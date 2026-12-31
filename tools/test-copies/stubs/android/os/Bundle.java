package android.os;

import java.util.HashMap;
import java.util.Map;

public class Bundle {
    private final Map<String, Object> map = new HashMap<>();

    public void putInt(String k, int v) { map.put(k, v); }
    public int getInt(String k) { Object o = map.get(k); return o instanceof Integer ? (Integer) o : 0; }
    public void putString(String k, String v) { map.put(k, v); }
    public String getString(String k) { Object o = map.get(k); return o instanceof String ? (String) o : null; }
    public void putBoolean(String k, boolean v) { map.put(k, v); }
    public boolean getBoolean(String k) { Object o = map.get(k); return o instanceof Boolean && (Boolean) o; }
    public void putStringArray(String k, String[] v) { map.put(k, v); }
    public String[] getStringArray(String k) { Object o = map.get(k); return o instanceof String[] ? (String[]) o : null; }
    public void putLongArray(String k, long[] v) { map.put(k, v); }
    public long[] getLongArray(String k) { Object o = map.get(k); return o instanceof long[] ? (long[]) o : null; }
}
