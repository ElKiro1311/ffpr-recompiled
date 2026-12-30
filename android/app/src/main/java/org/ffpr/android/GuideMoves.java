package org.ffpr.android;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The movements of the guide on the map and in the line under it, in steps as the games have them; those of its page are in GuideFilm. Something was found: first the
 * drawings of what was there change (a chest opens, a mark on the map closes), then the line says it the new way and the numbers turn. What moves is noted when the
 * line is drawn and then drawn over it, so that it is not laid out in every frame, and nothing is made in one.
 */
final class GuideMoves {
    /** In thousandths of a second: a step of a drawing, a step of a number, and how long a number stays gold. */
    static final int BEAT = 60, TURN = 50, GLOW = 200;
    static final int MARK = 7 * BEAT, REEL = 4 * TURN;
    /** When many things change at once, so many begin one after the other, a beat apart, and the others with the last of them. */
    private static final int ONE_BY_ONE = 4;
    static final int CHEST = 0, HIDDEN = 1;

    private static final String LIT = GuideArt.OPENED.replace('n', 'L').replace('t', 'n').replace('M', 'B'), AJAR = ajar(1), WIDE = ajar(2);
    /** A hidden thing at the moment when it is taken. */
    static final String FLARE = GuideArt.GLINT.replace('L', 'w').replace('G', 'L');
    static final String GLEAM = """
            ...k...
            ..kLk..
            .kLwLk.
            kLwwwLk
            .kLwLk.
            ..kLk..
            ...k...""";
    /** The chest with its lid lifted by so many squares, and light between it and the box. */
    private static String ajar(int squares) {
        String[] row = GuideArt.CHEST.split("\n");
        StringBuilder to = new StringBuilder();
        for (int i = 0; i < row.length; i++) {
            if (i == 6) for (int j = 0; j < squares; j++) to.append("nLLLLwwwwwwLLLLn\n");
            to.append(row[i]).append(i + 1 < row.length ? "\n" : "");
        }
        return to.toString();
    }

    private long since;
    private int length;
    private boolean turned, turns;                  // turns: the next line is laid out another way
    /** How many chests and hidden things of this place were found at this moment. */
    final int[] taken = new int[2];
    /** The things on the maps that are taken: the map that is still shown has them. */
    private final List<Guide.Spot> gone = new ArrayList<>();

    private boolean off;
    /** Nothing moves from here on: it cannot be drawn. What the guide says is there all the same. */
    void off(RuntimeException e) {
        Log.w(Deck.TAG, "the movements of the guide are off, they cannot be drawn: " + e);
        off = true;
        stop();
    }
    /** What the same place says before and after: whether something in it was found or done, by playing and not by loading a save. */
    boolean begin(Guide.Screen was, Guide.Screen now) {
        if (off) return false;
        try { return begins(was, now); } catch (RuntimeException e) { off(e); return false; }
    }
    private boolean begins(Guide.Screen was, Guide.Screen now) {
        if (!ValueAnimator.areAnimatorsEnabled() || !was.ready || !now.ready || was.load != now.load || was.area != now.area) return false;
        int chests = now.found - was.found, hidden = now.hiddenFound - was.hiddenFound;
        if (chests < 0 || hidden < 0 || was.all != now.all || was.hiddenAll != now.hiddenAll) return false;
        if (chests + hidden == 0) return false;
        taken[CHEST] = chests;
        taken[HIDDEN] = hidden;
        gone.clear();
        missing(was.spots, now.spots, now);
        missing(was.hiddenSpots, now.hiddenSpots, now);
        turns = (was.left > 0) != (now.left > 0) || (was.hiddenLeft > 0) != (now.hiddenLeft > 0) || was.last != now.last || !ids(now).equals(ids(was));
        since = Motion.now();
        length = MARK + BEAT * (Math.min(ONE_BY_ONE, chests + hidden) - 1);
        turned = false;
        said.clear();
        return true;
    }
    private static Set<String> ids(Guide.Screen s) {
        Set<String> to = new HashSet<>();
        for (Guide.Line l : s.lines) to.add(l.id);
        return to;
    }
    private void missing(List<Guide.Spot> was, List<Guide.Spot> now, Guide.Screen says) {
        for (Guide.Spot i : was) {
            boolean there = false;
            for (Guide.Spot j : now) there |= i.map == j.map && i.flag == j.flag && i.x == j.x && i.y == j.y;
            if (!there && says.took(i.flag)) gone.add(i);
        }
    }
    /** Nothing moves any more. */
    void stop() {
        since = 0;
        turned = false;
        taken[CHEST] = taken[HIDDEN] = 0;
        gone.clear();
        said.clear();
        page.all = last.all = 0;
    }
    private int at() { return (int) (Motion.now() - since); }
    boolean moving() { return since != 0; }
    /** The first part: the page is still the one before, and what was found changes on it. */
    boolean marking() { return since != 0 && !turned; }
    boolean marked() { return at() >= length; }
    /** The page says it the new way from here on. */
    void turn() {
        turned = true;
        Page p = last;
        last = page;
        page = p;
        page.all = 0;
        taken[CHEST] = taken[HIDDEN] = 0;
        gone.clear();
    }
    boolean over() { return at() >= length + REEL + GLOW; }
    /** How far down the new page has come over the one before; 1: nothing but numbers is another there, and they turn by themselves. */
    float come() { return since == 0 || !turned || !turns ? 1 : Math.min(DOWN, (at() - length) / TURN + 1) / (float) DOWN; }
    private static final int DOWN = 5;
    /** Where the new line ends and the one before begins, between these two; between two rows of pixels, so that what is the same on both stays as it is. */
    float edge(float top, float bottom) { return Math.round(top + (bottom - top) * come()); }

