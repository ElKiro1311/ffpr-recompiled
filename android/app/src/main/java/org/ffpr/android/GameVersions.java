package org.ffpr.android;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The version of a copy of a game, read from its globalgamemanagers: the Unity version in text near the start of the
 * file, and deeper inside the game version in text with its length in front of it. The versions the app knows are all
 * here, in KNOWN_UNITY and REQUIRED. A copy is old when its Unity or its game number is lower than those; a newer or
 * unreadable copy is never old.
 */
final class GameVersions {
    /** The Unity build the six games run on today. */
    static final String KNOWN_UNITY = "2019.4.26f1";
    /** The game version the app needs, by the order in Games.KNOWN: 1.2.0 in I to V, 1.2.1 in VI. */
    static final String[] REQUIRED = { "1.2.0", "1.2.0", "1.2.0", "1.2.0", "1.2.0", "1.2.1" };

    private static final int CAP = 4 << 20;

    static final class Info {
        final String game, unity;
        Info(String game, String unity) { this.game = game; this.unity = unity; }
        boolean readable() { return game != null || unity != null; }
        String needed(String name) { return neededFor(name); }
        boolean isOld(String name) {
            if (unity != null && compare(unity, KNOWN_UNITY) < 0) return true;
            String need = neededFor(name);
            return game != null && need != null && compare(game, need) < 0;
        }
    }

    private GameVersions() { }

    static String neededFor(String name) {
        int i = Games.order(name);
        return i < REQUIRED.length ? REQUIRED[i] : null;
    }

    /** True: the two copies are not the same version, so nothing of one may stay in the other. */
    static boolean differ(Info a, Info b) {
        boolean aAny = a != null && a.readable(), bAny = b != null && b.readable();
        if (!aAny && !bAny) return false;
        if (!aAny || !bAny) return true;
        return !Objects.equals(a.game, b.game) || !Objects.equals(a.unity, b.unity);
    }

    /** What the app says about an old copy: two short sentences, and no word of Unity. */
    static String oldMessage(Context c, String found, String needed) {
        if (needed == null) return c.getString(R.string.old_plain);
        // (a copy that is old only in its Unity can carry the right number: "you have 1.2.0, you need 1.2.0" says nothing)
        if (found != null && compare(found, needed) < 0) return c.getString(R.string.old_found_needed, found, needed);
        return c.getString(R.string.old_needed, needed);
    }

    static Info read(File f) {
        if (f == null || !f.isFile()) return new Info(null, null);
        try (InputStream in = new FileInputStream(f)) {
            return parse(readAll(in));
        } catch (IOException e) {
            return new Info(null, null);
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0 && o.size() < CAP; ) o.write(buf, 0, Math.min(n, CAP - o.size()));
        return o.toByteArray();
    }

    static Info parse(byte[] d) {
        if (d == null || d.length == 0) return new Info(null, null);
        int[] unityAt = { -1 };
        String unity = findUnity(d, Math.min(d.length, 8192), unityAt);
        return new Info(findGame(d, unityAt[0]), unity);
    }

    /** The first text like 2019.4.26f1 in the first bytes, or null. */
    private static String findUnity(byte[] d, int limit, int[] at) {
        for (int i = 0; i + 8 < limit; i++) {
            if (!digit(d, i) || !digit(d, i + 1) || !digit(d, i + 2) || !digit(d, i + 3) || d[i + 4] != '.') continue;
            if (i > 0 && (digit(d, i - 1) || d[i - 1] == '.')) continue;
            int j = digits(d, i + 5);
            if (j == i + 5 || j >= limit || d[j] != '.') continue;
            int k = digits(d, j + 1);
            if (k == j + 1) continue;
            int e = k;
            if (e < limit && letter(d, e)) e = digits(d, e + 1);
            at[0] = i;
            return new String(d, i, e - i, StandardCharsets.US_ASCII);
        }
        return null;
    }

    /** The first length-prefixed text like 1.2.0 (or 1.0.6), or null. Binary data that only looks like one is not taken. */
    private static String findGame(byte[] d, int skipAt) {
        for (int i = 0; i < d.length; i++) {
            if (!digit(d, i) || i == skipAt) continue;
            if (i > 0 && (digit(d, i - 1) || d[i - 1] == '.')) continue;
            int a = digits(d, i);
            if (a - i > 3 || a >= d.length || d[a] != '.') continue;
            int b = digits(d, a + 1);
            if (b == a + 1 || b >= d.length || d[b] != '.') continue;
            int e = digits(d, b + 1);
            if (e == b + 1 || e - i < 5 || e - i > 11) continue;
            if (e < d.length && d[e] == '.') continue;
            int len = e - i;
            boolean prefixed = (i >= 1 && (d[i - 1] & 0xFF) == len)
                    || (i >= 2 && ((d[i - 2] & 0xFF) | ((d[i - 1] & 0xFF) << 8)) == len)
                    || (i >= 4 && int32(d, i - 4) == len);
            if (prefixed) return new String(d, i, len, StandardCharsets.US_ASCII);
        }
        return null;
    }

    private static int int32(byte[] d, int at) {
        return (d[at] & 0xFF) | ((d[at + 1] & 0xFF) << 8) | ((d[at + 2] & 0xFF) << 16) | ((d[at + 3] & 0xFF) << 24);
    }

    private static boolean digit(byte[] d, int i) { return i >= 0 && i < d.length && d[i] >= '0' && d[i] <= '9'; }
    private static boolean letter(byte[] d, int i) { return (d[i] >= 'a' && d[i] <= 'z') || (d[i] >= 'A' && d[i] <= 'Z'); }
    private static int digits(byte[] d, int i) { while (digit(d, i)) i++; return i; }

    /** Below zero when a is older than b: number by number, then the letters (f1, f2…). */
    static int compare(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            String x = i < pa.length ? pa[i] : "", y = i < pb.length ? pb[i] : "";
            int c = Integer.compare(leading(x), leading(y));
            if (c != 0) return c;
            c = suffix(x).compareTo(suffix(y));
            if (c != 0) return c;
        }
        return 0;
    }

    private static int leading(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        try { return i > 0 ? Integer.parseInt(s.substring(0, i)) : 0; } catch (NumberFormatException e) { return 0; }
    }

    private static String suffix(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        return s.substring(i);
    }
}
