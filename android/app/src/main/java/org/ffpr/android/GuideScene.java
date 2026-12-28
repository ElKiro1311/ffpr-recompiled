package org.ffpr.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.List;

/** The inside of a place of each kind, drawn here in squares, dark on the window: behind the headline one even tone, below it the room with the chests on its floor. It shows
 *  the kind of the place and nothing of this one place: the party sees that much. When the chests take the room, only its floor is there. */
final class GuideScene {
    static final int TOWN = 1;
    private static final int Q = 8;                         // a square
    private static final int NIGHT = 0x060930, PALE = 0xaebbec, GLOW = 0x4670d6;
    private static final Paint fill = new Paint(), still = new Paint();
    private static Bitmap made;
    private static String of = "";

    private final Canvas c;
    /** In squares: the picture, where the room begins below the headline, and its floor. */
    private final int wide, high, top, ground;
    /** In squares: what stands on the floor reaches up to here and so far to the right. */
    private final int over, right;
    /** So deep the floor is free, before words or a plate stand on it: only there it has joints. */
    private final int free;
    /** How much of its full size there is room for. */
    private final float u;

    private GuideScene(Bitmap to, int top, int ground, int over, int right, int free) {
        c = new Canvas(to);
        wide = to.getWidth();
        high = to.getHeight();
        this.top = top;
        this.ground = ground;
        this.over = over;
        this.right = right;
        this.free = free;
        u = Math.max(0.5f, Math.min(1, (ground - top) / 38f));
    }

