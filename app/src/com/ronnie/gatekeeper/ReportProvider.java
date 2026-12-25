package com.ronnie.gatekeeper;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Serves exactly two files from the app cache — the weekly
 * report card PNG and the user-started diagnostic capture — so
 * they can be shared through the Android share sheet without
 * storage permissions (no AndroidX FileProvider in this
 * pure-Java build). Nothing else is readable through it.
 */
public class ReportProvider extends ContentProvider {

    static final String AUTHORITY = "com.ronnie.gatekeeper.fileprovider";
    static final String FILE_NAME = "gatekeeper-week.png";

    static Uri reportUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + FILE_NAME);
    }

    static Uri diagnosticsUri() {
        return Uri.parse("content://" + AUTHORITY + "/"
                + Diagnostics.FILE_NAME);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!FILE_NAME.equals(name)
                && !Diagnostics.FILE_NAME.equals(name)) {
            throw new FileNotFoundException("unknown file");
        }
        File f = new File(getContext().getCacheDir(), name);
        if (!f.exists()) throw new FileNotFoundException("no report yet");
        return ParcelFileDescriptor.open(f,
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return Diagnostics.FILE_NAME.equals(uri.getLastPathSegment())
                ? "text/plain" : "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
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
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
