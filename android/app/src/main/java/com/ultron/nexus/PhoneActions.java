package com.ultron.nexus;

import android.app.ActivityManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.AlarmClock;
import android.provider.Settings;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Real Android device controls & telemetry: apps, flashlight, volume, brightness,
 * ringer mode, alarms, timers, dialer, SMS draft, YouTube, web/maps search,
 * clipboard, share, battery, RAM, storage, network & local IP.
 */
public final class PhoneActions {

    private static final Map<String, String> APP_ALIASES = new HashMap<>();

    static {
        APP_ALIASES.put("ইউটিউব", "youtube");
        APP_ALIASES.put("হোয়াটসঅ্যাপ", "whatsapp");
        APP_ALIASES.put("হোয়াটসঅ্যাপ", "whatsapp");
        APP_ALIASES.put("ফেসবুক", "facebook");
        APP_ALIASES.put("মেসেঞ্জার", "messenger");
        APP_ALIASES.put("ক্রোম", "chrome");
        APP_ALIASES.put("ক্যামেরা", "camera");
        APP_ALIASES.put("ক্যালকুলেটর", "calculator");
        APP_ALIASES.put("সেটিংস", "settings");
        APP_ALIASES.put("ম্যাপস", "maps");
        APP_ALIASES.put("ম্যাপ", "maps");
        APP_ALIASES.put("টেলিগ্রাম", "telegram");
        APP_ALIASES.put("ইনস্টাগ্রাম", "instagram");
        APP_ALIASES.put("প্লে স্টোর", "play store");
        APP_ALIASES.put("গ্যালারি", "gallery");
        APP_ALIASES.put("ফোন", "phone");
        APP_ALIASES.put("মেসেজ", "messages");
        APP_ALIASES.put("ক্লক", "clock");
        APP_ALIASES.put("ঘড়ি", "clock");
        APP_ALIASES.put("ঘড়ি", "clock");
        APP_ALIASES.put("ক্যালেন্ডার", "calendar");
        APP_ALIASES.put("নোটস", "notes");
        APP_ALIASES.put("স্পটিফাই", "spotify");
        APP_ALIASES.put("ব্রাউজার", "chrome");
        APP_ALIASES.put("জিমেইল", "gmail");
        APP_ALIASES.put("বিকাশ", "bkash");
        APP_ALIASES.put("নগদ", "nagad");
        APP_ALIASES.put("ফাইল", "files");
        APP_ALIASES.put("ম্যানেজার", "files");
    }

    private final Context ctx;
    private String torchCameraId = null;
    private boolean torchOn = false;

    public PhoneActions(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public boolean isTorchOn() {
        return torchOn;
    }

    public String setFlashlight(boolean on) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return "Camera service unavailable.";
            if (torchCameraId == null) {
                for (String id : cm.getCameraIdList()) {
                    CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                    Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                    if (Boolean.TRUE.equals(hasFlash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        torchCameraId = id;
                        break;
                    }
                }
                if (torchCameraId == null && cm.getCameraIdList().length > 0) {
                    torchCameraId = cm.getCameraIdList()[0];
                }
            }
            if (torchCameraId == null) return "No flashlight found on this device.";
            cm.setTorchMode(torchCameraId, on);
            torchOn = on;
            return on ? "টর্চলাইট চালু করা হয়েছে।" : "টর্চলাইট বন্ধ করা হয়েছে।";
        } catch (Exception e) {
            return "Flashlight error: " + e.getMessage();
        }
    }

