package org.ffpr.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The guide on the second screen: draws what Guide says and answers the finger. It knows nothing of the games.
 * Its measures are those of a screen 1080 high, where it was drawn first; the real one is a scale.
 */
final class GuideView {
    interface Listener {
        /** The marks are wanted: the map comes to the front. */
        void onMap();
        /** The line under the map was touched: the guide comes to the front. */
        void onOpen();
        /** The level or the size of the text is another one. */
        void onChoice();
        void redraw();
    }

    static final int COUNTS = Guide.COUNTS, HINTS = Guide.HINTS, EVERYTHING = Guide.EVERYTHING;
    /** How high the line under the map is. */
    static final float STRIP = 99;
    private static final int HOME = 0, WHERE = 1, BACK = 2, PLACE = 3, NUDGE = 4, SETTINGS = 5, ALL = 6;
    private static final int XL = 0, M = 1, S = 2, LEAST = 3;
    private static final int[][] SIZE = { { 72, 48, 38, 38 }, { 84, 58, 48, 38 } }, HIGH = { { 84, 58, 48, 48 }, { 98, 70, 58, 48 } };
    private static final float SIDE = 46, BORDER = 3.78f, TITLE = 124, LOW = 140, FOOT = 130, EDGE = 24;
    private static final int INK = DeckView.INK, DIM = DeckView.DIM, GOLD = DeckView.GOLD, DARK = DeckView.BOTTOM,
            SOFT = Color.argb(33, 255, 255, 255), DEEP = Color.argb(128, 5, 8, 44), RIM = Color.argb(153, 160, 176, 224), ROAD = Color.rgb(214, 176, 92), NIGHT = Color.rgb(6, 9, 48);

    int level = HINTS;
    boolean large;

    private final Context context;
    private final Listener listener;
    private final TextPaint pen = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface plain = Typeface.create("sans-serif", Typeface.NORMAL), strong = Typeface.create("sans-serif", Typeface.BOLD);
    private final OverScroller scroller;
    private final Path path = new Path();
    private final List<RectF> targets = new ArrayList<>();
    private final List<Runnable> acts = new ArrayList<>();

    private Guide.Screen now = new Guide.Screen();
    private Map<Integer, Integer> looks = new HashMap<>();
    private int page = HOME, before = HOME, opened, area = -1;
    /** marked: the player wants the marks on the map; unmarked: does not, although they show unasked. */
    private boolean marked, unmarked, told, seek;
    private float scroll, most, passed;               // passed: where the way back was when a place of it was opened

    private Canvas c;
    private float s = 1, ox, oy, w, h, foot, clip;  // of the page that is being drawn: its scale, its corner on the screen, its size

    GuideView(Context context, Listener l) {
        this.context = context;
        listener = l;
        scroller = new OverScroller(context);
        line.setStyle(Paint.Style.STROKE);
        pen.setFontFeatureSettings("tnum");
    }

    // ---- what the player and the game say ----

    void show(Guide.Screen g) {
        boolean none = g.left + g.hidden.left == 0;
        if (g.area != area || none) marked = unmarked = false;
        if (page == WHERE && g.area != area) go(HOME);
        if (g.hint == null || now.hint == null || !g.hint.answer.equals(now.hint.answer)) told = false;
        area = g.area;
        now = g;
        if (!there(page)) go(HOME);
    }
    /** Whether there is something for that page to say. A touch can come just after what it was for has gone. */
    private boolean there(int page) {
        return page == NUDGE ? now.hint != null : page == WHERE ? left() > 0 : page == ALL ? !now.lines.isEmpty() : page != BACK && page != PLACE || !now.back.isEmpty();
    }
    /** How each place is drawn on the way back (GuideArt.place), by its area. */
    void looks(Map<Integer, Integer> byArea) { looks = byArea; }
    boolean ready() { return now.ready; }
    boolean warns() { return !now.lines.isEmpty(); }
    /** Whether nothing at all can be missed here. */
    boolean sure() { return now.lines.isEmpty() && left() == 0; }
    boolean strip() { return now.ready && (marks() || now.strip != null); }
    boolean marks() { return now.ready && !(now.spots.isEmpty() && now.hidden.spots.isEmpty()) && (marked || level == EVERYTHING && !unmarked); }
    private void mark(boolean on) {
        marked = on && left() > 0;
        unmarked = !on;
        if (on) listener.onMap();
    }
    /** Whether it needs the whole page: when there is nothing to miss, or one thing that has time, a note under the map is enough. */
    boolean whole() { return page != HOME || left() > 0 || now.last() || now.lines.size() > 1; }
    void home() { go(HOME); }

    private void go(int to) {
        if (!there(to)) to = HOME;
        if (to == NUDGE) before = page;
        if (to == PLACE) passed = scroll;
        boolean again = page == PLACE && to == BACK;
        page = to;
        scroll = again ? passed : 0;
        most = 0;
        seek = to == BACK && !again;
        scroller.forceFinished(true);
    }

    /** Before each drawing of the screen: nothing to touch yet. */
    void clear() {
        targets.clear();
        acts.clear();
    }
    boolean tap(float x, float y) {
        for (int i = targets.size() - 1; i >= 0; i--) if (targets.get(i).contains(x, y)) { acts.get(i).run(); return true; }
        return false;
    }
    void hold() { scroller.forceFinished(true); }
    void drag(float dy) { scroll = Math.max(0, Math.min(most, scroll + dy / s)); }
    void fling(float v) {
        scroller.fling(0, (int) scroll, 0, (int) (-v / s), 0, 0, 0, (int) most);
        if (page == BACK) rest(scroller.getFinalY(), 450);
    }
    /** The finger has gone: the way back comes to rest where no place is cut. */
    void settle() { if (page == BACK && most > 0 && scroller.isFinished()) rest(scroll, 220); }
    private void rest(float near, int ms) {
        int from = Math.round(scroll), to = Math.round(Math.min(most, Math.round(near / pitch) * pitch));
        scroller.forceFinished(true);
        if (to != from) scroller.startScroll(0, from, 0, to - from, ms);
        listener.redraw();
    }

    // ---- the parts that every page uses ----

    private void open(Canvas canvas, float left, float top, float width, float high, float scale) {
        c = canvas;
        s = scale;
        ox = left;
        oy = top;
        w = width / s;
        h = high / s;
        foot = h - FOOT;
        clip = 0;
        c.save();
        c.translate(ox, oy);
        c.scale(s, s);
    }
    private void touch(float l, float t, float r, float b, Runnable act) {
        t = Math.max(t, clip);
        b = Math.min(b, h);
        if (b <= t) return;
        targets.add(new RectF(ox + l * s, oy + t * s, ox + r * s, oy + b * s));
        acts.add(act);
    }
    /** In a town nothing lies on floors: the words for its parts. */
    private static final int[][] IN_TOWN = {
            { R.string.guide_where_help, R.string.guide_where_town }, { R.string.guide_mark_far, R.string.guide_mark_far_town }, { R.string.guide_mark_rest, R.string.guide_mark_rest_town },
            { R.string.guide_mark_far_any, R.string.guide_mark_far_any_town }, { R.string.guide_mark_rest_any, R.string.guide_mark_rest_any_town },
            { R.string.guide_this_floor, R.string.guide_this_floor_town }, { R.string.guide_other_floor, R.string.guide_other_floor_town }, { R.string.guide_other_floors, R.string.guide_other_floors_town },
            { R.string.guide_on_floors, R.string.guide_on_floors_town }, { R.string.guide_on_this_floor, R.string.guide_on_this_floor_town },
            { R.string.guide_on_other_floor, R.string.guide_on_other_floor_town }, { R.string.guide_on_other_floors, R.string.guide_on_other_floors_town },
    };
    private String say(int id, Object... with) {
        if (looks.getOrDefault(now.area, 0) == GuideScene.TOWN) for (int[] i : IN_TOWN) if (i[0] == id) return context.getString(i[1], with);
        return context.getString(id, with);
    }
    private String many(int id, int n) { return context.getResources().getQuantityString(id, n, n); }

    private float size(int size) { return SIZE[large ? 1 : 0][size]; }
    private float high(int size) { return HIGH[large ? 1 : 0][size]; }
    private float wide(String t, int size, boolean bold) {
        pen.setTypeface(bold ? strong : plain);
        pen.setTextSize(size(size));
        return pen.measureText(t);
    }
    /** One line of text, its top and not its foot at y. Too long, it takes the next smaller size. align as in DeckView. Returns its width. */
    private float text(String t, float x, float y, int size, int color, boolean bold, int align, float max) {
        int i = size;
        float is = wide(t, i, bold);
        while (is > max && i < LEAST) is = wide(t, ++i, bold);
        if (is > max) {
            t = TextUtils.ellipsize(t, pen, max, TextUtils.TruncateAt.END).toString();
            is = pen.measureText(t);
        }
        pen.setColor(color);
        c.drawText(t, align < 0 ? x : align > 0 ? x - is : x - is / 2, y + high(size) / 2 + 0.342f * size(i), pen);
        return is;
    }
    private List<String> wrap(String t, int size, boolean bold, float max) {
        List<String> to = new ArrayList<>();
        t = t.replaceAll(" (?=\\d+[,.])|(?<=\\d) (?=\\p{L})", "\u00a0");       // (a number stays with its word)
        wide(t, size, bold);
        StaticLayout l = StaticLayout.Builder.obtain(t, 0, t.length(), pen, (int) max).setBreakStrategy(size == XL ? Layout.BREAK_STRATEGY_HIGH_QUALITY : Layout.BREAK_STRATEGY_BALANCED).build();
        for (int i = 0; i < l.getLineCount(); i++) to.add(t.substring(l.getLineStart(i), l.getLineEnd(i)).trim());
        return to;
    }
    // WHY: the layout adds the words up without the kerning between them, so that a line can come out a hair wider than it was asked for
    private static float loose(float max) { return max * 1.02f + 1; }
    /** The first size, from this one down, in which the text fits. */
    private int fit(String t, int size, boolean bold, float max, float high) {
        while (size < LEAST && wrap(t, size, bold, max).size() * high(size) > high) size++;
        return size;
    }
    private float tall(String t, int size, boolean bold, float max) { return wrap(t, size, bold, max).size() * high(size); }
    /** A text on as many lines as it needs. Returns its height. */
    private float block(String t, float x, float y, int size, int color, boolean bold, int align, float max) {
        List<String> l = wrap(t, size, bold, max);
        for (int i = 0; i < l.size(); i++) text(l.get(i), x, y + i * high(size), size, color, bold, align, loose(max));
        return l.size() * high(size);
    }