    /** Its number among those that are taken; -1: it is still there. */
    int isGone(Guide.Spot s) { return marking() ? gone.indexOf(s) : -1; }

    // ---- what moves on the page that was drawn last ----

    private static final int OPENS = 0, TURNS = 1;
    private static final class Mover { int what, order, color; float ox, oy, s, x, y, k, size, high, wide, wasWide, base; boolean hides, stays, bold; String art, was, now; }
    private static final class Page { final List<Mover> movers = new ArrayList<>(); int all; float ox, oy, s = 1; }
    private Page page = new Page(), last = new Page();

    void page(float ox, float oy, float s) {
        page.ox = ox;
        page.oy = oy;
        page.s = s;
    }
    void clear() { page.all = 0; }
    private Mover next(int what, int order) {
        if (page.all == page.movers.size()) page.movers.add(new Mover());
        Mover m = page.movers.get(page.all++);
        m.what = what;
        m.ox = page.ox;
        m.oy = page.oy;
        m.s = page.s;
        m.order = Math.min(order, ONE_BY_ONE - 1);
        return m;
    }
    /** A chest or a hidden thing whose drawing is there; stays: more of them are left, and the drawing stands for all. */
    void opens(boolean hides, int order, float k, float x, float y, boolean stays) {
        Mover m = next(OPENS, order);
        m.hides = hides;
        m.k = k;
        m.x = x;
        m.y = y;
        m.stays = stays;
    }