    public int getVolumePercent() {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return 0;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            return Math.round(cur * 100f / Math.max(1, max));
        } catch (Exception e) {
            return 0;
        }
    }

    public String adjustVolume(String mode, int percent) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "Audio service unavailable.";
            int stream = AudioManager.STREAM_MUSIC;
            int max = am.getStreamMaxVolume(stream);
            String m = mode == null ? "" : mode.toLowerCase(Locale.ROOT);
            if ("mute".equals(m)) {
                am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI);
                return "মিডিয়া ভলিউম মিউট করা হয়েছে।";
            }
            if ("max".equals(m) || "full".equals(m)) {
                am.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI);
                return "মিডিয়া ভলিউম ১০০% করা হয়েছে।";
            }
            if ("up".equals(m)) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
                int pct = Math.round(am.getStreamVolume(stream) * 100f / Math.max(1, max));
                return "ভলিউম বাড়ানো হয়েছে (" + pct + "%)।";
            }
            if ("down".equals(m)) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                int pct = Math.round(am.getStreamVolume(stream) * 100f / Math.max(1, max));
                return "ভলিউম কমানো হয়েছে (" + pct + "%)।";
            }
            int clamped = Math.max(0, Math.min(100, percent));
            int target = Math.round(max * (clamped / 100f));
            am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI);
            return "মিডিয়া ভলিউম " + clamped + "% সেট করা হয়েছে।";
        } catch (Exception e) {
            return "Volume error: " + e.getMessage();
        }
    }

    public String setRingerMode(String mode) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "Audio service unavailable.";
            String m = mode == null ? "" : mode.toLowerCase(Locale.ROOT);
            if (m.contains("vibrate") || m.contains("ভাইব্রেট")) {
                am.setRingerMode(AudioManager.RINGER_MODE_VIBRATE);
                return "ফোন ভাইব্রেট মোডে দেওয়া হয়েছে।";
            }
            if (m.contains("silent") || m.contains("সাইলেন্ট")) {
                am.setRingerMode(AudioManager.RINGER_MODE_SILENT);
                return "ফোন সাইলেন্ট মোডে দেওয়া হয়েছে (DND অনুমতি প্রয়োজন হতে পারে)।";
            }
            am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            return "ফোন নরমাল রিং মোডে দেওয়া হয়েছে।";
        } catch (Exception e) {
            return "Ringer mode error (grant Do Not Disturb access if silent): " + e.getMessage();
        }
    }

    public String setBrightness(int percent) {
        try {
            if (!Settings.System.canWrite(ctx)) {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:" + ctx.getPackageName()));
                startSafe(i);
                return "ব্রাইটনেস পরিবর্তন করতে 'Modify system settings' অনুমতি চালু করুন। সেটিংস খোলা হয়েছে।";
            }
            int clamped = Math.max(5, Math.min(100, percent));
            int val = Math.round(clamped * 255f / 100f);
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, val);
            return "স্ক্রিন ব্রাইটনেস " + clamped + "% সেট করা হয়েছে।";
        } catch (Exception e) {
            return "Brightness error: " + e.getMessage();
        }
    }

    public int getBrightnessPercent() {
        try {
            int val = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.round(val * 100f / 255f);
        } catch (Exception e) {
            return 50;
        }
    }

    public String copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return "Clipboard unavailable.";
            cm.setPrimaryClip(ClipData.newPlainText("Ultron Nexus", text == null ? "" : text));
            return "ক্লিপবোর্ডে কপি করা হয়েছে।";
        } catch (Exception e) {
            return "Clipboard error: " + e.getMessage();
        }
    }

    public String shareText(String text) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
        Intent chooser = Intent.createChooser(send, "Share from Ultron Nexus");
        return startSafe(chooser) ? "শেয়ার মেনু খোলা হয়েছে।" : "শেয়ার করা যায়নি।";
    }

    public String openSettingsPanel(String kind) {
        String k = (kind == null ? "" : kind).toLowerCase(Locale.ROOT);
        String action = Settings.ACTION_SETTINGS;
        String label = "Settings";
        if (k.contains("wifi") || k.contains("wi-fi") || k.contains("ওয়াইফাই")) {
            action = Settings.ACTION_WIFI_SETTINGS; label = "Wi-Fi Settings";
        } else if (k.contains("bluetooth") || k.contains("ব্লুটুথ")) {
            action = Settings.ACTION_BLUETOOTH_SETTINGS; label = "Bluetooth Settings";
        } else if (k.contains("display") || k.contains("ডিসপ্লে")) {
            action = Settings.ACTION_DISPLAY_SETTINGS; label = "Display Settings";
        } else if (k.contains("sound") || k.contains("সাউন্ড")) {
            action = Settings.ACTION_SOUND_SETTINGS; label = "Sound Settings";
        } else if (k.contains("battery") || k.contains("ব্যাটারি")) {
            action = Intent.ACTION_POWER_USAGE_SUMMARY; label = "Battery Usage";
        } else if (k.contains("accessibility") || k.contains("pilot")) {
            action = Settings.ACTION_ACCESSIBILITY_SETTINGS; label = "Accessibility Settings";
        }
        return startSafe(new Intent(action)) ? label + " খোলা হয়েছে।" : label + " খোলা যায়নি।";
    }

    public JSONArray listInstalledApps(String filter, int limit) {
        JSONArray arr = new JSONArray();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN, null);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
            String q = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
            List<JSONObject> list = new ArrayList<>();
            Map<String, Boolean> seen = new HashMap<>();
            for (ResolveInfo ri : apps) {
                String pkg = ri.activityInfo.packageName;
                if (seen.containsKey(pkg)) continue;
                seen.put(pkg, true);
                String label = ri.loadLabel(pm).toString();
                if (!q.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(q)
                        && !pkg.toLowerCase(Locale.ROOT).contains(q)) continue;
                JSONObject o = new JSONObject();
                o.put("label", label);
                o.put("package", pkg);
                list.add(o);
            }
            list.sort(Comparator.comparing(o -> o.optString("label", "").toLowerCase(Locale.ROOT)));
            for (int i = 0; i < Math.min(limit, list.size()); i++) arr.put(list.get(i));
        } catch (Exception ignored) {}
        return arr;
    }

    public String openAppByPackage(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null && startSafe(launch)) {
                return pkg + " খোলা হয়েছে।";
            }
        } catch (Exception ignored) {}
        return "অ্যাপটি খোলা যায়নি: " + pkg;
    }

    public String openApp(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            return "কোন অ্যাপ খুলব বলুন।";
        }
        String query = rawName.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : APP_ALIASES.entrySet()) {
            if (query.contains(entry.getKey())) {
                query = entry.getValue();
                break;
            }
        }
        if (query.equals("settings") || query.equals("wifi") || query.equals("wi-fi") || query.equals("bluetooth")) {
            return openSettingsPanel(query);
        }

        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);

        String bestPkg = null;
        String bestLabel = null;
        int bestScore = 0;

        for (ResolveInfo ri : apps) {
            String label = ri.loadLabel(pm).toString();
            String lLow = label.toLowerCase(Locale.ROOT);
            String pkg = ri.activityInfo.packageName;
            String pLow = pkg.toLowerCase(Locale.ROOT);
            int score = 0;
            if (lLow.equals(query)) score = 100;
            else if (lLow.startsWith(query)) score = 80;
            else if (lLow.contains(query)) score = 60;
            else if (pLow.contains(query)) score = 40;
            if (score > bestScore) {
                bestScore = score;
                bestPkg = pkg;
                bestLabel = label;
            }
        }

        if (bestPkg != null) {
            Intent launch = pm.getLaunchIntentForPackage(bestPkg);
            if (launch != null && startSafe(launch)) {
                return bestLabel + " খোলা হয়েছে।";
            }
        }
        try {
            List<ApplicationInfo> all = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : all) {
                String label = pm.getApplicationLabel(ai).toString();
                if (label.toLowerCase(Locale.ROOT).contains(query)) {
                    Intent launch = pm.getLaunchIntentForPackage(ai.packageName);
                    if (launch != null && startSafe(launch)) {
                        return label + " খোলা হয়েছে।";
                    }
                }
            }
        } catch (Exception ignored) {}
        return "'" + rawName.trim() + "' অ্যাপটি ফোনে খুঁজে পাওয়া যায়নি।";
    }

    public String openDialer(String numberOrName) {
        String raw = numberOrName == null ? "" : numberOrName.trim();
        String clean = raw.replaceAll("[^0-9+*#]", "");
        String matchedName = null;
        if (clean.length() < 3 && !raw.isEmpty()) {
            String[] found = lookupContactPhone(raw);
            if (found != null) {
                matchedName = found[0];
                clean = found[1].replaceAll("[^0-9+*#]", "");
            } else {
                return "কন্টাক্টে '" + raw + "' পাওয়া যায়নি (Contacts অনুমতি চালু আছে কি দেখুন)।";
            }
        }
        Intent intent = new Intent(Intent.ACTION_DIAL);
        if (!clean.isEmpty()) intent.setData(Uri.parse("tel:" + clean));
        if (startSafe(intent)) {
            if (matchedName != null) return matchedName + " (" + clean + ") নম্বরে ডায়ালার খোলা হয়েছে।";
            return clean.isEmpty() ? "ডায়ালার খোলা হয়েছে।" : clean + " নম্বরে ডায়ালার খোলা হয়েছে (কল করতে Call বাটনে ট্যাপ করুন)।";
        }
        return "ডায়ালার খোলা যায়নি।";
    }

    public String openSms(String numberOrName, String message) {
        String raw = numberOrName == null ? "" : numberOrName.trim();
        String clean = raw.replaceAll("[^0-9+]", "");
        if (clean.length() < 3 && !raw.isEmpty()) {
            String[] found = lookupContactPhone(raw);
            if (found != null) clean = found[1].replaceAll("[^0-9+]", "");
        }
        Intent intent = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + clean));
        if (message != null && !message.isEmpty()) {
            intent.putExtra("sms_body", message);
        }
        if (startSafe(intent)) {
            return "SMS ড্রাফট খোলা হয়েছে — পাঠানোর আগে দেখে Send করুন।";
        }
        return "SMS অ্যাপ খোলা যায়নি।";
    }

    /** Returns {displayName, phoneNumber} or null if not found / no READ_CONTACTS permission. */
    public String[] lookupContactPhone(String query) {
        if (query == null || query.trim().isEmpty()) return null;
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return null;
        android.database.Cursor c = null;
        try {
            c = ctx.getContentResolver().query(
                    android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{
                            android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                    },
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
                    new String[]{"%" + query.trim() + "%"},
                    null);
            if (c != null && c.moveToFirst()) {
                return new String[]{c.getString(0), c.getString(1)};
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    public String setAlarm(int hour, int minute, String label) {
        int h = Math.max(0, Math.min(23, hour));
        int m = Math.max(0, Math.min(59, minute));
        Intent intent = new Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_MESSAGE, (label == null || label.isEmpty()) ? "Ultron Alarm" : label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false);
        if (startSafe(intent)) {
            return String.format(Locale.US, "অ্যালার্ম সেট করা হচ্ছে: %02d:%02d%s", h, m,
                    (label != null && !label.isEmpty()) ? " (" + label + ")" : "");
        }
        return "Clock অ্যাপে অ্যালার্ম সেট করা যায়নি।";
    }

    public String setTimer(int seconds, String label) {
        int sec = Math.max(5, seconds);
        Intent intent = new Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, sec)
                .putExtra(AlarmClock.EXTRA_MESSAGE, (label == null || label.isEmpty()) ? "Ultron Timer" : label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, false);
        if (startSafe(intent)) {
            if (sec >= 60 && sec % 60 == 0) {
                return (sec / 60) + " মিনিটের টাইমার চালু করা হচ্ছে।";
            }
            return sec + " সেকেন্ডের টাইমার চালু করা হচ্ছে।";
        }
        return "টাইমার চালু করা যায়নি।";
    }

    public String openYouTube(String query) {
        String q = query == null ? "" : query.trim();
        Uri uri = q.isEmpty()
                ? Uri.parse("https://www.youtube.com")
                : Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q));
        if (startSafe(new Intent(Intent.ACTION_VIEW, uri))) {
            return q.isEmpty() ? "YouTube খোলা হয়েছে।" : "YouTube-এ '" + q + "' সার্চ করা হচ্ছে।";
        }
        return "YouTube খোলা যায়নি।";
    }

    public String webSearch(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return "কী সার্চ করব বলুন।";
        Uri uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q));
        if (startSafe(new Intent(Intent.ACTION_VIEW, uri))) {
            return "Google-এ '" + q + "' সার্চ করা হচ্ছে।";
        }
        return "ব্রাউজার খোলা যায়নি।";
    }

    public String openUrl(String url) {
        String u = url == null ? "" : url.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://" + u;
        if (startSafe(new Intent(Intent.ACTION_VIEW, Uri.parse(u)))) {
            return "লিংক খোলা হচ্ছে: " + u;
        }
        return "লিংক খোলা যায়নি।";
    }

    public String openMaps(String place) {
        String p = place == null ? "" : place.trim();
        Uri uri = Uri.parse("geo:0,0?q=" + Uri.encode(p));
        if (startSafe(new Intent(Intent.ACTION_VIEW, uri))) {
            return "ম্যাপে '" + p + "' খোঁজা হচ্ছে।";
        }
        return "ম্যাপ খোলা যায়নি।";
    }

    public String getLocalIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "Offline";
    }

    public String getNetworkType() {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "Unknown";
            Network net = cm.getActiveNetwork();
            if (net == null) return "Offline";
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            if (caps == null) return "Offline";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile Data";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return "VPN";
            return "Connected";
        } catch (Exception e) {
            return "Unknown";
        }
    }

    public String getTimeString(boolean bangla) {
        SimpleDateFormat sdf = new SimpleDateFormat("EEEE, dd MMMM yyyy — hh:mm a", Locale.US);
        return (bangla ? "এখন সময়: " : "Current time: ") + sdf.format(new Date());
    }

    public JSONObject getDeviceTelemetry() {
        JSONObject o = new JSONObject();
        try {
            int pct = -1;
            boolean charging = false;
            float tempC = 0f;
            Intent bi = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lv >= 0 && sc > 0) pct = Math.round(lv * 100f / sc);
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
                tempC = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f;
            }
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            double freeGb = fs.getAvailableBytes() / (1024.0 * 1024.0 * 1024.0);
            double totalGb = fs.getTotalBytes() / (1024.0 * 1024.0 * 1024.0);

            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            double freeRam = 0, totalRam = 0;
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                freeRam = mi.availMem / (1024.0 * 1024.0 * 1024.0);
                totalRam = mi.totalMem / (1024.0 * 1024.0 * 1024.0);
            }

            o.put("device", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
            o.put("battery_pct", pct);
            o.put("charging", charging);
            o.put("battery_temp_c", tempC);
            o.put("storage_free_gb", Math.round(freeGb * 10.0) / 10.0);
            o.put("storage_total_gb", Math.round(totalGb * 10.0) / 10.0);
            o.put("ram_free_gb", Math.round(freeRam * 10.0) / 10.0);
            o.put("ram_total_gb", Math.round(totalRam * 10.0) / 10.0);
            o.put("network_type", getNetworkType());
            o.put("local_ip", getLocalIp());
            o.put("volume_pct", getVolumePercent());
            o.put("brightness_pct", getBrightnessPercent());
            o.put("torch_on", torchOn);
        } catch (Exception ignored) {}
        return o;
    }

    public String getBatteryAndStorage(boolean bangla) {
        JSONObject t = getDeviceTelemetry();
        if (bangla) {
            return String.format(Locale.US,
                    "ডিভাইস: %s (Android %s)\nব্যাটারি: %d%%%s (%.1f°C)\nRAM ফ্রি: %.1f / %.1f GB\nস্টোরেজ ফ্রি: %.1f / %.1f GB\nনেটওয়ার্ক: %s (%s)",
                    t.optString("device"), t.optString("android"),
                    t.optInt("battery_pct"), t.optBoolean("charging") ? " (চার্জ হচ্ছে)" : "", t.optDouble("battery_temp_c"),
                    t.optDouble("ram_free_gb"), t.optDouble("ram_total_gb"),
                    t.optDouble("storage_free_gb"), t.optDouble("storage_total_gb"),
                    t.optString("network_type"), t.optString("local_ip"));
        }
        return String.format(Locale.US,
                "Device: %s (Android %s)\nBattery: %d%%%s (%.1f°C)\nRAM free: %.1f / %.1f GB\nStorage free: %.1f / %.1f GB\nNetwork: %s (%s)",
                t.optString("device"), t.optString("android"),
                t.optInt("battery_pct"), t.optBoolean("charging") ? " (charging)" : "", t.optDouble("battery_temp_c"),
                t.optDouble("ram_free_gb"), t.optDouble("ram_total_gb"),
                t.optDouble("storage_free_gb"), t.optDouble("storage_total_gb"),
                t.optString("network_type"), t.optString("local_ip"));
    }

    /** Returns last known GPS/Network coordinates if location permission is granted, otherwise ok=false. */
    public JSONObject getLocationJson() {
        JSONObject out = new JSONObject();
        try {
            boolean fine = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            boolean coarse = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            if (!fine && !coarse) {
                return out.put("ok", false).put("error", "Location permission not granted");
            }
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return out.put("ok", false).put("error", "LocationManager unavailable");
            Location best = null;
            String[] providers = fine
                    ? new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}
                    : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
            for (String p : providers) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (SecurityException ignored) {}
            }
            if (best == null) return out.put("ok", false).put("error", "No cached GPS fix yet");
            return out.put("ok", true)
                    .put("lat", best.getLatitude())
                    .put("lon", best.getLongitude())
                    .put("provider", best.getProvider());
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); } catch (Exception ignored) { return out; }
        }
    }

    /** Sends standard Android media playback key events (play, pause, toggle, next, prev). */
    public String mediaControl(String op) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "AudioManager unavailable.";
            int code;
            String label;
            String low = op == null ? "toggle" : op.toLowerCase(Locale.ROOT);
            switch (low) {
                case "play": code = KeyEvent.KEYCODE_MEDIA_PLAY; label = "প্লে করা হচ্ছে।"; break;
                case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; label = "পজ করা হয়েছে।"; break;
                case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; label = "পরের গান।"; break;
                case "prev":
                case "previous": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; label = "আগের গান।"; break;
                default: code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; label = "মিডিয়া প্লে/পজ টগল করা হয়েছে।"; break;
            }
            long now = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(now, now + 40, KeyEvent.ACTION_UP, code, 0));
            return label;
        } catch (Exception e) {
            return "মিডিয়া কন্ট্রোল ব্যর্থ: " + e.getMessage();
        }
    }

    private boolean startSafe(Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