    private void art(String art, float k, float x, float y) { GuideArt.draw(c, art, k, x, y, 1); }
    private void artAt(String art, float k, float x, float y, float strength) {
        GuideArt.draw(c, art, k, Math.round(x - GuideArt.width(art) * k / 2), Math.round(y - GuideArt.height(art) * k / 2), strength);
    }
    private void rule(float x, float y, float width) {
        fill.setColor(SOFT);
        c.drawRect(x, y, x + width, y + 3, fill);
    }
    private void plate(float l, float t, float r, float b, int color) {
        fill.setColor(color);
        c.drawRoundRect(l, t, r, b, 12, 12, fill);
    }
    private void rim(float l, float t, float r, float b) {
        line.setColor(RIM);
        line.setStrokeWidth(3);
        c.drawRoundRect(l + 1.5f, t + 1.5f, r - 1.5f, b - 1.5f, 10.5f, 10.5f, line);
    }
    /** An arrow head around x, y: 0 looks to the right, 90 down. */
    private void head(float x, float y, float turn, float half, float thick, int color) {
        float a = half - thick / 2;
        c.save();
        c.translate(x, y);
        c.rotate(turn - 45);
        path.reset();
        path.moveTo(a, -half);
        path.lineTo(a, a);
        path.lineTo(-half, a);
        line.setColor(color);
        line.setStrokeWidth(thick);
        c.drawPath(path, line);
        c.restore();
    }
    /** choice: one of two, lit: the chosen one. */
    private void button(String t, float l, float y, float r, boolean lit, boolean choice, Runnable act) {
        plate(l, y, r, y + 100, lit ? GOLD : SOFT);
        float tick = choice && lit ? 60 : 0, is = Math.min(wide(t, M, lit), r - l - 24 - tick), x = (l + r - is - tick) / 2;
        if (tick > 0) art(GuideArt.TICK, 4, x, y + 34);
        text(t, x + tick, y + 50 - high(M) / 2, M, lit ? DARK : choice ? INK : GOLD, lit, -1, r - l - 24 - tick);
        touch(l, y, r, y + 100, act);
    }
    /** What can be asked for, on the plate at the foot of a page, and beside it what the answer gives away or what is known already. */
    private void askBar(int label, List<String> beside, float t, Runnable act) {
        plate(SIDE, t, w - SIDE, t + LOW, DEEP);
        float is = Math.max(400, wide(say(label), M, false) + 80), x = SIDE + 20 + is + 34, room = w - SIDE - 24 - x;
        button(say(label), SIDE + 20, t + 20, SIDE + 20 + is, false, false, act);
        List<String> l = new ArrayList<>();
        int size = S;
        for (String i : beside) if (wide(i, S, false) > room) size = LEAST;
        for (String i : beside) {
            List<String> more = wrap(i, size, false, room);
            if ((l.size() + more.size()) * high(size) <= LOW - 8) l.addAll(more);        // (what has no room is left out whole)
        }
        for (int i = 0; i < l.size(); i++) text(l.get(i), x, t + LOW / 2 + (i - l.size() / 2f) * high(size), size, i == 0 ? INK : DIM, false, -1, loose(room));
    }
    /** The first thing of a page, and at the end of its line, or above it when that is full, how much of it is done. */
    private void headline(String t, String done) {
        float in = w - 2 * SIDE, is = wide(t, XL, true), side = wide(done, S, false);
        boolean beside = is + 40 + side <= in;
        text(say(R.string.guide_before), SIDE, 32, S, GOLD, true, -1, in - (beside ? 0 : side + 40));
        text(t, SIDE, 82, XL, INK, true, -1, in);
        text(done, w - SIDE, beside ? 82 + high(XL) / 2 + 0.342f * (size(XL) - size(S)) - high(S) / 2 : 32, S, DIM, false, 1, in);
    }
    private void title(String t, int to) {
        head(69, 72, 180, 13, 6, INK);
        float is = text(t, 104, 72 - high(XL) / 2, XL, INK, true, -1, w - 104 - SIDE);
        touch(SIDE, 24, 104 + is, 120, () -> go(to));
    }

    // ---- what is left in this place: its chests, and with a number of their own its hidden things ----

    private int left() { return now.left + now.hidden.left; }
    /** Those with something left, the chests first. */
    private List<Guide.Finds> finds() {
        List<Guide.Finds> to = new ArrayList<>();
        for (Guide.Finds f : new Guide.Finds[] { now, now.hidden }) if (f.left > 0) to.add(f);
        return to;
    }
    private boolean hides(Guide.Finds f) { return f == now.hidden; }
    private static String art(boolean hidden) { return hidden ? GuideArt.GLINT : GuideArt.CHEST; }
    private String leftHere(Guide.Finds f) { return many(hides(f) ? R.plurals.guide_hidden_left_here : R.plurals.guide_left_here, f.left); }
    /** "3 chests, 2 hidden things": of what is at 0 it says nothing. */
    private String counted(int chests, int hidden) {
        String a = many(R.plurals.guide_chests, chests), b = many(R.plurals.guide_hidden, hidden);
        return hidden == 0 ? a : chests == 0 ? b : a + ", " + b;
    }
    /** How many are found, and how many open later when there is room to say it: "3 left" beside "0 of 10 found" would not add up. */
    private String found(Guide.Finds f, float max) {
        String t = f.later > 0 ? withLater(hides(f), f.found, f.all, f.later, S, false, max) : null;
        return t != null ? t : say(hides(f) ? R.string.guide_found_hidden : R.string.guide_found, f.found, f.all);
    }
    /** null: no room for it, but the least size takes what there is. */
    private String withLater(boolean hidden, int found, int all, int later, int size, boolean bold, float max) {
        String t = context.getResources().getQuantityString(hidden ? R.plurals.guide_found_hidden_later : R.plurals.guide_found_later, later, found, all, later), less = say(R.string.guide_of_later, found, all, later);
        return wide(t, size, bold) <= max ? t : size == LEAST || wide(less, size, bold) <= max ? less : null;
    }
    /** What cannot be had yet; null: nothing. */
    private String later(int chests, int hidden, boolean here) {
        if (chests > 0 && hidden > 0) return say(R.string.guide_later_both, counted(chests, 0), counted(0, hidden));
        if (hidden > 0) return many(here ? R.plurals.guide_hidden_later : R.plurals.guide_hidden_later_there, hidden);
        return chests > 0 ? many(here ? R.plurals.guide_later : R.plurals.guide_later_there, chests) : null;
    }

    /** Chests side by side, in more rows when they are many: {squares per square, chests in a row}. */
    private static int[] grid(int n, float width, float high, int k, float air) {
        for (; k > 1; k--) {
            int fit = Math.max(1, (int) ((width + air * k) / ((16 + air) * k))), rows = (n + fit - 1) / fit;
            if (rows * 13 * k + (rows - 1) * air * k <= high) return new int[] { k, (n + rows - 1) / Math.max(1, rows) };
        }
        return new int[] { 1, n };
    }
    /** The same from side to side, with as much air between the rows as beside the chests, and the last row as full as it can be; null: that does not go. */
    private static int[] even(int n, float width, float high, int k) {
        for (; k > 2; k--) {
            int[] to = null;
            int gone = n;
            for (int each = 2; each <= n && each * 17 * k - k <= width; each++) {
                int rows = (n + each - 1) / each;
                if (rows == 1) return new int[] { k, n };
                float air = (width - 16 * k * each) / (each - 1);
                if (rows * 13 * k + (rows - 1) * air > high || rows * each - n > gone) continue;
                gone = rows * each - n;
                to = new int[] { k, each };
            }
            if (to != null) return to;
        }
        return null;
    }
    private static float deep(int n, int[] g, float air) {
        int rows = (n + g[1] - 1) / Math.max(1, g[1]);
        return (rows * 13 + (rows - 1) * air) * g[0];
    }
    /** With so much air on each side. from: so many are there already. */
    private void things(boolean hidden, int from, int found, int left, int lost, float x, float y, int[] g, float air) {
        String had = hidden ? GuideArt.TAKEN : GuideArt.OPENED, gone = hidden ? GuideArt.GONE : GuideArt.MISSED;
        for (int i = 0, at = from; i < found + left + lost; i++, at++)
            art(i < found ? had : i < found + left ? art(hidden) : gone, g[0], x + at % g[1] * (16 * g[0] + air), y + at / g[1] * (13 * g[0] + air));
    }

    // ---- what can be missed ----

