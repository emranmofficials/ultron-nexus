package com.ultron.nexus;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Self-contained In-App Update & APK Installation Engine (zero external deps).
 * - Checks a GitHub Releases API endpoint or custom JSON update manifest
 * - Downloads APK over HTTPS with live progress & optional SHA-256 verification
 * - Installs both remote updates and local .apk files via Android's native installer
 */
public final class AppUpdater {
    public interface ProgressListener {
        void onProgress(int pct, long downloaded, long total);
    }

    private AppUpdater() {}

    public static JSONObject currentVersion(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            boolean canInstall = Build.VERSION.SDK_INT < 26 || ctx.getPackageManager().canRequestPackageInstalls();
            o.put("versionName", pi.versionName == null ? "0.0.0" : pi.versionName)
                    .put("versionCode", code)
                    .put("canInstall", canInstall);
        } catch (Exception e) {
            try { o.put("versionName", "3.5.0").put("versionCode", 16).put("canInstall", false); }
            catch (Exception ignored) {}
        }
        return o;
    }

    public static boolean canInstallPackages(Context ctx) {
        return Build.VERSION.SDK_INT < 26 || ctx.getPackageManager().canRequestPackageInstalls();
    }

    public static void openInstallPermissionSettings(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Checks a GitHub Releases API URL (https://api.github.com/repos/owner/repo/releases/latest)
     * or custom JSON manifest ({"versionName":"3.6.0","versionCode":17,"apkUrl":"https://...","notes":"...","sha256":"..."}).
     */
    public static JSONObject checkForUpdate(Context ctx, String feedUrl) {
        JSONObject out = new JSONObject();
        String urlStr = feedUrl == null ? "" : feedUrl.trim();
        if (urlStr.isEmpty()) {
            try {
                return out.put("ok", false).put("error", "Add a GitHub Releases API URL or JSON manifest URL first.");
            } catch (Exception e) { return out; }
        }
        if (!isSafeUrl(urlStr)) {
            try { return out.put("ok", false).put("error", "Only HTTPS URLs (or local LAN dev URLs) are allowed."); }
            catch (Exception e) { return out; }
        }

        HttpURLConnection conn = null;
        try {
            JSONObject cur = currentVersion(ctx);
            String curName = cur.optString("versionName", "0.0.0");
            long curCode = cur.optLong("versionCode", 0);

            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "UltronAI-Updater/" + curName);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return out.put("ok", false).put("error", "HTTP " + code + " while checking updates.");
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append("\n");
            }
            JSONObject root = new JSONObject(sb.toString());

            String remoteName = "";
            long remoteCode = 0;
            String apkUrl = "";
            String notes = "";
            String sha256 = "";
            long sizeBytes = 0;

            if (root.has("tag_name") && root.has("assets")) {
                // GitHub Releases API format
                remoteName = root.optString("tag_name", "").replaceFirst("^[vV]", "").trim();
                notes = root.optString("body", "").trim();
                JSONArray assets = root.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String n = a.optString("name", "").toLowerCase();
                        if (n.endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", "");
                            sizeBytes = a.optLong("size", 0);
                            break;
                        }
                    }
                }
            } else {
                // Custom JSON manifest format
                remoteName = root.optString("versionName", root.optString("version", "")).replaceFirst("^[vV]", "").trim();
                remoteCode = root.optLong("versionCode", root.optLong("code", 0));
                apkUrl = root.optString("apkUrl", root.optString("url", ""));
                notes = root.optString("notes", root.optString("changelog", "")).trim();
                sha256 = root.optString("sha256", "").trim().toLowerCase();
                sizeBytes = root.optLong("size", 0);
            }

            boolean updateAvailable = false;
            if (remoteCode > 0) {
                updateAvailable = remoteCode > curCode;
            } else if (!remoteName.isEmpty()) {
                updateAvailable = compareSemver(remoteName, curName) > 0;
            }

            return out.put("ok", true)
                    .put("currentVersion", curName)
                    .put("currentCode", curCode)
                    .put("remoteVersion", remoteName)
                    .put("remoteCode", remoteCode)
                    .put("apkUrl", apkUrl)
                    .put("notes", notes)
                    .put("sha256", sha256)
                    .put("size", sizeBytes)
                    .put("updateAvailable", updateAvailable && !apkUrl.isEmpty());
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", "Update check failed: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static JSONObject downloadApk(Context ctx, String apkUrl, String expectedSha256, ProgressListener listener) {
        JSONObject out = new JSONObject();
        if (!isSafeUrl(apkUrl)) {
            try { return out.put("ok", false).put("error", "Invalid or insecure APK URL."); }
            catch (Exception e) { return out; }
        }
        File target = ApkProvider.getUpdateApkFile(ctx, "ultron-update.apk");
        File part = new File(ApkProvider.getUpdatesDir(ctx), "ultron-update.apk.part");
        if (part.exists()) part.delete();

        HttpURLConnection conn = null;
        try {
            URL url = new URL(apkUrl);
            for (int hop = 0; hop < 5; hop++) {
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "UltronAI-Updater");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                int status = conn.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_TEMP
                        || status == HttpURLConnection.HTTP_MOVED_PERM
                        || status == HttpURLConnection.HTTP_SEE_OTHER
                        || status == 307 || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (loc == null || !isSafeUrl(loc)) {
                        return out.put("ok", false).put("error", "Unsafe redirect URL.");
                    }
                    url = new URL(loc);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    return out.put("ok", false).put("error", "Download failed: HTTP " + status);
                }
                break;
            }
            if (conn == null) return out.put("ok", false).put("error", "Too many redirects.");

            long total = conn.getContentLengthLong();
            long done = 0;
            int lastPct = -1;
            MessageDigest md = MessageDigest.getInstance("SHA-256");

            try (InputStream is = new BufferedInputStream(conn.getInputStream());
                 FileOutputStream fos = new FileOutputStream(part)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    md.update(buf, 0, n);
                    done += n;
                    if (listener != null) {
                        int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : -1;
                        if (pct != lastPct) {
                            lastPct = pct;
                            listener.onProgress(pct, done, total);
                        }
                    }
                }
                fos.flush();
            }

            if (done < 100_000) {
                part.delete();
                return out.put("ok", false).put("error", "Downloaded file is too small to be a valid APK.");
            }

            String gotHash = toHex(md.digest());
            if (expectedSha256 != null && !expectedSha256.trim().isEmpty()
                    && !gotHash.equalsIgnoreCase(expectedSha256.trim())) {
                part.delete();
                return out.put("ok", false).put("error", "SHA-256 verification failed! Update aborted.");
            }

            if (target.exists()) target.delete();
            if (!part.renameTo(target)) {
                return out.put("ok", false).put("error", "Could not finalize APK file.");
            }
            return out.put("ok", true)
                    .put("file", target.getName())
                    .put("bytes", done)
                    .put("sha256", gotHash);
        } catch (Exception e) {
            if (part.exists()) part.delete();
            try { return out.put("ok", false).put("error", "Download error: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Copies a user-picked local APK URI into cacheDir/updates/ so ApkProvider can install it safely. */
    public static JSONObject stageLocalApk(Context ctx, Uri srcUri) {
        JSONObject out = new JSONObject();
        File target = ApkProvider.getUpdateApkFile(ctx, "ultron-local.apk");
        try (InputStream is = ctx.getContentResolver().openInputStream(srcUri);
             FileOutputStream fos = new FileOutputStream(target)) {
            if (is == null) return out.put("ok", false).put("error", "Could not read selected file.");
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                fos.write(buf, 0, n);
                total += n;
            }
            fos.flush();
            if (total < 100_000) {
                target.delete();
                return out.put("ok", false).put("error", "Selected file does not look like a valid APK.");
            }
            return out.put("ok", true).put("file", target.getName()).put("bytes", total);
        } catch (Exception e) {
            if (target.exists()) target.delete();
            try { return out.put("ok", false).put("error", "Failed to read APK: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public static JSONObject launchInstaller(Context ctx, String filename) {
        JSONObject out = new JSONObject();
        try {
            if (!canInstallPackages(ctx)) {
                openInstallPermissionSettings(ctx);
                return out.put("ok", false).put("needs_permission", true)
                        .put("error", "Allow 'Install unknown apps' for Ultron AI, then tap Install again.");
            }
            File f = ApkProvider.getUpdateApkFile(ctx, filename);
            if (!f.exists()) {
                return out.put("ok", false).put("error", "APK file not found.");
            }
            Uri uri = ApkProvider.getUriForApk(f.getName());
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(i);
            return out.put("ok", true);
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", "Installer error: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    private static boolean isSafeUrl(String u) {
        if (u == null) return false;
        String low = u.trim().toLowerCase();
        if (low.startsWith("https://")) return true;
        return low.startsWith("http://127.0.0.1") || low.startsWith("http://localhost")
                || low.startsWith("http://192.168.") || low.startsWith("http://10.");
    }

    public static int compareSemver(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int max = Math.max(pa.length, pb.length);
        for (int i = 0; i < max; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? Integer.parseInt(pa[i]) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