    /** On a page of w and h: the headline ends at roof, the chests stand on floor, from their top at over to their right side, and below it so much is free. all: with its walls. */
    static void draw(Canvas c, int look, float w, float h, float roof, float floor, float over, float right, float free, boolean all) {
        int wide = (int) Math.ceil(w / Q), high = (int) Math.ceil(h / Q), top = Math.round(roof / Q), ground = Math.round(floor / Q), up = (int) (over / Q), side = (int) Math.ceil(right / Q), deep = (int) (free / Q);
        String now = look + " " + wide + " " + high + " " + top + " " + ground + " " + up + " " + side + " " + deep + " " + all;
        if (!now.equals(of)) {
            made = Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888);
            GuideScene s = new GuideScene(made, top, ground, up, side, deep);
            if (all) s.walls(look);
            s.floor(look, all);
            of = now;
        }
        still.setFilterBitmap(false);
        c.drawBitmap(made, null, new RectF(0, 0, wide * Q, high * Q), still);
    }
    private void walls(int look) {
        switch (look) {
        case TOWN: town(); break;
        case 2: castle(); break;
        case 3: cave(); break;
        case 4: tower(); break;
        case 5: falls(); break;
        case 6: shrine(); break;
        case 7: ship(); break;
        case 8: forest(); break;
        default:                                            // (of no kind that is known: a floor, and nothing that may be wrong)
        }
    }
    private void floor(int look, boolean all) {
        switch (look) {
        case TOWN: slabs(9); break;
        case 2: slabs(15); break;
        case 3: soil(9, 0.3, all ? new float[][] { { 63, 5, 1.8f }, { 68, 3, 1.3f }, { 90, 8, 2 }, { 131, 11, 2.2f }, { 137, 6, 1.5f }, { 147, 14, 2.6f } } : new float[0][], false); break;
        case 4: slabs(19); break;
        case 5: water(); break;
        case 7: slabs(41); break;
        case 8: soil(5, 0.2, new float[0][], all); break;
        default: slabs(0);
        }
    }
    /** Whether something that reaches down to low, with its left side at x, would look out from behind the chests. */
    private boolean behind(float x, float low) { return x < right && low > over; }

    private void part(float x, float y, float w, float h, int color, int strength) {
        if (h <= 0 || w <= 0) return;
        fill.setColor(color | strength << 24);
        c.drawRect(x, y, x + w, y + h, fill);
    }
    private int n(float squares) { return Math.max(1, Math.round(squares * u)); }
    private static double rough(int x, double seed) { return Math.sin(x * 0.21 + seed) * 1.9 + Math.sin(x * 0.53 + seed * 2.3) * 1.3 + Math.sin(x * 1.37 + seed * 0.7) * 0.8; }
    /** How far the longest of the spikes {middle, length, half width} reaches at x. */
    private double spike(float[][] spikes, int x) {
        double to = 0;
        for (float[] i : spikes) to = Math.max(to, u * i[1] * Math.pow(Math.max(0, 1 - Math.abs(x - i[0]) / (2.4 * i[2] * Math.max(u, 0.6f))), 1.12));
        return to;
    }
    /** An arch around x, its foot on the ground: half as wide as it says, so high. */
    private void arch(float x, float half, float tall, int color, int strength, int edge) {
        for (int i = (int) Math.ceil(x - half); i < x + half; i++) {
            double out = (i + 0.5 - x) / half;
            int from = (int) Math.round(ground - tall * Math.sqrt(Math.max(0, 1 - out * out)));
            part(i, from, 1, ground - from, color, strength);
            if (edge > 0) part(i, from, 1, 1, PALE, edge);
        }
    }
    /** The ceiling, in the one tone that the headline stands on. */
    private void ceiling(int strength) {
        part(0, 0, wide, top, NIGHT, strength);
        part(0, top, wide, 1, PALE, 48);
        part(0, top + 1, wide, 2, NIGHT, strength + 15);
    }
    /** Even below its edge, so that words can stand on it. joint: the slabs are so long, 0: none. */
    private void slabs(int joint) {
        part(0, ground, wide, high - ground, NIGHT, 118);
        part(0, ground, wide, 1, PALE, 44);
        if (joint > 0) for (int x = joint / 2; x < wide; x += joint) part(x, ground + 1, 1, free - 2, PALE, 16);
    }
    /** Only in the sky: those that a house would hide, or touch, are left out. */
    private void stars(int[][] at, List<int[]> houses) {
        for (int[] i : at) {
            int x = i[0], y = top + 2 + Math.round(i[1] * u);
            boolean hidden = y >= ground - 8;
            for (int[] h : houses) hidden |= x > h[0] - 4 && x < h[0] + h[1] + 3 && y > h[2] - 4;
            if (!hidden) part(x, y, 1, 1, PALE, x % 3 == 0 ? 150 : 100);
        }
    }

    private void town() {
        int count = 0, all = 0;                             // the houses, each other one turned to the street: as many as are whole, from side to side
        for (int is; all + (is = n(count % 2 == 0 ? 34 : 24)) + count * n(6) + 2 * n(5) <= wide; count++) all += is;
        float air = (wide - 2 * n(5) - all) / (float) Math.max(1, count - 1);
        List<int[]> houses = new ArrayList<>();
        for (int k = 0, from = n(5); k < count; k++) {
            boolean side = k % 2 == 0;
            int x = from + Math.round(k * air), w = side ? n(34) : n(24), walls = Math.min(n(side ? 17 : 20), ground - top - 8), roof = n(side ? 9 : 12), eave = ground - walls, mid = x + w / 2;
            from += w;
            houses.add(new int[] { x, w, eave - roof - (side ? n(5) : 1) });
            part(x, eave, w, walls, NIGHT, 84);
            for (int i = 0; i < roof; i++) {
                int in = side ? i * n(5) / roof : Math.round((w / 2f + 1) * i / roof);
                part(x - 1 + in, eave - 1 - i, w + 2 - 2 * in, 1, NIGHT, 122);
                part(x - 1 + in, eave - 1 - i, 1, 1, PALE, 58);
                part(x + w - in, eave - 1 - i, 1, 1, PALE, 30);
            }
            part(x - 1, eave, w + 2, 1, PALE, 34);
            if (side) {
                part(x - 1 + n(5), eave - roof - 1, w + 2 - 2 * n(5), 1, PALE, 58);
                part(x + w - n(11), eave - roof - n(5), n(4), n(5), NIGHT, 122);
                part(x + w - n(11), eave - roof - n(5), n(4), 1, PALE, 50);
            }
            int pane = Math.max(2, n(4)), sill = eave + n(3);
            for (int i = 0; i < (side ? 3 : 1); i++) {
                int at = side ? x + n(4) + i * n(11) : mid - pane / 2;
                if (behind(at - 1, side && i == 1 ? ground : sill + pane)) continue;
                if (side && i == 1) { part(at - 1, ground - n(9), n(6), n(9), NIGHT, 90); part(at - 1, ground - n(9), n(6), 1, PALE, 44); continue; }
                part(at, sill, pane, pane, GLOW, 120);
                part(at, sill, pane, 1, PALE, 70);
                if (pane > 2) part(at + pane / 2, sill, 1, pane, NIGHT, 90);
            }
        }
        stars(new int[][] { { 9, 3 }, { 21, 11 }, { 38, 1 }, { 45, 9 }, { 52, 5 }, { 67, 3 }, { 76, 8 }, { 83, 2 }, { 97, 5 }, { 111, 9 }, { 120, 3 }, { 134, 6 }, { 147, 2 } }, houses);
    }

    private void castle() {
        ceiling(105);
        int step = n(38), w = n(12), rows = 1 + Math.max(0, (wide - w - 4) / step), sill = Math.min(ground - n(5), over - 2), from = top + n(6);
        for (int k = 0, x = (wide - (rows - 1) * step - w) / 2; k < rows; k++, x += step) {
            if (sill - from < n(8) + 2) break;
            for (int i = 0; i < w; i++) {                   // a window up to the ceiling, with the night behind it
                double out = (i + 0.5 - w / 2.0) / (w / 2.0);
                int y = from + (int) Math.round(n(8) * (1 - Math.sqrt(1 - out * out)));
                part(x + i, y, 1, sill - y, GLOW, 62);
                part(x + i, y, 1, 1, PALE, 66);
            }
            part(x + w / 2 - 0.5f, from, 1, sill - from, NIGHT, 110);
            for (int y = from + n(8); y < sill - 1; y += n(8)) part(x, y, w, 1, NIGHT, 110);
            part(x - 1, sill, w + 2, 1, PALE, 50);
            if (k == rows - 1) break;
            int cloth = n(8), pole = x + w + (step - w - cloth) / 2, y = top + n(5), tall = Math.min(n(17), sill - y - 1);       // and between two of them a banner
            part(pole - 1, y, cloth + 2, 1, PALE, 70);
            for (int i = 0; i < cloth; i++) {
                int point = Math.round(Math.abs(i + 0.5f - cloth / 2f));
                part(pole + i, y + 1, 1, tall - point, NIGHT, 110);
                part(pole + i, y + tall - point, 1, 1, PALE, 40);
            }
            part(pole + n(3), y + n(6), n(2), n(2), PALE, 60);
        }
    }

    private void cave() {
        float[][] above = { { 24, 15, 1.7f }, { 69, 9, 1.2f }, { 96, 13, 1.6f }, { 103, 7, 1.1f }, { 121, 18, 2 }, { 140, 10, 1.4f } };
        for (int x = 0; x < wide; x++) {
            int roof = (int) Math.round(top + 1 + (rough(x, 1) * 0.6 + Math.max(0, 5 - x) * 1.6 + Math.max(0, x - wide + 6) * 1.6) * Math.max(0.6, u) + spike(above, x));
            part(x, 0, 1, roof, NIGHT, 118);
            part(x, roof, 1, 1, PALE, 40);
        }
        if (behind(110 - 11 * u, ground)) return;
        arch(110, 11 * u, 17 * u, NIGHT, 110, 52);          // a hollow in the wall, with some light in it
        arch(111, 7 * u, 11 * u, GLOW, 70, 0);
    }
    /** The bare ground, with the stones on it that the chests hide whole or leave free, or with grass. */
    private void soil(double seed, double steep, float[][] stones, boolean grown) {
        float[][] free = java.util.Arrays.stream(stones).filter(i -> !behind(i[0], ground) || ground - u * i[1] > over).toArray(float[][]::new);
        for (int x = 0; x < wide; x++) {
            int grass = !grown ? 0 : x * 7 % 5 == 0 ? 3 : x * 11 % 7 < 2 ? 2 : 0, y = (int) Math.round(ground + rough(x, seed) * steep - spike(free, x)) - grass;
            part(x, y, 1, high - y, NIGHT, 125);
            part(x, y, 1, 1, PALE, 46);
        }
    }

    private void tower() {
        ceiling(110);
        for (int y = top + 3, k = 0; y < ground; y += Math.max(3, n(5)), k++) {      // the round wall: its stones get narrower to the sides
            part(0, y, wide, 1, NIGHT, 46);
            for (int i = -7; i <= 7; i++) {
                double at = wide / 2.0 * (1 + Math.sin((i + k % 2 * 0.5) * 0.2));
                part((int) at, y, 1, Math.max(3, n(5)), NIGHT, 46);
            }
        }
        for (int i = 0; i < 9; i++) { part(i * 2, top + 3, 2, ground - top, NIGHT, 90 - 10 * i); part(wide - 2 - i * 2, top + 3, 2, ground - top, NIGHT, 90 - 10 * i); }
        int from = top + n(8), tall = Math.min(n(13), over - 2 - from);
        for (int i = 0, w = n(4); i < 3 && tall > 4; i++) {
            int x = Math.round(wide * (0.22f + 0.28f * i));
            part(x - 1, from, w + 2, tall, NIGHT, 110);
            part(x, from + 1, w, tall - 2, GLOW, 84);
            part(x, from + 1, w, 1, PALE, 70);
            part(x - 1, from + tall, w + 2, 1, PALE, 50);
        }
    }

    private void falls() {
        int from = Math.round(wide * 0.36f), to = Math.round(wide * 0.68f), foot = Math.min(ground, over - 3);       // (it lands behind a rock: no water between the chests)
        for (int x = 0; x < wide; x++) {
            boolean water = x >= from && x < to;
            int roof = (int) Math.round(top + 1 + rough(x, 4) * 0.5);
            part(x, 0, 1, water ? top - 1 : roof, NIGHT, 104);
            if (water) {
                part(x, top - 1, 1, foot - top + 1, GLOW, 26 + (x * 7 % 5) * 5);
                part(x, top - 1, 1, 1, PALE, 48);
                int run = 5 + x * 13 % 9;
                for (int y = top + 1 + x * 31 % 11; y < foot - 3; y += run + 4 + x * 17 % 6) part(x, y, 1, Math.min(run, foot - 2 - y), PALE, x % 3 == 0 ? 24 : 12);
            } else {                                        // the rock beside it, in steps
                int out = x < from ? from - x : x - to + 1, step = Math.min(3, out / Math.max(2, n(9)));
                int edge = Math.min(foot, (int) Math.round(top + 1 + n(7) * step + rough(x, 6) * 0.5));
                part(x, roof, 1, Math.max(0, ground - roof), NIGHT, 40);
                part(x, edge, 1, ground - edge, NIGHT, 78);
                part(x, edge, 1, 1, PALE, 44);
            }
        }
        for (int x = from - n(5); x < to + n(5); x++) {     // the spray where it lands
            int up = 1 + (int) Math.round(Math.abs(rough(x, 2)) * 0.9 * Math.max(u, 0.6));
            part(x, foot - up, 1, up, PALE, 28);
        }
        for (int x = from; x < to && foot < ground; x++) {
            part(x, foot, 1, ground - foot, NIGHT, 40);
            part(x, foot, 1, ground - foot, NIGHT, 78);
            part(x, foot, 1, 1, PALE, 44);
        }
    }
    private void water() {
        part(0, ground, wide, high - ground, NIGHT, 118);
        part(0, ground, wide, 1, PALE, 44);
        if (free > 3) for (int i = 0, x = 5; x + 13 < wide; i++, x += 19 + i * 5 % 9) part(x, ground + 2, 7 + i * 5 % 6, 1, GLOW, 44);
    }

    private void shrine() {
        ceiling(105);
        for (int x = 2; x < wide; x += 4) part(x, top + 1, 2, 1, PALE, 26);
        part(0, top + 3, wide, 1, PALE, 26);
        stars(new int[][] { { 23, 7 }, { 26, 22 }, { 49, 12 }, { 53, 27 }, { 73, 8 }, { 78, 21 }, { 88, 5 }, { 98, 14 }, { 104, 25 }, { 127, 6 }, { 133, 21 } }, new ArrayList<>());
        int step = n(27), w = Math.max(4, n(8));
        for (int k = 0, x = n(4); x < wide; k++, x += step) {
            boolean broken = k % 7 == 3;                    // (nobody has looked after it for a long time)
            int from = broken ? ground - n(17) : top + 7, foot = ground - 3;
            if (broken) for (int i = 0; i < w; i++) part(x + i, from - new int[] { 3, 3, 2, 1, 0, 1, 2, 1 }[i * 8 / w], 1, 3, NIGHT, 105);
            else {
                part(x - 2, top + 4, w + 4, 2, NIGHT, 125);
                part(x - 2, top + 4, w + 4, 1, PALE, 36);
                part(x - 1, top + 6, w + 2, 1, NIGHT, 125);
            }
            if (broken) from += 3;
            part(x, from, w, foot - from, NIGHT, 105);
            for (int i = 0; i < w; i += 3) part(x + i, from, 1, foot - from, PALE, 24);
            part(x - 1, foot, w + 2, 3, NIGHT, 125);
            part(x - 1, foot, w + 2, 1, PALE, 36);
            if (broken) {                                   // what has fallen off
                part(x + w - 1 + n(2), ground - 2, n(5), 2, NIGHT, 140);
                part(x + w + n(9), ground - 1, n(3), 1, NIGHT, 140);
            }
        }
    }

    private void ship() {
        ceiling(108);
        for (int y = top + 3 + n(9); y < ground; y += n(9)) part(0, y, wide, 1, NIGHT, 64);
        int step = n(38);
        for (int x = n(9), k = 0; x < wide + step; x += step, k++) {
            for (int y = top + 3; y < ground; y++) {        // a rib of the hull, bent to the keel
                double down = (y - top - 3) / (double) Math.max(1, ground - top - 3);
                float in = (float) Math.round(n(4) * (1 - down) * (1 - down));
                part(x - n(3) - in, y, n(5) + 2 * in, 1, NIGHT, 116);
                part(x - n(3) - in, y, 1, 1, PALE, 40);
            }
            int mid = x + step / 2, r = Math.min(Math.max(4, n(7)), (over - top - 6 - n(2)) / 2), cy = top + 4 + r + n(2);
            if (r < 3 || mid + r + 1 > wide) continue;
            for (int i = -r; i < r; i++) {                  // the sea through a round window
                double out = (i + 0.5) / r;
                int half = (int) Math.round(r * Math.sqrt(1 - out * out)), sea = cy + (int) Math.round(Math.sin((mid + i) * 0.7) * 0.6 + 1);
                part(mid + i, cy - half - 1, 1, 2 * half + 2, NIGHT, 130);
                part(mid + i, cy - half, 1, 2 * half, GLOW, 44);
                part(mid + i, Math.max(cy - half, sea), 1, Math.max(0, cy + half - Math.max(cy - half, sea)), GLOW, 96);
                if (half > 1) part(mid + i, sea, 1, 1, PALE, 60);
                part(mid + i, cy - half - 1, 1, 1, PALE, 66);
            }
        }
    }

    private void forest() {
        int[][] trunks = { { 8, 9 }, { 33, 5 }, { 47, 11 }, { 72, 6 }, { 93, 8 }, { 112, 5 }, { 129, 12 }, { 150, 6 } };
        for (int x = 0; x < wide; x += 1) {                 // far ones, a wall of them
            if (Math.sin(x * 0.9) + Math.sin(x * 0.37 + 2) > 0.7) part(x, top + 3, 1, ground - top - 3, NIGHT, 44);
        }
        for (int[] i : trunks) {
            int w = Math.max(2, Math.round(i[1] * Math.max(0.6f, u)));
            for (int y = top + n(6); y < ground; y++) {
                int root = Math.max(0, n(6) - (ground - y)), out = root * root / Math.max(2, n(6));
                part(i[0] - w / 2 - out, y, w + 2 * out, 1, NIGHT, 112);
                part(i[0] - w / 2 - out, y, 1, 1, PALE, 40);
            }
            if (w > 6) for (int k = 0; k < 3; k++) part(i[0] - w / 2 + 2 + k * 5 % (w - 3), top + n(11) + k * n(7), 1, n(5), PALE, 24);
        }
        for (int x = 0; x < wide; x++) {                    // the leaves, one roof
            int leaf = (int) Math.round(top + 2 + (Math.abs(Math.sin(x * 0.19)) * 5 + Math.abs(Math.sin(x * 0.47 + 1)) * 3) * Math.max(0.5, u));
            part(x, 0, 1, leaf, NIGHT, 116);
            part(x, leaf, 1, 1, PALE, 44);
        }
    }
}
