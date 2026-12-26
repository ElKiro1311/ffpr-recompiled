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

import java.text.NumberFormat;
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
    private static final int HOME = 0, WHERE = 1, BACK = 2, PLACE = 3, NUDGE = 4, GOALS = 5, SETTINGS = 6;
    private static final int XL = 0, M = 1, S = 2, LEAST = 3;
    private static final int[][] SIZE = { { 72, 48, 38, 38 }, { 84, 58, 48, 38 } }, HIGH = { { 84, 58, 48, 48 }, { 98, 70, 58, 48 } };
    private static final float SIDE = 46, BORDER = 3.78f, TITLE = 124, WELL = 190;
    private static final int INK = DeckView.INK, DIM = DeckView.DIM, GOLD = DeckView.GOLD, DARK = DeckView.BOTTOM,
            SOFT = Color.argb(33, 255, 255, 255), DEEP = Color.argb(128, 5, 8, 44), RIM = Color.argb(153, 160, 176, 224), ROAD = Color.rgb(214, 176, 92), NIGHT = Color.rgb(6, 9, 48);

    int level = HINTS;
    boolean large;

    private final Context context;
    private final Listener listener;
    private final TextPaint pen = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface plain = Typeface.create("sans-serif", Typeface.NORMAL), strong = Typeface.create("sans-serif", Typeface.BOLD);
    private final NumberFormat thousands;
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
        thousands = NumberFormat.getIntegerInstance(context.getResources().getConfiguration().getLocales().get(0));
        scroller = new OverScroller(context);
        line.setStyle(Paint.Style.STROKE);
        pen.setFontFeatureSettings("tnum");
    }

    // ---- what the player and the game say ----

    void show(Guide.Screen g) {
        boolean none = g.left == 0;
        if (g.area != area || none) marked = unmarked = false;
        if (page == WHERE && g.area != area) go(HOME);
        if (g.hint == null || now.hint == null || !g.hint.first.equals(now.hint.first)) told = false;
        area = g.area;
        now = g;
        if (!there(page)) go(HOME);
    }
    /** Whether there is something for that page to say. A touch can come just after what it was for has gone. */
    private boolean there(int page) {
        return page == NUDGE ? now.hint != null : page == WHERE ? now.left > 0 : page == BACK || page == PLACE ? !now.back.isEmpty() : page != GOALS || !now.goals.isEmpty();
    }
    /** How each place is drawn on the way back (GuideArt.place), by its area. */
    void looks(Map<Integer, Integer> byArea) { looks = byArea; }
    boolean ready() { return now.ready; }
    boolean strip() { return now.ready && (marks() || now.strip != null); }
    boolean marks() { return now.ready && !now.spots.isEmpty() && (marked || level == EVERYTHING && !unmarked); }
    private void mark(boolean on) {
        marked = on && now.left > 0;
        unmarked = !on;
        if (on) listener.onMap();
    }
    /** Whether it needs the whole page: when there is nothing to miss, a note under the map is enough. */
    boolean whole() { return page != HOME || now.left > 0; }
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
    void fling(float v) { scroller.fling(0, (int) scroll, 0, (int) (-v / s), 0, 0, 0, (int) most); }

    // ---- the parts that every page uses ----

    private void open(Canvas canvas, float left, float top, float width, float high, float scale) {
        c = canvas;
        s = scale;
        ox = left;
        oy = top;
        w = width / s;
        h = high / s;
        foot = h - 117;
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
    private String say(int id, Object... with) { return context.getString(id, with); }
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
    /** lit: what is wanted most, or what is chosen; ticked: a choice. */
    private void button(String t, float l, float y, float r, boolean lit, boolean choice, Runnable act) {
        plate(l, y, r, y + 100, lit ? GOLD : SOFT);
        float tick = choice && lit ? 60 : 0, is = Math.min(wide(t, M, lit), r - l - 24 - tick), x = (l + r - is - tick) / 2;
        if (tick > 0) art(GuideArt.TICK, 4, x, y + 34);
        text(t, x + tick, y + 50 - high(M) / 2, M, lit ? DARK : choice ? INK : GOLD, lit, -1, r - l - 24 - tick);
        touch(l, y, r, y + 100, act);
    }
    /** What can be asked for, and under it what the answer gives away. Its right side is at r; returns the left one. */
    private float ask(int label, int help, float r, float y, boolean lit, Runnable act) {
        String t = say(label), u = say(help);
        float is = Math.max(large ? 560 : 440, Math.max(wide(t, M, lit) + 60, wide(u, S, false)));
        button(t, r - is, y, r, lit, false, act);
        text(u, r - is / 2, y + 106, S, lit ? INK : DIM, false, 0, is);
        return r - is;
    }
    private void title(String t, int to) {
        head(69, 72, 180, 13, 6, INK);
        float is = text(t, 104, 72 - high(XL) / 2, XL, INK, true, -1, w - 104 - SIDE);
        touch(SIDE, 24, 104 + is, 120, () -> go(to));
    }

    // ---- what is left in this place: its chests ----

    private String leftHere() { return many(R.plurals.guide_left_here, now.left); }
    private String found() { return say(R.string.guide_found, now.found, now.all); }

    /** Chests side by side, in more rows when they are many: {squares per square, chests in a row}. */
    private static int[] grid(int n, float width, float high, int k, float air) {
        for (; k > 1; k--) {
            int fit = Math.max(1, (int) ((width + air * k) / ((16 + air) * k))), rows = (n + fit - 1) / fit;
            if (rows * 13 * k + (rows - 1) * air * k <= high) return new int[] { k, (n + rows - 1) / Math.max(1, rows) };
        }
        return new int[] { 1, n };
    }
    private static float deep(int n, int[] g, float air) {
        int rows = (n + g[1] - 1) / Math.max(1, g[1]);
        return (rows * 13 + (rows - 1) * air) * g[0];
    }
    private void things(int found, int left, float x, float y, int[] g, float air) {
        for (int i = 0; i < found + left; i++) art(i < found ? GuideArt.OPENED : GuideArt.CHEST, g[0], x + i % g[1] * (16 + air) * g[0], y + i / g[1] * (13 + air) * g[0]);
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
        case GOALS: goals(); break;
        case SETTINGS: settings(); break;
        default: calm();
        }
        c.restore();
    }

    /** The foot of the page, always the same: the nudge, and the ways to the other pages. */
    private void foot(boolean up) {
        float y = foot + 3, r = w - SIDE;
        rule(SIDE, foot, r - SIDE);
        if (now.hint == null) { ways(SIDE, r, y, 110, 20); return; }
        stuck(SIDE, y, 110, ways(r - waysWide(), r, y, 110, 20) - 20, up);
    }
    /** The way to the nudge, from l to end at most: without the question when that is too long. */
    private void stuck(float l, float y, float high, float end, boolean up) {
        float mid = y + high / 2, from = l + 86, room = end - 54 - from;
        artAt(GuideArt.SIGN, 4, l + 32, mid, 1);
        String stuck = say(R.string.guide_stuck), what = say(up ? R.string.guide_nudge_close : R.string.guide_nudge);
        float first = up || stuck.isEmpty() ? 0 : wide(stuck + " ", M, false);
        if (first + wide(what, M, false) > room) first = 0;
        if (first > 0) text(stuck, from, mid - high(M) / 2, M, INK, false, -1, first);
        from += first + text(what, from + first, mid - high(M) / 2, M, up ? INK : GOLD, false, -1, room - first);
        head(from + 41, up ? mid + 6 : mid - 6, up ? -90 : 90, 13, 6, DIM);
        touch(l, y, from + 62, y + high, () -> go(up ? before : NUDGE));
    }
    private String[] ways() { return new String[] { now.back.isEmpty() ? null : say(R.string.guide_back), now.goals.isEmpty() ? null : say(R.string.guide_goals) }; }
    private float waysWide() {
        float all = 80;
        for (String t : ways()) if (t != null) all += wide(t, S, false) + 38 + 20;
        return all;
    }
    /** To the places passed, the goals and the settings: from l on, the settings always at r. Returns l. */
    private float ways(float l, float r, float y, float high, float gap) {
        float mid = y + high / 2, x = l;
        String[] names = ways();
        for (int i = 0; i < 2; i++) {
            if (names[i] == null) continue;
            float is = wide(names[i], S, false) + 38;
            int to = i == 0 ? BACK : GOALS;
            rim(x, mid - 40, x + is, mid + 40);
            text(names[i], x + 19, mid - high(S) / 2, S, INK, false, -1, is);
            touch(x, y, x + is, y + high, () -> go(to));
            x += is + gap;
        }
        rim(r - 80, mid - 40, r, mid + 40);
        artAt(GuideArt.GEAR, 4, r - 40, mid, 1);
        touch(r - 80, y, r, y + high, () -> go(SETTINGS));
        return l;
    }

    private int maps() {
        List<Integer> maps = new ArrayList<>();
        for (Guide.Spot i : now.spots) if (!maps.contains(i.map)) maps.add(i.map);
        return maps.size();
    }
    private String others() { return say(maps() > (now.here > 0 ? 2 : 1) ? R.string.guide_other_floors : R.string.guide_other_floor); }
    /** How many are on this floor and on others, said unasked when the player wants to know everything. */
    private List<String> floors() {
        List<String> to = new ArrayList<>();
        if (level != EVERYTHING || now.spots.isEmpty()) return to;
        to.add(say(R.string.guide_this_floor) + " " + (now.here > 0 ? many(R.plurals.guide_chests, now.here) : thousands.format(0)));
        if (now.elsewhere > 0) to.add(others() + " " + many(R.plurals.guide_chests, now.elsewhere));
        return to;
    }

    private void askWhere(float r, float y, boolean lit) {
        if (level == EVERYTHING && now.here > 0) ask(R.string.guide_mark, R.string.guide_mark_help, r, y, lit, () -> mark(true));
        else ask(R.string.guide_where, R.string.guide_where_help, r, y, lit, () -> go(WHERE));
    }

    private void calm() {
        float in = w - 2 * SIDE, t = foot - 36 - WELL, room = t - 196;
        text(say(R.string.guide_before), SIDE, 32, S, GOLD, true, -1, in);
        text(leftHere(), SIDE, 88, XL, INK, true, -1, in);
        int all = now.found + now.left;
        int[] g = grid(all, in, room - 50, 10, 1);
        things(now.found, now.left, SIDE, 196 + (room - deep(all, g, 1)) / 2, g, 1);
        plate(SIDE, t, w - SIDE, t + WELL, DEEP);
        if (level > COUNTS) askWhere(w - SIDE - 34, t + 20, false);
        List<String> floors = floors();
        float is = in - 68 - (level > COUNTS ? large ? 580 : 460 : 0), y = t + (WELL - high(M) - floors.size() * high(S)) / 2;
        text(found(), SIDE + 34, y, M, INK, false, -1, is);
        for (int i = 0; i < floors.size(); i++) text(floors.get(i), SIDE + 34, y + high(M) + i * high(S), S, DIM, false, -1, is);
        foot(false);
    }

    private void where() {
        float in = w - 2 * SIDE, end = foot - 36, t = end - WELL;
        float x0 = 242, up = large ? 24 : 34;
        int maps = maps();
        head(69, 99, 180, 13, 6, INK);
        artAt(GuideArt.CHEST, 6, 157, 99, 1);
        text(say(R.string.guide_before), x0, up, S, GOLD, true, -1, w - SIDE - x0);
        text(maps > 1 ? say(R.string.guide_on_floors, many(R.plurals.guide_chests, now.left), maps) : leftHere(), x0, up + high(S), XL, INK, true, -1, w - SIDE - x0);
        touch(SIDE, 24, w - SIDE, 190, () -> go(HOME));
        rule(SIDE, 200, in);

        int rows = now.elsewhere > 0 ? 2 : 1;
        float mid = 203 + (t - 203) / 2, x = SIDE + 206;
        for (int i = 0; i < rows; i++) {
            String name = i == 0 ? say(R.string.guide_this_floor) : others();
            int n = i == 0 ? now.here : now.elsewhere, shown = n > 6 ? 1 : n;
            int[] g = grid(shown, 206, 86, 6, 2.33f);
            float y = mid + (i - (rows - 1) / 2f) * 114;
            things(0, shown, x - Math.min(shown, g[1]) * 18.33f * g[0] + 2.33f * g[0], y - deep(shown, g, 2.33f) / 2, g, 2.33f);
            if (n == 0) artAt(GuideArt.OPENED, 6, x - 48, y, 1);
            float is = text(name + " ", x + 36, y - high(M) / 2, M, INK, false, -1, w - SIDE - x);
            text(n == 0 ? say(R.string.guide_none) : many(R.plurals.guide_chests, n), x + 36 + is, y - high(M) / 2, M, n == 0 ? DIM : INK, true, -1, w - SIDE - x - 36 - is);
        }

        plate(SIDE, t, w - SIDE, end, DEEP);
        float r = w - SIDE - 34;
        if (now.here > 0) r = ask(R.string.guide_mark, R.string.guide_mark_help, r, t + 20, true, () -> mark(true)) - 30;
        art(GuideArt.PIN, 6, SIDE + 34, t + (WELL - 90) / 2);
        x = SIDE + 34 + 100;
        String what = now.here > 0 ? found() : say(R.string.guide_mark_far);
        int size = fit(what, M, false, r - x, WELL - 40);
        block(what, x, t + (WELL - tall(what, size, false, r - x)) / 2, size, INK, false, -1, r - x);
        foot(false);
    }

    private void nudge() {
        String left = now.left > 0 ? leftHere() : say(R.string.guide_clear), art = now.left > 0 ? GuideArt.CHEST : GuideArt.CHECK;
        artAt(art, 3, SIDE + GuideArt.width(art) * 1.5f, 64, 1);
        text(left, SIDE + GuideArt.width(art) * 3 + 18, 64 - high(S) / 2, S, INK, false, -1, w);
        float top = 116, end = foot - 32, side = SIDE + 34, in = w - 2 * side, cut = foot - 268;
        plate(SIDE, top, w - SIDE, end, DEEP);
        text(say(R.string.guide_step, 1), side, top + 30, S, GOLD, true, -1, in);
        float t = top + 38 + high(S);
        int size = fit(now.hint.first, XL, true, in, cut - 16 - t), as = M;
        if (told) {                                         // (the answer takes what the first step leaves, and both get smaller together)
            float need;
            while ((need = 35 + high(S) + tall(now.hint.answer, as, true, in - 102)) > end - t - 16 - tall(now.hint.first, size, true, in) && as < LEAST) if (size < as) size++; else as++;
            cut = Math.min(cut, end - need);
        }
        block(now.hint.first, side, t, size, INK, true, -1, in);
        rule(side, cut, in);
        artAt(GuideArt.PIN, 6, side + 36, (cut + 3 + end) / 2, 1);
        float r = told ? w - side : ask(R.string.guide_tell, R.string.guide_tell_help, w - side, cut + 34 + 8, false, () -> told = true) - 20;
        float x = side + 102;
        String what = told ? now.hint.answer : say(R.string.guide_answer);
        if (!told) as = fit(what, M, false, r - x, 220 - high(S));
        float is = high(S) + tall(what, as, told, r - x);
        t = cut + 3 + (end - cut - 3 - is) / 2;
        text(say(R.string.guide_step, 2), x, t, S, GOLD, true, -1, r - x);
        block(what, x, t + high(S), as, INK, told, -1, r - x);
        foot(true);
    }

    /** How high the note under the map is. */
    float noteHigh() { return (now.hint == null ? 198 : 294) + 2 * BORDER; }
    /** The note under the map when nothing can be missed here. */
    void note(Canvas canvas, RectF in, float scale) {
        float b = BORDER * scale;
        open(canvas, in.left + b, in.top + b, in.width() - 2 * b, in.height() - 2 * b, scale);
        artAt(GuideArt.CHECK, 4, 52, 46, 1);
        String clear = say(R.string.guide_clear), later = now.later > 0 ? many(R.plurals.guide_later, now.later) : null;
        float is = wide(clear, M, false) + 30;
        if (later == null || is + wide(later, S, false) <= w - 126) {
            text(clear, 100, 46 - high(M) / 2, M, INK, false, -1, w - 126);
            if (later != null) text(later, w - 26, 46 - high(S) / 2, S, DIM, false, 1, w - 126 - is);
        } else {                                            // (no room for both: this one says more)
            int size = fit(later, M, false, w - 126, high(M));
            List<String> two = wrap(later, size, false, w - 126);
            for (int i = 0; i < two.size(); i++) text(two.get(i), 100, 46 - high(size) / 2 + (i - (two.size() - 1) / 2f) * 42, size, INK, false, -1, loose(w - 126));
        }
        rule(26, 92, w - 52);
        float r = w - 26, all = waysWide(), y = 95;
        if (now.hint != null) {                             // (being stuck has nothing to do with the chests)
            stuck(20, y, 93, r, false);
            rule(26, y + 93, w - 52);
            y += 96;
        }
        int n = 0;
        for (String t : ways()) if (t != null) n++;
        ways(26, r, y, 103, 20 + (r - 26 - all) / Math.max(1, n));
        c.restore();
    }

    // ---- the way back ----

    /** Where each place is: the first one alone at the foot, by the sea, and above it three (two on a narrow screen) in each row, to one side and back, as a road goes. */
    private int row(int i) { return i == 0 ? 0 : 1 + (i - 1) / columns; }
    private int column(int i) { return i == 0 ? 0 : row(i) % 2 == 1 ? (i - 1) % columns : columns - 1 - (i - 1) % columns; }

    private final List<RectF> taken = new ArrayList<>();
    private int nameSize, columns = 3;

    private void back() {
        List<Guide.Place> l = now.back;
        columns = w < 1150 ? 2 : 3;
        int n = l.size(), rows = n == 0 ? 0 : row(n - 1);
        float[] at = { 203, columns < 3 ? w - 213 : 595 * w / 1211, w - 213 }, widest = { 352, 380, 356 };
        float tallest = 0;
        float[] roomy = new float[n];
        for (int i = 0; i < n; i++) roomy[i] = i == 0 ? 396 : widest[column(i)];
        nameSize = M;                                       // all the names alike
        for (int i = 0; i < n; i++) if (wide(l.get(i).name, M, true) > labelRoom(l.get(i), roomy[i])) nameSize = S;
        for (int i = 0; i < n; i++) tallest = Math.max(tallest, labelHigh(l.get(i), roomy[i]));
        float pitch = Math.max(342, tallest + 170), low = Math.max(167, n == 0 ? 0 : labelHigh(l.get(0), 396) + 14), top0 = 304 - Math.max(0, Math.min(24, 304 + pitch * Math.max(1, rows) + low - h)), end = top0 + pitch * Math.max(1, rows);
        most = Math.max(0, end + low - h);
        if (seek) {
            for (int i = 0; i < n; i++) if (l.get(i).here) scroll = top0 + (rows - row(i)) * pitch - h / 2;
            seek = false;
        }
        scroll = Math.max(0, Math.min(most, scroll));
        float base = most > 0 ? end - scroll : h - low;     // of the lowest name

        c.save();
        c.clipRect(0, TITLE, w, h);
        clip = TITLE;
        taken.clear();
        float[] x = new float[n], y = new float[n], tops = new float[n], wides = new float[n];
        for (int i = 0; i < n; i++) {
            Guide.Place p = l.get(i);
            int in = column(i);
            float top = base - row(i) * pitch + (in > 0 ? 62 : 0), high = labelHigh(p, roomy[i]);
            String art = GuideArt.place(look(p));
            wides[i] = labelWide(p, roomy[i]);
            x[i] = Math.max(40 + wides[i] / 2, Math.min(w - 40 - wides[i] / 2, at[in]));
            tops[i] = top;
            float a = GuideArt.width(art) * 3, b = GuideArt.height(art) * 6;
            y[i] = top - 6 - b / 2;
            taken.add(new RectF(x[i] - a, top - 6 - b, x[i] + a, top));
            taken.add(new RectF(x[i] - wides[i] / 2, top, x[i] + wides[i] / 2, top + high));
        }
        sea(base);
        for (int r = 0; r <= Math.max(1, rows); r++) land(base - r * pitch, r % 2 == 1);
        for (int i = 1; i < n; i++) road(x[i - 1], y[i - 1], x[i], y[i], row(i) == row(i - 1));
        for (int i = 0; i < n; i++) {
            if (tops[i] > h + 150 || tops[i] + tallest < TITLE) continue;
            artAt(GuideArt.place(look(l.get(i))), 6, x[i], y[i], 1);
            label(l.get(i), x[i], tops[i], wides[i], roomy[i]);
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
    /** What stands under the name of a place: where the party is, or its chests; null: nothing. */
    private String under(Guide.Place p) { return p.here ? say(R.string.guide_you) : p.all > 0 ? say(R.string.guide_of, p.found, p.all) : null; }
    private boolean opens(Guide.Place p) { return p.all > 0; }
    private float labelRoom(Guide.Place p, float widest) { return widest - 38 - (opens(p) ? 32 : 0); }
    private int labelSize(Guide.Place p, float widest) { return nameSize == M ? M : fit(p.name, S, true, labelRoom(p, widest), 2 * high(S)); }
    private float labelHigh(Guide.Place p, float widest) {
        return 16 + tall(p.name, labelSize(p, widest), true, labelRoom(p, widest)) + (under(p) != null ? high(S) : 0);
    }
    private float labelWide(Guide.Place p, float widest) {
        float is = 0;
        for (String t : wrap(p.name, labelSize(p, widest), true, labelRoom(p, widest))) is = Math.max(is, wide(t, labelSize(p, widest), true));
        is += opens(p) ? 32 : 0;
        if (under(p) != null) is = Math.max(is, wide(under(p), S, false) + (p.here ? 51 : 60));
        return Math.min(widest, is + 38);
    }
    private void label(Guide.Place p, float x, float y, float is, float widest) {
        float l = x - is / 2, r = x + is / 2, t = y + 7, in = is - 34;
        int size = labelSize(p, widest);
        rim(l, y, r, y + labelHigh(p, widest));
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
        String art = p.here ? GuideArt.HERE : GuideArt.OPENED, under = under(p);
        if (under == null) return;
        float side = GuideArt.width(art) * 3 + 12, all = side + Math.min(wide(under, S, false), in - side);
        artAt(art, 3, x - all / 2 + (side - 12) / 2, t + high(S) / 2, 1);
        text(under, x - all / 2 + side, t, S, p.here ? GOLD : DIM, false, -1, in - side);
    }
    /** Dots from one place to the next, but not under a picture or a name. */
    private void road(float ax, float ay, float bx, float by, boolean along) {
        if (Math.min(ay, by) > h + 100 || Math.max(ay, by) < TITLE - 100) return;
        float cx = along ? ax + (bx - ax) * 0.45f : ax + 40, cy = along ? ay - 32 : ay - 70, dx = along ? ax + (bx - ax) * 0.55f : bx - 40, dy = along ? by + 10 : by + 200, wx = ax, wy = ay, run = 13;
        for (int i = 1; i <= 600; i++) {
            float t = i / 600f, k = 1 - t, x = k * k * k * ax + 3 * k * k * t * cx + 3 * k * t * t * dx + t * t * t * bx, y = k * k * k * ay + 3 * k * k * t * cy + 3 * k * t * t * dy + t * t * t * by;
            run += Math.hypot(x - wx, y - wy);
            wx = x;
            wy = y;
            if (run < 26) continue;
            run = 0;
            if (!free(x - 12, y - 12, x + 12, y + 12, 10)) continue;
            float px = Math.round(x / 4) * 4, py = Math.round(y / 4) * 4;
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
        if (y + b > TITLE && y - b < h && free(x - a, y - b, x + a, y + b, 0)) artAt(art, k, x, y, strength);
    }
    /** The sea at the foot of the way. */
    private void sea(float y) {
        float end = Math.max(y + 170, h);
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
        String art = GuideArt.place(look(p));
        artAt(art, 10, 196, 286, 1);
        float x = 426, in = w - SIDE - x, y;
        int[] g = grid(p.all, in, 176, 6, 2.6f);
        y = 168 + deep(p.all, g, 2.6f) + 20;
        things(p.found, p.all - p.found, x, 168, g, 2.6f);
        float is = text(say(R.string.guide_of_chests, p.found, p.all), x, y, M, INK, true, -1, in);
        if (p.here) {
            artAt(GuideArt.HERE, 3, x + is + 60, y + high(M) / 2, 1);
            text(say(R.string.guide_you), x + is + 91, y + high(M) / 2 - high(S) / 2, S, GOLD, false, -1, in - is - 91);
        }

        float t = h - 343, high = 290, from = SIDE + 44, side = from + 160 + 44;
        int left = p.all - p.found - p.later;
        plate(SIDE, t, w - SIDE, t + high, DEEP);
        artAt(left + p.later > 0 ? GuideArt.CHEST : GuideArt.CHECK, 10, from + 80, t + high / 2, 1);
        in = w - SIDE - 40 - side;
        String head = left > 0 ? many(R.plurals.guide_can_open, left) : p.later > 0 ? many(p.here ? R.plurals.guide_later : R.plurals.guide_later_there, p.later) : say(R.string.guide_all_found), under = left > 0 ? say(R.string.guide_can_open_sub) : null;
        float more = under == null ? 0 : 6 + tall(under, S, false, in);
        int size = fit(head, M, true, in, high - 32 - more);
        float at = t + (high - more - tall(head, size, true, in)) / 2;
        at += block(head, side, at, size, INK, true, -1, in);
        if (under != null) block(under, side, at + 6, S, INK, false, -1, in);
    }

    // ---- the goals and the settings ----

    private void goals() {
        float in = w - 2 * SIDE, end = 144;
        List<Guide.Goal> own = new ArrayList<>(), story = new ArrayList<>();
        for (Guide.Goal g : now.goals) (g.story ? story : own).add(g);
        for (Guide.Goal g : own) end += goal(g, 0, false);
        float each = high(M) + high(S) + 22, bottom = end + (story.isEmpty() ? 0 : (story.size() + 1) / 2 * each + 74);
        most = Math.max(0, bottom - h);
        scroll = Math.max(0, Math.min(most, scroll));
        c.save();
        c.clipRect(0, TITLE, w, h);
        float y = 144 - scroll;
        for (Guide.Goal g : own) y += goal(g, y, true);
        if (!story.isEmpty()) {
            if (!own.isEmpty()) rule(SIDE, y + 2, in);
            y += 40;
            for (int i = 0; i < story.size(); i++) {
                Guide.Goal g = story.get(i);
                float x = SIDE + i % 2 * in / 2, t = y + i / 2 * each, tx = x + 101, all = high(M) + high(S);
                artAt(g.earned ? GuideArt.MEDAL : GuideArt.HIDDEN, 5, x + 37, t + all / 2, 1);
                text(g.text, tx, t, M, g.earned ? INK : DIM, false, -1, in / 2 - 121);
                text(say(g.earned ? R.string.guide_earned : R.string.guide_not_yet), tx, t + high(M), S, g.earned ? GOLD : DIM, false, -1, in / 2 - 121);
            }
        }
        c.restore();
        thumb();
        if (scroll > 0) rule(SIDE, TITLE - 3, in);
        title(say(R.string.guide_goals), HOME);
    }
    /** One that is not of the story, its text on two lines when it is long. Returns its height. */
    private float goal(Guide.Goal g, float y, boolean draw) {
        boolean counts = g.goal > 0 || g.kind == Guide.CHESTS || g.kind == Guide.BESTIARY;
        String of = g.earned ? say(R.string.guide_earned) : !counts ? say(R.string.guide_not_yet)
                : g.goal > 0 && level == EVERYTHING ? say(g.kind == Guide.HERE ? R.string.guide_goal_of_app : R.string.guide_goal_of, thousands.format(g.goal))
                : say(g.kind == Guide.CHESTS ? R.string.guide_goal_found : g.kind == Guide.BESTIARY ? R.string.guide_goal_filled : g.kind == Guide.LEVEL ? R.string.guide_goal_now : g.kind == Guide.HERE ? R.string.guide_goal_app : R.string.guide_so_far);
        String n = g.earned || !counts ? null : thousands.format(g.now), art = g.earned ? GuideArt.CHECK : g.kind == Guide.CHESTS ? GuideArt.CHEST : g.kind == Guide.BESTIARY ? GuideArt.FOE : null;
        float in = w - 2 * SIDE, right = wide(of, S, false) + (n == null ? 0 : 10 + wide(n, M, true)), side = art == null ? 0 : GuideArt.width(art) * 3, room = in - right - (art == null ? 0 : 18 + side) - 24;
        int size = fit(g.text, M, false, room, high(M));
        if (size == LEAST) size = S;
        List<String> t = wrap(g.text, size, false, room);
        float tall = Math.max(high(M), t.size() * high(size)), mid = y + tall / 2;
        if (draw) {
            float is = text(of, w - SIDE, mid - high(S) / 2 + (n == null ? 0 : 3), S, g.earned ? GOLD : DIM, false, 1, in);
            if (n != null) text(n, w - SIDE - is - 10, mid - high(M) / 2, M, GOLD, true, 1, in);
            if (art != null) artAt(art, 3, w - SIDE - right - 18 - side / 2, mid, 1);
            for (int i = 0; i < t.size(); i++) text(t.get(i), SIDE, mid + (i - t.size() / 2f) * high(size), size, INK, false, -1, loose(room));
            if (g.goal > 0) trail(y + 12 + tall, g.earned ? 1 : (float) g.now / g.goal);
        }
        return tall - high(M) + (g.goal > 0 ? 132 : 98) + (large ? 14 : 0);
    }
    /** How far a goal is: a dotted way with a flag on it. */
    private void trail(float y, float part) {
        int n = (int) ((w - 2 * SIDE + 10) / 22), on = Math.min(n - 1, Math.round(n * Math.min(1, part)));
        for (int i = 0; i < n; i++) {
            float x = SIDE + i * 22, is = i < on ? 11 : 9;
            fill.setColor(i < on ? ROAD : Color.argb(107, 160, 176, 224));
            if (i != on) c.drawRect(x, y, x + is, y + is, fill);
        }
        art(GuideArt.FLAG, 2, SIDE + on * 22 - 4, y - 16);
    }

    private void settings() {
        title(say(R.string.guide_settings), HOME);
        float in = w - 2 * SIDE, one = (in - 50) / 3;
        text(say(R.string.guide_how_much), SIDE, 122, M, INK, false, -1, in);
        int[] names = { R.string.guide_counts, R.string.guide_hints, R.string.guide_everything }, helps = { R.string.guide_counts_help, R.string.guide_hints_help, R.string.guide_everything_help };
        for (int i = 0; i < 3; i++) {
            float l = SIDE + i * (one + 25), mid = l + one / 2;
            boolean on = i == level;
            int to = i;
            c.save();
            path.reset();
            fill.setColor(on ? GOLD : DEEP);
            c.drawRoundRect(l, 196, l + one, 532, 14, 14, fill);
            c.restore();
            if (i == COUNTS) artAt(GuideArt.CHEST, 6, mid, 274, 1);
            else if (i == HINTS) {
                artAt(GuideArt.CHEST, 6, mid - 56, 274, 1);
                artAt(GuideArt.QUESTION, 6, mid + 56, 274, 1);
            } else plan(mid - 100, 216);
            String name = say(names[i]);
            float tick = on ? 60 : 0, is = Math.min(one - 28 - tick, wide(name, M, true)), x = mid - (is + tick) / 2;
            if (on) art(GuideArt.TICK, 4, x, 342 + high(M) / 2 - 16);
            text(name, x + tick, 342, M, on ? DARK : INK, true, -1, one - 28 - tick);
            String help = say(helps[i]);
            float t = 348 + high(M);
            block(help, mid, t, fit(help, S, false, one - 28, 528 - t), on ? DARK : DIM, false, 0, one - 28);
            touch(l, 196, l + one, 532, () -> { level = to; unmarked = false; listener.onChoice(); });
        }
        choice(570, R.string.guide_text, R.string.guide_normal, R.string.guide_large, !large, () -> large = false, () -> large = true);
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
    /** The chests that are left on this map of the game, on its picture: zoom = screen for each pixel of the game; left, top = what is at the corner. */
    void marks(Canvas canvas, int map, float left, float top, float zoom, float scale) {
        open(canvas, 0, 0, 0, 0, scale);
        List<float[]> all = new ArrayList<>();
        float near = 1000;                                  // side by side they get smaller, so that each one is seen
        for (Guide.Spot p : now.spots) if (p.map == map) {
            float[] a = { (p.x - left) * zoom / scale, (p.y - top) * zoom / scale };
            for (float[] b : all) near = Math.min(near, Math.max(Math.abs(a[0] - b[0]), Math.abs(a[1] - b[1])));
            all.add(a);
        }
        float r = Math.max(15, Math.min(42, near / 2 - 14));
        for (float[] a : all) {
            artAt(GuideArt.CHEST, r > 36 ? 3 : r > 16.5f ? 2 : 1, a[0], a[1], 1);
            ring(a[0], a[1], r);
        }
        c.restore();
    }
    /** The line under the map: what is left, or what the marks show. */
    void strip(Canvas canvas, float left, float top, float width, float scale) {
        open(canvas, left, top, width, STRIP * scale, scale);
        float l = 26, r = w - 26, x = l;
        rule(l, 0, r - l);
        boolean marks = marks();
        String t = now.strip, no = say(R.string.guide_unmark);
        if (marks) {
            String there = now.elsewhere > 0 ? many(R.plurals.guide_elsewhere, now.elsewhere) : "";
            t = now.here == 0 ? there : say(R.string.guide_here, now.here) + (there.isEmpty() ? "" : ", " + there);
        }
        float k = marks ? 2 : 3;
        artAt(GuideArt.CHEST, k, x + 8 * k, 49, 1);
        x += 16 * k + (marks ? 12 : 20);
        if (marks) r -= text(no, r, 49 - high(LEAST) / 2, LEAST, GOLD, true, 1, r - l) + 16;
        else {
            head(r - 25, 49, 0, 13, 6, DIM);
            r -= 60;
        }
        int size = wide(t, S, false) <= r - x ? S : LEAST;
        List<String> two = wrap(t, size, false, r - x);
        float step = two.size() > 1 ? 42 : high(size);
        for (int i = 0; i < two.size(); i++) text(two.get(i), x, 49 - high(size) / 2 + (i - (two.size() - 1) / 2f) * step, size, INK, false, -1, loose(r - x));
        touch(26, 3, w - 26, 95, marks ? () -> mark(false) : listener::onOpen);
        c.restore();
    }
}
