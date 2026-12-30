package org.ffpr.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The pictures behind the pages of the guide, worked out square by square: the sea with an island for each place, the gate that everything lies behind, the night with the
 * owl, the wall behind the shelves. Each is made once for a size and a colour of the windows and is a bitmap from then on.
 */
final class GuideScene {
    /** By the number of its kind in the data, as in GuideArt.place. */
    static final int TOWN = 1, CASTLE = 2, CAVE = 3, TOWER = 4, FALLS = 5, SHRINE = 6, SHIP = 7, FOREST = 8, ELVEN = 9, KEEP = 10, OUTDOORS = 11;
    /** The sea is so many squares wide, and the middle of an island so far from its left side. */
    static final int SEA = 60, MIDDLE = 28;
    /** Where the gate is in its wall, and how far from its middle to its side. */
    private static final int HALF = 33;

    private static final Map<String, Bitmap> made = new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) { return size() > 24; }
    };
    private static Bitmap once(String key, Supplier<Bitmap> how) {
        Bitmap b = made.get(key);
        if (b == null) made.put(key, b = how.get());
        return b;
    }
    private static final Paint paint = new Paint();
    private static final RectF at = new RectF();
    /** With its top left corner at x, y; every square of it is k wide. */
    static void draw(Canvas c, Bitmap b, float k, float x, float y) {
        paint.setFilterBitmap(false);
        at.set(x, y, x + k * b.getWidth(), y + k * b.getHeight());
        c.drawBitmap(b, null, at, paint);
    }

    // ---- squares ----

    private static double hash(int x, int y, int s) {
        int h = x * 374761393 + y * 668265263 + s * 1442695041;
        h = (h ^ h >>> 13) * 1274126177;
        return ((h ^ h >>> 16) & 0xffffffffL) / 4294967296.0;
    }
    private static double smooth(double t) { return t * t * (3 - 2 * t); }
    private static double noise(double x, double y, int s) {
        int a = (int) Math.floor(x), b = (int) Math.floor(y);
        double u = smooth(x - a), v = smooth(y - b);
        return (hash(a, b, s) * (1 - u) + hash(a + 1, b, s) * u) * (1 - v) + (hash(a, b + 1, s) * (1 - u) + hash(a + 1, b + 1, s) * u) * v;
    }
    private static final int[] BAYER = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };
    private static double dith(int x, int y) { return (BAYER[(y & 3) * 4 + (x & 3)] + 0.5) / 16; }

    private final int w, h;
    private final int[] px;
    private GuideScene(int w, int h) { this.w = w; this.h = h; px = new int[w * h]; }
    private void dot(int x, int y, int rgb) { if (x >= 0 && y >= 0 && x < w && y < h) px[y * w + x] = 0xff000000 | rgb; }
    private Bitmap done() { return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888); }
    private void put(String art, int x, int y) { put(art, x, y, "", null); }
    /** from and to: inks that this one drawing has in other colours; -1: not drawn. */
    private void put(String art, int x, int y, String from, int[] to) {
        for (int j = 0; j < GuideArt.height(art); j++) for (int i = 0; i < GuideArt.width(art); i++) {
            char ink = GuideArt.ink(art, i, j);
            int k = from.indexOf(ink);
            if (ink != '.' && (k < 0 || to[k] >= 0)) dot(x + i, y + j, k < 0 ? GuideArt.color(ink) : to[k]);
        }
    }

    // ---- the sea and its islands ----

    private static final int[] GRASS = { 0x6bb877, 0x4b9f6d, 0x3b8a66, 0xe3cf92, 0xf3e6b4 }, MARSH = { 0x5a9a70, 0x3b7f68, 0x2c6a62, 0x9fae7c, 0xc9cf9c };
    private static final int[] GREEN = { 0x123a3a, 0x123a3a, 0x4d9a68, 0x2c6f5a, 0x7cc07e }, STONE = { 0x2a2f5e, 0x2a2f5e, 0xa3a0c4, 0x6d6c9c, 0xdcd9ee }, BARE = { 0x54466a }, REEDS = { 0x6e3b1c, 0xa5622e, 0x8fc07a };
    private static final int T = 0, P = 1, H = 2, D = 3, R = 4, IT = 5;
    /** What stands on an island of each kind, from the back to the front: what it is, and where it begins, from the middle of the island and the top of its row. */
    private static final int[][] STANDS = {
            { H, 7, 8, T, -22, 9, IT, -12, 7, T, 12, 11, T, -20, 15 },
            { H, 7, 6, T, -22, 8, IT, -13, 4, T, 12, 11, T, -22, 14 },
            { P, 5, 3, H, -19, 7, T, -22, 10, IT, -13, 2, T, 12, 11, T, -17, 15 },
            { H, 6, 7, IT, -13, 7, T, -22, 7, T, 13, 12, T, -20, 15 },
            { P, -21, 6, H, 7, 9, IT, -7, 1, T, 9, 13, T, -18, 13 },
            { H, 8, 7, IT, -13, 2, T, -22, 9, T, 12, 12, T, -20, 14 },
            { P, -20, 3, P, 3, 3, IT, -15, 4, T, 13, 14, T, -22, 14 },
            { IT, -15, 3 },
            { P, 5, 4, IT, -13, 3, T, -22, 9, T, 13, 10, T, -19, 14, T, 8, 15 },
            { T, -21, 6, T, -16, 4, T, 8, 4, T, 13, 6, IT, -13, 1, T, -21, 13, T, 12, 13 },
            { H, -19, 8, P, 4, 5, IT, -13, 4, D, -20, 17, D, 12, 16 },
            { P, -14, 3, H, 4, 6, T, -22, 9, T, 13, 10, T, -3, 12, T, -15, 15, T, 6, 16 },
    }, WET = { { H, 6, 7, IT, -13, 7, R, -19, 16, R, 12, 15, T, -22, 7, R, 3, 20 } };
    private static final int[] SEED = { 83, 19, 23, 947, 61, 13, 59, 0, 29, 71, 37, 43 }, WIDE = { 21, 21, 20, 23, 20, 21, 21, 0, 21, 21, 22, 21 };
    private static final int[] DEEP = { 0x182372, 0x151f69, 0x121a5f, 0x0f1654, 0x0c124a };

    /** An island for each row of a list, high squares apart; which: the kind of the place, and which one of its kind it is (null: only water there). */
    static Bitmap sea(List<int[]> which, int row, int high) {
        StringBuilder key = new StringBuilder("sea ").append(row).append(' ').append(high);
        for (int[] i : which) key.append(i == null ? " -" : " " + i[0] + "/" + i[1]);
        return once(key.toString(), () -> new GuideScene(SEA, high).sea(which, row));
    }
    private Bitmap sea(List<int[]> which, int row) {
        int[] land = new int[w * h];                        // (the number of its row and one more)
        boolean[] may = new boolean[w * ROWS];
        int[] todo = new int[w * ROWS];
        for (int n = 0; n < which.size(); n++) if (which.get(n) != null) island(land, may, todo, n, which.get(n), n * row, (row - 34) / 2);
        double[] far = distance(land);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if (land[y * w + x] > 0) continue;
            double f = far[y * w + x], d = f + (noise(x / 6.0, y / 6.0, 5) - 0.5) * 5;
            int c = DEEP[(int) Math.min(4, y * 4.6 / h + dith(x, y) * 0.9)];
            if (d < 10.5) c = 0x1c2a80;
            if (d < 6.5) c = 0x243592;
            if (d < 3.4) c = 0x3047a8;
            if (d >= 10.5 && d < 11.3 || d >= 6.5 && d < 7.2) c = 0x2f429f;
            if (f < 1.5) c = 0xc3cff2;
            if (Math.max((x - 46) / 14.0, (4 - y) / 5.0) <= dith(x, y)) dot(x, y, c);
        }
        for (int n = 0; n < which.size(); n++) if (which.get(n) != null) ground(land, n, which.get(n), n * row, (row - 34) / 2);
        for (int n = 0; n * 34 < h; n++) {                 // (waves here and there)
            put(GuideArt.WAVE, n % 2 == 0 ? 1 : 3, n * 34 + 30, "kd", new int[] { -1, 0x3a4fae });
            put(GuideArt.WAVE, n % 2 == 0 ? 40 : 43, n * 34 + 32, "kd", new int[] { -1, 0x3a4fae });
        }
        for (int n = 0; n < which.size(); n++) {
            int[] i = which.get(n);
            if (i == null) continue;
            for (int[] a = stands(i), k = { 0 }; k[0] < a.length; k[0] += 3) {
                int x = MIDDLE + a[k[0] + 1], y = n * row + (row - 34) / 2 + a[k[0] + 2];
                switch (a[k[0]]) {
                case T: put(GuideArt.TREE, x, y, "nkdms", GREEN); break;
                case P: put(GuideArt.PEAK, x, y, "nkdms", STONE); break;
                case H: put(GuideArt.HILL, x, y, "nkdms", STONE); break;
                case D: put(GuideArt.DEAD, x, y, "k", BARE); break;
                case R: put(GuideArt.REED, x, y, "bBs", REEDS); break;
                default: put(GuideArt.place(i[0]), x, y);
                }
            }
        }
        return done();
    }
    private static int kind(int look) { return look >= 0 && look < STANDS.length ? look : 0; }
    /** Every second cave lies in a marsh. */
    private static boolean wet(int[] i) { return i[0] == CAVE && i[1] % 2 == 1; }
    private static int[] stands(int[] i) { return wet(i) ? WET[0] : STANDS[kind(i[0])]; }
    private static int seed(int[] i) { return SEED[kind(i[0])] + (i[0] == CAVE ? -900 : 100) * i[1]; }
    /** An island is at most so many squares high, and its middle is so many below the first of them. */
    private static final int ROWS = 25, ABOVE = 13;
    private static int middle(int top, int down) { return top + down + 18; }
    /** Its squares: those that hang together with the middle. may, todo: room to count in, the same for each island. */
    private void island(int[] land, boolean[] may, int[] todo, int n, int[] i, int top, int down) {
        int cy = middle(top, down), first = cy - ABOVE, seed = seed(i), all = 0;
        double rx = WIDE[kind(i[0])];
        if (rx == 0) return;
        for (int y = Math.max(0, first); y < Math.min(h, first + ROWS); y++) for (int x = 0; x < w; x++)
            may[(y - first) * w + x] = 1 - Math.hypot((x - MIDDLE) / rx, (y - cy) / 11.0) + (noise(x / 9.0, (y - top - down) / 6.0, seed) * 0.62 + noise(x / 4.0, (y - top - down) / 3.0, seed + 1) * 0.3 - 0.46) * 0.5 > 0.08;
        if (cy >= h) return;
        todo[all++] = cy * w + MIDDLE;
        land[cy * w + MIDDLE] = n + 1;
        while (all > 0) {
            int q = todo[--all], x = q % w, y = q / w;
            for (int k = 0; k < 4; k++) {
                int a = x + (k == 0 ? 1 : k == 1 ? -1 : 0), b = y + (k == 2 ? 1 : k == 3 ? -1 : 0), to = b * w + a;
                if (a < 0 || b < 0 || a >= w || b >= h || b < first || b >= first + ROWS || !may[to - first * w] || land[to] == n + 1) continue;
                land[to] = n + 1;
                todo[all++] = to;
            }
        }
    }
    private void ground(int[] land, int n, int[] i, int top, int down) {
        int[] g = wet(i) ? MARSH : GRASS;
        int seed = seed(i), first = middle(top, down) - ABOVE;
        for (int y = Math.max(0, first); y < Math.min(h, first + ROWS); y++) for (int x = 0; x < w; x++) {
            if (land[y * w + x] != n + 1) continue;
            double t = noise(x / 8.0, (y - top) / 6.0, seed + 9) + (dith(x, y) - 0.5) * 0.3;
            boolean under = in(land, x, y + 1, n);
            int c = t > 0.62 ? g[0] : t > 0.34 ? g[1] : g[2];
            if (!under || !in(land, x + 2, y, n) || !in(land, x - 2, y, n)) c = g[3];
            if (!in(land, x, y - 1, n) || !in(land, x - 1, y, n)) c = g[4];
            dot(x, y, c);
            if (under) continue;
            dot(x, y + 1, 0xa98a5a);
            dot(x, y + 2, 0x7d6350);
            dot(x, y + 3, 0x54466a);
            if (hash(x, y, 4) > 0.3) dot(x, y + 4, 0xc3cff2);
        }
    }
    private boolean in(int[] land, int x, int y, int n) { return x >= 0 && y >= 0 && x < w && y < h && land[y * w + x] == n + 1; }
    /** How far each square is from the next land. */
    private double[] distance(int[] land) {
        int[] down = new int[w * h];
        for (int x = 0; x < w; x++) {
            for (int y = 0, d = 99; y < h; y++) down[y * w + x] = d = land[y * w + x] > 0 ? 0 : Math.min(99, d + 1);
            for (int y = h - 1, d = 99; y >= 0; y--) down[y * w + x] = Math.min(down[y * w + x], d = land[y * w + x] > 0 ? 0 : Math.min(99, d + 1));
        }
        double[] to = new double[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int best = 99 * 99;
            for (int i = Math.max(0, x - 20); i < Math.min(w, x + 21); i++) best = Math.min(best, (x - i) * (x - i) + down[y * w + i] * down[y * w + i]);
            to[y * w + x] = Math.sqrt(best);
        }
        return to;
    }

    // ---- the gate ----

    /** Between 74 and 54 squares high all of the gate gets flatter, so that nothing of it is cut; 1: as flat as it gets. */
    private static float low(int h) { return Math.max(0, Math.min(1, (74 - h) / 20f)); }
    /** So many squares are more than the wall needs: the sky above it and the sides of the arch share them. */
    private static int high(int h) { return Math.max(0, h - 124); }
    /** Where the ground begins, for a picture so many squares high, and how far the arch rises. */
    private static int ground(int h) { return h - Math.round(17 - 7 * low(h)); }
    private static int rise(int h) { return Math.round(24 - 7 * low(h)); }
    /** The middle of the gate in a picture so many squares wide, and the left edges of the hourglass and the signpost: neither stands before a torch. */
    private static int gateAt(int w) { return Math.min(Math.round(w * 0.563f), w - 81); }
    private static int glassAt(int w) { return Math.max(1, Math.min(18, gateAt(w) - 83)); }
    private static int postAt(int w) { return Math.max(w - 30, gateAt(w) + 57); }
    /** Where the arch springs. calm: 0 when something can be lost, 1 when not, and between them while it changes. */
    private static int spring(int h, float calm) { return Math.max(ground(h) - Math.round(26 + (14 + 0.4f * high(h)) * calm), rise(h) + 6); }
    private static boolean arch(int x, int y, double more, int cx, int spring, int rise) {
        double a = (x - cx) / (HALF + more);
        return Math.abs(x - cx) < HALF + more && y > spring - Math.sqrt(Math.max(0, 1 - a * a)) * (rise + more);
    }
    /** How the gate looks at one moment. day: 1 by day, 0 in the evening before it shuts; tall: the same for how high its arch stands; left, right: the torches, 0 to 2;
     *  sun: so many squares lower; sand: the part of it that is still above; runs: it runs. */
    static final class Look {
        float day = 1, tall = 1, sand = 1;
        int left, right, sun;
        boolean runs, flickers;
        /** Nothing gets lost, or something can be. */
        Look(boolean calm) { if (!calm) { day = tall = 0; left = right = 2; sand = 0.3f; runs = true; } }
        @Override public String toString() { return day + " " + tall + ' ' + sand + ' ' + left + right + ' ' + sun + runs + flickers; }
    }
    /** Without its bars: they move. */
    static Bitmap gate(int wide, int high, Look l) { return once("gate " + wide + ' ' + high + ' ' + l, () -> new GuideScene(wide, high).gate(l)); }
    /** The bars, so far down, over the same picture. */
    static Bitmap bars(int wide, int high, float tall, int foot) { return once("bars " + wide + ' ' + high + ' ' + tall + ' ' + foot, () -> new GuideScene(wide, high).bars(tall, foot)); }
    /** The lowest row of the bars. notch: 0 up, 1 and 2 the two at which they stop on their way down; in a low arch they leave the roofs and the sun free. */
    static int foot(int high, float tall, int notch) {
        int top = spring(high, tall) - rise(high);
        float part = notch == 0 ? 0.12f : notch == 1 ? 0.34f - 0.06f * low(high) : 0.56f - 0.12f * low(high);
        return Math.round((ground(high) - top) * part) + top;
    }
    private static final int[] EVENING = { 0xffd66e, 0xf3a35c, 0xc96a7a, 0x7d57a0, 0x4654ac }, DAY = { 0xdce3fa, 0xaebbec, 0x8fb4f4, 0x70acff, 0x5a8fe6 };
    /** The world behind it: the sky, the sun and the sea. */
    private static int through(int x, int y, int cx, int horizon, int spring, int rise, Look l) {
        if (y < horizon) {
            double t = Math.max(0, Math.min(1, (horizon - y) / (double) (horizon - spring + rise))), r = Math.hypot(x - cx - 14, y - horizon + 3 - l.sun);
            return r < 7.5 ? 0xfff0be : r < 10 && dith(x, y) < 0.5 ? 0xffd66e : (l.day > dith(x, y) ? DAY : EVENING)[(int) Math.min(4, t * 4.4 + dith(x, y) * 0.9)];
        }
        int d = y - horizon;
        return Math.abs(x - cx - 14) < 5 + d && hash(x >> 1, y, 6) > 0.45 ? 0xffd66e : hash(x >> 2, y, 7) > 0.8 ? 0x6f83d4 : d < 3 + dith(x, y) * 3 ? 0x3047a8 : 0x243592;
    }
    private static boolean seam(int x, int y, int cx, int spring) {
        return y < spring ? (int) ((Math.atan2(y - spring, x - cx) + 3.2) * 7.2) != (int) ((Math.atan2(y - spring, x - 1 - cx) + 3.2) * 7.2) : y % 7 == 0;
    }
    private Bitmap gate(Look look) {
        int g = ground(h), cx = gateAt(w), top = Math.round(9 - 3 * low(h) + 0.5f * high(h) * look.tall), spring = spring(h, look.tall), rise = rise(h), horizon = g - 9;
        int[][] fires = { { cx - HALF - 17, look.left }, { cx + HALF + 17, look.right } };
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int c;
            boolean calm = look.day > dith(x, y);
            if (y >= g) {
                int d = y - g;
                boolean joint = d % 5 == 4 || (x + (d / 5 & 1) * 9) % 18 == 0;
                double way = HALF - 4 + d * 1.7, far = Math.abs(x - cx), l = 1 - far / way * 0.55 - d / 22.0;
                c = far < way && l > dith(x, y) * 0.95 ? calm ? joint ? 0x7489d8 : d % 5 == 0 ? 0xdce3fa : 0xaebbec : joint ? 0xb9812c : d % 5 == 0 ? 0xf3c56a : 0xd99f4c
                        : joint ? 0x121a5f : d % 5 == 0 ? 0x2f429f : 0x243592;
            } else if (arch(x, y, 0, cx, spring, rise)) c = through(x, y, cx, horizon, spring, rise, look);
            else if (arch(x, y, 5, cx, spring, rise)) c = seam(x, y, cx, spring) || !arch(x, y, 4, cx, spring, rise) ? 0x26357e : arch(x, y, 1.4, cx, spring, rise) ? 0xaebbec : 0x7489d8;
            else {
                int line = x / 7 % 2 == 0 ? top : top + 5, row = (y - top) / 7, k = (y - top) % 7, off = (row & 1) * 8;
                if (y < line) c = calm ? y / (top + 5.0) > dith(x, y) ? 0x5a8fe6 : 0x4a74d0 : hash(x, y, 1) > 0.988 ? 0xdce3fa : y / (double) top > dith(x, y) ? 0x151f69 : 0x0f1654;
                else {
                    boolean joint = k == 6 || (x + off) % 16 == 0;
                    c = y == line ? 0x7489d8 : joint ? 0x141d5a : k == 0 ? 0x33459f : hash((x + off) / 16, row, 3) > 0.35 ? 0x263788 : 0x2b3d94;
                    for (int[] f : fires) {
                        if (f[1] == 0) continue;
                        double l = 1 - Math.hypot(x - f[0], (y - spring - 2) * 1.1) / (f[1] == 1 ? 9 : 19);
                        if (l > dith(x, y)) c = joint ? 0x8a5a4a : l > 0.62 ? 0xc9862f : 0x7a5a78;
                    }
                }
            }
            dot(x, y, c);
        }
        for (int x = cx - HALF + 1; x < cx + 9; x++) {      // (the land behind)
            double t = (x - cx + 22) / 26.0;
            int r = (int) (Math.sqrt(Math.max(0, 1 - t * t)) * 4.5);
            for (int j = 0; j <= r; j++) if (arch(x, horizon + 5 - j, 0, cx, spring, rise)) dot(x, horizon + 5 - j, j == r ? 0x6bb877 : j > 0 ? 0x3b8a66 : 0xe3cf92);
        }
        put(GuideArt.TOWN, cx - 31, horizon - 14);
        put(GuideArt.TREE, cx - 5, horizon - 6, "nkdms", GREEN);
        for (int[] f : fires) {
            if (f[1] == 0) continue;
            put(f[1] == 1 ? GuideArt.SPARK : look.flickers ? GuideArt.FLICKER : GuideArt.FLAME, f[0] - 6, spring - 9);
            for (int j = 0; j < 7; j++) for (int i = j / 3 - 2; i <= 2 - j / 3; i++) dot(f[0] + i, spring + 3 + j, Math.abs(i) == 2 - j / 3 || j == 6 ? 0x0a0e44 : i < 1 ? 0xa5622e : 0x6e3b1c);
        }
        put(GuideArt.POST, postAt(w), g - 25);
        glass(glassAt(w), g - 31, look.sand, look.runs);
        return done();
    }
    private Bitmap bars(float tall, int foot) {
        int cx = gateAt(w), spring = spring(h, tall), rise = rise(h);
        for (int y = spring - rise - 1; y < foot; y++) for (int x = cx - HALF; x <= cx + HALF; x++) {
            if (!arch(x, y, 0, cx, spring, rise)) continue;
            int bar = (x - cx + 300) % 8, cross = (foot - y) % 10;
            if (foot - y <= 5) { if (bar < 4 && (foot - y > 2 || bar == 1 || bar == 2)) dot(x, y, bar == 1 ? 0xdce3fa : bar == 2 ? 0x7489d8 : 0x060930); }
            else if (bar < 4) dot(x, y, bar == 1 ? 0xaebbec : bar == 2 ? 0x4a5fbc : 0x060930);
            else if (cross > 5) dot(x, y, cross == 7 ? 0x4a5fbc : cross == 8 ? 0xaebbec : 0x060930);
        }
        return done();
    }
    /** A big hourglass: part of its sand is still above. */
    private void glass(int x, int y, float part, boolean runs) {
        for (int j = 0; j < 40; j++) for (int i = 0; i < 27; i++) {
            char c = '.';
            int d = Math.abs(i - 13);
            if (j < 5 || j > 34) {
                int k = j < 5 ? j : j - 35;
                if ((i == 0 || i == 26) && (k == 0 || k == 4)) continue;
                c = k == 0 || k == 4 || i == 0 || i == 26 ? 'n' : k == 1 && i < 24 ? 'L' : k == 3 || i == 25 ? 'q' : 'G';
            } else {
                double r = 1.2 + 8.3 * Math.pow(Math.min(1, Math.abs(j - 19.5) / 14.5 * 1.25), 0.8);
                if (d < r) {
                    c = 'm';
                    if (j < 19 && j > 5 + (1 - part) * 13 + (d < 3 && runs ? 2 : 0)) c = i < 16 ? 'G' : 'q';
                    if (j > 20 && j > 34 - (1 - part) * 13 + d * 0.45) c = i < 15 ? 'G' : 'q';
                    if (runs && j > 17 && d < 1) c = 'L';
                } else if (d < r + 1.3) c = i < 13 ? 'W' : 'S';
                else if (d < r + 2.3) c = 'n';
                if (i == 2 || i == 23) c = 'G';
                if (i == 3 || i == 24) c = 'q';
                if ((i == 1 || i == 4 || i == 22 || i == 25) && (c == '.' || c == 'n')) c = 'n';
            }
            if (c != '.') dot(x + i, y + j, GuideArt.color(c));
        }
    }

    // ---- the night, and the wall with the shelves ----

    private static final int[] SKY = { 0x121a5f, 0x182372, 0x1f2d86, 0x283b9b, 0x3047a8 }, WOODS = { 0x0f1654, 0x0f1654, 0x26357e, 0x1b2870, 0x3c50b0 };
    /** The owl on the signpost, under the moon, as it is drawn there, and what it dreams; null: nothing. */
    static Bitmap night(int wide, int high, String owl, String dream) { return night(wide, high, owl, dream, true); }
    /** moon: it is there, and stars at the top; under a heading of two lines they would stand behind the words. */
    static Bitmap night(int wide, int high, String owl, String dream, boolean moon) { return once("night " + wide + ' ' + high + owl + dream + moon, () -> new GuideScene(wide, high).night(owl, dream, moon)); }
    private Bitmap night(String owl, String dream, boolean moon) {
        int up = h - 102, mx = 17, my = 15 + up / 3, lx = 20, ly = 88;      // (a higher picture has more sky)
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int v = y - up;
            double d = moon ? Math.hypot(x - mx, y - my) : 99, ridge = 75 - noise(x / 15.0, 1, 3) * 13 - noise(x / 5.0, 2, 5) * 3, hill = 88 - (x < 46 ? Math.sin((x + 6) / 40.0 * 3.14) * 5 : 0) - noise(x / 12.0, 4, 9) * 4;
            int c = SKY[(int) Math.min(4, Math.max(0, y / (78.0 + up) * 4.4 + dith(x, y) * 0.9 - 0.3))];
            if (d < 15 && (15 - d) / 9 > dith(x, y)) c = 0x2f429f;
            if (v < 62 && hash(x, y, 21) > 0.986 && d > 12 && (moon || y > 19)) c = hash(x, y, 22) > 0.5 ? 0xdce3fa : 0x7489d8;
            if (d < 9) c = d > 7.6 || Math.hypot(x - mx + 3, y - my + 2) > 8 ? 0xdce3fa : 0xfff0be;
            if (d < 9 && (Math.hypot(x - mx - 3, y - my + 2) < 2.2 || Math.hypot(x - mx + 3, y - my - 3) < 1.6)) c = 0xe0d3a4;
            if (v >= ridge) c = v < ridge + 1 ? 0x8296d6 : (v - ridge) / 16 < dith(x, y) * 0.55 ? 0x4a5fbc : 0x33459f;
            if (v >= hill) {
                double l = 1 - Math.hypot((x - lx) * 0.7, (v - ly) * 1.2) / 17;
                c = l > dith(x, y) ? l > 0.55 ? 0xa9b765 : 0x4b9f6d : v < hill + 1 ? 0x6bb877 : v < hill + 4 + dith(x, y) * 3 ? 0x2c6f5a : v < hill + 8 + dith(x, y) * 4 ? 0x1d4f52 : 0x123a3a;
            }
            dot(x, y, c);
        }
        for (int[] t : new int[][] { { 52, 74 }, { 60, 76 }, { w - 9, 73 }, { 44, 75 } }) put(GuideArt.TREE, t[0], up + t[1], "nkdms", WOODS);
        String post = GuideArt.POST;
        put(post.substring(0, (GuideArt.height(post) - 5) * (GuideArt.width(post) + 1) - 1), 5, up + 58);
        put(owl, 9, up + 59 - GuideArt.height(owl));
        put(GuideArt.LANTERN, 18, up + 75);
        if (dream != null) put(dream, 20, up + 29, "W", new int[] { 0xaebbec });
        return done();
    }
    static Bitmap shelves(int wide, int high, boolean lantern) { return once("shelves " + wide + ' ' + high + lantern, () -> new GuideScene(wide, high).shelves(lantern)); }
    /** The wall behind them, in the light of a lantern at the right when there is room for one. */
    private Bitmap shelves(boolean lantern) {
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            if (y < 5 && (5 - y) / 5.0 > dith(x, y)) continue;
            boolean joint = y % 7 == 6 || (x + (y / 7 & 1) * 8) % 16 == 0;
            double l = lantern ? 1 - Math.hypot((x - w + 18) * 0.62, y - 29) / 25 : -1;
            dot(x, y, l > dith(x, y) ? joint ? 0x3d3560 : l > 0.55 ? 0x6a4a5c : 0x3a3a78 : joint ? 0x0f1654 : y % 7 == 0 ? 0x18236e : 0x141d5f);
        }
        return done();
    }
}
