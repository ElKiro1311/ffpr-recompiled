package android.content;

import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;

public abstract class ContentProvider {
    private Context context;
    public static String fakeCallingPackage;

    public void attachInfo(Context context, ProviderInfo info) {
        this.context = context;
        onCreate();
    }

    public final Context getContext() {
        return context;
    }

    public final String getCallingPackage() {
        return fakeCallingPackage;
    }

    public abstract boolean onCreate();
    public Bundle call(String method, String arg, Bundle extras) { return null; }
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException { return null; }
    public abstract Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder);
    public abstract String getType(Uri uri);
    public abstract Uri insert(Uri uri, ContentValues values);
    public abstract int delete(Uri uri, String selection, String[] selectionArgs);
    public abstract int update(Uri uri, ContentValues values, String selection, String[] selectionArgs);
}
