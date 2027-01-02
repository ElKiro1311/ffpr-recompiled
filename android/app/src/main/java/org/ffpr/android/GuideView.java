package org.ffpr.android;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Picture;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Log;
import android.widget.OverScroller;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The guide on the second screen: draws what Guide says and answers the finger. It knows nothing of the games.
 * On its page four tiles stand at the left, always the same and in the same order, and beside them is what belongs to the chosen one.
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
    /** The pages: the first four are the tiles, each of the others belongs to one of them. */
    static final int BEFORE = 0, BEHIND = 1, GOALS = 2, STUCK = 3, PLACE = 4, LIST = 5, SETTINGS = 6, HOW = 7;
    private static final int[] TILE = { BEFORE, BEHIND, GOALS, STUCK, BEHIND, GOALS, STUCK, GOALS };
    /** What is asked of the owl. */
    private static final int NOTHING = 0, NUDGE = 1, ANSWER = 2;
    /** The sizes of the texts, and what they are in Large: the big line, a name, a number, a sentence, a small line. */
    private static final float BIG = 48, NAME = 44, NUMBER = 64, BODY = 38, SMALL = 34, LEAST = 34, UNDER_MAP = 38;
    private static final float BORDER = 3.78f, L = 20, ROUND = 11;
    /** Of the tiles: from the edge of their window, between two of them, and inside each. */
    private static final float INSET = 8, GAP = 10, IN = 24;
    private static final int INK = DeckView.INK, GOLD = DeckView.GOLD, CORAL = Color.rgb(255, 138, 122), BOARD = Color.rgb(165, 98, 46), UNDER = Color.rgb(110, 59, 28);
    private final int DIM = own(0xacbae6), PALE = own(0xc6d0f2), DARK = DeckView.BOTTOM, DEEP = Color.argb(128, 5, 8, 44), OPEN = own(0x687bce), WAY = own(0x4a5fbc), RULE = own(0x34469c), KEY = own(0x3c488e), OPENS = own(0x7489d8), EDGE = own(0xdce3fa);
    private final int PRESSED = Color.argb(70, 8, 12, 64);
    private final int BOX = Color.argb(225, 8, 12, 64);
    private static int own(int rgb) { return 0xff000000 | rgb; }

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
    /** What is said as soon as the drawings have shown what was found; null: nothing waits. */
    private Guide.Screen next;
    private final GuideMoves moves = new GuideMoves(plain, strong);
    private final GuideFilm film = new GuideFilm();
    /** What the guide said before what moves now; null: nothing moves. */
    private Guide.Screen was;
    private int askedBefore, life;             // life: 1 while the sleeping owl has breathed in, or a flame stands the other way
    private long still;                               // since when nothing has moved on the page
    private boolean paged, hides;                     // paged: the page was drawn last, and not the line under the map; hides: what was taken lay hidden
    /** Those of the lines that are done which were done just now; and in which order the rows of the first page stand. */
    private final Set<String> justDone = new HashSet<>();
    private final List<String> order = new ArrayList<>();
    /** The goal that was reached while its page was open, which of its steps that was, the goals as they were, and those with a row of their own. */
    private String just;
    private String goal;                             // the achievement whose way is told
    private boolean how;                             // and all of it, not only the nudge
    private int rare = Integer.MIN_VALUE;            // the place of which it is said how many come seldom
    private String full;                              // the line of which the whole sentence is shown
    private boolean opens;                            // it was opened just now: the list rolls so far that all of it can be read
    private String shut;                              // the only line of the page, when the player has closed it
    private int justStep;
    private List<Guide.Goal> goalsBefore;
    private final List<String> inRows = new ArrayList<>();
    private float stood;                              // how high the picture of the gate was when nothing moved
    /** The page that was there before the finger chose another tile, and where and how large the page was drawn last. */
    private final Picture left = new Picture();
    private final RectF sheetAt = new RectF();
    private float sheetScale;
    private Map<Integer, Integer> looks = new HashMap<>();
    private int page = BEFORE, asked = NOTHING, opened, area = -1;
    /** Another number as soon as it can look another way. */
    int changed;
    /** marked: the player wants the marks on the map; unmarked: does not, although they show unasked; where: wants to know on which floor; whole: all places, also those with nothing left. */
    private boolean marked, unmarked, where, whole, lost;
    /** What opened up and the player knows of by now, by the flags of it; and the warnings that were just done, as they were. */
    private final Set<Integer> known = new HashSet<>();
    private final List<Guide.Line> finished = new ArrayList<>();
    private final Set<String> asks = new HashSet<>();  // the lines of now, by their ids
    private float scroll, most, passed;               // passed: where the list was when a place of it was opened
    /** Where the rows of a page begin when it rolls: it comes to rest there. */
    private final List<Float> stops = new ArrayList<>();
    private float pitch = 1;                          // from one row of places to the next

    private Canvas c;
    private float s = 1, ox, oy, w, h, clip, clipEnd;            // of the window that is being drawn: its scale, its corner on the screen, its size

    GuideView(Context context, Listener l) {
        this.context = context;
        listener = l;
        thousands = NumberFormat.getIntegerInstance(context.getResources().getConfiguration().getLocales().get(0));
        scroller = new OverScroller(context);
        line.setStyle(Paint.Style.STROKE);
        pen.setFontFeatureSettings("tnum");
    }

    // ---- what the player and the game say ----

    /** seen: it is before the player's eyes at this moment. Only then what was found there moves; anywhere else it is simply so. */
    void show(Guide.Screen g, boolean seen) {
        if (next != null && moves.marking() && g.ready && g.load == next.load && g.area == next.area) { next = g; return; }      // (one more thing while the first ones move)
        int what = seen && paged ? moving(now, g) : GuideFilm.NONE;
        if (what == GuideFilm.NONE && film.on() && g.ready && g.load == now.load) { take(g); return; }                            // (nothing that moves: what is on goes on)
        finish();
        if (seen && !paged && moves.begin(now, g)) {
            next = g;
            changed++;
            return;
        }
        Guide.Screen before = now;
        boolean counts = g.ready && seen && paged;      // (when the guide goes because its page is at fault, nothing is counted on that page once more)
        int fresh = counts ? fresh() : 0;
        take(g);
        if (what == GuideFilm.NONE) {
            if (counts && film.may() && before.load == g.load && fresh() > fresh) film.begin(GuideFilm.NEW, 0);
            return;
        }
        was = before;
        hides = g.found == before.found;
        justDone.clear();
        for (Guide.Line l : done(before, g)) justDone.add(l.id);
        if (page == GOALS) reach(before, g);
        film.begin(what, 0);
    }
    /** What moves between these two. If that cannot be told, nothing of the page moves from here on; what the guide says is there all the same. */
    private int moving(Guide.Screen a, Guide.Screen b) {
        try { return film(a, b); } catch (RuntimeException e) { off(e); return GuideFilm.NONE; }
    }
    private void off(RuntimeException e) {
        Log.w(Deck.TAG, "the movements of the guide's page are off, they cannot be drawn: " + e);
        film.off();
        was = null;
        changed++;
    }
    /** The warnings that went because all of them was had. */
    private static List<Guide.Line> done(Guide.Screen a, Guide.Screen b) {
        List<Guide.Line> to = new ArrayList<>();
        for (Guide.Line l : a.lines) if (l.id != null && b.done.contains(l.id) && !has(b.lines, l.id)) to.add(l);
        return to;
    }
    /** What moves between these two: what gets lost first of all, then what belongs to the page that is open, then the weightiest. */
    private int film(Guide.Screen a, Guide.Screen b) {
        if (!film.may() || !a.ready || !b.ready || a.load != b.load) return GuideFilm.NONE;
        if (b.last && !a.last) return GuideFilm.DOWN;
        boolean place = a.area == b.area && a.all == b.all && a.hiddenAll == b.hiddenAll;
        int found = place ? b.found + b.hiddenFound - a.found - a.hiddenFound : 0;
        int line = done(a, b).isEmpty() ? GuideFilm.NONE : a.last && !b.last ? GuideFilm.UP : GuideFilm.DONE, goal = reached(a, b);
        int chest = found <= 0 ? GuideFilm.NONE : b.found == b.all && b.hiddenFound == b.hiddenAll ? GuideFilm.LAST : GuideFilm.CHEST;
        int first = page == BEFORE ? line : TILE[page] == BEHIND ? chest : GuideFilm.NONE;
        return first != GuideFilm.NONE ? first : goal != GuideFilm.NONE ? goal : chest != GuideFilm.NONE ? chest : line;
    }
    private static Guide.Goal goal(List<Guide.Goal> in, String name) {
        for (Guide.Goal g : in) if (name.equals(g.name)) return g;
        return null;
    }
    private static int story(Guide.Screen s) {
        int n = 0;
        for (Guide.Goal g : s.goals) if (g.story && g.earned) n++;
        return n;
    }
    /** The step of this goal that was reached between the two; -1: none. */
    private static int step(Guide.Goal a, Guide.Goal b) {
        if (a == null || b == null || a.steps.size() != b.steps.size()) return -1;
        for (int i = 0; i < b.steps.size(); i++) if (b.steps.get(i)[1] != 0 && a.steps.get(i)[1] == 0) return i;
        return -1;
    }
    private int reached(Guide.Screen a, Guide.Screen b) {
        for (Guide.Goal g : b.goals) if (g.name != null && step(goal(a.goals, g.name), g) >= 0) return inRows.contains(g.name) ? GuideFilm.GOAL : GuideFilm.COIN;
        return story(b) > story(a) && story(a) > 0 ? GuideFilm.COIN : GuideFilm.NONE;
    }
    /** The page of the goals keeps what was reached just now where it is, until it is opened again. */
    private void reach(Guide.Screen a, Guide.Screen b) {
        if (reached(a, b) == GuideFilm.NONE) return;
        just = null;
        goalsBefore = a.goals;
        for (Guide.Goal g : b.goals) if (just == null && g.name != null && step(goal(a.goals, g.name), g) >= 0) { just = g.name; justStep = step(goal(a.goals, g.name), g); }
    }

    /** Before each drawing. Returns whether something moves. */
    boolean moves() {
        if (film.turn()) {
            changed++;
            if (!film.on()) was = null;
            still = Motion.now();
        }
        int alive = alive() == 0 || film.on() || !film.may() ? 0 : (int) ((Motion.now() - still) / alive()) & 1;
        if (alive != life) { life = alive; changed++; }
        return marks(moves.moving()) || film.on();
    }
    private boolean marks(boolean moving) {
        if (!moving) return false;
        if (moves.marking() && moves.marked()) {
            moves.turn();
            Guide.Screen g = next;
            next = null;
            take(g);
        }
        if (!moves.marking() && moves.over()) {
            moves.stop();
            changed++;
        }
        return moves.moving();
    }
    /** How long each picture of what lives on this page is on; 0: nothing does. */
    private int alive() { return !paged || !now.ready ? 0 : page == STUCK && asked == NOTHING ? GuideFilm.BREATH : page == BEFORE && now.last ? GuideFilm.FLAME : 0; }
    /** In how many thousandths of a second it is to be drawn again although nothing happens; 0: not at all. */
    int wakes() { return alive() == 0 || film.on() || !film.may() ? 0 : alive() - (int) ((Motion.now() - still) % alive()); }
    /** Whether an answer was told, and whether the owl is awake. */
    boolean told() { return page == HOW ? how : asked == ANSWER; }
    boolean nudges() { return page == HOW || asked != NOTHING; }
    /** The tile whose page is open. */
    int tile() { return TILE[page]; }

    /** What moves is where it belongs. */
    void finish() {
        if (film.on()) {
            film.end();
            was = null;
            still = Motion.now();
            changed++;
        }
        if (!moves.moving()) return;
        moves.stop();
        settled();
    }
    /** What moves cannot be drawn: it is where it belongs from here on. false: nothing moves, and the fault is not of a movement. */
    boolean still(RuntimeException e) {
        if (film.on()) {
            off(e);
            return true;
        }
        if (!moves.moving()) return false;
        moves.off(e);
        settled();
        return true;
    }
    private void settled() {
        changed++;
        Guide.Screen g = next;
        next = null;
        if (g != null) take(g);
    }
    /** What moves on the page, over it. */
    void move(Canvas canvas) { moves.draw(canvas); }
    void moved(Canvas canvas) { moves.drawBefore(canvas); }
    /** How far the page has come over the one before. */
    float come() { return moves.come(); }
    float edge(RectF in) { return moves.edge(in.top, in.bottom); }

    private void take(Guide.Screen g) {
        changed++;
        boolean place = g.area != area || g.load != now.load, other = g.load != now.load;
        Set<String> had = listed();
        if (g.left + g.hiddenLeft == 0 || place) marked = unmarked = where = false;
        if (place) { finished.clear(); order.clear(); }
        if (paged && page == BEFORE && g.load == now.load) try { finished.addAll(done(now, g)); } catch (RuntimeException e) { if (film.may()) off(e); }
        if (g.load != now.load) known.clear();
        if (g.hint == null || now.hint == null || !g.hint.answer.equals(now.hint.answer)) {
            if (asked != NOTHING && film.on() && was == null) film.end();
            asked = NOTHING;
        }
        boolean hot = g.last && !now.last;                  // (the only thing that turns the page by itself)
        area = g.area;
        now = g;
        asks.clear();
        for (Guide.Line l : g.lines) asks.add(l.id);
        if (place) passed = 0;
        if (other || place && page == BEHIND || page == BEFORE && (place || !listed().equals(had))) top();
        if (hot || !there(page)) go(hot ? BEFORE : TILE[page]);
    }
    /** A list that is another one begins at its top, where the most urgent is. */
    private void top() {
        scroll = 0;
        scroller.forceFinished(true);
    }
    /** What the page of now is about, with what was ticked off on it and still stands there. */
    private Set<String> listed() {
        Set<String> to = new HashSet<>(asks);
        for (Guide.Line l : finished) to.add(l.id);
        return to;
    }
    private static boolean has(List<Guide.Line> l, String id) {
        for (Guide.Line i : l) if (id.equals(i.id)) return true;
        return false;
    }
    /** Whether there is something for that page to say. A touch can come just after what it was for has gone. */
    private boolean there(int page) { return page == PLACE ? place(opened) != null : page != LIST || !now.goals.isEmpty(); }
    private Guide.Place place(int area) { return placeOf(now, area); }
    private static Guide.Place placeOf(Guide.Screen in, int area) {
        for (Guide.Place p : in.back) if (p.area == area) return p;
        return null;
    }
    /** How each place is drawn (GuideArt.place), by its area. */
    void looks(Map<Integer, Integer> byArea) { looks = byArea; changed++; }
    boolean ready() { return now.ready; }
    boolean last() { return now.ready && now.last; }
    /** Whether the page about it is open: its window stands out. */
    boolean loud() { return page == BEFORE && (last() && film.at(GuideFilm.DOWN) >= 0 || film.at(GuideFilm.UP) < 2); }
    boolean strip() { return now.ready && (marks() || now.strip != null); }
    boolean marks() { return now.ready && (now.left > 0 && !now.spots.isEmpty() || now.hiddenLeft > 0 && !now.hiddenSpots.isEmpty()) && (marked || level == EVERYTHING && !unmarked); }
    private void mark(boolean on) {
        marked = on && now.left + now.hiddenLeft > 0;
        unmarked = !on;
        if (on) listener.onMap();
    }
    /** The guide comes to the front, with the page that is worth the most at this moment: what gets lost, what has opened up, what is left behind, how far the goals are. */
    void home() {
        boolean here = now.all + now.hiddenAll > 0;
        go(now.last ? BEFORE : fresh() > 0 || behind(false) > 0 ? BEHIND : here || now.goals.isEmpty() ? BEFORE : GOALS);
        finished.clear();
        order.clear();
        if (fresh() > 0 && film.may()) film.begin(GuideFilm.NEW, 200);
    }

    private void go(int to) {
        finish();
        changed++;
        if (!there(to)) to = TILE[to];
        if (TILE[page] == BEHIND && TILE[to] != BEHIND) {   // (what is new is known when that page is left)
            for (Guide.Place p : now.back) known.addAll(p.fresh);
            whole = false;
        }
        if (page == BEFORE && to != BEFORE) { finished.clear(); order.clear(); }
        just = full = shut = null;
        goalsBefore = null;
        still = Motion.now();
        if (TILE[to] != STUCK) asked = NOTHING;
        if (to == PLACE) passed = scroll;
        scroll = page == PLACE && to == BEHIND ? passed : 0;
        page = to;
        most = 0;
        scroller.forceFinished(true);
    }

    /** The finger chose something of another tile: its page grows out of that one. */
    private void choose(int to) {
        boolean grows = TILE[page] != TILE[to] && film.may() && !sheetAt.isEmpty();
        if (grows) try { sheet(left.beginRecording((int) Math.ceil(sheetAt.right), (int) Math.ceil(sheetAt.bottom)), sheetAt, sheetScale); } finally { left.endRecording(); }
        go(to);
        if (grows) film.begin(GuideFilm.TILE, 0);
    }
    /** The owl is asked for more, or for nothing. */
    private void ask(int what) {
        askedBefore = asked;
        asked = what;
        still = Motion.now();
        if (film.may()) film.begin(what == NUDGE ? GuideFilm.NUDGE : what == ANSWER ? GuideFilm.ANSWER : GuideFilm.CLOSE, 0);
    }

    /** Before each drawing of it: nothing to touch yet. */
    void clear() {
        targets.clear();
        acts.clear();
        moves.clear();
        stops.clear();
    }
    boolean tap(float x, float y) {
        for (int i = targets.size() - 1; i >= 0; i--) if (targets.get(i).contains(x, y)) { Runnable act = acts.get(i); finish(); changed++; act.run(); return true; }
        return false;
    }
    /** Whether tap() would find something to do there. */
    boolean at(float x, float y) {
        for (RectF i : targets) if (i.contains(x, y)) return true;
        return false;
    }
    void hold() { scroller.forceFinished(true); }
    void drag(float dy) { scroll = Math.max(0, Math.min(most, scroll + dy / s)); changed++; }
    boolean rolls() { return !scroller.isFinished(); }
    void fling(float v) {
        scroller.fling(0, (int) scroll, 0, (int) (-v / s), 0, 0, 0, (int) most);
        if (rests()) rest(scroller.getFinalY(), 450);
    }
    /** The finger has gone: a list comes to rest where no row is cut, at once when the player wants nothing to move. */
    void settle() { if (rests() && most > 0 && scroller.isFinished()) rest(scroll, ValueAnimator.areAnimatorsEnabled() ? 220 : 0); }
    private boolean rests() { return page == BEHIND || !stops.isEmpty(); }
    private float stop(float near) {
        if (page == BEHIND) return Math.round(near / pitch) * pitch;
        float to = near, off = TALL;                        // (inside a row that is higher than this it may rest anywhere)
        for (float i : stops) if (Math.abs(i - near) < off) { to = i; off = Math.abs(i - near); }
        return to;
    }
    private static final float TALL = 110;
    private void rest(float near, int ms) {
        int from = Math.round(scroll), to = Math.round(Math.min(most, stop(near)));
        scroller.forceFinished(true);
        if (ms == 0) { scroll = to; changed++; }
        else if (to != from) scroller.startScroll(0, from, 0, to - from, ms);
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
        clip = 0;
        if (width > 0) moves.page(ox, oy, s);           // (the marks have no page of their own: they move by themselves)
        c.save();
        c.translate(ox, oy);
        c.scale(s, s);
    }
    private void touch(float l, float t, float r, float b, Runnable act) {
        t = Math.max(t, clip);
        b = Math.min(b, clip > 0 ? clipEnd : h);
        if (b <= t) return;
        targets.add(new RectF(ox + l * s, oy + t * s, ox + r * s, oy + b * s));
        acts.add(act);
    }
    /** In a town nothing lies on floors: the words for its parts. */
    private static final java.util.Map<Integer, Integer> IN_TOWN = new java.util.HashMap<>();
    static {
        int[][] all = {
                { R.string.guide_all_elsewhere, R.string.guide_all_elsewhere_town },
                { R.string.guide_on_this_floor, R.string.guide_on_this_floor_town }, { R.string.guide_on_other_floor, R.string.guide_on_other_floor_town },
                { R.string.guide_on_other_floors, R.string.guide_on_other_floors_town },
                { R.string.guide_tap_where, R.string.guide_tap_where_town }, { R.string.guide_stairs, R.string.guide_stairs_town }, { R.string.guide_marks_more, R.string.guide_marks_more_town }, { R.string.guide_rest_elsewhere, R.string.guide_rest_elsewhere_town },
        };
        for (int[] i : all) IN_TOWN.put(i[0], i[1]);
    }
    private String say(int id, Object... with) {
        int of = looks.getOrDefault(now.area, 0) == GuideScene.TOWN ? IN_TOWN.getOrDefault(id, id) : id;
        return with.length == 0 ? context.getString(of) : context.getString(of, with);
    }
    private String many(int id, int n) { return context.getResources().getQuantityString(id, n, n); }

    /** A size as it is with the size of the text that the player has chosen: large, each is as the next one above it, so that a page never has
     *  more than these four (and the number of a place). */
    private float big(float size) { return !large || size >= BIG ? size : size >= NAME ? BIG : size >= BODY ? NAME : BODY; }
    private static float less(float size) { return size > BIG ? BIG : size > NAME ? NAME : size > BODY ? BODY : SMALL; }
    private float wide(String t, float size, boolean bold) {
        pen.setTypeface(bold ? strong : plain);
        pen.setTextSize(size);
        return pen.measureText(t);
    }
    /** The size, from this one down, with which it fits on one line. */
    private float fit(String t, float size, boolean bold, float max) {
        while (size > LEAST && wide(t, size, bold) > max) size = less(size);
        return size;
    }
    /** One line of text, the middle of its capitals at y. Too long, it gets smaller. align as in DeckView. Returns its width. */
    private float text(String t, float x, float y, float size, int color, boolean bold, int align, float max) {
        size = fit(t, size, bold, max);
        float is = wide(t, size, bold);
        if (is > max) {
            t = TextUtils.ellipsize(t, pen, max, TextUtils.TruncateAt.END).toString();
            is = pen.measureText(t);
        }
        if (cuts(y, size)) return is;
        pen.setColor(color);
        float l = align < 0 ? x : align > 0 ? x - is : x - is / 2, base = y + 0.356f * size;
        if (moves.writes(t, x, y, align, l, base, 1.2f * size, size, color, bold, pen)) {
            c.drawText(moves.first(), l, base, pen);
            c.drawText(moves.rest, moves.restAt(), base, pen);
        } else c.drawText(t, l, base, pen);
        return is;
    }
    /** Whether the edge of what rolls goes through a line of this size with its middle at y: then none of it is drawn, never half of its letters. */
    private boolean cuts(float y, float size) { return clip > 0 && (y - 0.4f * size < clip || y + 0.6f * size > clipEnd); }
    /** The same for a small drawing that reaches so far above and below y. */
    private boolean slices(float y, float half) { return clip > 0 && (y - half < clip || y + half > clipEnd); }
    private List<String> wrap(String t, float size, boolean bold, float max) {
        List<String> to = new ArrayList<>();
        t = t.replaceAll(" (?=\\d+[,.])|(?<=\\d) (?=\\p{L})", "\u00a0");       // (a number stays with its word)
        wide(t, size, bold);
        StaticLayout l = StaticLayout.Builder.obtain(t, 0, t.length(), pen, (int) max).setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY).build();
        for (int i = 0; i < l.getLineCount(); i++) to.add(t.substring(l.getLineStart(i), l.getLineEnd(i)).trim());
        return to;
    }
    // WHY: the layout adds the words up without the kerning between them, so that a line can come out a hair wider than it was asked for
    private static float loose(float max) { return max * 1.02f + 1; }
    /** Lines below each other, each step high, the first one in the uppermost step. */
    private void lines(List<String> l, float x, float y, float size, float step, int color, boolean bold, float max) {
        for (int i = 0; i < l.size(); i++) text(l.get(i), x, y + (i + 0.5f) * step, size, color, bold, -1, loose(max));
    }

    /** So wide that each square of a drawing is made of whole points of the screen. */
    private float sharp(float k) { return Math.max(1, Math.round(k * s)) / s; }
    private void art(String art, float k, float x, float y) {
        x = (Math.round(ox + x * s) - ox) / s;
        y = (Math.round(oy + y * s) - oy) / s;
        GuideArt.draw(c, art, sharp(k), x, y, 1);
    }
    /** Its middle at x, y. */
    private void artAt(String art, float k, float x, float y) { art(art, k, x - GuideArt.width(art) * sharp(k) / 2, y - GuideArt.height(art) * sharp(k) / 2); }
    private void box(float l, float t, float r, float b, float round, int color) {
        fill.setColor(color);
        c.drawRoundRect(l, t, r, b, round, round, fill);
    }
    private void dot(float x, float y, float side, int color) {
        fill.setColor(color);
        c.drawRect(x, y - side / 2, x + side, y + side / 2, fill);
    }
    private void rule(float x, float y, float width, int color) {
        fill.setColor(color);
        c.drawRect(x, y, x + width, y + 2, fill);
    }
    /** An arrow head around x, y: 0 looks to the right, 90 down. */
    private void head(float x, float y, float turn, float half, float thick, int color) {
        if (slices(y, half)) return;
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
    private float arrowWide() { return GuideArt.width(GuideArt.ARROW) * sharp(3); }
    /** At the right end of a row that opens something. */
    private void arrow(float y) {
        float half = GuideArt.height(GuideArt.ARROW) * sharp(3) / 2;
        if (!slices(y, half)) art(GuideArt.ARROW, 3, w - L - arrowWide(), y - half);
    }
    /** What stands behind a page, inside the edge of its window. */
    private void scene(Bitmap b, float k, float x, float y) {
        path.reset();
        path.addRoundRect(0, 0, w, h, ROUND, ROUND, Path.Direction.CW);
        c.save();
        c.clipPath(path);
        GuideScene.draw(c, b, k, x, y);
        c.restore();
    }
    private int squares(float width, float k) { return (int) Math.ceil(width / k); }

    /** What a page says first (null: it says nothing yet), and below it a small line; with a way back, an arrow stands before both. Returns where it ends. */
    private float band(float y, String t, String small, float high, Runnable back) {
        high += large ? 20 : 0;
        box(L, y, w - L, y + high, 12, DEEP);
        if (t == null) return y + high;
        float x = L + 28, room = w - 2 * L - 48;
        if (back != null) {
            head(L + 34, y + high / 2, 180, 14, 6, PALE);
            touch(0, 0, w, y + high, back);
            x += 34;
            room -= 34;
        }
        float mid = small == null ? y + high / 2 : y + (large ? 40 : 34);
        List<String> two = wide(t, BODY, true) > room ? wrap(t, BODY, true, room) : null;
        if (two != null) for (int i = 0; i < two.size(); i++) text(two.get(i), x, y + high / 2 + (i - (two.size() - 1) / 2f) * 44, BODY, GOLD, true, -1, loose(room));
        else text(t, x, mid, big(BIG), GOLD, true, -1, room);
        if (small != null && (two == null || two.size() < 2)) text(small, x, y + high - (large ? 30 : 26), big(SMALL), DIM, false, -1, room);
        return y + high;
    }
    private void bits(float x, float y, float side, float step, int n, int on) { for (int i = 0; i < n; i++) dot(x + i * step, y, side, i < on ? GOLD : OPEN); }
    private void key(String t, String small, float l, float y, float r, boolean lit, Runnable act) { key(t, small, l, y, r, lit, false, act); }
    /** down: the finger has just pressed it; act: null while it is not to be pressed. */
    private void key(String t, String small, float l, float y, float r, boolean lit, boolean down, Runnable act) {
        float foot = y + 100;
        if (down) y += 4;
        box(l, y, r, foot, 12, lit ? GOLD : KEY);
        float x = (l + r) / 2, in = r - l - 24;
        text(t, x, y + (small == null ? 50 : 34), big(small == null ? NAME : BODY), lit ? DARK : small == null ? INK : GOLD, lit, 0, in);
        if (small != null) text(small, x, y + 73, SMALL, lit ? DARK : PALE, false, 0, in);
        if (down) box(l, y, r, foot, 12, PRESSED);
        if (act != null) touch(l, y, r, foot, act);
    }

    // ---- what is left in this place: its chests, and with a number of their own the things that lie hidden ----

    private static final class Heap { int kind, found, left, total, later, here, elsewhere; List<Guide.Spot> spots; }
    /** Those with something left, the chests first. */
    private List<Heap> heaps() {
        List<Heap> to = new ArrayList<>();
        if (now.left > 0) to.add(heap(Guide.CHEST, now.found, now.left, now.all, now.later - now.soon, now.here, now.elsewhere, now.spots));
        if (now.hiddenLeft > 0) to.add(heap(Guide.HIDDEN, now.hiddenFound, now.hiddenLeft, now.hiddenAll, now.hiddenLater - now.hiddenSoon, now.hiddenHere, now.hiddenElsewhere, now.hiddenSpots));
        return to;
    }
    private static Heap heap(int kind, int found, int left, int total, int later, int here, int elsewhere, List<Guide.Spot> spots) {
        Heap p = new Heap();
        p.kind = kind;
        p.found = found;
        p.left = left;
        p.total = total;
        p.later = later;
        p.here = here;
        p.elsewhere = elsewhere;
        p.spots = spots;
        return p;
    }
    private String counted(int kind, int n) { return many(kind == Guide.HIDDEN ? R.plurals.guide_hidden : R.plurals.guide_chests, n); }
    private String leftHere(Heap p) { return many(p.kind == Guide.HIDDEN ? R.plurals.guide_hidden_left_here : R.plurals.guide_left_here, p.left); }
    /** How many are found, and how many open later when there is room to say it: "3 left" beside "0 of 10 found" would not add up. */
    private String found(int kind, int found, int total, int later, float max) {
        boolean hides = kind == Guide.HIDDEN;
        String t = later > 0 ? withLater(kind, found, total, later, big(SMALL), false, max) : null;
        return t != null ? t : say(hides ? R.string.guide_found_hidden : R.string.guide_found, found, total);
    }
    private String withLater(int kind, int found, int total, int later, float size, boolean bold, float max) {
        for (String t : new String[] { context.getResources().getQuantityString(kind == Guide.HIDDEN ? R.plurals.guide_found_hidden_later : R.plurals.guide_found_later, later, found, total, later),
                say(R.string.guide_of_later, found, total, later) }) if (wide(t, size, bold) <= max) return t;
        return null;
    }
    private String found(Heap p, float max) { return found(p.kind, p.found, p.total, p.later, max); }
    /** What cannot be had yet; null: nothing. */
    private String later(int chests, int hidden, boolean here) {
        return chests > 0 && hidden > 0 ? say(R.string.guide_later_both, counted(Guide.CHEST, chests), counted(Guide.HIDDEN, hidden))
                : chests > 0 ? many(here ? R.plurals.guide_later : R.plurals.guide_later_there, chests)
                : hidden > 0 ? many(here ? R.plurals.guide_hidden_later : R.plurals.guide_hidden_later_there, hidden) : null;
    }

    private static String art(int kind) {
        return kind == Guide.CHEST ? GuideArt.CHEST : kind == Guide.ENEMY ? GuideArt.FOE : kind == Guide.SEA ? GuideArt.SEA_FOE : kind == Guide.WORD ? GuideArt.BOOK
                : kind == Guide.HIDDEN ? GuideArt.GLINT : kind == Guide.PLACE ? GuideArt.TOWN : GuideArt.FLAG;
    }
    /** Of a line about more than one kind of thing: what there is most of, and of as many the first. */
    private static String art(Guide.Line l) {
        if (l.kind != Guide.MIXED) return art(l.kind);
        int most = Guide.TODO;
        for (int k : new int[] { Guide.PLACE, Guide.CHEST, Guide.HIDDEN, Guide.ENEMY, Guide.SEA, Guide.WORD }) if (l.of[k] > (most == Guide.TODO ? 0 : l.of[most])) most = k;
        return art(most);
    }

    private static final class Row {
        /** key: the same for as long as it is about the same. */
        String art, text, more, id, key;
        float k = 5;
        /** It says once more what a count says, for the sake of its reason; done: it was asked for and is done, now: at this moment; open: all of it is told. */
        boolean counted, done, now, open;
        /** heading: words over the rows below it, which are not what has to be done first; later: one of those. count: how many things it is about. */
        boolean heading, later;
        int count = 1;
        /** The line that it can tell all of. */
        Guide.Line line;
        Runnable act;
        List<String> big = new ArrayList<>(), small = new ArrayList<>();
        /** Where it is, one place below the other: the name on one line or two. */
        final Map<Guide.Where, List<String>> spots = new java.util.LinkedHashMap<>();
        float size, high;
    }
    private Row row(String art, String text, String more) {
        Row r = new Row();
        r.art = art;
        r.text = text;
        r.more = more;
        if (GuideArt.width(art) > 22) r.k = 4;
        return r;
    }
    /** What is lost for good by going on; what is here or behind the party and can wait; what the story leads to anyway. */
    private static final int FIRST = 0, WAITS = 1, COMING = 2;
    private List<Guide.Line> lines(int group) {
        List<Guide.Line> to = new ArrayList<>();
        for (Guide.Line l : now.lines) if ((l.last ? FIRST : l.ahead ? COMING : WAITS) == group) to.add(l);
        return to;
    }
    /** Whether the count of what is left here says it already, all but its enemies. */
    private static boolean folds(Guide.Line l) {
        int others = l.left - l.of[Guide.CHEST] - l.of[Guide.HIDDEN];
        return !l.keep && l.whole && (others == l.of[Guide.ENEMY] || others == l.of[Guide.SEA]);
    }
    /** These lines without what the counts of this place already say. */
    private List<Guide.Line> rest(List<Guide.Line> lines) {
        List<Guide.Line> to = new ArrayList<>();
        boolean[] said = new boolean[Guide.MIXED + 1];
        for (Guide.Line l : lines) {
            int foes = l.of[Guide.ENEMY], others = l.left - l.of[Guide.CHEST] - l.of[Guide.HIDDEN];
            if (said[l.kind] || !folds(l)) { to.add(l); continue; }
            said[l.kind] = true;
            if (others == 0) continue;
            Guide.Line foe = new Guide.Line();              // (of finds and enemies in one sentence, the enemies)
            foe.kind = foes > 0 ? Guide.ENEMY : Guide.SEA;
            foe.of[foe.kind] = foe.left = foe.count = others;
            foe.id = l.id;
            foe.text = many(foes > 0 ? R.plurals.guide_enemies : R.plurals.guide_sea_enemies, others);
            foe.more = l.more == null ? say(R.string.guide_never_beaten) : l.more;
            foe.last = l.last;
            if (brief(l) != null) {                         // (it tells where and until when, and all of it like any other)
                foe.head = foe.text;
                foe.sub = l.sub;
                foe.text = l.text;
                foe.more = l.more;
                foe.costs = l.costs;
                foe.away = l.away;
                foe.unnamed = l.unnamed;
                for (Guide.Where i : l.where) if (i.of[foe.kind] > 0 && i.place != Guide.Where.ANYWHERE) {
                    Guide.Where one = new Guide.Where();
                    one.place = i.place;
                    one.name = i.name;
                    one.of[foe.kind] = i.of[foe.kind];
                    foe.where.add(one);
                }
            }
            to.add(foe);
        }
        return to;
    }
    /** A line in two short ones, what it is about and where; null: it has only its sentence. */
    private static String[] brief(Guide.Line l) { return l.head == null || l.sub == null ? null : new String[] { l.head, l.sub }; }
    private Row line(Guide.Line l, String said) { return line(l, said, l.id != null && l.id.equals(full)); }
    private Row line(Guide.Line l, String said, boolean open) {
        Row r = row(art(l), l.text, l.more != null && l.more.equals(said) ? null : l.more);
        r.id = l.id;
        r.count = l.count;
        String[] brief = brief(l);
        if (brief == null) return r;
        if (l.id != null) r.line = l;
        r.text = brief[0];
        r.more = open ? l.text + (l.more == null ? "" : " " + l.more) + (l.costs == null ? "" : " " + l.costs) : brief[1];
        r.act = () -> { full = open ? null : l.id; shut = open ? l.id : null; opens = !open; };
        r.open = open;
        if (open && (l.where.size() > 1 || l.where.size() == 1 && !stands(l.where.get(0)) && !named(l))) for (Guide.Where i : l.where) r.spots.put(i, new ArrayList<>());
        return r;
    }
    /** Whether its sentence begins with the only place that it is about. */
    private static boolean named(Guide.Line l) { String is = l.where.get(0).name; return is == null ? l.unnamed : l.away && l.text.startsWith(is + ":"); }
    /** Whether the party is there. */
    private boolean stands(Guide.Where i) {
        for (Guide.Place p : now.back) if (p.here && p.area == i.place) return true;
        return false;
    }
    /** How wide the counts of one place are, each with its drawing; draw: they end at x, y. */
    private float counts(Guide.Where i, float x, float y, boolean draw) {
        float is = 0;
        for (int k = i.of.length - 1; k >= 0; k--) {
            if (i.of[k] == 0) continue;
            String n = thousands.format(i.of[k]), art = art(k);
            float wide = wide(n, big(SMALL), true), side = GuideArt.width(art) * sharp(2), half = GuideArt.height(art) * sharp(2) / 2;
            if (draw) {
                text(n, x - is, y, big(SMALL), INK, true, 1, wide + 4);
                if (!slices(y, half)) art(art, 2, x - is - wide - 8 - side, y - half);
            }
            is += wide + 8 + side + 22;
        }
        return is;
    }
    private String name(Guide.Where i) { return i.name != null ? i.name : say(i.place == Guide.Where.ANYWHERE ? R.string.guide_anywhere : R.string.guide_unseen); }
    private List<Row> others(String said, List<Guide.Line> lines) {
        String first = said;
        List<Row> to = new ArrayList<>();
        for (Guide.Line l : rest(lines)) {
            to.add(line(l, said));
            if (l.more != null) said = l.more;
        }
        List<Row> why = new ArrayList<>();                  // (a line that the count of this place says already can have a reason, and that is not said yet: it goes first)
        for (Guide.Line l : lines) {
            boolean told = l.more == null || !l.whole || l.keep || l.more.equals(first);
            for (Row r : to) told |= l.more != null && r.more != null && r.more.contains(l.more);
            for (Row r : why) told |= l.more != null && r.more.contains(l.more);
            if (told) continue;
            Row r = row(art(l), l.text, l.more);
            r.id = l.id;
            r.counted = true;
            why.add(r);
        }
        why.addAll(to);
        return why;
    }

    // ---- the page ----

    /** Where the tiles and the page beside them are, in a window so big. */
    static void split(RectF in, float scale, RectF tiles, RectF beside, boolean large) {
        float wide = in.width() / scale, left = (wide < 1150 ? 380 : wide < 1300 ? 407 : wide < 1700 ? 420 : 480) + (large && wide >= 1150 ? 33 : 0);
        tiles.set(in.left, in.top, in.left + left * scale, in.bottom);
        beside.set(tiles.right + 12 * scale, in.top, in.right, in.bottom);
    }
    /** Both, inside windows that are already drawn. */
    void draw(Canvas canvas, RectF tiles, RectF beside, float scale) {
        paged = true;
        float b = BORDER * scale;
        if (scroller.computeScrollOffset()) { scroll = scroller.getCurrY(); listener.redraw(); }
        int grows = film.at(GuideFilm.TILE);
        if (grows != GuideFilm.END && beside.equals(sheetAt)) {
            canvas.drawPicture(left);
            canvas.save();
            canvas.clipPath(grown(tiles, beside, b, scale, GROWS[Math.max(0, grows)]));
            sheet(canvas, beside, scale);
            canvas.restore();
        } else sheet(canvas, beside, scale);
        sheetAt.set(beside);
        sheetScale = scale;
        Guide.Screen said = now;
        try {
            if (was != null && film.before(true)) now = was;
            open(canvas, tiles.left + b, tiles.top + b, tiles.width() - 2 * b, tiles.height() - 2 * b, scale);
            tiles();
            c.restore();
        } finally { now = said; }
    }
    /** The page beside the tiles, inside its window. */
    private void sheet(Canvas canvas, RectF beside, float scale) {
        float b = BORDER * scale;
        Guide.Screen said = now;
        try {
            if (was != null && film.before(false)) now = was;
            open(canvas, beside.left + b, beside.top + b, beside.width() - 2 * b, beside.height() - 2 * b, scale);
            switch (page) {
            case BEHIND: behind(); break;
            case GOALS: goals(); break;
            case STUCK: stuck(); break;
            case PLACE: place(); break;
            case LIST: list(); break;
            case SETTINGS: settings(); break;
            case HOW: how(); break;
            default: before();
            }
            c.restore();
        } finally { now = said; }
    }
    private static final float[] GROWS = { 0.25f, 0.5f, 0.78f };
    private static final int[] BAYER = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };
    private final Path grown = new Path();
    /** So much of the new page: it grows out of its tile in squares, the last three of its edge thinned out. */
    private Path grown(RectF tiles, RectF beside, float b, float scale, float part) {
        float x0 = beside.left + b, y0 = beside.top + b, x1 = beside.right - b, y1 = beside.bottom - b, side = Math.max(1, Math.round(8 * scale));
        float high = ((tiles.height() - 2 * b) / scale - 2 * INSET - 3 * GAP) / 4 * scale, ty = tiles.top + b + INSET * scale + TILE[page] * (high + GAP * scale);
        float top = ty + (y0 - ty) * part, bottom = ty + high + (y1 - ty - high) * part, right = x0 + (x1 - x0) * part;
        grown.reset();
        for (int j = 0; y0 + j * side < y1; j++) {
            float y = y0 + j * side, over = Math.min((y + side - top) / side, (bottom - y) / side);
            if (over <= 0) continue;
            int from = -1;
            for (int i = 0; x0 + i * side < x1 + side; i++) {
                float in = Math.min(over, (right - x0) / side - i);
                boolean shown = x0 + i * side < x1 && in > 0 && in / 3 > (BAYER[(j & 3) * 4 + (i & 3)] + 0.5f) / 16;
                if (shown && from < 0) from = i;
                if (!shown && from >= 0) { grown.addRect(x0 + from * side, y, Math.min(x1, x0 + i * side), Math.min(y1, y + side), Path.Direction.CW); from = -1; }
            }
        }
        return grown;
    }

    private void tiles() {
        float high = (h - 2 * INSET - 3 * GAP) / 4;
        int fresh = film.at(GuideFilm.NEW);
        String[] owl = owl(true);
        for (int i = 0; i < 4; i++) {
            float l = INSET, t = INSET + i * (high + GAP), r = w - INSET, mid = t + 52, in = r - l - 44;
            boolean on = TILE[page] == i;
            box(l, t, r, t + high, 12, Color.argb(on ? 51 : 33, 255, 255, 255));
            if (on) {
                line.setColor(INK);
                line.setStrokeWidth(6);
                c.drawRoundRect(l + 3, t + 3, r - 3, t + high - 3, 9, 9, line);
            }
            String name = say(i == BEFORE ? R.string.guide_go_on : i == BEHIND ? R.string.guide_behind : i == GOALS ? R.string.guide_achievements : R.string.guide_stuck);
            String art = i == BEFORE ? GuideArt.GLASS : i == BEHIND ? GuideArt.CHEST : i == GOALS ? GuideArt.TROPHY : owl[0];
            float up = i == BEFORE && film.at(GuideFilm.DOWN) == 8 || i == BEHIND && (fresh == 0 || fresh == 2) ? sharp(4) : i == BEHIND && fresh == 1 ? 2 * sharp(4) : 0;
            float foot = GuideArt.height(art.equals(GuideArt.BREATH) ? asleep() : art) * sharp(4) / 2;     // (it breathes with its head)
            art(art, 4, l + IN, mid + foot - GuideArt.height(art) * sharp(4) - up);
            float low = high - 191;                         // (a higher tile has the room between its picture and its words)
            text(name, l + IN, t + 118 + low * 0.6f, big(NAME), INK, true, -1, in);
            String told = told(i);
            if (i == BEHIND && fresh() > 0 && wide(told, LEAST, false) > in) told = many(R.plurals.guide_opened, fresh());
            text(told, l + IN, t + (large ? 162 : 159) + low * 0.6f, big(SMALL), on ? INK : PALE, false, -1, in);
            corner(i, r - IN, mid, owl[1]);
            int to = i;
            touch(l, t, r, t + high, () -> {
                if (page == to && to == STUCK && asked != NOTHING) { ask(NOTHING); return; }
                if (page == to && to == BEFORE) where = false;
                choose(to);
            });
        }
    }
    /** The sleeping owl as it sits on its tile: without the empty row above it. */
    private static String asleep() { return GuideArt.ASLEEP.substring(GuideArt.width(GuideArt.ASLEEP) + 1); }
    /** The small line of a tile. */
    private String told(int tile) {
        switch (tile) {
        case BEFORE: return now.last ? many(R.plurals.guide_do_first, first()) : say(lines(WAITS).isEmpty() ? R.string.guide_lose_nothing : R.string.guide_no_hurry);
        case BEHIND:
            int fresh = fresh(), left = open(false), hidden = open(true);
            if (fresh > 0) return many(freshHidden() ? R.plurals.guide_things_opened : R.plurals.guide_chests_opened, fresh);
            if (left <= 0 && !foes().isEmpty()) return many(R.plurals.guide_foes_tile, foes(foes()));
            return left <= 0 ? say(hides() ? R.string.guide_nothing_left : R.string.guide_no_chests) : many(hidden > 0 ? R.plurals.guide_things_left : R.plurals.guide_left, left);
        case GOALS: return many(R.plurals.guide_earned_all, earned());
        default:
            int asks = asks(true);
            return say(asks == NUDGE ? R.string.guide_first : asks == ANSWER ? R.string.guide_second : now.hint == null ? R.string.guide_ask_none : R.string.guide_ask);
        }
    }
    /** What stands in the upper right corner of a tile. */
    private void corner(int tile, float r, float y, String dream) {
        int down = film.at(GuideFilm.DOWN), up = film.at(GuideFilm.UP), fresh = film.at(GuideFilm.NEW);
        boolean news = fresh() > 0 && film.at(GuideFilm.NEW) != -1;
        if (tile == BEFORE && now.last) {
            if (down >= 7) pill(thousands.format(first()), CORAL, r, y, down == 7 || up == 1 || film.at(GuideFilm.DONE) == 1 ? 36 : down == 8 ? 64 : 56);
        } else if (tile == BEHIND && news) {
            if (fresh != 0) pill(say(R.string.guide_new), GOLD, r, y, fresh == 1 ? 28 : fresh == 2 ? 64 : 56);
        } else if (tile == BEFORE && !now.last && lines(WAITS).isEmpty() && (down == GuideFilm.END || down < 0) && (up < 2 || up >= 9) || tile == BEHIND && foes().isEmpty() && open(false) <= 0)
            art(GuideArt.CHECK, 4, r - GuideArt.width(GuideArt.CHECK) * sharp(4), y - 20);
        else if (tile == GOALS && level > COUNTS && all() > 0) bits(r - 13 * 16 + 4, y, 10, 16, 13, Math.min(earned() < all() ? 12 : 13, Math.round(13f * earned() / all())));
        else if (tile == STUCK && dream != null) art(dream.replace('W', 't'), 4, INSET + IN + 78, y - 32);
    }
    /** high: 56 when it does not move; lower, it has no room for its words yet. */
    private void pill(String t, int color, float r, float y, float high) {
        float is = high < 56 ? high : wide(t, SMALL, true) + 40;
        box(r - is, y - high / 2, r, y + high / 2, high > 30 ? 10 : 6, color);
        if (high >= 56) text(t, r - is / 2, y, SMALL, DARK, true, 0, is);
    }
    /** A number turns like a counter, upwards: k of 4 steps from the old one to the new one, either may be null. */
    private void reel(String old, String to, float x, float y, float size, int align, int k) {
        float way = 0.875f * size, wide = Math.max(old == null ? 0 : wide(old, size, true), to == null ? 0 : wide(to, size, true)) + 4;
        c.save();
        c.clipRect(align > 0 ? x - wide : x - 2, y - 0.44f * size, align > 0 ? x + 2 : x + wide, y + 0.44f * size);
        if (old != null && k < 4) text(old, x, y - way * k / 4, size, INK, true, align, wide);
        if (to != null) text(to, x, y + way * (4 - k) / 4, size, INK, true, align, wide);
        c.restore();
    }
    /** Around a chest that is opened: so many steps out, the last of them small and gold; k is the size of its squares. */
    private void rays(int n, float x, float y, float k) {
        float d = (8 + n * 8) / 1.6f, half = n < 3 ? k : k / 2;
        fill.setColor(n < 3 ? LIT : GOLD);
        for (int i = 0; i < RAYS.length; i += 2) {
            float ax = x + Math.round(RAYS[i] * d / 2) * k, ay = y - 3 * k + Math.round(RAYS[i + 1] * d / 2) * k;
            c.drawRect(ax - half, ay - half, ax + half, ay + half, fill);
        }
    }
    private static final float[] RAYS = { -2.6f, 0.2f, -2, -0.7f, -0.8f, -1.1f, 0.8f, -1.1f, 2, -0.7f, 2.6f, 0.2f };
    private static final int LIT = Color.rgb(255, 240, 190);
    /** What is taken at this moment, with its first three pictures; x, y: where it lies when it is shut. */
    private void opening(int step, float k, float x, float y) {
        String art = hides ? GuideMoves.FLARE : step <= 0 ? GuideArt.AJAR : GuideArt.LIGHT;
        k = sharp(k);
        art(art, k, x, y + 13 * k - GuideArt.height(art) * k - (step <= 0 ? k : 3 * k));
        if (step > 0) rays(step, x + 8 * k, y + 6.5f * k, k);
    }
    /** Whether the drawing of these things shows how one of them is taken. */
    private boolean opens(boolean hidden) { int at = film.at(GuideFilm.CHEST, GuideFilm.LAST); return at >= 0 && at < 3 && hidden == hides; }
    /** A coin that turns: part of its width is left; up: so much higher; glint: 0 none, then 1 to 3. */
    private void coin(String medal, boolean got, float part, float k, float x, float y, float up, int glint) {
        artAt(GuideArt.turned(medal, part, got), k, x, y - up);
        float r = GuideArt.height(medal) * sharp(k) / 2;
        if (glint == 1 || glint == 2) glint(x - r * 0.6f, y - r * 0.7f, glint + 1);
        if (glint >= 2) glint(x + r * 0.7f, y + r / 2, glint - 1);
    }
    private void glint(float x, float y, int n) {
        fill.setColor(INK);
        c.drawRect(x - 2, y - 4 * n - 2, x + 2, y + 4 * n + 2, fill);
        c.drawRect(x - 4 * n - 2, y - 2, x + 4 * n + 2, y + 2, fill);
    }

    // ---- before you go on ----

    private String why() {
        for (Guide.Line l : now.lines) if (l.last) return l.away || brief(l) != null ? null : l.more;
        return null;
    }
    /** What is said here, one below the other: with a last chance all that it is about, else what the line under the map leaves out. */
    private List<Row> all(String why) {
        List<Row> to = asked(why);
        if (film.at(GuideFilm.UP) < 4 && was != now && !finished.isEmpty()) to.clear();       // (first what is done is told, then what still has time)
        done(to);
        int chests = now.last ? 0 : now.later - now.soon, hidden = now.last ? 0 : now.hiddenLater - now.hiddenSoon;
        if (chests > 0) to.add(row(GuideArt.LOCK, many(R.plurals.guide_locked, chests), say(R.string.guide_they_stay)));
        if (hidden > 0) to.add(row(GuideArt.LOCK, many(R.plurals.guide_hidden_later, hidden), null));
        if (to.isEmpty() && !now.last) {
            boolean all = now.all > 0 && now.found == now.all, things = now.hiddenAll > 0 && now.hiddenFound == now.hiddenAll;      // (else there is nothing to say that the page does not say already)
            if (all || things) to.add(row(GuideArt.CHECK, say(!things ? R.string.guide_all_opened : all ? R.string.guide_all_both : R.string.guide_all_things), null));
        }
        int back = open(false);
        if (to.size() < 2 && !now.last && back > 0 && heaps().isEmpty() && lines(COMING).isEmpty()) {       // (nothing to do here: then where there is)
            boolean things = open(true) > 0;
            Row r = row(GuideArt.CHEST, many(things ? R.plurals.guide_things_behind : R.plurals.guide_chests_behind, back), say(R.string.guide_way));
            r.act = () -> choose(BEHIND);
            to.add(r);
        }
        if (now.last) under(to, R.string.guide_can_wait, lines(WAITS));
        under(to, R.string.guide_coming, lines(COMING));
        Row only = to.size() == 1 ? to.get(0) : null;       // (the only one is open at once: there is room for all of it)
        if (only != null && only.line != null && !only.open && !only.id.equals(shut)) to.set(0, line(only.line, why, true));
        return to;
    }
    /** These lines below the others, with a quiet heading of their own. */
    private void under(List<Row> to, int heading, List<Guide.Line> lines) {
        if (lines.isEmpty()) return;
        Row r = row(GuideArt.FLAG, say(heading), null);
        r.heading = r.later = true;
        to.add(r);
        for (Guide.Line l : lines) { Row one = line(l, null); one.later = true; to.add(one); }
    }
    /** How many things have to be done first: as many as the rows say that stand there for it. */
    private int first() {
        int n = 0;
        if (now.last) for (Row r : asked(null)) n += r.count;
        return n;
    }
    /** What is left to do: with a last chance only what is lost by going on, else all that has its time. */
    private List<Row> asked(String why) {
        List<Row> to = new ArrayList<>(), others = others(why, lines(now.last ? FIRST : WAITS));
        List<Heap> heaps = heaps();
        StringBuilder because = new StringBuilder();
        for (Row r : others) if (r.counted) because.append(r.more).append(' ');
        boolean floors = where || level == EVERYTHING;
        for (Heap p : heaps) {
            if (now.last && !warned(p.kind)) continue;
            int held = p.kind == Guide.HIDDEN ? p.left - p.here - p.elsewhere : 0;
            if (!floors || p.here + p.elsewhere + held == 0) {
                Row r = row(art(p.kind), leftHere(p), because + found(p, 0) + "." + (level > COUNTS ? " " + say(R.string.guide_tap_where) : ""));
                if (level > COUNTS) r.act = () -> where = now.left + now.hiddenLeft > 0;
                r.key = "#" + p.kind;
                r.count = p.left;
                to.add(r);
            } else {
                if (p.here > 0) {
                    Row r = row(art(p.kind), say(R.string.guide_on_this_floor, counted(p.kind, p.here)), because + say(marks() ? R.string.guide_tap_unmark : R.string.guide_tap_mark));
                    r.act = () -> mark(!marks());
                    r.key = "#" + p.kind;
                    r.count = p.here;
                    to.add(r);
                    because.setLength(0);
                }
                if (p.elsewhere > 0) to.add(counts(p.elsewhere, row(GuideArt.STAIRS, others(p), because + say(R.string.guide_stairs))));
                if (p.elsewhere > 0) because.setLength(0);
                if (held > 0) to.add(counts(held, row(GuideArt.PERSON, counted(p.kind, held) + ": " + lower(say(R.string.guide_somebody)), because + say(R.string.guide_somebody_help))));
            }
            because.setLength(0);
        }
        for (Row r : others) if (!r.counted) to.add(r);
        return to;
    }
    private static Row counts(int n, Row r) { r.count = n; return r; }
    /** With them what was asked for and is done, each where it stood. */
    private void done(List<Row> to) {
        for (Guide.Line l : finished) {
            if (has(now.lines, l.id)) continue;
            Row r = row(art(l), brief(l) != null ? brief(l)[0] : l.left > 0 && l.left == l.of[Guide.ENEMY] ? many(R.plurals.guide_enemies, l.left) : l.text, say(R.string.guide_done));
            r.id = l.id;
            r.key = l.whole && !l.keep && (l.kind == Guide.CHEST || l.kind == Guide.HIDDEN) ? "#" + l.kind : l.id;
            r.done = true;
            r.now = justDone.contains(l.id);
            to.add(r);
        }
        if (!finished.isEmpty()) to.sort((a, b) -> below(a) != below(b) ? below(a) - below(b) : stands(a) - stands(b));
        order.clear();
        for (Row r : to) order.add(key(r));
    }
    /** What is done stands below what is not. Only while more has to be done first it stays where it is ticked off, until the next thing happens. */
    private int below(Row r) { return r.done && !(r.now && now.last) ? 1 : 0; }
    /** Whether a last chance is about what is left here of this kind. */
    private boolean warned(int kind) {
        for (Guide.Line l : lines(FIRST)) if (folds(l) && l.of[kind] > 0) return true;
        return false;
    }
    private static String key(Row r) { return r.key != null ? r.key : r.id != null ? r.id : r.text; }
    /** Where it stood when the page was drawn last: what is done stays there, and what is new comes below. */
    private int stands(Row r) { int at = order.indexOf(key(r)); return at < 0 ? order.size() : at; }
    private static String lower(String t) { return t.substring(0, 1).toLowerCase() + t.substring(1); }
    private String others(Heap p) {
        List<Integer> maps = new ArrayList<>();
        for (Guide.Spot i : p.spots) if (!maps.contains(i.map)) maps.add(i.map);
        return say(maps.size() > (p.here > 0 ? 2 : 1) ? R.string.guide_on_other_floors : R.string.guide_on_other_floor, counted(p.kind, p.elsewhere));
    }
    /** What the page says first, and its small line. */
    private String[] headline() {
        String why = why(), save = " " + say(R.string.guide_save), slot = " " + say(R.string.guide_save_slot), last = say(R.string.guide_is_last), small = now.last ? last : say(lines(WAITS).isEmpty() ? R.string.guide_go_ahead : R.string.guide_has_time);
        if (now.last) for (String t : new String[] { why == null ? null : why + slot, why == null ? null : why + save, why, last + slot, say(R.string.guide_last) + "." + slot, last + save, last })
            if (t != null && wide(t, big(SMALL), false) <= w - 2 * L - 48) { small = t; break; }
        return new String[] { say(now.last ? R.string.guide_do_this : lines(WAITS).isEmpty() ? R.string.guide_now_nothing : R.string.guide_now_calm), small };
    }
    private void before() {
        int down = film.at(GuideFilm.DOWN), up = film.at(GuideFilm.UP);
        String[] head = headline();
        if (up < 4 && was != null && was != now) {          // (it is done, and the gate still shows that it was not)
            Guide.Screen g = now;
            now = was;
            head = headline();
            now = g;
        }
        boolean hot = now.last || up < 4;
        List<Row> l = all(why());
        float band = 108 + (large ? 20 : 0), k = sharp(4), all = lay(l, hot ? NAME : BODY);
        int room = (int) ((h - 14 - band - 8 - 4 - all) / k), want = l.isEmpty() ? room : (hot ? l.size() > 2 ? 74 : l.size() > 1 ? 90 : 104 : l.size() > 1 ? 104 : 124) + (int) Math.max(0, (h - 813) / 8), high = Math.max(LOW, Math.min(hot ? want : Math.min(want, (int) (460 / k)), room));
        GuideScene.Look look = new GuideScene.Look(!hot);
        int shut = hot ? 2 : 0;
        float part = 1;          // part: of the way from the picture before to this one
        if (down == 0) shut = 1;
        if (down == 1) shut = 2;
        if (down >= 2 && down < GuideFilm.END) {
            part = down < 6 ? LOWER[down - 2] : 1;
            look.day = down < 6 ? 1 - (down - 1) * 0.25f : 0;
            look.tall = 1 - part;
            look.left = down < 6 ? 0 : down == 6 ? 1 : 2;
            look.right = down < 7 ? 0 : down == 7 ? 1 : 2;
            look.runs = down > 6;
            look.sand = down < 7 ? 1 : 0.85f - (down - 7) * 0.15f;
        }
        if (up < 4) {
            part = 0;
            look.sun = up == 3 ? 5 : 0;
            if (up >= 2) {
                shut = up == 2 ? 1 : 0;
                look.left = look.right = up == 2 ? 1 : 0;
                look.sand = up == 2 ? 0.5f : 0.75f;
            }
        } else if (up < GuideFilm.END) {
            part = up == 4 ? 0 : up < 8 ? 1 - LOWER[7 - up] : 1;
            look.day = Math.min(1, (up - 4) * 0.25f);
            look.tall = part;
            look.sun = SETS[up - 4];
        }
        if (part == 1 && film.at(GuideFilm.DOWN, GuideFilm.UP) >= GuideFilm.END || stood == 0 || down < 2) stood = high;
        high = Math.round(stood + (high - stood) * part);
        look.flickers = life == 1;
        scene(GuideScene.gate(squares(w, k), high, look), k, 0, 0);
        scene(GuideScene.bars(squares(w, k), high, look.tall, GuideScene.foot(high, look.tall, shut)), k, 0, 0);
        boolean silent = down >= 2 && down < 8 || up >= 4 && up < 8;
        float top = band(high * k + 14, silent ? null : head[0], silent ? null : head[1], 108, null) + 8;
        if (!l.isEmpty()) rows(l, top, hot || all > h - 4 - top ? h - 4 : Math.min(h - 4, top + all + 14 * l.size()), all, down < 2 ? 99 : Math.max(0, down - 8));
    }
    /** So many squares high the picture of the gate is when there is much to say. */
    private static final int LOW = 54;
    /** How far the picture of the gate has shrunk with each step, and how far below its place the sun is while it grows again. */
    private static final float[] LOWER = { 0.27f, 0.53f, 0.8f, 1 };
    private static final int[] SETS = { 11, 11, 8, 5, 3, 1 };
    private static final float TEXT = 142;
    /** How high each of them is, and all of them. */
    private float lay(List<Row> l, float size) {
        float all = 0;
        for (Row r : l) {
            if (r.heading) { all += r.high = 62; continue; }
            float in = w - L - TEXT - (r.done ? 70 : r.act != null ? 40 : 0);
            r.size = big(r.later ? BODY : size);
            while (r.size > LEAST && wrap(r.text, r.size, true, in).size() > 2) r.size = less(r.size);
            r.big = wrap(r.text, r.size, true, in);
            r.small = r.more == null ? new ArrayList<>() : wrap(r.more, big(SMALL), false, in);
            for (Map.Entry<Guide.Where, List<String>> i : r.spots.entrySet()) i.setValue(wrap(name(i.getKey()), big(SMALL), false, w - L - 4 - TEXT - counts(i.getKey(), 0, 0, false)));
            r.high = Math.max(r.done ? 104 : 112, r.big.size() * step(r.size) + r.small.size() * step(big(SMALL)) + listed(r) + (r.done ? 12 : 20));
            all += r.high;
        }
        return all;
    }
    /** Where the words of a row begin that is so high and stands at y. */
    private float words(Row r, float y, float high) { return y + high / 2 - (r.big.size() * step(r.size) + r.small.size() * step(big(SMALL)) + listed(r)) / 2; }
    /** How high the places of an open row are, with the room above them. */
    private float listed(Row r) {
        float high = r.spots.isEmpty() ? 0 : 10;
        for (List<String> i : r.spots.values()) high += i.size() * step(big(SMALL)) + 8;
        return high;
    }
    private static float step(float size) { return Math.round(size * 1.18f); }
    /** Rows between top and end, with a line between two of them; more than there is room for roll. shown: only so many of them are there yet. */
    private void rows(List<Row> l, float top, float end, float all, int shown) {
        boolean more = all - (end - top) > 6 && shown >= l.size();
        if (more) end -= BELOW;
        int real = 0;
        for (Row r : l) if (!r.heading) real++;
        float spare = Math.max(0, (end - top - all) / Math.max(1, real));
        most = more ? all - (end - top) : 0;
        if (more) {
            float at = 0;
            stops.clear();
            for (Row r : l) { stops.add(at); at += r.high; }
            for (int i = 1; i < stops.size(); i++) if (stops.get(i) >= most) { if (!l.get(i - 1).open) most = stops.get(i); break; }      // (so that the last rows can stand whole as well)
            stops.add(most);                                // (the end of an open row that is higher than the window)
        }
        scroll = Math.max(0, Math.min(most, scroll));
        if (opens) {
            float at = 0;
            for (Row r : l) { if (r.open && at + r.high > scroll + end - top) scroll = Math.min(most, at); at += r.high; }
            opens = false;
        }
        roll(top, end);
        float y = top - scroll;
        int below = 0, places = 0;
        float next = 0;
        boolean over = false;
        for (int k = 0; k < Math.min(shown, l.size()); k++) {
            Row r = l.get(k), of = r.heading && k + 1 < l.size() ? l.get(k + 1) : null;
            if (r.heading) {
                boolean ofCut = false;
                if (of != null) {
                    float ofHigh = of.high + spare, ofT = words(of, y + r.high, ofHigh), ofSaid = ofT + of.big.size() * step(of.size);
                    ofCut = cuts(ofT + step(of.size) / 2, of.size) || (!of.open && !of.small.isEmpty() && ofSaid >= top && cuts(ofSaid + (of.small.size() - 0.5f) * step(big(SMALL)), big(SMALL)));
                }
                if ((cuts(y + 36, big(SMALL)) || ofCut) && y > top) { y += r.high; continue; }      // (nor alone, without the row that it is for)
                if (y > top - scroll) rule(L, y - 1, w - 2 * L, RULE);
                text(r.text, L, y + 36, big(SMALL), PALE, true, -1, w - 2 * L);
                y += r.high;
                over = true;
                continue;
            }
            float high = r.high + spare, mid = y + high / 2, leads = r.open ? y + spare / 2 + 56 : mid, small = big(SMALL), t = words(r, y, high);
            float said = t + r.big.size() * step(r.size);
            boolean whole = r.open || r.small.isEmpty() || said < top || !cuts(said + (r.small.size() - 0.5f) * step(small), small);       // (a sentence is there to its end, or not yet)
            boolean cutOff = y > top && (cuts(t + step(r.size) / 2, r.size) || !whole);
            if ((y + high > end + 12 || cutOff) && below++ == 0) next = y - top + scroll;
            if (cutOff) { y += high; continue; }      // (a row with a second line is shown whole, or not yet)
            if (y > top - scroll && !over) rule(L, y - 1, w - 2 * L, RULE);
            over = false;
            float tall = GuideArt.height(r.art) * sharp(r.k), ax = 72 - GuideArt.width(r.art) * sharp(r.k) / 2, ay = leads - tall / 2;
            if (more) ay = Math.max(y + 8, Math.min(Math.max(ay, Math.min(top + 6, y + high - tall - 8)), end - tall - 6));      // (of a row that is cut, the drawing stays beside what is there of its words)
            boolean chest = r.art.equals(GuideArt.CHEST), hidden = r.art.equals(GuideArt.GLINT);
            if (r.id == null && (chest || hidden) && opens(hidden)) opening(film.at(GuideFilm.CHEST, GuideFilm.LAST), r.k, ax, ay);
            else art(r.art, r.k, ax, ay);
            float in = w - L - TEXT;
            lines(r.big, TEXT, t, r.size, step(r.size), r.done ? DIM : INK, true, in);
            if (whole) lines(r.small, TEXT, said, small, step(small), DIM, false, in);
            float at = t + r.big.size() * step(r.size) + r.small.size() * step(small) + 10;
            for (Map.Entry<Guide.Where, List<String>> i : r.spots.entrySet()) {
                float line = i.getValue().size() * step(small);
                if (at > top && cuts(at + line - step(small) / 2, small)) places++;       // (a place is there with all of its name, or not yet)
                else {
                    lines(i.getValue(), TEXT, at, small, step(small), PALE, false, in);
                    counts(i.getKey(), w - L - 4, at + line / 2, true);
                }
                at += line + 8;
            }
            if (r.done) art(GuideArt.CHECK, 4, w - L - GuideArt.width(GuideArt.CHECK) * sharp(4), mid - GuideArt.height(GuideArt.CHECK) * sharp(4) / 2 - (r.now && film.at(GuideFilm.UP, GuideFilm.DONE) == 0 ? 2 * sharp(4) : 0));
            else if (r.act != null) {
                if (r.open) head(w - L - 12, leads, 90, 13, 6, PALE); else arrow(mid);
                if (end - y > 60) touch(0, y, w, Math.min(y + high, end), r.act);
            }
            y += high;
        }
        rolled(top, end);
        if (places > 0) below(many(R.plurals.guide_places_below, places), end, scroll + (end - top) / 2);
        else if (below > 0) below(many(R.plurals.guide_more_below, below), end, next > scroll + 1 ? next : scroll + (end - top) / 2);
    }
    private void below(int n, float end) { if (n > 0) below(many(R.plurals.guide_more_below, n), end, scroll + Math.max(140, end - 200)); }
    /** Below what rolls, how many more rows there are; a touch there rolls on to here. */
    private void below(String t, float end, float to) {
        float is = wide(t, big(SMALL), true), x = w / 2 - is / 2 - 20;
        text(t, x, end + BELOW / 2 + 2, big(SMALL), GOLD, true, -1, w - 2 * L);
        head(x + is + 34, end + BELOW / 2, 90, 13, 6, GOLD);
        touch(0, end, w, h, () -> scroll = Math.min(most, to));
    }
    /** How high the line is that says how many more rows there are. */
    private static final float BELOW = 48;
    /** What follows rolls between these two. */
    private void roll(float top, float end) {
        c.save();
        clip = most > 0 ? top : 0;
        clipEnd = end;
        if (most <= 0) return;
        c.clipRect(0, top, w, end);
    }
    private void rolled(float top, float end) {
        c.restore();
        clip = 0;
        if (most <= 0) return;                              // (how far down it is, at its side)
        float room = end - top - 16, part = Math.max(60, room * (end - top) / (end - top + most)), t = top + 8 + (room - part) * scroll / most;
        fill.setColor(OPEN);
        c.drawRoundRect(w - 11, t, w - 5, t + part, 3, 3, fill);
    }
    /** In the line under the map, the drawing of a kind of things before their number: one of them opens there when some were found. */
    private void one(String art, float k, float x, float y) {
        boolean hides = art.equals(GuideArt.GLINT);
        if ((hides || art.equals(GuideArt.CHEST)) && moves.taken[hides ? GuideMoves.HIDDEN : GuideMoves.CHEST] > 0) moves.opens(hides, 0, sharp(k), Math.round(x), Math.round(y), true);
        else art(art, k, x, y);
    }

    // ---- behind you ----

    private static int left(Guide.Finds p) { return p.all - p.found - p.lost - p.later; }
    private static int left(Guide.Place p) { return left((Guide.Finds) p) + left(p.hidden); }
    private static int lost(Guide.Place p) { return p.lost + p.hidden.lost; }
    private static boolean finds(Guide.Place p) { return p.all + p.hidden.all > 0; }
    /** How many things are left at the places that the party has left; hidden: of those only what lies hidden. */
    private int behind(boolean hidden) {
        int n = 0;
        for (Guide.Place p : now.back) if (!p.here) n += hidden ? left(p.hidden) : left(p);
        return n;
    }
    /** The same with what is left where the party is. */
    private int open(boolean hidden) {
        int n = behind(hidden);
        for (Guide.Place p : now.back) if (p.here) n += hidden ? left(p.hidden) : left(p);
        return n;
    }
    /** Whether this game has hidden things that the player knows of. */
    private boolean hides() {
        for (Guide.Place p : now.back) if (p.hidden.all > 0) return true;
        return false;
    }
    private int fresh(Guide.Place p) {
        int n = 0;
        for (int i : p.fresh) if (!known.contains(i)) n++;
        return n;
    }
    private int fresh() {
        int n = 0;
        for (Guide.Place p : now.back) n += fresh(p);
        return n;
    }
    private boolean freshHidden() {
        for (Guide.Place p : now.back) if (fresh(p) > left((Guide.Finds) p)) return true;
        return false;
    }
    private int look(Guide.Place p) { return looks.getOrDefault(p.area, 0); }
    /** Its kind, and which one of its kind it is, in the order of the story: so each island always looks the same. */
    private int[] isle(Guide.Place p) {
        int n = 0;
        for (Guide.Place i : now.back) { if (i.area == p.area) break; if (look(i) == look(p)) n++; }
        return new int[] { look(p), n };
    }
    /** Whether some of what is left there is lost by going on. */
    private static boolean lasts(Guide.Place p) { return p.last && left(p) > 0; }
    /** What can be had first, what is lost by going on at the top, then what has just opened up, most of it first; then where the party is, what waits for the story, what is lost. */
    private int rank(Guide.Place p) { return left(p) > 0 && !p.here ? lasts(p) ? -1 : fresh(p) > 0 ? 0 : 1 : p.here ? 2 : p.later + p.hidden.later > 0 ? 3 : lost(p) > 0 ? 4 : 5; }
    private void behind() {
        int fresh = fresh(), left = behind(false), hidden = behind(true), gone = 0, done = 0;
        List<Guide.Place> l = new ArrayList<>(), after = new ArrayList<>();
        for (Guide.Place p : now.back) {
            gone += lost(p);
            boolean ended = rank(p) == 5 || !finds(p);
            if (ended) done++;
            if (ended && !p.here) { if (whole) after.add(p); }
            else if (left(p) + p.later + p.hidden.later > 0 || lost(p) == 0 || p.here && film.at(GuideFilm.CHEST) < GuideFilm.END) l.add(p);
        }
        int ended = after.size();
        if (lost) for (Guide.Place p : now.back) if (lost(p) > 0) after.add(p);
        l.sort((a, b) -> rank(a) != rank(b) ? rank(a) - rank(b) : left(b) - left(a));
        List<GuideLive.Stop> foes = foes();
        int near = open(false) - left;
        boolean fight = left + near == 0 && fresh == 0 && !foes.isEmpty();       // (nothing else is left: the page is about them)
        String t = fight ? many(R.plurals.guide_foes_open, foes(foes)) : fresh > 0 ? many(freshHidden() ? R.plurals.guide_things_unlocked : R.plurals.guide_no_longer_locked, fresh) : near > 0 ? many(open(true) > 0 ? R.plurals.guide_things_left : R.plurals.guide_left, left + near)
                : left > 0 ? many(hidden > 0 ? R.plurals.guide_things_behind : R.plurals.guide_chests_behind, left)
                : say(hides() ? R.string.guide_nothing_behind : R.string.guide_none_behind);
        float bottom = 12 + 108 + (large ? 20 : 0), top = bottom + 9, k = sharp(4);
        int sq = Math.max(33, Math.min(42, (int) ((h - top) / 5 / k)));
        pitch = sq * k;
        int names = foes.isEmpty() || fight ? 0 : 1;
        float foot = (done > 0 ? 90 : 0) + (gone > 0 ? 90 : 0) + (done + gone > 0 ? 20 : 0), all = (l.size() + foes.size() + names + after.size()) * pitch + foot;
        float end = all - (h - top) > 6 ? h - BELOW : h;
        most = end < h ? all - (end - top) : 0;
        scroll = Math.max(0, Math.min(most, scroll));
        int below = 0;
        for (int i = 0, n = l.size() + foes.size() + names + after.size(); i < n; i++) if ((names == 0 || i != l.size()) && top - scroll + (i + 1) * pitch > end + 20) below++;
        for (int i = 0; i < (done > 0 ? 1 : 0) + (gone > 0 ? 1 : 0); i++) if (top - scroll + all - foot + (i + 1) * 90 > end + 20) below++;
        List<int[]> isles = new ArrayList<>();
        if (!fight) for (Guide.Place p : l) isles.add(isle(p));
        if (names > 0) isles.add(null);
        for (GuideLive.Stop s : foes) isles.add(s.place >= 0 ? isle(place(s.place)) : (s.place & 1) == 0 ? new int[] { GuideScene.OUTDOORS, -s.place / 2 } : null);
        if (fight) for (Guide.Place p : l) isles.add(isle(p));
        for (Guide.Place p : after) isles.add(isle(p));
        roll(bottom + 2, end);
        scene(GuideScene.sea(isles, sq, squares(Math.max(all, h - top) + 10, k)), k, 0, top - 10 - scroll);
        float y = top - scroll;
        if (!fight) y = places(l, l.size(), bottom, y);
        for (int i = -names; i < foes.size(); i++) {
            if (y + 20 > bottom && y < end) foes(foes, i, y);
            y += pitch;
        }
        if (fight) y = places(l, l.size(), bottom, y);
        y = places(after, ended, bottom, y);
        float x = GuideScene.SEA * k + 6;
        if (done > 0) {
            text(many(R.plurals.guide_places_done, done), x, y + 50, big(SMALL), DIM, false, -1, w - L - 40 - x);
            head(w - L - 12, y + (whole ? 54 : 46), whole ? -90 : 90, 13, 6, DIM);
            touch(0, y, w, y + 90, () -> whole = !whole);
            y += 90;
        }
        if (gone > 0) {
            text(say(R.string.guide_lost_all, thousands.format(gone)), x, y + 50, big(SMALL), DIM, false, -1, w - L - 40 - x);
            head(w - L - 12, y + (lost ? 54 : 46), lost ? -90 : 90, 13, 6, DIM);
            touch(0, y, w, y + 90, () -> lost = !lost);
        }
        rolled(bottom + 2, end);
        below(below, end);
        boolean red = false;
        for (Guide.Place p : l) red |= lasts(p);
        String total = thousands.format(left + near), also = fresh > 0 && near > 0 ? say(R.string.guide_in_all_here, total, thousands.format(near)) : fresh > 0 && left > fresh ? say(R.string.guide_in_all, total) : near == 0 ? null : left > 0 ? say(R.string.guide_split, thousands.format(left), thousands.format(near)) : many(R.plurals.guide_all_here, near);
        band(12, t, also != null ? also : fight ? enough(foes.size()) : left > 0 || fresh > 0 ? say(red ? R.string.guide_red : R.string.guide_way) : say(R.string.guide_so_far_done), 108, null);
    }
    private String enough(int places) {
        int ahead = now.live.elsewhere;
        return ahead > 0 ? many(R.plurals.guide_foes_ahead, ahead) : ahead < 0 ? say(R.string.guide_foes_so_far) : context.getResources().getQuantityString(R.plurals.guide_foes_enough, places);
    }
    /** One place below the other; from the one with this number on they say only what is lost there. Returns where they end. */
    private float places(List<Guide.Place> l, int lost, float bottom, float y) {
        for (int i = 0; i < l.size(); i++, y += pitch) if (y + 20 > bottom && y < clipEnd) place(l.get(i), y, i >= lost);
        return y;
    }
    /** One place in the list: its name, and below it what was found there and what is not, one by one. */
    private void place(Guide.Place p, float y, boolean gone) {
        float add = (pitch - 136) / 2, x = GuideScene.SEA * sharp(4) + 2, mid = y + add + (large ? 100 : 92), top = y + add + (large ? 37 : 42);
        int left = left(p), later = p.later + p.hidden.later;
        boolean full = left + later + lost(p) == 0;
        float side = !gone && full && finds(p) ? w - 84 - 50 : gone || left == 0 ? w - L : w - L - arrowWide() - 27 - 76 - (wide(thousands.format(left), big(NUMBER), true) - 36);
        float is = name(p.name, x, top, gone || rank(p) > 2 ? PALE : INK, side - x - (p.here ? 60 : 0), w - L - x - (p.here ? 60 : 0));
        if (p.here) artAt(GuideArt.HERE, 3, x + is + 34, top);
        if (!gone && !slices(top, 22) && lasts(p)) {        // (red as in the first tile, at the corner of its island)
            box(10, top - 22, 50, top + 22, 10, CORAL);
            fill.setColor(DARK);
            c.drawRect(27, top - 14, 33, top + 4, fill);
            c.drawRect(27, top + 8, 33, top + 14, fill);
        }
        if (gone) {
            text(missed(p), x, mid, big(SMALL), DIM, false, -1, w - L - arrowWide() - 27 - x);
            arrow(mid);
            if (seen(y)) touch(0, y, w, y + pitch, () -> { opened = p.area; go(PLACE); });
            return;
        }
        if (left > 0 && cuts(mid, big(NUMBER))) { if (seen(y)) touch(0, y, w, y + pitch, () -> { opened = p.area; go(PLACE); }); return; }        // (only the name: its number has no room yet)
        if (!finds(p)) { if (p.here) text(say(R.string.guide_you), x, mid, big(SMALL), GOLD, false, -1, w - L - x); return; }
        float r = w - L - arrowWide() - 27, end = r;
        int at = p.here ? film.at(GuideFilm.CHEST, GuideFilm.LAST) : GuideFilm.END;
        Guide.Place before = at < 3 || at > 5 || was == null ? null : placeOf(was, p.area);
        arrow(mid);
        if (full) {
            if (p.here && film.at(GuideFilm.LAST) < GuideFilm.END) {
                if (at >= 6) coin(GuideArt.medal("chest", at >= 10), at >= 10, at == 6 || at == 10 ? 0.1f : at == 7 || at == 9 || at == 11 ? 0.55f : 1, 3, w - 84, mid, at == 10 || at == 11 ? 4 : 0, at - 11);
            } else if (!slices(mid, GuideArt.height(GuideArt.medal("chest", true)) * sharp(3) / 2)) artAt(GuideArt.medal("chest", true), 3, w - 84, mid);
            end = w - 84 - 50;
        } else if (left > 0) end = r - (before == null ? text(thousands.format(left), r, mid, big(NUMBER), INK, true, 1, 200) : wide(thousands.format(left), big(NUMBER), true)) - 14;
        if (before != null) reel(thousands.format(left(before)), left > 0 ? thousands.format(left) : null, r, mid, big(NUMBER), 1, at - 2);
        if (p.here) {
            float is2 = wide(say(R.string.guide_you), big(SMALL), false);
            boolean room = end - x > is2 + 130;
            if (room || at >= GuideFilm.END) text(say(R.string.guide_you), room ? end : x, mid, big(SMALL), GOLD, false, room ? 1 : -1, end - x);
            if (!room && at >= GuideFilm.END) end = x;
            else if (room) end -= is2 + 20;
        }
        if (end <= x) { }
        else if (left > 0 || full || p.found + p.hidden.found > 0 && later == 0 && lost(p) == 0) trail(p, x + 2, mid, end);
        else text(later > 0 ? say(R.string.guide_later_row, thousands.format(later)) : missed(p), x, mid, big(SMALL), DIM, false, -1, Math.min(end, r) - x);
        if (seen(y)) touch(0, y, w, y + pitch, () -> { opened = p.area; go(PLACE); });
    }
    /** The name of a row: on one line, or on two when it is longer than that in the smallest letters. room: how wide its first line can be, which stands above the
     *  number of the row: a third line would run into what is below the name. Returns how wide it is. */
    private float name(String t, float x, float y, int color, float max, float room) {
        if (wide(t, LEAST, true) <= max) return text(t, x, y, big(NAME), color, true, -1, max);
        List<String> two = wrap(t, LEAST, true, max);
        int at = two.size() < 3 ? -1 : t.lastIndexOf(' ');
        while (at > 0 && wide(t.substring(0, at), LEAST, true) > room) at = t.lastIndexOf(' ', at - 1);
        if (at > 0 && wide(t.substring(at + 1), LEAST, true) <= max) two = List.of(t.substring(0, at), t.substring(at + 1));
        lines(two, x, y - two.size() * 18 - (large ? 0 : 5), LEAST, 36, color, true, room);
        return at > 0 ? Math.max(max, wide(two.get(0), LEAST, true)) : max;
    }
    /** Whether so much of the row at y is to be seen that a finger can mean it. */
    private boolean seen(float y) { return Math.min(clipEnd, y + pitch) - Math.max(y, clip) >= 60; }
    /** The fewest places to go to for all enemies that were never beaten. */
    private List<GuideLive.Stop> foes() {
        List<GuideLive.Stop> to = new ArrayList<>();
        if (now.live != null) for (GuideLive.Stop s : now.live.stops) {
            GuideLive.Stop same = null;                         // (two countries, or two seas, have one name here)
            for (GuideLive.Stop i : to) if (s.place < 0 && i.place < 0 && (s.place & 1) == (i.place & 1)) same = i;
            if (same == null) { if (s.place < 0 || place(s.place) != null) to.add(s); continue; }
            GuideLive.Stop both = new GuideLive.Stop();
            both.place = same.place;
            both.enemies = same.enemies + s.enemies;
            both.rare = same.rare + s.rare;
            both.floors = same.floors;
            to.set(to.indexOf(same), both);
        }
        return to;
    }
    private int foes(List<GuideLive.Stop> l) {
        int n = 0;
        for (GuideLive.Stop s : l) n += s.enemies;
        return n;
    }
    /** One of these places, with a mark for each enemy; -1: how many there are in all. */
    private void foes(List<GuideLive.Stop> l, int i, float y) {
        float add = (pitch - 136) / 2, x = GuideScene.SEA * sharp(4) + 2, mid = y + add + (large ? 100 : 92), top = y + add + (large ? 37 : 42), r = w - L - arrowWide() - 27;
        if (i < 0) {
            artAt(GuideArt.FOE, 5, GuideScene.MIDDLE * sharp(4), y + pitch / 2);
            String all = many(R.plurals.guide_foes_open, foes(l));
            if (wide(all, LEAST, true) > w - L - x) {       // (on a narrow page it goes on in a second line)
                List<String> head = wrap(all, LEAST, true, w - L - x), rest = wrap(enough(l.size()), LEAST, false, w - L - x);
                float from = y + (pitch - (head.size() + rest.size()) * 36) / 2;
                lines(head, x, from, LEAST, 36, GOLD, true, w - L - x);
                lines(rest, x, from + head.size() * 36, LEAST, 36, DIM, false, w - L - x);
                return;
            }
            List<String> two = wrap(enough(l.size()), big(SMALL), false, w - L - x);
            boolean more = two.size() > 1;                  // (then all of it is a little closer, and the room above stays)
            if (more) two = wrap(enough(l.size()), LEAST, false, w - L - x);
            text(all, x, more ? y + add + 32 : top, big(NAME), GOLD, true, -1, w - L - x);
            lines(two, x, more ? y + add + 54 : mid - step(big(SMALL)) / 2, more ? LEAST : big(SMALL), more ? 38 : step(big(SMALL)), DIM, false, w - L - x);
            return;
        }
        GuideLive.Stop s = l.get(i);
        if (s.place < 0 && (s.place & 1) != 0) artAt(GuideArt.SEA_FOE, 5, GuideScene.MIDDLE * sharp(4), y + pitch / 2);
        String name = s.place >= 0 ? place(s.place).name : say((s.place & 1) == 0 ? R.string.guide_outdoors : R.string.guide_at_sea);
        name(name, x, top, INK, r - 40 - wide(thousands.format(s.enemies), big(NUMBER), true) - x, w - L - x);
        float end = r - text(thousands.format(s.enemies), r, mid, big(NUMBER), INK, true, 1, 200) - 14;
        if (cuts(mid, big(NUMBER))) return;
        if (s.place == rare) text(many(R.plurals.guide_foes_rare, s.rare), x, mid, big(SMALL), DIM, false, -1, end - x);
        else {
            String art = s.place < 0 && (s.place & 1) != 0 ? GuideArt.SEA_FOE : GuideArt.FOE;
            float each = Math.max(36, Math.min(40, (end - x) / s.enemies));
            int fits = Math.min(s.enemies, (int) ((end - x - 16) / each));
            if (fits < s.enemies) fits--;                   // (and three dots: these are not all)
            for (int n = 0; n < 3 && fits < s.enemies; n++) dot(x + 8 + fits * each + n * 14, mid, 6, PALE);
            for (int n = 0; n < fits; n++) art(art, 2, x + 2 + n * each, mid - GuideArt.height(art) * sharp(2) / 2);
        }
        if (s.rare == 0) return;
        head(w - L - 12, mid, s.place == rare ? -90 : 90, 13, 6, PALE);
        if (seen(y)) touch(0, y, w, y + pitch, () -> rare = rare == s.place ? Integer.MIN_VALUE : s.place);
    }
    private String missed(Guide.Place p) { return many(p.lost > 0 ? R.plurals.guide_missed : R.plurals.guide_missed_hidden, lost(p)); }
    /** A gold square for each thing that was found, a small chest for each one that was not, and dots as far as the number. */
    private void trail(Guide.Place p, float x, float y, float end) {
        if (slices(y, 14)) return;
        int found = p.found + p.hidden.found, chests = left((Guide.Finds) p), left = left(p);
        float side = 12, step = 16, each = 36, room = end - x - 10;
        if (found * step + left * each > room) { side = 8; step = 12; }
        if (found * step + left * each > room) each = 30;
        int fits = Math.max(1, Math.min(left, (int) ((room - Math.min(found * step, room / 2)) / each))), dots = Math.min(found, (int) ((room - fits * each) / step));
        boolean some = fits < left && fits > 1;             // (and three dots: these are not all)
        if (some) fits--;
        int at = p.here ? film.at(GuideFilm.CHEST, GuideFilm.LAST) : GuideFilm.END;
        for (int i = 0; i < dots; i++) if (i < dots - 1 || at < 3 || at > 4) dot(x + i * step, y, side, GOLD);
        if (dots > 0 && (at == 3 || at == 4)) {             // (what was taken shrinks to its square, and the others move up to it)
            float mx = x + (dots - 1) * step + side / 2;
            dot(mx - (at == 3 ? 12 : 8), y, at == 3 ? 24 : 16, LIT);
            if (at == 3) rays(3, mx, y, sharp(2));
        }
        x += dots * step + (dots > 0 ? 4 : 0);
        float push = at < 3 || at > 7 ? 0 : (each - step - 4) * (at < 5 ? 1 : (8 - at) * 0.25f);
        for (int i = 0; i < Math.min(fits, left); i++, x += each) {
            boolean hidden = i >= chests;
            if (p.here && opens(hidden) && i == (hidden ? chests : 0)) opening(at, 2, x, y - 13);
            else art(hidden ? GuideArt.GLINT : GuideArt.CHEST, 2, x + push, y - 13);
        }
        if (some) for (int n = 0; n < 3; n++) dot(x + 6 + n * 12, y, 6, PALE);
        else for (float q = end - 32; q >= x + 4; q -= 20) dot(q, y, 4, WAY);
    }

    /** All about one place. */
    private void place() {
        Guide.Place p = place(opened);
        if (p == null) { go(BEHIND); behind(); return; }
        Guide.Finds hid = p.hidden;
        float bottom = 12 + 108 + (large ? 20 : 0), top = bottom + 9, k = sharp(4), x = GuideScene.SEA * k + 6, in = w - L - x, y = top + 12;
        int sq = Math.max(33, Math.min(42, (int) ((h - top) / 5 / k)));
        List<int[]> isles = new ArrayList<>();
        isles.add(isle(p));
        float need = place(p, x, y, in, false);
        most = need > h - 16 ? need - h + 16 : 0;
        scroll = Math.max(0, Math.min(most, scroll));
        roll(bottom + 2, h);
        scene(GuideScene.sea(isles, sq, squares(h - top + 10, k)), k, 0, top - 10);
        place(p, x, y - scroll, in, true);
        rolled(bottom + 2, h);
        int all = p.all + hid.all, found = p.found + hid.found;
        band(12, p.name, p.here ? say(R.string.guide_you) : all > 0 ? say(R.string.guide_found, found, all) : null, 108, () -> go(BEHIND));
    }
    /** What stands beside its island, from y on; returns where it ends. */
    private float place(Guide.Place p, float x, float y, float in, boolean draw) {
        Guide.Finds hid = p.hidden;
        for (int i = 0; i < 2; i++) {
            Guide.Finds f = i == 0 ? p : hid;
            if (f.all == 0) continue;
            int kind = i == 0 ? Guide.CHEST : Guide.HIDDEN, later = f.later - f.soon;
            String t = later > 0 ? withLater(kind, f.found, f.all, later, big(SMALL), false, in) : null;
            if (draw) text(say(i == 0 ? R.string.guide_of_chests : hid.all == p.all + hid.all ? R.string.guide_of_hidden_things : R.string.guide_of_hidden, f.found, f.all), x, y + 26, big(NAME), INK, true, -1, in);
            y += 58;
            if (later > 0 && t != null) {
                if (draw) text(t, x, y + 16, big(SMALL), DIM, false, -1, in);
                y += 46;
            }
            float side = 16 * sharp(3), step = side + 8;
            int each = Math.max(1, (int) ((in + 8) / step)), rows = (f.all + each - 1) / each;
            if (draw) things(kind, f.found, f.all - f.found - f.lost, f.lost, x, y, each, step, p.here);
            y += rows * (13 * sharp(3) + 10) + 18;
        }
        for (Row r : about(p)) {
            List<String> name = wrap(r.text, big(BODY), true, in), more = r.more == null ? new ArrayList<>() : wrap(r.more, big(SMALL), false, in);
            if (draw) {
                rule(x, y, in, RULE);
                lines(name, x, y + 16, big(BODY), step(big(BODY)), INK, true, in);
                lines(more, x, y + 16 + name.size() * step(big(BODY)), big(SMALL), step(big(SMALL)), DIM, false, in);
            }
            y += 16 + name.size() * step(big(BODY)) + more.size() * step(big(SMALL)) + 18;
        }
        return y;
    }
    private void things(int kind, int found, int left, int lost, float x, float y, int each, float step, boolean here) {
        boolean hides = kind == Guide.HIDDEN;
        for (int i = 0; i < found + left + lost; i++) {
            float ax = x + i % each * step, ay = y + i / each * (13 * sharp(3) + 10);
            if (here && i == found && left > 0 && opens(hides)) opening(film.at(GuideFilm.CHEST, GuideFilm.LAST), 3, ax, ay);
            else art(i < found ? hides ? GuideArt.TAKEN : GuideArt.OPENED : i < found + left ? art(kind) : hides ? GuideArt.GONE : GuideArt.MISSED, 3, ax, ay);
        }
    }
    /** What is lost there, and what is not: never in one sentence. */
    private List<Row> about(Guide.Place p) {
        Guide.Finds hid = p.hidden;
        int left = left((Guide.Finds) p), more = left(hid), gone = lost(p);
        List<Row> l = new ArrayList<>();
        if (!finds(p)) { l.add(row(GuideArt.CHECK, say(R.string.guide_all_found), null)); return l; }
        if (gone > 0) {
            List<String> missed = new ArrayList<>(p.missed);
            missed.addAll(hid.missed);
            int same = p.missedElsewhere.size() + hid.missedElsewhere.size();     // (a list with a gap would say that the rest was not missed)
            l.add(row(p.lost == 0 ? GuideArt.GONE : GuideArt.MISSED, missed.size() == gone ? TextUtils.join(", ", missed) : missed(p),
                    same == 0 ? context.getResources().getQuantityString(p.lost > 0 ? R.plurals.guide_older : R.plurals.guide_older_hidden, gone) : say(same < gone ? hid.lost > 0 ? R.string.guide_missed_some_any : R.string.guide_missed_some : hid.lost > 0 ? R.string.guide_missed_same : R.string.guide_missed_chest)));
        }
        if (p.call != null) l.add(row(p.soon == 0 ? GuideArt.GLINT : GuideArt.CHEST, p.call.text, p.call.more));       // (a warning asks for them: the same words)
        else if (left + more > 0)
            l.add(row(left == 0 ? GuideArt.GLINT : GuideArt.CHEST, left > 0 && more > 0 ? say(R.string.guide_both_still, counted(Guide.CHEST, left), counted(Guide.HIDDEN, more)) : left > 0 ? many(R.plurals.guide_can_open, left) : many(R.plurals.guide_hidden_still, more),
                    p.here ? say(R.string.guide_can_get_sub) : context.getResources().getQuantityString(R.plurals.guide_go_back, left + more)));
        else if (gone == 0 && p.later + hid.later > 0) l.add(row(GuideArt.LOCK, later(p.later, hid.later, p.here), null));
        else if (gone == 0) l.add(row(GuideArt.CHECK, say(R.string.guide_all_found), null));
        return l;
    }

    // ---- the achievements ----

    private int earned() {
        int n = 0;
        for (Guide.Goal g : now.goals) { int own = 0; for (int[] i : g.steps) own += i[1]; n += g.steps.isEmpty() ? g.earned ? 1 : 0 : own; }
        return n;
    }
    /** All that there are; of those of the story that are still to come only one. */
    private int all() {
        int n = 0;
        for (Guide.Goal g : now.goals) n += Math.max(1, g.steps.size());
        return n;
    }
    private static boolean counts(Guide.Goal g) { return !g.story && (g.goal > 0 || g.kind == Guide.CHESTS || g.kind == Guide.BESTIARY); }
    /** How near it is; -1: that stays hidden. */
    private static float near(Guide.Goal g) { return g.earned ? -2 : g.goal > 0 ? (float) g.now / g.goal : -1; }
    private static List<int[]> steps(Guide.Goal g) {
        if (!g.steps.isEmpty()) return g.steps;
        List<int[]> to = new ArrayList<>();
        to.add(new int[] { g.goal, g.earned ? 1 : 0 });
        return to;
    }
    private static String sign(Guide.Goal g) { return GuideArt.stands(g.name == null ? g.kind == Guide.CHESTS ? "treasure_box" : g.kind == Guide.BESTIARY ? "picture_book" : g.kind == Guide.LEVEL ? "level_all" : "" : g.name); }
    private String label(Guide.Goal g) {
        switch (g.name == null ? "" : g.name) {                 // (short, and as careful as the words in the list: it may be ahead)
        case "job_master": return say(now.game == 3 ? R.string.guide_row_job : R.string.guide_row_jobs);
        case "get_hidden_item": return say(R.string.guide_row_hidden);
        case "area_visit": return say(R.string.guide_row_places);
        case "word_master": return say(R.string.guide_row_words);
        case "all_summon": return say(R.string.guide_row_summons);
        case "magic_learning": case "blue_magic_master": return say(R.string.guide_row_learned);
        case "magicite_collect": return say(R.string.guide_row_rare);
        case "machinery_master": return say(R.string.guide_row_tools);
        case "monk_master": return say(R.string.guide_row_fighter);
        case "samurai_master": return say(R.string.guide_row_fighter_2);
        case "wild_master": return say(R.string.guide_row_styles);
        case "coliseum_champion": return say(R.string.guide_row_arena);
        default:
        }
        switch (sign(g)) {
        case "chest": return say(R.string.guide_row_chests);
        case "book": return say(R.string.guide_row_book);
        case "foe": return say(R.string.guide_row_foes);
        case "coin": return say(R.string.guide_row_gil);
        case "level": return say(R.string.guide_row_level);
        default: return g.text;
        }
    }
    private String howFar(Guide.Goal g) {
        String n = thousands.format(g.now);
        return g.kind == Guide.LEVEL && g.goal > 0 ? say(R.string.guide_level_now, n) : g.goal > 0 ? say(R.string.guide_of_all, n, thousands.format(g.goal)) : say(R.string.guide_up_to_now, n);
    }
    private void goals() {
        List<Guide.Goal> own = new ArrayList<>(), coins = new ArrayList<>(), story = new ArrayList<>();
        for (Guide.Goal g : now.goals) (g.story ? story : counts(g) && g.now > 0 ? own : coins).add(g);
        Map<Guide.Goal, Float> nears = new HashMap<>();
        for (Guide.Goal g : own) { Guide.Goal old = goalsBefore == null || g.name == null ? null : goal(goalsBefore, g.name); nears.put(g, near(old == null ? g : old)); }
        own.sort((a, b) -> Float.compare(nears.get(b), nears.get(a)));
        float k = sharp(4), foot = h - 176, first = 12 + 104 + (large ? 20 : 0) + 4;
        int fit = Math.min(own.size(), Math.min(4, (int) ((foot + 8 - first) / (large ? 140 : 117)))), rowed = film.at(GuideFilm.GOAL), coined = film.at(GuideFilm.COIN);
        coins.addAll(0, own.subList(fit, own.size()));
        own = own.subList(0, fit);
        inRows.clear();
        for (Guide.Goal g : own) if (g.name != null) inRows.add(g.name);
        List<String> arts = new ArrayList<>(), others = new ArrayList<>();
        int part = 0, turns = -1;
        String blank = null;
        for (Guide.Goal g : story) arts.add(GuideArt.medal(g.earned ? String.valueOf(++part) : "?", g.earned, true));
        for (Guide.Goal g : coins) for (int[] i : steps(g)) {
            if (coined < GuideFilm.END && g.name != null && g.name.equals(just) && g.steps.indexOf(i) == justStep) { turns = others.size(); blank = GuideArt.medal(sign(g), false, true); }
            others.add(GuideArt.medal(sign(g), i[1] != 0, true));
        }
        scene(GuideScene.shelves(squares(w, k), squares(h - foot, k), lantern(others)), k, 0, foot);
        Guide.Goal near = own.isEmpty() || nears.get(own.get(0)) < 0 ? null : own.get(0), done = just != null && inRows.contains(just) ? goal(now.goals, just) : null;
        if (done != null && rowed >= 8) band(12, hadText(done), say(R.string.guide_just_now), 104, null);
        else if (near == null) band(12, say(R.string.guide_achievements), many(R.plurals.guide_earned_all, earned()), 104, null);
        else {
            Guide.Goal old = goalsBefore == null || near.name == null ? null : goal(goalsBefore, near.name);
            if (old != null) near = old;
            band(12, near.text, say(R.string.guide_closest, howFar(near)), 104, null);
        }
        float high = fit == 0 ? 0 : Math.min(170, (foot + 8 - first) / fit);
        for (int i = 0; i < fit; i++) goal(own.get(i), first + i * high, high);
        shelf(foot + 74, say(R.string.guide_row_story), arts, false, coined < GuideFilm.END && just == null ? part - 1 : -1, GuideArt.medal("?", false, true));
        shelf(foot + 148, say(R.string.guide_row_others), others, true, turns, blank);
        touch(0, foot, w, h, () -> go(LIST));
    }
    /** A goal that was reached just now, in words. */
    private String hadText(Guide.Goal g) {
        Guide.Goal old = goalsBefore == null ? null : goal(goalsBefore, g.name);
        return "level_all".equals(g.name) && justStep < g.steps.size() ? say(R.string.guide_level_had, thousands.format(g.steps.get(justStep)[0])) : old == null ? g.text : old.text;
    }
    /** One that is counted: how far it is, with the coins on the way that are earned and the next one at its end. */
    private void goal(Guide.Goal g, float y, float high) {
        String art = sign(g).equals("level") ? GuideArt.LEVEL : sign(g).equals("job") ? GuideArt.PERSON : sign(g).equals("chest") ? GuideArt.CHEST : sign(g).equals("foe") ? GuideArt.FOE : sign(g).equals("book") ? GuideArt.BOOK : GuideArt.medal(sign(g), true);
        float add = (high - 131) / 2, mid = y + add + 47, end = w - L - 38, x = 106, from = Math.max(400, w * 0.42f), side = sharp(4), under = mid + 55 + (side - 4) * 10;
        if (w < 700) from = 388;
        artAt(art, GuideArt.width(art) > 17 ? 3 : 4, 56, y + high / 2);
        text(label(g), x, y + add + 42, big(SMALL), INK, false, -1, from - x - 24);
        int at = g.name != null && g.name.equals(just) ? film.at(GuideFilm.GOAL) : GuideFilm.END;
        Guide.Goal old = at < 3 && goalsBefore != null ? goal(goalsBefore, g.name) : null;
        if (old != null) reel(thousands.format(old.now), thousands.format(g.now), x, y + add + 87, big(NAME), -1, at + 1);
        else text(thousands.format(g.now), x, y + add + 87, big(NAME), INK, true, -1, from - x - 10);
        List<int[]> all = steps(g), had = new ArrayList<>();
        int[] next = all.get(all.size() - 1);
        for (int i = all.size() - 1; i >= 0; i--) if (all.get(i)[1] == 0) next = all.get(i);
        if (g.name != null && g.name.equals(just) && justStep < all.size()) next = all.get(justStep);      // (what was reached just now stays in its place)
        for (int[] i : all) { if (i == next) break; if (i[1] != 0) had.add(i); }
        int shown = Math.min(had.size(), w < 700 ? 1 : 2);
        float u = from, way = end - from, before = 0;
        String sign = sign(g), after = next[0] > 0 ? thousands.format(next[0]) : g.kind == Guide.CHESTS ? say(R.string.guide_all_chests) : g.kind == Guide.BESTIARY ? say(R.string.guide_all_pages) : null;
        float edge = after == null ? end - 40 : Math.min(end - 40, w - L + 6 - Math.max(76, wide(after, big(SMALL), true)));
        while (shown > 0) {                                 // (a coin without its number would say nothing)
            float cx = from + way * (shown == 1 ? 0.4f : 0.216f), half = wide(thousands.format(had.get(had.size() - shown)[0]), big(SMALL), false) / 2, last = wide(thousands.format(had.get(had.size() - 1)[0]), big(SMALL), false) / 2;
            if (cx - half > from - 60 && from + way * (shown == 1 ? 0.4f : 0.6f) + last + 8 < edge) break;
            shown--;
        }
        for (int i = 0; i < shown; i++) {
            int[] on = had.get(had.size() - shown + i);
            float cx = from + way * (shown == 1 ? 0.4f : i == 0 ? 0.216f : 0.6f);
            String n = thousands.format(on[0]);
            way(u, cx - 32 - 8, mid, 1);
            artAt(GuideArt.medal(sign, true), 3, cx, mid);
            text(n, cx, under, big(SMALL), INK, false, 0, 200);
            u = cx + 32;
            before = on[0];
        }
        float to = next[0] > 0 ? next[0] : g.goal, part = to > before ? (g.now - before) / (to - before) : next[1] != 0 ? 1 : 0;       // (as far as the number at its end)
        way(u, end - 19 * side / 2 - 12, mid, next[1] != 0 ? 1 : Math.max(0, Math.min(1, part)), at < 2 ? at : 2);
        boolean got = next[1] != 0 && at >= 6;
        coin(GuideArt.medal(sign, got), got, at == 5 || at == 6 ? 0.1f : at == 4 || at == 7 ? 0.55f : 1, 4, end, mid, at == 6 || at == 8 ? 4 : at == 7 ? 8 : 0, at < 8 || at > 10 ? 0 : at - 7);
        if (after != null) text(after, Math.min(end, w - L + 2 - wide(after, big(SMALL), true) / 2), under, big(SMALL), INK, true, 0, 220);
        touch(0, y, w, Math.min(y + high, h - 176), sign.equals("chest") && now.back.size() > 0 ? () -> choose(BEHIND) : () -> go(LIST));
    }
    private void way(float from, float to, float y, float part) { way(from, to, y, part, 2); }
    /** last: the last square before the goal is not there yet (-1), is light (0, 1), or gold like the others (2). */
    private void way(float from, float to, float y, float part, int last) {
        int n = (int) Math.max(0, Math.ceil((to - from) / 18)), on = Math.min(part < 1 ? n - 1 : n, Math.round(n * part));
        bits(from, y, 12, 18, n, last < 2 ? Math.min(on, n - 1) : on);
        if (n > 0 && (last == 0 || last == 1)) dot(from + (n - 1) * 18 + 6 - (last == 0 ? 12 : 8), y, last == 0 ? 24 : 16, LIT);
    }
    /** Where the coins of a board begin, and how far they are from each other. */
    private static final float COINS = 156;
    private float apart(List<String> coins) { return coins.size() * 78 <= w - L - COINS + 20 ? 78 : 58; }
    /** Whether a lantern has room behind them. */
    private boolean lantern(List<String> coins) { return !coins.isEmpty() && COINS + coins.size() * apart(coins) < w - 90; }
    /** Coins on a board: closer together when they are many, and how many more there are. turns: the one that turns now, blank: as it was until then; what is new behind it comes last. */
    private void shelf(float y, String name, List<String> coins, boolean lantern, int turns, String blank) {
        int at = film.at(GuideFilm.COIN);
        fill.setColor(BOARD);
        c.drawRect(L, y, w - L, y + 4, fill);
        fill.setColor(UNDER);
        c.drawRect(L, y + 4, w - L, y + 10, fill);
        text(name, L, y - 25, big(SMALL), PALE, false, -1, 130);
        if (coins.isEmpty()) return;
        float from = COINS, room = w - L - from, side = GuideArt.width(coins.get(0)) * sharp(3), step = apart(coins);
        int fits = Math.min(coins.size(), (int) ((room + step - side) / step));
        if (fits < coins.size()) fits = (int) ((room - 70 + step - side) / step);
        for (int i = 0; i < fits; i++) {
            float x = from + i * step;
            if (turns < 0 || i != turns && (lantern || i != turns + 1)) art(coins.get(i), 3, x, y - 22 - side / 2);
            else if (i == turns) coin(at < 2 ? blank : coins.get(i), at >= 2, at == 0 || at == 3 ? 0.55f : at == 1 || at == 2 ? 0.1f : 1, 3, x + side / 2, y - 22, at == 2 || at == 4 ? 3 : at == 3 ? 6 : 0, at < 4 || at > 6 ? 0 : at - 3);
            else if (at >= 7) coin(coins.get(i), false, at == 7 ? 0.1f : at == 8 ? 0.55f : 1, 3, x + side / 2, y - 22, 0, 0);
        }
        if (fits < coins.size()) text("+" + (coins.size() - fits), w - L, y - 25, big(SMALL), PALE, true, 1, 80);
        else if (lantern && lantern(coins)) art(GuideArt.LANTERN, 3, w - 81, y - 39);
    }
    /** All of them in words. */
    private void list() {
        float bottom = 12 + 108 + (large ? 20 : 0), top = bottom + 6, in = w - L - 106;
        List<List<String>> names = new ArrayList<>();
        float all = 16;
        for (Guide.Goal g : now.goals) {
            names.add(wrap(g.text, big(BODY), true, way(g) ? in - 40 : in));
            all += names.get(names.size() - 1).size() * step(big(BODY)) + step(big(SMALL)) + 26;
        }
        float end = all > h - top ? h - BELOW : h - 2;
        most = end < h - 2 ? all - end + top : 0;
        scroll = Math.max(0, Math.min(most, scroll));
        roll(top, end);
        float y = top + 4 - scroll;
        int part = 0, below = 0;
        for (int i = 0; i < names.size(); i++) {
            Guide.Goal g = now.goals.get(i);
            List<String> name = names.get(i);
            float high = name.size() * step(big(BODY)) + step(big(SMALL)) + 26;
            if (g.story && g.earned) part++;
            if (y + high > end + 20) below++;
            if (way(g)) {
                arrow(y + high / 2);
                touch(0, y, w, y + high, () -> { goal = mark(g); how = false; go(HOW); });
            }
            if (i > 0) rule(L, y - 1, w - 2 * L, RULE);
            if (!slices(y + high / 2, 24)) artAt(GuideArt.medal(g.story ? g.earned ? String.valueOf(part) : "?" : sign(g), g.earned), 3, 56, y + high / 2);
            lines(name, 106, y + 13, big(BODY), step(big(BODY)), INK, true, in);
            text(g.earned ? say(R.string.guide_earned) : counts(g) && (g.kind != Guide.LEVEL || g.now > 0) ? howFar(g) + (g.kind == Guide.HERE ? ", " + say(R.string.guide_goal_app) : "") : say(R.string.guide_not_yet), 106, y + 13 + name.size() * step(big(BODY)) + step(big(SMALL)) / 2, big(SMALL), g.earned ? GOLD : DIM, false, -1, in);
            y += high;
        }
        rolled(top, end);
        below(below, end);
        band(12, say(R.string.guide_achievements), many(R.plurals.guide_earned_all, earned()), 108, () -> go(GOALS));
    }

    private static boolean way(Guide.Goal g) { return g.way != null && mark(g) != null && !g.earned; }
    /** By what it is found again: its name, or for the one that stands for all of the story that are still to come a mark, for it must not be named. */
    private static String mark(Guide.Goal g) { return g.name != null ? g.name : g.story && !g.earned ? "?" : null; }
    /** How to get one that nothing else leads to: first a nudge, and the rest when it is asked for. */
    private void how() {
        Guide.Goal g = null;
        for (Guide.Goal i : now.goals) if (goal != null && goal.equals(mark(i))) g = i;
        if (g == null || !way(g)) { go(LIST); list(); return; }
        float k = sharp(8), y = h - 120, l = Math.max(244, w - L - 800), r = w - L;
        scene(GuideScene.night(squares(w, k), squares(h, k), GuideArt.AWAKE, null, false), k, 0, h - squares(h, k) * k);
        band(12, g.text, counts(g) ? howFar(g) : say(R.string.guide_not_yet), 108, () -> go(LIST));
        slip(say(how ? R.string.guide_second : R.string.guide_first), how ? g.way.answer : g.way.first, 144 + (large ? 20 : 0), y, l, r, 1);
        key(say(how ? R.string.guide_answer_close : R.string.guide_tell), how ? null : say(R.string.guide_tell_help), l, y, r, !how, false, () -> { if (how) go(LIST); else how = true; });
    }

    // ---- stuck, and the settings ----

    /** What is asked of the owl, as the page or its tile has it at this moment. */
    private int asks(boolean tile) { return film.at(GuideFilm.NUDGE) < (tile ? 2 : 3) ? NOTHING : film.at(GuideFilm.ANSWER) < 3 ? NUDGE : film.at(GuideFilm.CLOSE) < 3 ? askedBefore : asked; }
    private static final String[] WAKES = { null, GuideArt.BLINK, GuideArt.BLINK, GuideArt.DROWSY, GuideArt.DROWSY, GuideArt.AWAKE, GuideArt.AWAKE, GuideArt.AWAKE, GuideArt.BLINK },
            NODS = { GuideArt.AWAKE, GuideArt.AWAKE, GuideArt.AWAKE, GuideArt.DROWSY, GuideArt.DROWSY, GuideArt.BLINK, GuideArt.BLINK, null, null };
    /** The owl at this moment and what it dreams, which can be null. */
    private String[] owl(boolean tile) {
        int wakes = film.at(GuideFilm.NUDGE), nods = film.at(GuideFilm.CLOSE);
        String art = wakes < 9 ? WAKES[Math.max(0, wakes)] : nods < 9 ? NODS[Math.max(0, nods)] : asked != NOTHING ? GuideArt.AWAKE : page == STUCK && life == 1 ? GuideArt.BREATH : null;
        String dream = wakes < 9 ? wakes < 1 ? GuideArt.DREAM : wakes == 1 ? GuideArt.NODDING : null : nods < 9 ? nods == 8 ? GuideArt.NODDING : null : asked == NOTHING ? GuideArt.DREAM : null;
        return new String[] { art != null ? art : tile ? asleep() : GuideArt.ASLEEP, dream };
    }
    /** How much of the slip is there with each step while the old one folds and the new one unfolds. */
    private static final float[][] FOLDS = { { 1, 0.72f, 0.44f, 0, 0.39f, 0.59f, 0.79f }, { 1, 0.65f, 0.32f, 0, 0.33f, 0.5f, 0.67f, 0.84f }, { 1, 0.725f, 0.45f, 0, 0.52f, 0.78f } };
    private float unfolded() {
        for (int i = 0; i < FOLDS.length; i++) {
            int at = film.at(GuideFilm.NUDGE + i);
            if (at < FOLDS[i].length) return FOLDS[i][Math.max(0, at)];
        }
        return 1;
    }
    private void stuck() {
        if (now.hint == null) asked = NOTHING;
        int asks = now.hint == null ? NOTHING : asks(false);
        float k = sharp(8), high = 100, y = h - 20 - high, l = Math.max(244, w - L - 800), r = w - L, in = r - l - 52;
        boolean slim = w < 700;
        String[] owl = owl(false);
        scene(GuideScene.night(squares(w, k), squares(h, k), owl[0], owl[1]), k, 0, h - squares(h, k) * k);
        float gear = slim ? 12 : y;
        box(r - 100, gear, r, gear + 100, 12, KEY);
        artAt(GuideArt.GEAR.replace('k', '.'), 4, r - 50, gear + 50);
        touch(r - 100, gear, r, gear + 100, () -> go(SETTINGS));
        float end = slim ? r : r - 116, top = slim ? 128 : 20;
        if (asks != NOTHING) slip(say(asks == NUDGE ? R.string.guide_first : R.string.guide_second), asks == NUDGE ? now.hint.first : now.hint.answer, top, y, l, r, unfolded());
        else {
            boolean off = now.hint == null && level == COUNTS;
            List<String> two = wrap(say(now.hint != null ? R.string.guide_want_help : off ? R.string.guide_nudges_off_help : R.string.guide_none_now_help), big(BODY), false, in);
            slip(say(now.hint != null ? R.string.guide_want : off ? R.string.guide_nudges_off : R.string.guide_none_now), two, big(BODY), 54, false, 92 + two.size() * 54, top, y, l, r, unfolded());
        }
        boolean down = film.at(GuideFilm.NUDGE) < 1 || film.at(GuideFilm.ANSWER) < 1 || film.at(GuideFilm.CLOSE) < 1, live = asks == asked && !down;
        if (now.hint == null) return;
        if (asks == NOTHING) key(say(R.string.guide_nudge), null, l, y, end, true, down, live ? () -> ask(NUDGE) : null);
        else if (asks == NUDGE) key(say(R.string.guide_tell), say(R.string.guide_tell_help), l, y, end, false, down, live ? () -> ask(ANSWER) : null);
        else key(say(asks == ANSWER ? R.string.guide_answer_close : R.string.guide_nudge_close), null, l, y, end, false, down, live ? () -> ask(NOTHING) : null);
    }
    /** What the owl says, in the largest letters with which all of it fits between top and the key at y. part: how far the slip is unfolded. */
    private void slip(String title, String says, float top, float y, float l, float r, float part) {
        float room = y - 20 - top - 96, size = fits(says, room, r - l - 52);
        if (size < 0) size = fits(says, room, r - (l = L) - 52);          // (then it is as wide as the page)
        List<String> two = wrap(says, size = Math.max(LEAST, size), true, r - l - 52);
        float step = two.size() * (size + 12) > room ? step(size) : size + 12;
        slip(title, two, size, step, true, 100 + two.size() * step, top, y, l, r, part);
    }
    /** The largest letters in which this has room; the smallest ones may have their lines closer together. -1: it has none. */
    private float fits(String says, float room, float in) {
        for (float size = BIG; size >= LEAST; size = less(size)) {
            if (wrap(says, size, true, in).size() * (size > LEAST ? size + 12 : step(size)) <= room) return size;
            if (size == LEAST) break;
        }
        return -1;
    }
    private void slip(String title, List<String> two, float size, float step, boolean bold, float is, float top, float y, float l, float r, float part) {
        float t0 = Math.max(top, Math.min(227, y - 20 - is)), cut = Math.max(76, Math.round(is * part)), in = r - l - 52;
        boolean folds = cut < is;
        c.save();
        if (folds) c.clipRect(l, t0, r, t0 + cut);
        box(l, t0, r, t0 + is, 12, BOX);
        text(title, l + 26, t0 + (bold ? 42 : 46), big(bold ? BODY : BIG), GOLD, true, -1, in);
        lines(two, l + 26, t0 + (bold ? 76 : 78), size, step, INK, bold, in);
        if (folds) {
            fill.setColor(OPENS);
            c.drawRect(l, t0 + cut - 8, r, t0 + cut - 4, fill);
            fill.setColor(EDGE);
            c.drawRect(l, t0 + cut - 4, r, t0 + cut, fill);
        }
        c.restore();
    }

    private void settings() {
        float bottom = 92 + (large ? 20 : 0), y = bottom + 12 - scroll, all = 54 + 6 + 110 + 104;
        int[] names = { R.string.guide_counts, R.string.guide_hints, R.string.guide_everything }, helps = { R.string.guide_counts_help, R.string.guide_hints_help, R.string.guide_everything_help };
        String[] arts = { GuideArt.CHEST, GuideArt.QUESTION, GuideArt.PIN };
        float in = w - L - 24 - 126;
        List<List<String>> told = new ArrayList<>();
        for (int i : helps) {
            told.add(wrap(say(i).replace('\n', ' '), SMALL, false, in));
            all += Math.max(112, 64 + told.get(told.size() - 1).size() * 40 + 8) + 10;
        }
        float end = bottom + 12 + all - h > 6 ? h - BELOW : h;
        most = end < h ? bottom + 12 + all - end : 0;
        y += scroll - (scroll = Math.max(0, Math.min(most, scroll)));
        roll(bottom + 2, end);
        int below = 0;
        text(say(R.string.guide_how_much), L, y + 24, big(BODY), PALE, false, -1, w - 2 * L);
        y += 54;
        for (int i = 0; i < 3; i++) {
            List<String> help = told.get(i);
            float high = Math.max(112, 64 + help.size() * 40 + 8);
            boolean on = i == level;
            int to = i;
            box(L, y, w - L, y + high, 12, Color.argb(on ? 51 : 33, 255, 255, 255));
            if (on) {
                line.setColor(INK);
                line.setStrokeWidth(6);
                c.drawRoundRect(L + 3, y + 3, w - L - 3, y + high - 3, 9, 9, line);
                art(GuideArt.CHECK, 3, w - L - 24 - 39, y + 16);
            }
            artAt(arts[i], 4, L + 62, y + high / 2);
            text(say(names[i]), 126, y + 34, big(BODY), INK, true, -1, in - 60);
            lines(help, 126, y + 58, SMALL, 40, on ? INK : PALE, false, in);
            touch(L, y, w - L, y + high, () -> { level = to; unmarked = false; listener.onChoice(); });
            if (y + high > end + 6) below++;
            y += high + 10;
        }
        y += 6;
        choice(y, R.string.guide_text, R.string.guide_normal, R.string.guide_large, !large, () -> large = false, () -> large = true);
        for (int i = 0; i < 2; i++) if (y + i * 110 + 94 > end + 6) below++;
        rolled(bottom + 2, end);
        below(below, end);
        band(12, say(R.string.guide_settings), null, 80, () -> go(STUCK));
    }
    private void choice(float y, int label, int a, int b, boolean first, Runnable yes, Runnable no) {
        if (cuts(y + 50, big(NAME))) return;                // (keys without their words say nothing)
        float one = Math.min(190, (w - 2 * L) * 0.28f), r = w - L, in = r - 2 * one - 10 - 16 - L;
        List<String> t = wrap(say(label), SMALL, false, in);
        lines(t, L, y + 50 - t.size() * 20, SMALL, 40, INK, false, in);
        key(say(a), null, r - 2 * one - 10, y, r - one - 10, first, () -> { yes.run(); listener.onChoice(); });
        key(say(b), null, r - one, y, r, !first, () -> { no.run(); listener.onChoice(); });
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
    /** Those of this map, where they are in the game, and how near two of them are. */
    private final List<float[]> shown = new ArrayList<>();
    private int shownOf = -1, shownOn;
    private float near;
    /** The chests and the hidden things that are left on this map of the game, on its picture: zoom = screen for each pixel of the game; left, top = what is at the corner. */
    void marks(Canvas canvas, int map, float left, float top, float zoom, float scale) {
        open(canvas, 0, 0, 0, 0, scale);
        if (shownOf != changed || shownOn != map) {
            shownOf = changed;
            shownOn = map;
            shown.clear();
            near = 1000;
            for (Heap i : heaps()) for (Guide.Spot p : i.spots) if (p.map == map) {
                float[] a = { p.x, p.y, i.kind, moves.isGone(p) };
                for (float[] b : shown) near = Math.min(near, Math.max(Math.abs(a[0] - b[0]), Math.abs(a[1] - b[1])));
                shown.add(a);
            }
        }
        zoom /= scale;
        float r = Math.max(15, Math.min(42, near * zoom / 2 - 14));     // (side by side they get smaller, so that each one is seen)
        for (int i = 0; i < shown.size(); i++) {
            float[] a = shown.get(i);
            float x = (a[0] - left) * zoom, y = (a[1] - top) * zoom;
            int k = r > 36 ? 3 : r > 16.5f ? 2 : 1;
            float open = r;
            if (a[3] >= 0 && moves.marking()) open = moves.mark(c, a[2] == Guide.HIDDEN, (int) a[3], x, y, r, Math.max(2, k));
            else artAt(art((int) a[2]), k, x, y);
            if (open > 0) ring(x, y, open);
        }
        c.restore();
    }
    /** So many on other floors, or in other parts of a town. */
    private String elsewhere(int n) { return n == 1 ? say(R.string.guide_on_other_floor, "1") : many(R.plurals.guide_elsewhere, n); }
    /** The last chance in gold, below it what the marks show, and beside both the way to take the marks away. */
    private void lastAndMarks(float l, float r, String last, String no) {
        float x = l + 68, end = r - text(no, r, 49, UNDER_MAP, GOLD, true, 1, r - l) - 28;
        int here = now.here + now.hiddenHere, away = now.elsewhere + now.hiddenElsewhere;
        String marks = here == 0 ? elsewhere(away) : say(R.string.guide_here, here) + (away == 0 ? "" : ", " + elsewhere(away));
        artAt(GuideArt.GLASS, 4, l + 24, 49);
        text(wide(last, UNDER_MAP, true) <= end - x ? last : say(R.string.guide_last), x, 28, UNDER_MAP, GOLD, true, -1, end - x);
        if (here > 0 && wide(marks, UNDER_MAP, false) > end - x) marks = say(R.string.guide_here, here);
        text(marks, x, 70, UNDER_MAP, INK, false, -1, end - x);
        touch(26, 3, end + 14, 95, listener::onOpen);
        touch(end + 14, 3, w - 26, 95, () -> mark(false));
    }
    /** The line under the map: what is left, or what the marks show; a last chance stays on it, in gold, also with the marks. */
    void strip(Canvas canvas, float left, float top, float width, float scale) {
        paged = false;
        open(canvas, left, top, width, STRIP * scale, scale);
        float l = 26, r = w - 26, x = l;
        rule(l, 0, r - l, RULE);
        boolean marks = marks(), hot = now.last;
        String t = now.strip, no = say(R.string.guide_unmark);
        if (hot && marks) { lastAndMarks(l, r, t, no); c.restore(); return; }
        List<Heap> heaps = heaps();
        boolean both = heaps.size() > 1;
        if (marks && both && now.here > 0 && now.hiddenHere > 0) {     // each number behind its own drawing
            for (Heap p : heaps) {
                one(art(p.kind), 2, x, 36);
                x += 40 + text(thousands.format(p.here), x + 40, 49, large ? 48 : UNDER_MAP, INK, true, -1, 100) + 18;
            }
            t = say(now.elsewhere + now.hiddenElsewhere > 0 ? R.string.guide_marks_more : R.string.guide_marks_here);
        } else {
            Heap one = marks && both && now.here == 0 ? heaps.get(1) : heaps.isEmpty() ? null : heaps.get(0);
            if (marks) {
                String there = one.elsewhere > 0 ? elsewhere(one.elsewhere) : null;
                t = one.here == 0 ? there == null ? now.strip : there : say(R.string.guide_here, one.here) + (both ? ", " + say(R.string.guide_rest_elsewhere) : there != null ? ", " + there : "");
                if (both && one.here == 0) t = say(R.string.guide_all_elsewhere);
            }
            String art = hot ? GuideArt.GLASS : one == null ? now.lines.isEmpty() ? GuideArt.CHEST : art(now.lines.get(0)) : both && (!marks || one.here == 0) ? GuideArt.pair(GuideArt.CHEST, GuideArt.GLINT) : art(one.kind);
            float k = marks || GuideArt.width(art) > 22 ? 2 : 3;
            one(art, k, x, Math.round(49 - GuideArt.height(art) * k / 2));
            x += GuideArt.width(art) * k + (marks ? 12 : 20);
        }
        if (marks) r -= text(no, r, 49, UNDER_MAP, GOLD, true, 1, r - l) + 16;
        else {
            head(r - 25, 49, 0, 13, 6, hot ? GOLD : DIM);
            r -= 60;
        }
        float size = large && wide(t, 48, hot) <= r - x ? 48 : UNDER_MAP;
        List<String> two = wrap(t, size, hot, r - x);
        if (hot && two.size() > 2) two = wrap(say(R.string.guide_last), size, hot, r - x);       // (no room for all that is missing: the guide says it)
        float step = 42;
        for (int i = 0; i < two.size(); i++) text(two.get(i), x, 49 + (i - (two.size() - 1) / 2f) * step, size, hot ? GOLD : INK, hot, -1, loose(r - x));
        touch(26, 3, w - 26, 95, marks ? () -> mark(false) : listener::onOpen);
        c.restore();
    }
}