    private static final String[] KINDS = { GuideArt.CHEST, GuideArt.FOE, GuideArt.SEA_FOE, GuideArt.BOOK, GuideArt.FLAG, GuideArt.PIN, GuideArt.GLINT };
    /** more: a quiet second line, may be null. */
    private static final class Row {
        final String art, text, more;
        /** Of a line about more than one kind of thing: the second one. */
        String beside;
        /** It says once more what the count says, for the sake of its reason. */
        boolean counted;
        Row(String art, String text, String more) { this.art = art; this.text = text; this.more = more; }
    }
    private static Row row(Guide.Line l, String more) {
        Row r = new Row(KINDS[l.kind], l.text, more);
        for (int k : Guide.ORDER) if (r.beside == null && l.of[k] > 0 && k != l.kind && !(k == Guide.SEA && l.kind == Guide.ENEMY)) r.beside = KINDS[k];
        return r;
    }
    private void icon(Row r, int k, float x, float y) {
        if (r.beside == null) { artAt(r.art, k, x, y, 1); return; }
        artAt(r.art, k - 1, x - 2 * k, y - 2 * k, 1);
        artAt(r.beside, k - 1, x + 2 * k, y + 2 * k, 1);
    }
    /** What the guide has to say beside the count of this place. said: a second line that is on the page already. */
    private List<Row> others(String said) {
        String first = said;
        List<Row> to = new ArrayList<>();
        for (Guide.Line l : now.lines) {
            if (l.counted()) continue;
            to.add(row(l, l.more != null && l.more.equals(said) ? null : l.more));
            said = l.more;
        }
        for (Guide.Line l : now.lines) {                    // (a line that the count of this place says already can have a reason, and that is not said yet: it goes first)
            boolean told = l.more == null || !l.counted() || l.more.equals(first);
            for (Row r : to) told |= l.more != null && r.more != null && r.more.contains(l.more);
            if (told) continue;
            to.add(0, row(l, l.more));
            to.get(0).counted = true;
        }
        return to;
    }
    /** The lines for which there is room, and for the rest one that leads to all of them: nothing that can be missed goes without a word. */
    private List<Row> page(List<Row> l, float y, float high) {
        float in = w - 2 * SIDE;
        if (l.size() < 2 || rows(l, SIDE, 0, in, high, false) <= high) return l;
        List<Row> to;
        int k = l.size();
        do {
            to = new ArrayList<>(l.subList(0, --k));
            int n = 0;
            for (Row r : l.subList(k, l.size())) if (!r.counted) n++;       // (that page has the reason beside the count)
            to.add(new Row(GuideArt.STAIRS, many(R.plurals.guide_more, Math.max(1, n)), null));
        } while (k > 0 && rows(to, SIDE, 0, in, high, false) > high);
        touch(SIDE, y, w - SIDE, y + high, () -> go(ALL));
        return to;
    }
    /** All that can be missed now, each with its reason, and what is left here, on a page of its own. */
    private void all() {
        List<Row> l = new ArrayList<>();
        for (Guide.Finds f : finds()) {
            String reason = found(f, w - 2 * SIDE - 200);   // (the count stands for a line about all that is left here, and gives its reason)
            for (Guide.Line i : now.lines) if (i.counted() && i.more != null && (i.kind == Guide.HIDDEN) == hides(f)) reason = i.more;
            l.add(new Row(art(hides(f)), leftHere(f), reason));
        }
        for (Guide.Line i : now.lines) if (!i.counted()) l.add(row(i, i.more));
        if (finds().size() > 1 && rows(l, SIDE, 0, w - 2 * SIDE, h - TITLE - 40, false) > h - TITLE - 40) {      // (too much: the two counts on one line)
            String reason = null;
            for (Guide.Line i : now.lines) if (i.counted() && i.more != null) reason = i.more;
            l.subList(0, 2).clear();
            l.add(0, new Row(GuideArt.CHEST, counted(now.left, now.hidden.left), reason));
            l.get(0).beside = GuideArt.GLINT;
        }
        float room = h - TITLE - 40, high = rows(l, SIDE, 0, w - 2 * SIDE, room, false);
        most = Math.max(0, high - room);                    // (too much for a screen that is not high: it rolls)
        scroll = Math.max(0, Math.min(most, scroll));
        c.save();
        c.clipRect(0, most > 0 ? TITLE : 0, w, h);
        clip = most > 0 ? TITLE : 0;
        rows(l, SIDE, TITLE + 20 - scroll, w - 2 * SIDE, Math.max(room, high), true);
        c.restore();
        clip = 0;
        thumb();
        if (scroll > 0) rule(SIDE, TITLE - 3, w - 2 * SIDE);
        title(say(now.last() ? R.string.guide_last : R.string.guide_before), HOME);
    }
    /** Lines with their drawings, in the middle of a height: smaller until they fit. Returns the height taken. */
    private float rows(List<Row> l, float x, float y, float width, float high, boolean draw) {
        for (int step = large ? 1 : 0; ; step++) {
            int size = Math.min(step + M, LEAST), quiet = Math.max(S, size), k = step > 1 ? 3 : 4;
            float side = 16 * k + 30, gap = step > 1 ? 12 : 22, all = -gap;
            float[] tall = new float[l.size()];
            for (int i = 0; i < tall.length; i++) {
                Row r = l.get(i);
                tall[i] = tall(r.text, size, false, width - side) + (r.more != null ? tall(r.more, quiet, false, width - side) : 0);
                all += Math.max(tall[i], GuideArt.height(r.art) * k) + gap;
            }
            if (all > high && step < 2) continue;
            if (!draw) return all;
            float at = y + (high - all) / 2;
            for (int i = 0; i < tall.length; i++) {
                Row r = l.get(i);
                float own = Math.max(tall[i], GuideArt.height(r.art) * k), t = at + (own - tall[i]) / 2;
                icon(r, k, x + 8 * k, at + own / 2);
                t += block(r.text, x + side, t, size, INK, false, -1, width - side);
                if (r.more != null) block(r.more, x + side, t, quiet, DIM, false, -1, width - side);
                at += own + gap;
            }
            return all;
        }
    }

    // ---- the pages ----

    /** The whole page, inside a window that is already drawn. */
    void draw(Canvas canvas, RectF in, float scale) {
        float b = BORDER * scale;
        if (scroller.computeScrollOffset()) { scroll = scroller.getCurrY(); listener.redraw(); }
        open(canvas, in.left + b, in.top + b, in.width() - 2 * b, in.height() - 2 * b, scale);
        switch (page) {
        case WHERE: where(); break;
        case BACK: back(); break;
        case PLACE: place(); break;
        case NUDGE: nudge(); break;
        case SETTINGS: settings(); break;
        case ALL: all(); break;
        default: if (now.last()) lastChance(); else calm();
        }
        c.restore();
    }

    /** The foot of the page, always the same: the nudge, and the ways to the other pages. */
    private void foot(boolean up) {
        float r = w - SIDE;
        rule(SIDE, foot, r - SIDE);
        if (now.hint == null) { ways(SIDE, r, foot + 20, false); return; }
        stuck(SIDE, foot + 20, 90, ways(SIDE, r, foot + 20, false) - 20, up);
    }
    /** The way to the nudge, from l to end at most: without the question when that is too long. */
    private void stuck(float l, float y, float high, float end, boolean up) {
        float mid = y + high / 2, from = up ? l : l + 86, room = end - 54 - from;
        if (!up) artAt(GuideArt.SIGN, 4, l + 32, mid, 1);
        String stuck = say(R.string.guide_stuck), what = say(up ? R.string.guide_nudge_close : R.string.guide_nudge);
        float first = up || stuck.isEmpty() ? 0 : wide(stuck + " ", M, false);
        if (first + wide(what, M, false) > room) first = 0;
        if (first > 0) text(stuck, from, mid - high(M) / 2, M, INK, false, -1, first);
        from += first + text(what, from + first, mid - high(M) / 2, M, up ? INK : GOLD, false, -1, room - first);
        head(from + 41, up ? mid + 6 : mid - 6, up ? -90 : 90, 13, 6, DIM);
        touch(l, y, from + 62, y + high, () -> go(up ? before : NUDGE));
    }
    /** To the places passed and the settings, 90 high with 20 between them: at the right, or over the whole width. Returns where they begin. */
    private float ways(float l, float r, float y, boolean whole) {
        float x = r - 90;
        if (!now.back.isEmpty()) {
            String t = say(R.string.guide_back);
            float end = x - 20;
            x = whole ? l : end - wide(t, S, false) - 48;
            rim(x, y, end, y + 90);
            text(t, (x + end) / 2, y + 45 - high(S) / 2, S, INK, false, 0, end - x);
            touch(x, y, end, y + 90, () -> go(BACK));
        }
        rim(r - 90, y, r, y + 90);
        artAt(GuideArt.GEAR, 4, r - 45, y + 45, 1);
        touch(r - 90, y, r, y + 90, () -> go(SETTINGS));
        return x;
    }

    private int maps() {
        List<Integer> maps = new ArrayList<>();
        for (Guide.Finds f : finds()) for (Guide.Spot i : f.spots) if (!maps.contains(i.map)) maps.add(i.map);
        return maps.size();
    }
    private int here() { return now.here + now.hidden.here; }
    private int away() { return now.elsewhere + now.hidden.elsewhere; }
    /** Whether there is something on more floors than one, besides this one. */
    private boolean several() { return maps() > (here() > 0 ? 2 : 1); }
    /** How many are on this floor and on others, said unasked when the player wants to know everything. */
    private List<String> floors() {
        List<String> to = new ArrayList<>();
        if (level != EVERYTHING || here() + away() == 0) return to;
        to.add(say(R.string.guide_on_this_floor, here() > 0 ? counted(now.here, now.hidden.here) : "0"));
        if (away() > 0) to.add(say(several() ? R.string.guide_on_other_floors : R.string.guide_on_other_floor, counted(now.elsewhere, now.hidden.elsewhere)));
        return to;
    }
    /** With everything on view the exact spots can be asked for at once. */
    private boolean exact() { return level == EVERYTHING && here() > 0; }

