package com.ultron.nexus;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/**
 * Receives Android PackageInstaller session commit callbacks and either:
 * - launches the system confirmation dialog (STATUS_PENDING_USER_ACTION), or
 * - reports clean success/failure status back to MainActivity/UI.
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    public static final String ACTION_INSTALL_STATUS = "com.ultron.nexus.ACTION_INSTALL_STATUS";

    public interface StatusListener {
        void onInstallStatus(String status, String message);
    }

    private static volatile StatusListener listener;

    public static void setStatusListener(StatusListener l) {
        listener = l;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    notifyListener("confirm", "ইনস্টল নিশ্চিত করুন...");
                } catch (Exception e) {
                    notifyListener("error", "ইনস্টল ডায়ালগ খোলা যায়নি: " + e.getMessage());
                }
            } else {
                notifyListener("error", "ইনস্টল ডায়ালগ পাওয়া যায়নি — ফাইল থেকে ইনস্টল চেষ্টা করুন।");
            }
            return;
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            notifyListener("success", "আপডেট সফলভাবে ইনস্টল হয়েছে!");
            return;
        }

        String human;
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                human = "ইনস্টলেশন বাতিল করা হয়েছে।";
                break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                human = "ডিভাইস/সিকিউরিটি পলিসি ইনস্টল ব্লক করেছে (Unknown Apps অনুমতি চেক করুন)।";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                human = "সিগনেচার বা প্যাকেজ কনফ্লিক্ট — আগের ভার্সন আনইনস্টল করে চেষ্টা করুন।";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                human = "এই APK আপনার ফোনের Android ভার্সন/আর্কিটেকচারের সাথে সামঞ্জস্যপূর্ণ নয়।";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                human = "অবৈধ APK ফাইল।";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                human = "ফোনে পর্যাপ্ত স্টোরেজ নেই।";
                break;
            default:
                human = "ইনস্টল ব্যর্থ হয়েছে" + (msg != null && !msg.isEmpty() ? ": " + msg : "।");
                break;
        }
        notifyListener("error", human);
    }

    private static void notifyListener(String status, String message) {
        StatusListener l = listener;
        if (l != null) {
            try { l.onInstallStatus(status, message); } catch (Throwable ignored) {}
        }
    }
}
