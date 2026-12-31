package android.content.pm;

import android.content.ComponentName;

public abstract class PackageManager {
    public static final int CERT_INPUT_SHA256 = 1;
    public static final int GET_SIGNATURES = 0x40;
    public static final int GET_META_DATA = 0x80;

    public static class NameNotFoundException extends Exception {
        private static final long serialVersionUID = 1L;
        public NameNotFoundException(String msg) { super(msg); }
    }

    public abstract boolean hasSigningCertificate(String packageName, byte[] certificate, int type);
    public abstract PackageInfo getPackageInfo(String packageName, int flags) throws NameNotFoundException;
    public abstract ProviderInfo getProviderInfo(ComponentName component, int flags) throws NameNotFoundException;
}