    /** The place where the party is, from the inside, behind the whole page: under its first lines, which stand on one even tone, and so far down that things can stand on its
     *  floor: so tall, to right, in rows. Its walls are there only where one row leaves as much room above it, and 100 at least: else they would look out between the things as scraps.
     *  Below the floor so much is free, before words or a plate. Nothing without room for it. true: with its walls. */
    private boolean inside(float top, float floor, float tall, float right, int rows, float free) {
        if (floor - top < 72) return false;
        boolean all = rows < 2 && floor + 6 - tall - top >= Math.max(tall, 100);
        path.reset();
        path.addRoundRect(0, 0, w, h, 11, 11, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        GuideScene.draw(c, looks.getOrDefault(now.area, 0), w, h, top, floor, floor + 6 - tall, right, free, all);
        c.restore();
        return all;
    }
    private void calm() {
        float in = w - 2 * SIDE;
        List<Row> l = others(null);
        if (left() == 0) {                    // (nothing to open here, and more than one thing elsewhere that has time)
            text(say(R.string.guide_before), SIDE, 32, S, GOLD, true, -1, in);
            rows(page(l, 96, foot - 100), SIDE, 96, in, foot - 100, true);
            foot(false);
            return;
        }
        Guide.Finds one = finds().get(0);
        if (finds().size() > 1) l.add(0, new Row(GuideArt.GLINT, leftHere(now.hidden), found(now.hidden, in - 200)));
        int all = one.found + one.left;
        boolean asks = level > COUNTS, alone = l.isEmpty();
        float end = alone ? foot - EDGE : 454, t = asks ? end - LOW : end, top = 176;
        int big = alone ? 10 : 7;
        int[] g = grid(all, in, t - top - (alone ? 48 : 24), big, 1), even = null;
        if (all * 17 * 5 <= in + 5) g = new int[] { Math.min(big, (int) (in / (all * 17 - 1))), all };       // (side by side on the floor, not piled up)
        else even = even(all, in, t - 28 - top, big);
        if (even != null) g = even;
        int rows = (all + g[1] - 1) / g[1];
        float ground = t - 32, air = rows > 1 && even != null ? (in - 16 * g[0] * g[1]) / (g[1] - 1) : g[0], tall = rows * 13 * g[0] + (rows - 1) * air;
        inside(top, ground, tall, SIDE + g[1] * (16 * g[0] + air), rows, t - ground);
        headline(leftHere(one), found(one, in - 40 - wide(say(R.string.guide_before), S, true)));
        things(hides(one), 0, one.found, one.left, 0, SIDE, ground + 6 - tall, g, air);
        if (asks) {
            List<String> help = floors();
            if (help.size() < 2) help.add(say(exact() ? R.string.guide_mark_help : R.string.guide_where_help));
            askBar(exact() ? R.string.guide_mark : R.string.guide_where, help, t, () -> { if (exact()) mark(true); else go(WHERE); });
        }
        if (!alone) rows(page(l, end + 10, foot - end - 14), SIDE, end + 10, in, foot - end - 14, true);
        foot(false);
    }

    private void lastChance() {
        float in = w - 2 * SIDE, end = foot - EDGE, t = end - LOW, top = 222, x = 184;
        boolean here = true;
        String why = now.lines.get(0).away ? null : now.lines.get(0).more;
        for (Guide.Line l : now.lines) here &= !l.last || l.here;
        List<Row> l = others(why);
        boolean walls = false;
        if (l.isEmpty() && finds().size() == 1) {           // (all of it is about the chests of this place, or its hidden things: they stand in it)
            Guide.Finds one = finds().get(0);
            int all = one.found + one.left;
            float text = 16 + high(M) + high(S), room = t - 14 - top;
            int[] g = grid(all, in, room - text, 8, 1);
            float tall = deep(all, g, 1), at = top + (room - tall - text) / 2, under = at + tall + 16;
            walls = inside(200, at + tall - 6, tall, SIDE + 17 * g[0] * g[1], (all + g[1] - 1) / g[1], 0);
            things(hides(one), 0, one.found, one.left, 0, SIDE, at, g, g[0]);
            text(leftHere(one), SIDE, under, M, INK, true, -1, in);
            text(found(one, in), SIDE, under + high(M), S, DIM, false, -1, in);
        } else {
            float room = t - 14 - top, floor = t - 32;
            boolean told = false;
            for (Guide.Line i : now.lines) told |= i.counted();
            List<Row> counts = new ArrayList<>();
            for (Guide.Finds f : finds()) counts.add(new Row(art(hides(f)), leftHere(f), found(f, in - 200)));
            l.addAll(0, counts);
            if (!told && rows(l, SIDE, 0, in, room, false) > room) {       // (too much: the count of this place is the least urgent, when it does not stand for a line)
                l.subList(0, counts.size()).clear();
                l.addAll(counts);
            }
            l = page(l, top, room);
            float all = rows(l, SIDE, 0, in, room, false);
            boolean fits = floor - top - all - 16 >= 72;    // (what is to be read stands above the place, not on it)
            if (fits) inside(top + all + 16, floor, 0, 0, 1, 32);
            rows(l, SIDE, top, in, fits ? all : room, true);
        }
        art(GuideArt.GLASS, 7, 50, 36);
        text(say(here ? R.string.guide_last_here : R.string.guide_last), x, large ? 22 : 30, XL, GOLD, true, -1, w - SIDE - x);
        List<String> small = why == null || wide(why, LEAST, false) <= w - SIDE - x ? null : wrap(why, LEAST, false, w - SIDE - x);
        for (int i = 0; small != null && i < small.size(); i++) text(small.get(i), x, (large ? 16 : 26) + high(XL) + 40 * i, LEAST, INK, false, -1, loose(w - SIDE - x));
        if (why != null && small == null) text(why, x, (large ? 22 : 32) + high(XL), M, INK, false, -1, w - SIDE - x);
        if (!walls) rule(SIDE, 200, in);                    // (else the ceiling of the place is that line)

        plate(SIDE, t, w - SIDE, end, DEEP);
        float r = w - SIDE - 20;
        if (left() > 0 && level > COUNTS) {
            String ask = say(exact() ? R.string.guide_mark : R.string.guide_where);
            float is = wide(ask, M, true) + 80;
            button(ask, r - is, t + 20, r, true, false, () -> { if (exact()) mark(true); else go(WHERE); });
            r -= is + 20;
        }
        x = SIDE + 34;
        String then = say(R.string.guide_save_then);
        int size = fit(then, S, false, r - x, high(S));
        boolean two = here && wide(then, size, false) <= r - x;
        float y = t + (LOW - high(M) - (two ? high(size) : 0)) / 2;
        text(say(R.string.guide_save), x, y, M, GOLD, true, -1, r - x);
        if (two) text(then, x, y + high(M), size, INK, false, -1, r - x);
        foot(false);
    }

    private void where() {
        float in = w - 2 * SIDE, end = foot - EDGE, t = end - LOW, x0 = 242, up = large ? 24 : 34, base = t;
        int maps = maps(), here = here(), away = away(), held = now.hidden.left - now.hidden.here - now.hidden.elsewhere;       // (held: somebody has it)
        Row what = new Row(art(now.left == 0), finds().size() == 1 ? leftHere(finds().get(0)) : counted(now.left, now.hidden.left), null);
        if (finds().size() > 1) what.beside = GuideArt.GLINT;
        String gold = say(R.string.guide_before);
        head(69, 99, 180, 13, 6, INK);
        icon(what, 6, 157, 99);
        text(gold, x0, up, S, GOLD, true, -1, w - SIDE - x0);
        text(maps > 1 && held == 0 ? say(R.string.guide_on_floors, counted(now.left, now.hidden.left), maps) : what.text, x0, up + high(S), XL, INK, true, -1, w - SIDE - x0);
        touch(SIDE, 24, w - SIDE, 190, () -> go(HOME));
        rule(SIDE, 200, in);
        for (Guide.Finds f : finds()) if (f.later > 0) {    // (without it "3 left" beside "0 of 10" would not add up)
            String found = found(f, in - 66);
            if (wide(gold, S, true) + 40 + wide(found, S, false) <= w - SIDE - x0) text(found, w - SIDE, up, S, DIM, false, 1, in);
            else {
                base = t - 60;
                artAt(hides(f) ? GuideArt.TAKEN : GuideArt.OPENED, 3, SIDE + 24, t - 42, 1);
                text(found, SIDE + 66, t - 42 - high(S) / 2, S, DIM, false, -1, in - 66);
            }
            break;
        }

        // a column for each floor, with what lies there, and one for what somebody has
        List<String> names = new ArrayList<>(), signs = new ArrayList<>();
        List<int[]> counts = new ArrayList<>();             // {chests, hidden things}
        if (here + away > 0) {
            names.add(say(R.string.guide_this_floor));
            signs.add(GuideArt.HERE);
            counts.add(new int[] { now.here, now.hidden.here });
        }
        if (away > 0) {
            names.add(say(several() ? R.string.guide_other_floors : R.string.guide_other_floor));
            signs.add(GuideArt.STAIRS);
            counts.add(new int[] { now.elsewhere, now.hidden.elsewhere });
        }
        if (held > 0) {
            names.add(say(R.string.guide_somebody));
            signs.add(GuideArt.PERSON);
            counts.add(new int[] { 0, held });
        }
        int n = names.size(), k = n > 2 ? 4 : n > 1 ? 6 : 9, title = n > 1 ? S : M, bold = M, deep = 1, sign = 56;
        float gap = 56, own = (in - (n - 1) * gap) / n, space = base - 203, most = 0;
        String[] lie = new String[n];
        for (int i = 0; i < n; i++) {
            int[] of = counts.get(i);
            lie[i] = of[0] + of[1] > 0 ? counted(of[0], of[1]) : say(now.hidden.left > 0 ? R.string.guide_nothing : R.string.guide_none);
            if (wide(names.get(i), S, false) > own - 60) title = LEAST;
            if (wide(names.get(i), LEAST, false) > own - 56) sign = 0;       // (three columns on a narrow screen: the words without their signs)
            while (bold < LEAST && wide(lie[i], bold, true) > own) bold++;
        }
        for (String i : lie) deep = Math.max(deep, wrap(i, bold, true, own).size());
        float lines = high(title) + (n > 1 ? deep * high(bold) : 0);
        for (int[] of : counts) k = Math.min(k, grid(Math.max(1, of[0] + of[1]), own, space - 88 - lines, k, 1)[0]);
        for (int[] of : counts) most = Math.max(most, deep(Math.max(1, of[0] + of[1]), grid(Math.max(1, of[0] + of[1]), own, 999, k, 1), 1));
        float y = 203 + (space - lines - 24 - most) / 2;
        for (int i = 0; i < n; i++) {
            int[] of = counts.get(i), g = grid(Math.max(1, of[0] + of[1]), own, 999, k, 1);
            float x = SIDE + i * (own + gap);
            if (i > 0) {
                fill.setColor(SOFT);
                c.drawRect(x - gap / 2 - 1.5f, 203 + 30, x - gap / 2 + 1.5f, base - 30, fill);
            }
            if (sign > 0) artAt(signs.get(i), 3, x + 20, y + high(title) / 2, 1);
            text(names.get(i), x + sign, y, title, n > 1 ? DIM : INK, false, -1, own - sign);
            if (n > 1) block(lie[i], x, y + high(title), bold, of[0] + of[1] == 0 ? DIM : INK, true, -1, own);        // (all in one place: the line above says how many)
            things(false, 0, of[0] + of[1] == 0 ? 1 : 0, of[0], 0, x, y + lines + 24, g, k);
            things(true, of[0], 0, of[1], 0, x, y + lines + 24, g, k);
        }

        if (here > 0) {
            List<String> beside = new ArrayList<>();
            beside.add(say(R.string.guide_mark_help));
            if (away > 0) beside.add(say(now.hidden.left > 0 ? R.string.guide_mark_rest_any : R.string.guide_mark_rest));
            askBar(R.string.guide_mark, beside, t, () -> mark(true));
        } else {
            plate(SIDE, t, w - SIDE, end, DEEP);
            artAt(away > 0 ? GuideArt.PIN : GuideArt.PERSON, 6, SIDE + 34 + 36, t + LOW / 2, 1);
            String look = say(away == 0 ? R.string.guide_somebody_help : now.hidden.left > 0 ? R.string.guide_mark_far_any : R.string.guide_mark_far);
            float x = SIDE + 34 + 72 + 34, room = w - SIDE - 24 - x;
            int size = fit(look, M, false, room, LOW - 12);
            block(look, x, t + (LOW - tall(look, size, false, room)) / 2, size, INK, false, -1, room);
        }
        foot(false);
    }

    private void nudge() {
        float top = 36, end = foot - EDGE, left = SIDE + 262, in = w - SIDE - 34 - left, cut = end - 184, k = 9, post = end - 4 - k * GuideArt.height(GuideArt.POST), at = SIDE + 30;
        plate(SIDE, top, w - SIDE, end, DEEP);
        art(GuideArt.POST, k, at, post);
        art(GuideArt.AWAKE, k, at + 4 * k, post - 19 * k);
        art(GuideArt.LANTERN, 7, at + 15 * k, post + 17 * k - 5);
        float t = top + 30 + high(S);
        boolean only = told && t + tall(now.hint.first, LEAST, false, in) + 21 + high(S) + tall(now.hint.answer, LEAST, true, in) > end;      // (no room for both steps, on a screen that is not high: the first one has been read)
        leftBeside(left + text(say(only ? R.string.guide_second : R.string.guide_first), left, top + 26, S, GOLD, true, -1, in) + 40, w - SIDE - 34, top + 26);
        if (only) block(now.hint.answer, left, t, fit(now.hint.answer, XL, true, in, end - t - 12), INK, true, -1, in);
        else if (told) {                                         // (the answer is what was asked for: the first step above it is small, and it takes the rest)
            int size = S, as;
            float need;
            while (true) {
                cut = t + tall(now.hint.first, size, false, in) + 18;
                as = fit(now.hint.answer, XL, true, in, end - cut - 3 - high(S) - 36);
                if (size == LEAST || tall(now.hint.answer, as, true, in) <= end - cut - 3 - high(S) - 36) break;
                size++;
            }
            block(now.hint.first, left, t, size, INK, false, -1, in);
            rule(left, cut, in);
            need = high(S) + tall(now.hint.answer, as, true, in);
            t = cut + 3 + Math.min(24, (end - cut - 3 - need) / 2);
            text(say(R.string.guide_second), left, t, S, GOLD, true, -1, in);
            block(now.hint.answer, left, t + high(S), as, INK, true, -1, in);
        } else {
            float mid = (cut + 3 + end) / 2;
            block(now.hint.first, left, t, fit(now.hint.first, XL, true, in, cut - 16 - t), INK, true, -1, in);
            rule(left, cut, in);
            String ask = say(R.string.guide_still_stuck), help = say(R.string.guide_tell_help);
            float is = Math.max(400, wide(say(R.string.guide_tell), M, false) + 72), room = w - SIDE - 34 - is - 4 - left;
            button(say(R.string.guide_tell), w - SIDE - 34 - is, mid - 50, w - SIDE - 34, false, false, () -> told = true);
            boolean two = Math.max(wide(ask, LEAST, false), wide(help, LEAST, false)) <= room;      // (on a narrow screen the button has the line alone)
            if (two) text(ask, left, mid - (high(M) + high(S)) / 2, M, INK, false, -1, room);
            if (two) text(help, left, mid + (high(M) - high(S)) / 2, S, DIM, false, -1, room);
        }
        foot(true);
    }

    /** What is still left here, at the end of a line from x to r: in a few words, or without room for them as numbers. */
    private void leftBeside(float x, float r, float y) {
        List<Guide.Finds> l = finds();
        if (l.isEmpty()) return;
        String t = l.size() > 1 ? counted(now.left, now.hidden.left) : leftHere(l.get(0));
        boolean words = x + 62 + wide(t, S, false) <= r;
        for (int i = words ? 0 : l.size() - 1; i >= 0; i--) {
            r -= text(words ? t : String.valueOf(l.get(i).left), r, y, S, DIM, false, 1, r - x) + 38;
            artAt(art(hides(l.get(i))), 3, r, y + high(S) / 2, 1);
            r -= 52;
        }
    }

    /** The upper part of the note: that nothing can be missed here, or what can, smaller when it is long, so that the map keeps its room. Returns its height. */
    private float noteTop(boolean draw) {
        if (now.lines.isEmpty()) { if (draw) nothing(w - 126); return 92; }
        Guide.Line l = now.lines.get(0);
        float in = w - 126, high;
        int size = M - 1;
        do { size++; high = 28 + tall(l.text, size, false, in) + (l.more == null ? 0 : tall(l.more, Math.max(S, size), false, in)); } while (high > 300 && size < LEAST);
        if (draw) {
            icon(row(l, null), 4, 52, high / 2);
            float y = 14 + block(l.text, 100, 14, size, INK, false, -1, in);
            if (l.more != null) block(l.more, 100, y, Math.max(S, size), DIM, false, -1, in);
        }
        return Math.max(92, high);
    }
    private void nothing(float in) {
        artAt(GuideArt.CHECK, 4, 52, 46, 1);
        String clear = say(R.string.guide_clear), later = later(now.later, now.hidden.later, true);
        float is = wide(clear, M, false) + 30;
        if (later == null || is + wide(later, S, false) <= in) {
            text(clear, 100, 46 - high(M) / 2, M, INK, false, -1, in);
            if (later != null) text(later, w - 26, 46 - high(S) / 2, S, DIM, false, 1, in - is);
        } else {                                            // (no room for both: this one says more)
            int size = fit(later, M, false, in, high(M));
            List<String> two = wrap(later, size, false, in);
            for (int i = 0; i < two.size(); i++) text(two.get(i), 100, 46 - high(size) / 2 + (i - (two.size() - 1) / 2f) * 42, size, INK, false, -1, loose(in));
        }
    }
    /** How high the note under the map is, on so much room. */
    float noteHigh(float width) {
        w = width - 2 * BORDER;
        return noteTop(false) + (now.hint == null ? 133 : 229) + 2 * BORDER;
    }
    /** The note under the map when nothing can be missed here, or nothing that is in a hurry. */
    void note(Canvas canvas, RectF in, float scale) {
        float b = BORDER * scale;
        open(canvas, in.left + b, in.top + b, in.width() - 2 * b, in.height() - 2 * b, scale);
        float top = noteTop(true);
        rule(26, top, w - 52);
        float r = w - 26, y = top + 3;
        if (now.hint != null) {                             // (being stuck has nothing to do with the chests)
            stuck(20, y, 93, r, false);
            rule(26, y + 93, w - 52);
            y += 96;
        }
        ways(26, r, y + 20, true);
        c.restore();
    }

    // ---- the way back ----

    /** Where each place is: the first one alone at the foot, by the sea, and above it three (two on a narrow screen) in each row, to one side and back, as a road
     *  goes. What is missing to full rows is missing in the lowest ones, so that no place stands alone at the top. */
    private int[][] way(int n) {
        int each = w < 1150 ? 2 : 3, full = (n - 1 + each - 1) / each, less = full * each - (n - 1);
        int[][] to = new int[n][];                          // {row, place in it from the left, places in it}
        for (int i = 1, r = 1; i < n; r++) {
            int in = each - less / full - (r - 1 < less % full ? 1 : 0);
            for (int k = 0; k < in; k++) to[i++] = new int[] { r, r % 2 == 1 ? k : in - 1 - k, in };
        }
        if (n > 0) to[0] = new int[] { 0, 0, 1 };
        return to;
    }

    private final List<RectF> taken = new ArrayList<>(), dots = new ArrayList<>();
    private int nameSize;
    private float pitch = 1;                          // from one row of places to the next

    private void back() {
        List<Guide.Place> l = now.back;
        int n = l.size(), rows = n == 0 ? 0 : way(n)[n - 1][0] + 1;
        int[][] at = way(n);
        float room = h - TITLE, widest[] = new float[n], under = 0;
        pitch = room / Math.max(1, Math.min(rows, Math.round(room / 335)));     // (as many rows as fit, and none of them cut)
        nameSize = M;                                       // all the names alike
        for (int i = 0; i < n; i++) {
            widest[i] = at[i][2] > 2 ? Math.min(380, (w - 70) / 3) : i == 0 ? 396 : 460;
            if (wide(l.get(i).name, M, true) > labelRoom(l.get(i), widest[i])) nameSize = S;
        }
        for (int i = 0; i < n; i++) under = Math.max(under, labelHigh(l.get(i), widest[i]));
        int k = rows == 1 ? 9 : 6;                          // the squares of the drawings: those of the place where the party is are bigger
        while (k > 4 && pitch < 26 + under + 23 * k) k--;
        pitch = Math.max(pitch, 26 + under + 23 * k);
        most = Math.max(0, rows * pitch - room);
        if (seek) {
            for (int i = 0; i < n; i++) if (l.get(i).here) scroll = (rows - 1 - at[i][0]) * pitch;
            seek = false;
        }
        scroll = Math.max(0, Math.min(most, scroll));

        c.save();
        c.clipRect(0, TITLE, w, h);
        clip = TITLE;
        taken.clear();
        dots.clear();
        float[] x = new float[n], y = new float[n], tops = new float[n], wides = new float[n], line = new float[rows];
        int[] big = new int[n];
        for (int r = 0; r < rows; r++) {
            float label = 0, art = 0;
            for (int i = 0; i < n; i++) if (at[i][0] == r) {
                big[i] = l.get(i).here ? (int) Math.max(k, Math.min(k + 3, (pitch - 14 - labelHigh(l.get(i), widest[i])) / GuideArt.height(GuideArt.place(look(l.get(i)))))) : k;
                label = Math.max(label, labelHigh(l.get(i), widest[i]));
                art = Math.max(art, GuideArt.height(GuideArt.place(look(l.get(i)))) * big[i]);
            }
            line[r] = TITLE - scroll + (rows - 1 - r) * pitch + Math.min((pitch - label - art) / 2, 22) + art;       // (the names of a row stand on one line)
        }
        for (int i = 0; i < n; i++) {
            Guide.Place p = l.get(i);
            wides[i] = labelWide(p, widest[i]);
            x[i] = at[i][2] > 2 ? 28 + (w - 56) * (at[i][1] + 0.5f) / 3 : at[i][2] > 1 ? w * (at[i][1] == 0 ? 0.27f : 0.73f) : i == 0 ? 220 : w / 2;
            x[i] = Math.max(28 + wides[i] / 2, Math.min(w - 28 - wides[i] / 2, x[i]));
        }
        for (int i = 0; i < n; i++) if (at[i][2] > 2 && at[i][1] == 1) {        // (three wide names: the same room between them)
            int a = at[i - 1][1] == 0 ? i - 1 : i + 1, b = 2 * i - a;
            x[a] = Math.min(x[a], Math.max(28 + wides[a] / 2, x[i] - wides[i] / 2 - 20 - wides[a] / 2));
            x[b] = Math.max(x[b], Math.min(w - 28 - wides[b] / 2, x[i] + wides[i] / 2 + 20 + wides[b] / 2));
            float l1 = x[a] + wides[a] / 2, r1 = x[b] - wides[b] / 2;
            if (x[i] - wides[i] / 2 < l1 + 20 || x[i] + wides[i] / 2 > r1 - 20) x[i] = (l1 + r1) / 2;
        }
        for (int i = 0; i < n; i++) {
            String art = GuideArt.place(look(l.get(i)));
            tops[i] = line[at[i][0]] + 6;
            float a = GuideArt.width(art) * big[i] / 2f, b = GuideArt.height(art) * big[i];
            y[i] = line[at[i][0]] - b / 2;
            taken.add(new RectF(x[i] - a, y[i] - b / 2, x[i] + a, y[i] + b / 2));
            taken.add(new RectF(x[i] - wides[i] / 2, tops[i], x[i] + wides[i] / 2, tops[i] + labelHigh(l.get(i), widest[i])));
        }
        if (n > 0) sea(tops[0], TITLE - scroll + rows * pitch);
        for (int i = 1; i < n; i++) road(x[i - 1], y[i - 1], x[i], y[i], at[i][0] == at[i - 1][0]);
        for (int r = 0; r < rows; r++) land(line[r] + 6, r % 2 == 1);
        for (int i = 0; i < n; i++) {
            if (tops[i] - 250 > h || tops[i] + under < TITLE) continue;
            artAt(GuideArt.place(look(l.get(i))), big[i], x[i], y[i], 1);
            label(l.get(i), x[i], tops[i], wides[i], widest[i]);
        }
        c.restore();
        clip = 0;
        thumb();
        if (scroll > 0) rule(SIDE, TITLE - 3, w - 2 * SIDE);
        title(say(R.string.guide_back_title), HOME);
    }
    private int look(Guide.Place p) {
        Integer i = looks.get(p.area);
        return i == null ? 0 : i;
    }
    /** How far down the page is, at its side. */
    private void thumb() {
        if (most <= 0) return;
        float room = h - TITLE - 24, part = Math.max(60, room * h / (h + most)), t = TITLE + 12 + (room - part) * scroll / most;
        fill.setColor(RIM);
        c.drawRoundRect(w - 14, t, w - 8, t + part, 3, 3, fill);
    }
    /** What stands under the name of a place: where the party is, or its chests and its hidden things. */
    private List<Row> under(Guide.Place p) {
        List<Row> to = new ArrayList<>();
        if (p.here) to.add(new Row(GuideArt.HERE, say(R.string.guide_you), null));
        else for (Guide.Lot i : new Guide.Lot[] { p, p.hidden }) if (i.all > 0)
            to.add(new Row(i == p ? GuideArt.OPENED : GuideArt.TAKEN, p.all > 0 && p.hidden.all > 0 ? i.found + "/" + i.all : say(R.string.guide_of, i.found, i.all), null));
        return to;
    }
    /** The squares of their drawings: two side by side are smaller. */
    private static int small(List<Row> under) { return under.size() > 1 ? 2 : 3; }
    private float underWide(List<Row> l) {
        float is = (l.size() - 1) * 20;
        for (Row i : l) is += GuideArt.width(i.art) * small(l) + 10 + wide(i.text, S, false);
        return is;
    }
    private boolean opens(Guide.Place p) { return p.all + p.hidden.all > 0; }
    private static int lost(Guide.Place p) { return p.lost + p.hidden.lost; }
    private String missed(Guide.Place p) { return many(p.lost > 0 ? R.plurals.guide_missed : R.plurals.guide_missed_hidden, lost(p)); }
    private float labelRoom(Guide.Place p, float widest) { return widest - 38 - (opens(p) ? 32 : 0); }
    private int labelSize(Guide.Place p, float widest) { return nameSize == M ? M : fit(p.name, S, true, labelRoom(p, widest), 2 * high(S)); }
    private float labelHigh(Guide.Place p, float widest) {
        return 16 + tall(p.name, labelSize(p, widest), true, labelRoom(p, widest)) + ((under(p).isEmpty() ? 0 : 1) + (lost(p) > 0 ? 1 : 0)) * high(S);
    }
    private float labelWide(Guide.Place p, float widest) {
        float is = 0;
        for (String t : wrap(p.name, labelSize(p, widest), true, labelRoom(p, widest))) is = Math.max(is, wide(t, labelSize(p, widest), true));
        is += opens(p) ? 32 : 0;
        if (!under(p).isEmpty()) is = Math.max(is, underWide(under(p)));
        if (lost(p) > 0) is = Math.max(is, wide(missed(p), S, false));
        return Math.min(widest, is + 38);
    }
    private void label(Guide.Place p, float x, float y, float is, float widest) {
        float l = x - is / 2, r = x + is / 2, t = y + 7, in = is - 34;
        int size = labelSize(p, widest);
        if (p.here) {
            line.setColor(GOLD);
            line.setStrokeWidth(4);
            c.drawRoundRect(l + 2, y + 2, r - 2, y + labelHigh(p, widest) - 2, 10, 10, line);
        } else rim(l, y, r, y + labelHigh(p, widest));
        List<String> name = wrap(p.name, size, true, labelRoom(p, widest));
        float own = 0;
        for (String i : name) own = Math.max(own, wide(i, size, true));
        float mid = opens(p) ? x - 16 : x;
        for (int i = 0; i < name.size(); i++) text(name.get(i), mid, t + i * high(size), size, INK, true, 0, in);
        if (opens(p)) {
            head(mid + own / 2 + 23, t + name.size() * high(size) / 2, 0, 9, 5, DIM);
            touch(l, y, r, y + labelHigh(p, widest), () -> { opened = p.area; go(PLACE); });
        }
        t += name.size() * high(size);
        List<Row> under = under(p);
        if (lost(p) > 0) text(missed(p), x, t + (under.isEmpty() ? 0 : high(S)), S, INK, false, 0, in + 8);
        float at = x - Math.min(underWide(under), in) / 2;
        for (Row i : under) {
            float side = GuideArt.width(i.art) * small(under) + 10;
            artAt(i.art, small(under), at + (side - 10) / 2, t + high(S) / 2, 1);
            at += side + text(i.text, at + side, t, S, p.here ? GOLD : DIM, false, -1, in - side) + 20;
        }
    }
    /** Dots from one place to the next, but not under a picture or a name. */
    private void road(float ax, float ay, float bx, float by, boolean along) {
        if (Math.min(ay, by) > h + 100 || Math.max(ay, by) < TITLE - 100) return;
        float cx = along ? ax + (bx - ax) * 0.45f : ax + 40, cy = along ? ay - 40 : ay - 90, dx = along ? ax + (bx - ax) * 0.55f : bx - 40, dy = along ? by + 34 : by + 200, wx = ax, wy = ay, run = 13;
        int from = dots.size();
        for (int i = 1; i <= 600; i++) {
            float t = i / 600f, k = 1 - t, x = k * k * k * ax + 3 * k * k * t * cx + 3 * k * t * t * dx + t * t * t * bx, y = k * k * k * ay + 3 * k * k * t * cy + 3 * k * t * t * dy + t * t * t * by;
            run += Math.hypot(x - wx, y - wy);
            wx = x;
            wy = y;
            if (run < 26) continue;
            run = 0;
            if (y + 14 <= h && free(x - 12, y - 12, x + 12, y + 12, 10)) dots.add(new RectF(x - 16, y - 16, x + 16, y + 16));
        }
        if (dots.size() - from == 1) dots.remove(from);     // (one dot is no road)
        for (RectF i : dots.subList(from, dots.size())) {
            float px = Math.round(i.centerX() / 4) * 4, py = Math.round(i.centerY() / 4) * 4;
            fill.setColor(NIGHT);
            c.drawRect(px - 10, py - 10, px + 10, py + 10, fill);
            fill.setColor(ROAD);
            c.drawRect(px - 6, py - 6, px + 6, py + 6, fill);
        }
    }
    private boolean free(float l, float t, float r, float b, float room) {
        for (RectF i : taken) if (l < i.right + room && r > i.left - room && t < i.bottom + room && b > i.top - room) return false;
        return true;
    }
    /** What stands around, where there is room for it: hills and woods by turns. y: the names of that row. */
    private void land(float y, boolean peaks) {
        if (peaks) {
            some(GuideArt.PEAK, 6, 440, y - 128, 0.7f);
            some(GuideArt.HILL, 6, 502, y - 112, 0.65f);
            some(GuideArt.PEAK, 6, w - 115, y - 128, 0.7f);
        } else {
            some(GuideArt.TREE, 5, 500, y - 90, 0.75f);
            some(GuideArt.TREE, 5, 534, y - 76, 0.75f);
        }
    }
    private void some(String art, float k, float x, float y, float strength) {
        float a = GuideArt.width(art) * k / 2, b = GuideArt.height(art) * k / 2;
        for (RectF i : dots) if (i.intersects(x - a, y - b, x + a, y + b)) return;
        if (y + b > TITLE && y - b < h && free(x - a, y - b, x + a, y + b, 0)) artAt(art, k, x, y, strength);
    }
    /** The sea at the foot of the way. */
    private void sea(float y, float end) {
        if (y - 90 > h) return;
        path.reset();
        path.addRoundRect(0, 0, w, h, 11, 11, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        for (float x = 440; x < w; x += 8) {
            float t = Math.round(Math.max(y - 80, y - 6 + 22 * Math.sin(x / 90) + 12 * Math.sin(x / 31) - (x - 440) / 14 + Math.max(0, (560 - x) * 2.2)) / 4) * 4;
            if (t >= end) continue;
            fill.setColor(Color.argb(87, 70, 112, 214));
            c.drawRect(x, t, x + 8, end, fill);
            fill.setColor(Color.argb(140, 174, 187, 236));
            c.drawRect(x, t, x + 8, t + 4, fill);
        }
        c.restore();
        artAt(GuideArt.WAVE, 5, w - 81, y - 20, 0.8f);
        artAt(GuideArt.WAVE, 5, w - 351, y + 16, 0.8f);
    }

    private void place() {
        Guide.Place p = null;
        for (Guide.Place i : now.back) if (i.area == opened) p = i;
        if (p == null) { go(BACK); back(); return; }
        title(p.name, BACK);
        Guide.Lot hid = p.hidden;
        boolean both = p.all > 0 && hid.all > 0;
        float x = 426, in = w - SIDE - x, middle = 286;
        int[] g = grid(p.all + hid.all, in, both ? h - 363 - 202 - 2 * high(S) : 176, 6, 2.6f);
        float y = 168 + deep(p.all + hid.all, g, 2.6f) + 20, is = 0, end = y;
        things(false, 0, p.found, p.left() + p.later, p.lost, x, 168, g, 2.6f * g[0]);
        things(true, p.all, hid.found, hid.left() + hid.later, hid.lost, x, 168, g, 2.6f * g[0]);
        int as = both ? S : M;
        while (of(p, false, as, in) == null || of(hid, true, as, in) == null) as++;
        for (Guide.Lot i : new Guide.Lot[] { p, hid }) if (i.all > 0) {
            is = Math.max(is, text(of(i, i == hid, as, in), x, end, as, INK, true, -1, in));
            end += high(as);
        }
        if (p.here) {
            boolean beside = is + 90 + wide(say(R.string.guide_you), S, false) < in;
            boolean under = !beside && end + high(S) > h - 363 - 12;       // (no room for another line above the plate: below the drawing of the place)
            float hx = beside ? x + is + 40 : under ? 196 - (51 + wide(say(R.string.guide_you), S, false)) / 2 : x, hy = beside ? y + high(as) / 2 : under ? h - 363 - 12 - high(S) / 2 : end + high(S) / 2;
            artAt(GuideArt.HERE, 3, hx + 20, hy, 1);
            text(say(R.string.guide_you), hx + 51, hy - high(S) / 2, S, GOLD, false, -1, in);
            float up = hy - high(S) / 2 - 5 * GuideArt.height(GuideArt.place(look(p)));
            if (under && middle > up) middle = up - 8;
        }
        artAt(GuideArt.place(look(p)), 10, 196, middle, 1);

        int left = p.left() + hid.left(), lost = lost(p), same = p.elsewhere + hid.elsewhere;
        String later = later(p.later, hid.later, p.here), head = p.left() > 0 && hid.left() > 0 ? say(R.string.guide_both_still, counted(p.left(), 0), counted(0, hid.left()))
                : p.left() > 0 ? many(R.plurals.guide_can_open, left) : left > 0 ? many(R.plurals.guide_hidden_still, left) : later != null ? later : say(R.string.guide_all_found),
                under = left == 0 ? null : p.here ? say(R.string.guide_can_get_sub) : many(R.plurals.guide_go_back, left);
        String art = p.left() > 0 || left == 0 && p.later > 0 ? GuideArt.CHEST : left > 0 || hid.later > 0 ? GuideArt.GLINT : GuideArt.CHECK;
        float t = h - 363, high = 317, mid = t + high / 2, side = SIDE + 34 + 160 + 40;
        plate(SIDE, t, w - SIDE, t + high, DEEP);
        if (lost > 0) {
            List<Row> l = new ArrayList<>();
            List<String> names = new ArrayList<>(p.missed);
            names.addAll(hid.missed);
            String missed = missed(p);        // (a list with a gap would say that the rest was not missed)
            l.add(new Row(p.lost > 0 ? GuideArt.MISSED : GuideArt.GONE, names.size() < lost ? missed : missed + ": " + TextUtils.join(", ", names),
                    say(same == 0 ? R.string.guide_older : hid.lost == 0 ? same < lost ? R.string.guide_missed_some : R.string.guide_missed_same : same < lost ? R.string.guide_missed_some_any : R.string.guide_missed_same_any)));
            if (left > 0 || later != null) l.add(new Row(art, head, under));
            rows(l, SIDE + 34, t + 12, w - 2 * SIDE - 68, high - 24, true);
            return;
        }
        artAt(art, 10, SIDE + 34 + 80, mid, 1);
        in = w - SIDE - 34 - side;
        float more = under == null ? 0 : tall(under, S, false, in);
        int size = fit(head, M, true, in, high - 44 - more);
        y = mid - (tall(head, size, true, in) + more) / 2;
        y += block(head, side, y, size, INK, true, -1, in);
        if (under != null) block(under, side, y, S, DIM, false, -1, in);
    }

    /** How much of it is found, and how much comes later; null: no room for that in this size. */
    private String of(Guide.Lot l, boolean hidden, int size, float max) {
        return l.later > 0 ? withLater(hidden, l.found, l.all, l.later, size, true, max) : say(hidden ? R.string.guide_of_hidden_things : R.string.guide_of_chests, l.found, l.all);
    }

    // ---- the settings ----

    private void settings() {
        title(say(R.string.guide_settings), HOME);
        float in = w - 2 * SIDE, one = (in - 50) / 3;
        text(say(R.string.guide_how_much), SIDE, 134, M, INK, false, -1, in);
        int[] names = { R.string.guide_counts, R.string.guide_hints, R.string.guide_everything }, helps = { R.string.guide_counts_help, R.string.guide_hints_help, R.string.guide_everything_help };
        float foot = 546, room = 182 - high(M);
        for (int i : helps) if (tall(say(i), fit(say(i), S, false, one - 28, room), false, one - 28) > room)      // (narrow boxes, on a tall screen: they get higher)
            foot = Math.max(foot, Math.min(374 + high(M) + tall(say(i), S, false, one - 28), 546 + Math.max(0, h - 736)));
        for (int i = 0; i < 3; i++) {
            float l = SIDE + i * (one + 25), mid = l + one / 2;
            boolean on = i == level;
            int to = i;
            c.save();
            path.reset();
            fill.setColor(on ? GOLD : DEEP);
            c.drawRoundRect(l, 212, l + one, foot, 14, 14, fill);
            c.restore();
            if (i == COUNTS) artAt(GuideArt.CHEST, 6, mid, 290, 1);
            else if (i == HINTS) {
                artAt(GuideArt.CHEST, 6, mid - 56, 290, 1);
                artAt(GuideArt.QUESTION, 6, mid + 56, 290, 1);
            } else plan(mid - 100, 232);
            String name = say(names[i]);
            float tick = on ? 60 : 0, is = Math.min(one - 28 - tick, wide(name, M, true)), x = mid - (is + tick) / 2;
            if (on) art(GuideArt.TICK, 4, x, 356 + high(M) / 2 - 16);
            text(name, x + tick, 356, M, on ? DARK : INK, true, -1, one - 28 - tick);
            String help = say(helps[i]);
            float t = 360 + high(M);
            block(help, mid, t, fit(help, S, false, one - 28, foot - 4 - t), on ? DARK : DIM, false, 0, one - 28);
            touch(l, 212, l + one, foot, () -> { level = to; unmarked = false; listener.onChoice(); });
        }
        choice(foot + 30, R.string.guide_text, R.string.guide_normal, R.string.guide_large, !large, () -> large = false, () -> large = true);
    }
    private void choice(float y, int label, int a, int b, boolean first, Runnable yes, Runnable no) {
        float r = w - SIDE, one = 264;
        String t = say(label);
        float in = r - 2 * one - 14 - 24 - SIDE;
        int size = fit(t, M, false, in, high(M));
        block(t, SIDE, y + 52 - tall(t, size, false, in) / 2, size, INK, false, -1, in);
        button(say(a), r - 2 * one - 14, y + 2, r - one - 14, first, true, () -> { yes.run(); listener.onChoice(); });
        button(say(b), r - one, y + 2, r, !first, true, () -> { no.run(); listener.onChoice(); });
    }
    /** A floor with a marked chest. */
    private void plan(float x, float y) {
        float[] p = { 4, 4, 88, 4, 88, 36, 112, 36, 112, 4, 196, 4, 196, 112, 112, 112, 112, 72, 88, 72, 88, 112, 4, 112 };
        path.reset();
        path.moveTo(x + p[0], y + p[1]);
        for (int i = 2; i < p.length; i += 2) path.lineTo(x + p[i], y + p[i + 1]);
        path.close();
        fill.setColor(Color.rgb(56, 72, 156));
        c.drawPath(path, fill);
        line.setColor(Color.rgb(130, 150, 214));
        line.setStrokeWidth(7);
        c.drawPath(path, line);
        artAt(GuideArt.CHEST, 3, x + 154, y + 58, 1);
        ring(x + 154, y + 58, 38);
    }

    // ---- on the map ----

    /** Four corners around a spot. */
    private void ring(float x, float y, float r) {
        float arm = Math.min(16, r * 0.42f), thick = Math.max(4, r * 0.19f);
        for (int pass = 0; pass < 2; pass++) {
            line.setColor(pass == 0 ? Color.rgb(26, 15, 2) : GOLD);
            line.setStrokeWidth(pass == 0 ? thick + 7 : thick);
            line.setStrokeCap(Paint.Cap.SQUARE);
            for (int i = 0; i < 4; i++) {
                float a = i % 2 == 0 ? 1 : -1, b = i < 2 ? 1 : -1;
                path.reset();
                path.moveTo(x + a * r, y + b * (r - arm));
                path.lineTo(x + a * r, y + b * r);
                path.lineTo(x + a * (r - arm), y + b * r);
                c.drawPath(path, line);
            }
            line.setStrokeCap(Paint.Cap.BUTT);
        }
    }
    /** The chests and the hidden things that are left on this map of the game, on its picture: zoom = screen for each pixel of the game; left, top = what is at the corner. */
    void marks(Canvas canvas, int map, float left, float top, float zoom, float scale) {
        open(canvas, 0, 0, 0, 0, scale);
        List<float[]> all = new ArrayList<>();
        float near = 1000;                                  // side by side they get smaller, so that each one is seen
        for (Guide.Finds f : finds()) for (Guide.Spot p : f.spots) if (p.map == map) {
            float[] a = { (p.x - left) * zoom / scale, (p.y - top) * zoom / scale, hides(f) ? 1 : 0 };
            for (float[] b : all) near = Math.min(near, Math.max(Math.abs(a[0] - b[0]), Math.abs(a[1] - b[1])));
            all.add(a);
        }
        float r = Math.max(15, Math.min(42, near / 2 - 14));
        for (float[] a : all) {
            artAt(art(a[2] > 0), r > 36 ? 3 : r > 16.5f ? 2 : 1, a[0], a[1], 1);
            ring(a[0], a[1], r);
        }
        c.restore();
    }
    /** So many on other floors, or in other parts of a town. */
    private String elsewhere(int n) { return n == 1 ? say(R.string.guide_on_other_floor, "1") : many(R.plurals.guide_elsewhere, n); }
    /** The last chance in gold, below it what the marks show, and beside both the way to take the marks away. */
    private void lastAndMarks(float l, float r, String last, String no) {
        float x = l + 68, end = r - text(no, r, 49 - high(LEAST) / 2, LEAST, GOLD, true, 1, r - l) - 28;
        int here = here(), away = away();
        String marks = here == 0 ? elsewhere(away) : say(R.string.guide_here, here) + (away == 0 ? "" : ", " + elsewhere(away));
        artAt(GuideArt.GLASS, 4, l + 24, 49, 1);
        text(wide(last, LEAST, true) <= end - x ? last : say(R.string.guide_last), x, 28 - high(LEAST) / 2, LEAST, GOLD, true, -1, end - x);
        if (here > 0 && wide(marks, LEAST, false) > end - x) marks = say(R.string.guide_here, here);
        text(marks, x, 70 - high(LEAST) / 2, LEAST, INK, false, -1, end - x);
        touch(26, 3, end + 14, 95, listener::onOpen);
        touch(end + 14, 3, w - 26, 95, () -> mark(false));
    }
    /** The line under the map: what is left, or what the marks show; a last chance stays on it, in gold, also with the marks. */
    void strip(Canvas canvas, float left, float top, float width, float scale) {
        open(canvas, left, top, width, STRIP * scale, scale);
        float l = 26, r = w - 26, x = l;
        rule(l, 0, r - l);
        boolean marks = marks(), hot = now.last();
        String t = now.strip, no = say(R.string.guide_unmark);
        if (hot && marks) { lastAndMarks(l, r, t, no); c.restore(); return; }
        if (marks) {
            String there = away() > 0 ? elsewhere(away()) : "";
            t = here() == 0 ? there : say(R.string.guide_here, here()) + (there.isEmpty() ? "" : ", " + there);
        }
        float k = marks ? 2 : 3;
        artAt(hot ? GuideArt.GLASS : art(now.left == 0), hot ? 4 : k, x + 8 * k, 49, 1);
        x += 16 * k + (marks ? 12 : 20);
        if (marks) r -= text(no, r, 49 - high(LEAST) / 2, LEAST, GOLD, true, 1, r - l) + 16;
        else {
            head(r - 25, 49, 0, 13, 6, hot ? GOLD : DIM);
            r -= 60;
        }
        int size = wide(t, S, hot) <= r - x ? S : LEAST;
        List<String> two = wrap(t, size, hot, r - x);
        if (hot && two.size() > 2) two = wrap(say(R.string.guide_last), size, hot, r - x);       // (no room for all that is missing: the guide says it)
        float step = two.size() > 1 ? 42 : high(size);
        for (int i = 0; i < two.size(); i++) text(two.get(i), x, 49 - high(size) / 2 + (i - (two.size() - 1) / 2f) * step, size, hot ? GOLD : INK, hot, -1, loose(r - x));
        touch(26, 3, w - 26, 95, marks ? () -> mark(false) : listener::onOpen);
        c.restore();
    }
}