    /** Where the words with numbers in them stood on the page before, in its measure but from the corner of the screen. */
    private static final class Said { float x, y; int align; String text; }
    private final List<Said> said = new ArrayList<>();
    static boolean numbered(String t) {
        for (int i = 0; i < t.length(); i++) if (Character.isDigit(t.charAt(i))) return true;
        return false;
    }
    /** Whether it is the same sentence with other numbers: word by word, and a word may have the ending that goes with its number ("2 chests", "1 chest"). */
    private static boolean alike(String was, String now) {
        String[] a = was.split("[ \u00a0]+"), b = now.split("[ \u00a0]+");
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (numbered(a[i]) != numbered(b[i])) return false;
            if (numbered(a[i])) continue;
            int same = 0, most = Math.max(a[i].length(), b[i].length());
            while (same < Math.min(a[i].length(), b[i].length()) && a[i].charAt(same) == b[i].charAt(same)) same++;
            if (same < most && (2 * same < most || same < 2)) return false;
        }
        return true;
    }
    /** A text that is about to be written, its left side at l: true when its number turns and it is written here. */
    boolean writes(String t, float x, float y, int align, float l, float base, float high, float size, int color, boolean bold, TextPaint pen) {
        if (since == 0 || !numbered(t)) return false;
        if (!turned) {
            Said i = new Said();
            i.x = page.ox / page.s + x;
            i.y = page.oy / page.s + y;
            i.align = align;
            i.text = t;
            said.add(i);
            return false;
        }
        String was = null;
        for (Said i : said) if (i.align == align && Math.abs(i.x - page.ox / page.s - x) < 2 && Math.abs(i.y - page.oy / page.s - y) < 2 && alike(i.text, t)) was = i.text;
        if (was == null) return false;
        int a = 0, b = 0;
        while (true) {                                      // the first number that is another one
            while (a < was.length() && !Character.isDigit(was.charAt(a))) a++;
            while (b < t.length() && !Character.isDigit(t.charAt(b))) b++;
            if (a == was.length() || b == t.length()) return false;
            int c = end(was, a), d = end(t, b);
            String from = was.substring(a, c), to = t.substring(b, d);
            if (from.equals(to)) { a = c; b = d; continue; }
            Mover m = next(TURNS, 0);
            m.art = t.substring(0, b);
            m.was = from;
            m.now = to;
            m.x = l + (b > 0 ? pen.measureText(t, 0, b) : 0);
            m.wide = pen.measureText(to);
            m.wasWide = pen.measureText(from);
            m.k = l;
            m.y = y;
            m.base = base;
            m.high = high;
            m.size = size;
            m.color = color;
            m.bold = bold;
            m.hides = false;
            rest = t.substring(d);
            return true;
        }
    }
    /** What stands behind the number of the text that writes() has just taken. */
    String rest = "";
    float restAt() { Mover m = page.movers.get(page.all - 1); return m.x + m.wide; }
    String first() { return page.movers.get(page.all - 1).art; }
    private static int end(String t, int i) {
        while (i < t.length() && (Character.isDigit(t.charAt(i)) || i + 1 < t.length() && !Character.isWhitespace(t.charAt(i)) && t.charAt(i) != '\u00a0' && !Character.isLetter(t.charAt(i)) && Character.isDigit(t.charAt(i + 1)))) i++;
        return i;
    }

    private final TextPaint pen = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
    private final Paint fill = new Paint();
    private final Typeface plain, strong;
    GuideMoves(Typeface plain, Typeface strong) {
        this.plain = plain;
        this.strong = strong;
        pen.setFontFeatureSettings("tnum");
    }

    /** Over the page: what moves on it, as far as it has come. */
    void draw(Canvas c) { draw(c, page, at()); }
    /** The same over the page before, on which all of it has happened. */
    void drawBefore(Canvas c) { draw(c, last, length); }
    private void draw(Canvas c, Page p, int at) {
        if (since == 0 || p.all == 0) return;
        for (int i = 0; i < p.all; i++) {
            Mover m = p.movers.get(i);
            c.save();
            c.translate(m.ox, m.oy);
            c.scale(m.s, m.s);
            int beat = Math.max(0, at / BEAT - m.order);
            switch (m.what) {
            case OPENS: opening(c, m.hides, beat, m.k, m.x, m.y, m.stays); break;
            default: turning(c, m, (at - length) / TURN, at - length >= REEL + GLOW);
            }
            c.restore();
        }
    }
    /** From its first beat to the last, where it is as the next page has it. */
    private static void opening(Canvas c, boolean hides, int beat, float k, float x, float y, boolean stays) {
        if (hides) {
            boolean flares = beat == 1 || beat == 2 || beat == 4;
            GuideArt.draw(c, beat >= 5 && !stays ? GuideArt.TAKEN : flares ? FLARE : GuideArt.GLINT, k, x, y, 1);
            if (beat == 2 || beat == 3 || beat == 4) gleam(c, k, x + 6.5f * k, y + (2 - beat) * k);
            return;
        }
        if (beat == 0) GuideArt.draw(c, GuideArt.CHEST, k, x, y, 1);
        else if (beat < 3) GuideArt.draw(c, beat == 1 ? AJAR : WIDE, k, x, y - beat * k, 1);
        else if (beat < 6) GuideArt.draw(c, LIT, k, x, y, 1);
        else GuideArt.draw(c, stays ? GuideArt.CHEST : GuideArt.OPENED, k, x, y, 1);
        if (beat >= 3 && beat < 6) gleam(c, k, x + 8 * k, y + (5 - 2 * beat + 4) * k);
    }
    private static void gleam(Canvas c, float k, float x, float y) { GuideArt.draw(c, GLEAM, k, x - 3.5f * k, y - 3.5f * k, 1); }
    /** The old number goes up and out, the new one comes from below. */
    private void turning(Canvas c, Mover m, int step, boolean still) {
        pen.setTypeface(m.bold ? strong : plain);
        pen.setTextSize(m.size);
        pen.setColor(still ? m.color : DeckView.GOLD);
        float wide = Math.max(m.wide, m.wasWide), way = m.high * 0.8f;
        c.save();
        c.clipRect(m.x - 2, m.base - 0.78f * m.size, m.x + wide + 2, m.base + 0.1f * m.size);
        int k = Math.max(0, Math.min(4, step + 1));
        if (k < 4) c.drawText(m.was, m.x, m.base - way * k / 4, pen);
        c.drawText(m.now, m.x, m.base + way * (4 - k) / 4, pen);
        c.restore();
    }

    /** A mark on the map that closes around what was found: the corners draw together, it opens, and four sparks fly off. Returns how far out the corners still are, 0: they are gone. */
    float mark(Canvas c, boolean hides, int order, float x, float y, float r, float k) {
        int beat = Math.max(0, at() / BEAT - Math.min(order, ONE_BY_ONE - 1));
        float w = 16 * k, h = 13 * k, l = Math.round(x - w / 2), t = Math.round(y - h / 2);
        if (beat < 6) GuideArt.draw(c, beat < 2 ? hides ? GuideArt.GLINT : GuideArt.CHEST : beat < 4 ? hides ? FLARE : LIT : hides ? GuideArt.TAKEN : GuideArt.OPENED, k, l, t, 1);
        if (beat >= 4 && beat < 7) {
            float d = r * (beat - 3) * 0.45f, a = Math.max(5, r * 0.2f) * (beat == 6 ? 0.7f : 1);
            for (int i = 0; i < 4; i++) {
                float sx = x + (i % 2 == 0 ? d : -d), sy = y + (i < 2 ? d : -d);
                fill.setColor(DARK);
                c.drawRect(sx - a / 2 - 2, sy - a / 2 - 2, sx + a / 2 + 2, sy + a / 2 + 2, fill);
                fill.setColor(DeckView.GOLD);
                c.drawRect(sx - a / 2, sy - a / 2, sx + a / 2, sy + a / 2, fill);
            }
        }
        return beat == 0 ? 1.2f * r : beat == 1 ? 0.8f * r : beat == 2 ? 0.55f * r : 0;
    }
    private static final int DARK = Color.rgb(26, 15, 2);
}
