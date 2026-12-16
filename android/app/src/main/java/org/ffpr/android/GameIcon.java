package org.ffpr.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/** The picture inside the .exe of a game, read on the device from the player's own copy: the app carries none. */
final class GameIcon {
    private static final int RT_ICON = 3, RT_GROUP_ICON = 14, PNG = 0x474e5089;
    private static final Map<String, Bitmap> cache = new HashMap<>();

    private final ByteBuffer b;
    private final int sections, sectionCount, resources;

    /** As an adaptive icon (108 dp, of which a launcher shows the middle in the shape it likes); null if the .exe has none. */
    static synchronized Bitmap of(Games.Game g) {
        String key = g.dir.getAbsolutePath();
        if (!cache.containsKey(key)) {
            Bitmap icon = null;
            try {
                icon = adaptive(new GameIcon(Files.readAllBytes(new File(g.dir, g.name + ".exe").toPath())).largest());
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("ffpr", "no icon in " + g.name + ".exe: " + e);
            }
            cache.put(key, icon);
        }
        return cache.get(key);
    }

    private static Bitmap adaptive(Bitmap icon) {
        int size = 432, side = size * 56 / 108, at = (size - side) / 2, back = icon.getPixel(0, 0);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(Color.alpha(back) == 255 ? back : Color.WHITE);
        c.drawBitmap(icon, null, new Rect(at, at, at + side, at + side), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    private GameIcon(byte[] exe) throws IOException {
        b = ByteBuffer.wrap(exe).order(ByteOrder.LITTLE_ENDIAN);
        int pe = b.getInt(0x3c), optional = pe + 24;
        if (b.getInt(pe) != 0x4550) throw new IOException("not a PE file");
        sectionCount = b.getShort(pe + 6);
        sections = optional + b.getShort(pe + 20);
        resources = offset(b.getInt(optional + (b.getShort(optional) == 0x20b ? 112 : 96) + 2 * 8));
    }

    private int offset(int rva) throws IOException {
        for (int s = sections; s < sections + 40 * sectionCount; s += 40) {
            int in = rva - b.getInt(s + 12);
            if (in >= 0 && in < b.getInt(s + 16)) return b.getInt(s + 20) + in;
        }
        throw new IOException("address outside the file");
    }

    /** The data of a resource; id -1: the first one of that type. */
    private int resource(int type, int id) throws IOException {
        int at = resources;
        for (int want : new int[] { type, id, -1 }) {
            int e = at + 16, end = e + 8 * (b.getShort(at + 12) + b.getShort(at + 14));
            while (e < end && want != -1 && b.getInt(e) != want) e += 8;
            if (e >= end) throw new IOException("no resource " + type + "/" + id);
            at = resources + (b.getInt(e + 4) & 0x7fffffff);
        }
        return offset(b.getInt(at));
    }

    private Bitmap largest() throws IOException {
        int group = resource(RT_GROUP_ICON, -1), best = -1, size = 0, length = 0;
        for (int i = 0; i < b.getShort(group + 4); i++) {
            int e = group + 6 + 14 * i, w = b.get(e) == 0 ? 256 : b.get(e) & 255;
            if (w > size && b.getShort(e + 6) == 32) { size = w; length = b.getInt(e + 8); best = b.getShort(e + 12); }
        }
        if (best < 0) throw new IOException("no icon of 32 bits");
        int at = resource(RT_ICON, best);
        if (b.getInt(at) == PNG) return BitmapFactory.decodeByteArray(b.array(), at, length);
        int w = b.getInt(at + 4), h = b.getInt(at + 8) / 2, px = at + b.getInt(at);     // a DIB, from the bottom row up, and its mask
        int[] argb = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) argb[(h - 1 - y) * w + x] = b.getInt(px + 4 * (y * w + x));
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
    }
}
