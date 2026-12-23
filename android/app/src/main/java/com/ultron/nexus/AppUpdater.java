package com.ultron.nexus;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Self-contained In-App Update & PackageInstaller Engine (zero external deps).
 * - Checks GitHub Releases API (default: emranmofficials/ultron-nexus)
 * - Auto-parses release notes, APK size, and SHA-256 (from asset digest or release body)
 * - Downloads APK over HTTPS with retries, relative redirect support & live progress
 * - Reuses verified cached APK if already downloaded
 * - Installs via Android PackageInstaller.Session (with graceful ACTION_VIEW fallback)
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
            boolean canInstall = canInstallPackages(ctx);
            o.put("versionName", pi.versionName == null ? "0.0.0" : pi.versionName)
                    .put("versionCode", code)
                    .put("canInstall", canInstall);
        } catch (Exception e) {
            try { o.put("versionName", "3.7.0").put("versionCode", 19).put("canInstall", false); }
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

    public static String targetApkName(String version) {
        String safe = (version == null ? "latest" : version).replaceAll("[^0-9A-Za-z._-]", "_");
        return "ultron-" + safe + ".apk";
    }

    public static boolean isApkCached(Context ctx, String version, long expectedSize) {
        if (version == null || version.trim().isEmpty()) return false;
        File f = ApkProvider.getUpdateApkFile(ctx, targetApkName(version));
        if (!f.exists() || f.length() < 100_000) return false;
        return expectedSize <= 0 || Math.abs(f.length() - expectedSize) < 4096;
    }

    /** Cleans older cached update APKs to save storage. */
    public static void cleanOldUpdates(Context ctx, String keepName) {
        try {
            File dir = ApkProvider.getUpdatesDir(ctx);
            File[] files = dir.listFiles();
            if (files == null) return;
            for (File f : files) {
                if (f.isFile() && !f.getName().equals(keepName) && !f.getName().endsWith(".part")) {
                    f.delete();
                }
            }
        } catch (Exception ignored) {}
    }

    public static JSONObject checkForUpdate(Context ctx, String feedUrl) {
        JSONObject out = new JSONObject();
        String urlStr = (feedUrl == null || feedUrl.trim().isEmpty())
                ? UpdateCheckReceiver.DEFAULT_FEED_URL
                : feedUrl.trim();
        if (!isSafeUrl(urlStr)) {
            try { return out.put("ok", false).put("error", "শুধু HTTPS আপডেট লিংক অনুমোদিত।"); }
            catch (Exception e) { return out; }
        }

        HttpURLConnection conn = null;
        try {
            JSONObject cur = currentVersion(ctx);
            String curName = cur.optString("versionName", "0.0.0");
            long curCode = cur.optLong("versionCode", 0);

            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/json");
            conn.setRequestProperty("User-Agent", "UltronAI-Updater/" + curName);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            int code = conn.getResponseCode();
            if (code == 403 || code == 429) {
                return out.put("ok", false).put("error", "GitHub rate limit হয়েছে — কিছুক্ষণ পর আবার চেষ্টা করুন।");
            }
            if (code < 200 || code >= 300) {
                return out.put("ok", false).put("error", "আপডেট সার্ভার HTTP " + code + " রিটার্ন করেছে।");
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
                            String digest = a.optString("digest", "");
                            if (digest.toLowerCase().startsWith("sha256:")) {
                                sha256 = digest.substring(7).trim().toLowerCase();
                            }
                            break;
                        }
                    }
                }
                if (sha256.isEmpty() && !notes.isEmpty()) {
                    Matcher m = Pattern.compile("(?i)sha-?256[^0-9a-f]{0,12}([0-9a-f]{64})").matcher(notes);
                    if (m.find()) sha256 = m.group(1).toLowerCase();
                }
            } else {
                remoteName = root.optString("versionName", root.optString("version", "")).replaceFirst("^[vV]", "").trim();
                remoteCode = root.optLong("versionCode", root.optLong("code", 0));
                apkUrl = root.optString("apkUrl", root.optString("url", ""));
                notes = root.optString("notes", root.optString("changelog", "")).trim();
                sha256 = root.optString("sha256", "").trim().toLowerCase();
                sizeBytes = root.optLong("size", 0);
            }

            boolean updateAvailable = false;
            if (remoteCode > 0) updateAvailable = remoteCode > curCode;
            else if (!remoteName.isEmpty()) updateAvailable = compareSemver(remoteName, curName) > 0;

            boolean cached = updateAvailable && isApkCached(ctx, remoteName, sizeBytes);
            String cachedFile = cached ? targetApkName(remoteName) : "";

            return out.put("ok", true)
                    .put("currentVersion", curName)
                    .put("currentCode", curCode)
                    .put("remoteVersion", remoteName)
                    .put("remoteCode", remoteCode)
                    .put("apkUrl", apkUrl)
                    .put("notes", notes)
                    .put("sha256", sha256)
                    .put("size", sizeBytes)
                    .put("cached", cached)
                    .put("cachedFile", cachedFile)
                    .put("updateAvailable", updateAvailable && !apkUrl.isEmpty());
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", "ইন্টারনেট বা সার্ভার এরর: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static JSONObject downloadApk(Context ctx, String apkUrl, String version, long expectedSize, String expectedSha256, ProgressListener listener) {
        JSONObject out = new JSONObject();
        if (!isSafeUrl(apkUrl)) {
            try { return out.put("ok", false).put("error", "অবৈধ বা অনিরাপদ APK URL।"); }
            catch (Exception e) { return out; }
        }

        String fileName = targetApkName(version);
        File target = ApkProvider.getUpdateApkFile(ctx, fileName);
        if (isApkCached(ctx, version, expectedSize)) {
            if (listener != null) listener.onProgress(100, target.length(), target.length());
            try { return out.put("ok", true).put("file", fileName).put("bytes", target.length()).put("cached", true); }
            catch (Exception ignored) { return out; }
        }

        File part = new File(ApkProvider.getUpdatesDir(ctx), fileName + ".part");
        Exception lastErr = null;

        for (int attempt = 1; attempt <= 2; attempt++) {
            HttpURLConnection conn = null;
            if (part.exists()) part.delete();
            try {
                URL url = new URL(apkUrl);
                for (int hop = 0; hop < 8; hop++) {
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setRequestProperty("User-Agent", "UltronAI-Updater");
                    conn.setRequestProperty("Accept", "application/octet-stream, */*");
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(45000);
                    int status = conn.getResponseCode();
                    if (status == HttpURLConnection.HTTP_MOVED_TEMP
                            || status == HttpURLConnection.HTTP_MOVED_PERM
                            || status == HttpURLConnection.HTTP_SEE_OTHER
                            || status == 307 || status == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        conn = null;
                        if (loc == null || loc.trim().isEmpty()) {
                            return out.put("ok", false).put("error", "Redirect URL পাওয়া যায়নি।");
                        }
                        URL nextUrl = new URL(url, loc.trim());
                        if (!isSafeUrl(nextUrl.toString())) {
                            return out.put("ok", false).put("error", "অনিরাপদ redirect ব্লক করা হয়েছে।");
                        }
                        url = nextUrl;
                        continue;
                    }
                    if (status < 200 || status >= 300) {
                        throw new Exception("HTTP " + status);
                    }
                    break;
                }
                if (conn == null) throw new Exception("অনেক বেশি redirect হয়েছে।");

                long total = conn.getContentLengthLong();
                if (total <= 0 && expectedSize > 0) total = expectedSize;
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
                    return out.put("ok", false).put("error", "ডাউনলোড করা ফাইলটি বৈধ APK নয় (খুব ছোট)।");
                }
                String gotHash = toHex(md.digest());
                if (expectedSha256 != null && !expectedSha256.trim().isEmpty()
                        && !gotHash.equalsIgnoreCase(expectedSha256.trim())) {
                    part.delete();
                    return out.put("ok", false).put("error", "SHA-256 চেকসাম মেলেনি! নিরাপত্তা কারণে আপডেট বাতিল।");
                }
                if (target.exists()) target.delete();
                if (!part.renameTo(target)) {
                    return out.put("ok", false).put("error", "APK ফাইল সংরক্ষণ করা যায়নি (স্টোরেজ চেক করুন)।");
                }
                cleanOldUpdates(ctx, target.getName());
                if (listener != null) listener.onProgress(100, done, done);
                return out.put("ok", true)
                        .put("file", target.getName())
                        .put("bytes", done)
                        .put("sha256", gotHash);
            } catch (Exception e) {
                lastErr = e;
                if (part.exists()) part.delete();
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        try { return out.put("ok", false).put("error", "ডাউনলোড ব্যর্থ: " + (lastErr != null ? lastErr.getMessage() : "unknown")); }
        catch (Exception ignored) { return out; }
    }

    public static JSONObject stageLocalApk(Context ctx, Uri srcUri) {
        JSONObject out = new JSONObject();
        File target = ApkProvider.getUpdateApkFile(ctx, "ultron-local.apk");
        try (InputStream is = ctx.getContentResolver().openInputStream(srcUri);
             FileOutputStream fos = new FileOutputStream(target)) {
            if (is == null) return out.put("ok", false).put("error", "সিলেক্ট করা ফাইল পড়া যায়নি।");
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
                return out.put("ok", false).put("error", "সিলেক্ট করা ফাইলটি বৈধ APK নয়।");
            }
            return out.put("ok", true).put("file", target.getName()).put("bytes", total);
        } catch (Exception e) {
            if (target.exists()) target.delete();
            try { return out.put("ok", false).put("error", "APK পড়তে সমস্যা: " + e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    /**
     * Installs an APK inside cacheDir/updates/ using Android's modern PackageInstaller.Session API.
     * Falls back cleanly to ACTION_VIEW (ApkProvider) if the ROM rejects Session creation.
     */
    public static JSONObject launchInstaller(Context ctx, String filename) {
        JSONObject out = new JSONObject();
        if (!canInstallPackages(ctx)) {
            openInstallPermissionSettings(ctx);
            try {
                return out.put("ok", false)
                        .put("needs_permission", true)
                        .put("file", filename)
                        .put("error", "'Install unknown apps' অনুমতি চালু করুন — ফিরে এলেই ইনস্টল শুরু হবে।");
            } catch (Exception e) { return out; }
        }
        File f = ApkProvider.getUpdateApkFile(ctx, filename);
        if (!f.exists() || f.length() < 100_000) {
            try { return out.put("ok", false).put("error", "APK ফাইল পাওয়া যায়নি — আবার ডাউনলোড করুন।"); }
            catch (Exception e) { return out; }
        }

        // Primary: PackageInstaller.Session (modern, reliable, rich error feedback)
        PackageInstaller.Session session = null;
        try {
            PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(ctx.getPackageName());
            params.setSize(f.length());
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            }
            int sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);

            try (InputStream in = new FileInputStream(f);
                 OutputStream outStream = session.openWrite("ultron_update.apk", 0, f.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    outStream.write(buf, 0, n);
                }
                session.fsync(outStream);
            }

            Intent cbIntent = new Intent(ctx, UpdateInstallReceiver.class)
                    .setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS);
            // CRITICAL: PackageInstaller REQUIRES FLAG_MUTABLE on Android 12+ so EXTRA_STATUS/EXTRA_INTENT can be attached!
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) piFlags |= PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, cbIntent, piFlags);

            session.commit(pi.getIntentSender());
            session.close();
            session = null;
            return out.put("ok", true).put("method", "package_installer").put("file", f.getName());
        } catch (Throwable sessionErr) {
            if (session != null) {
                try { session.abandon(); } catch (Throwable ignored) {}
            }
            // Graceful fallback to ACTION_VIEW via ApkProvider
            try {
                Uri uri = ApkProvider.getUriForApk(f.getName());
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ctx.startActivity(i);
                return out.put("ok", true).put("method", "action_view").put("file", f.getName());
            } catch (Exception viewErr) {
                try {
                    return out.put("ok", false)
                            .put("error", "ইনস্টলার চালু করা যায়নি: " + sessionErr.getMessage());
                } catch (Exception ignored) { return out; }
            }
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
