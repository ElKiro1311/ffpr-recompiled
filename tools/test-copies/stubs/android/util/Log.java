package android.util;

public final class Log {
    public static int d(String tag, String msg) { return 0; }
    public static int i(String tag, String msg) { return 0; }
    public static int w(String tag, String msg) {
        System.out.println("[LOG.W " + tag + "] " + msg);
        return 0;
    }
    public static int w(String tag, String msg, Throwable tr) {
        System.out.println("[LOG.W " + tag + "] " + msg + " :: " + tr);
        return 0;
    }
    public static int e(String tag, String msg) { return 0; }
    public static int e(String tag, String msg, Throwable tr) { return 0; }
}
