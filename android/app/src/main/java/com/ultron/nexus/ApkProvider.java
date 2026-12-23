package com.ultron.nexus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Pure-SDK ContentProvider (zero AndroidX dependency) serving only validated APK update files
 * inside cacheDir/updates/ for Android's native package installer.
 */
public final class ApkProvider extends ContentProvider {
    public static final String AUTHORITY = "com.ultron.nexus.updates";

    public static File getUpdatesDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "updates");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getUpdateApkFile(Context ctx, String name) {
        String safe = (name == null ? "ultron-update.apk" : new File(name).getName())
                .replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!safe.endsWith(".apk")) safe = safe + ".apk";
        return new File(getUpdatesDir(ctx), safe);
    }

    public static Uri getUriForApk(String filename) {
        String safe = new File(filename).getName().replaceAll("[^a-zA-Z0-9._-]", "_");
        return Uri.parse("content://" + AUTHORITY + "/" + safe);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("No context");
        String seg = uri.getLastPathSegment();
        if (seg == null || !seg.endsWith(".apk") || seg.contains("..")) {
            throw new FileNotFoundException("Disallowed APK path");
        }
        File f = getUpdateApkFile(getContext(), seg);
        if (!f.exists()) throw new FileNotFoundException("APK not found");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
