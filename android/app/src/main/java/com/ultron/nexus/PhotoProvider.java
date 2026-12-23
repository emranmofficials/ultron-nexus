package com.ultron.nexus;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal pure-SDK ContentProvider (zero AndroidX dependency) serving only
 * camera capture files inside cacheDir/snaps/ so Gemini 4 Live receives
 * full-resolution photos instead of low-res thumbnails.
 */
public final class PhotoProvider extends ContentProvider {
    public static final String AUTHORITY = "com.ultron.nexus.photos";

    public static File getCaptureFile(android.content.Context ctx) {
        File dir = new File(ctx.getCacheDir(), "snaps");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "capture.jpg");
    }

    public static Uri getCaptureUri() {
        return Uri.parse("content://" + AUTHORITY + "/capture.jpg");
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (getContext() == null) throw new FileNotFoundException("No context");
        String seg = uri.getLastPathSegment();
        if (!"capture.jpg".equals(seg)) throw new FileNotFoundException("Disallowed path");
        File f = getCaptureFile(getContext());
        int pfdMode = ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE;
        if ("r".equals(mode)) pfdMode = ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(f, pfdMode);
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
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
