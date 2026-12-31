package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * What the guide says at one moment: from what the game says (runtime/src/guide.c) and our own data (assets/guide/ff&lt;n&gt;.json).
 * No Android here, so that it can be tested on a PC. One thread at a time. Flags are looked at one by one, never compared as numbers.
 */
final class Guide {
    /** What a line is about. HIDDEN: things that lie hidden or that somebody gives, counted beside the chests; MIXED: more than one of these. */
    static final int CHEST = 0, ENEMY = 1, SEA = 2, WORD = 3, TODO = 4, HIDDEN = 5, PLACE = 6, MIXED = 7;
    /** How much it shows: only counts, more on request, everything unasked. */
    static final int COUNTS = 0, HINTS = 1, EVERYTHING = 2;
    private static final int LINES = 3;

    /** text: the short sentence; more: the quiet second line, may be null; all = 0 if unknown; of: how many are left of each kind; id: the same for as long as it is the same warning; keep: it says more than its number;
     *  here: everything that it misses is in the place where the party is; whole: and they are all that is left there, so that the count of the place says it already;
     *  away: it is about another place, whose name stands before it; unnamed: instead of the name it says that the player has not been there. cost: what it means to miss what is left of it, and costs says it in a sentence. MENDED: another save can
     *  still make up for it; LOST: an achievement is lost in this save; 0 and null: no achievement hangs on it, or the data does not say. head, sub: the same in two short lines,
     *  what it is about and where or by when; costShort: costs in one short line; null: the data has none. */
    /** count: how many things its first short line says there are, 1 when it has no number. */
    static final class Line { String id; int kind; String text, more, costs, head, sub, costShort; int left, all, cost, count; final int[] of = new int[MIXED]; boolean last, keep, here, whole, away, ahead, unnamed;
        /** Of which places the sentence speaks. */
        private int[] at;
        private int priority, end;
        /** Where all that it misses is, each thing once; nothing for a line that is still ahead, or that is only about what has no place. */
        final List<Where> where = new ArrayList<>(); }
    /** One place of what a line is about, and how many of each kind are there. place: an area; below 0 the open country or the sea of a world map; UNSEEN: all that lies where the player has not been; ANYWHERE: what has
     *  no place, or none that is known. name: null for these two. */
    static final class Where { static final int UNSEEN = 0, ANYWHERE = Integer.MIN_VALUE; int place; String name; final int[] of = new int[MIXED]; }
    static final int MENDED = 1, LOST = 2;
    /** Of a chest that is left: the middle of it, in pixels of the game's map from its upper left corner. */
    static final class Spot { int flag, map; float x, y; }
    /**
     * all = found + lost + later + those that can be opened now; canOpen: there are some of these. later: the way to them is still closed.
     * soon: those of later that a warning already asks for, because it is up before their way opens. "Later" is not the word for them.
     * missed: what was in the lost ones; fewer names than lost as long as the game has not given them all. missedElsewhere: those of
     * the names whose thing also lies in another chest, so that only this chest is lost and not the thing.
     * hidden: the same for the hidden things, which are in none of the numbers here.
     */
    static class Finds {
        int found, all, lost, later, soon; boolean canOpen;
        final List<String> missed = new ArrayList<>(), missedElsewhere = new ArrayList<>();
    }
    /** last: some of what is left there is in a last chance. call: the warning that asks for what is soon, here or in hidden; null: none. */
    static final class Place extends Finds { int area; String name; boolean here, last; Line call; final Finds hidden = new Finds();
        /** Those that can be had by now and could not when the party was there, by their flags: the way to them has opened since this save was loaded, and the party has not gone back for them yet. */
        final Set<Integer> fresh = new HashSet<>();
    }
    /** head, sub: a way in two short lines; null: a hint, or the data has none. */
    static final class Hint { String first, answer, head, sub; }
    /** What the number of a goal is: so many up to now, as far as it is at this moment, chests found, entries filled in; HERE: only since
     *  the player plays in this app, because the game keeps this number on Steam and not in its saves. */
    static final int SO_FAR = 0, LEVEL = 1, CHESTS = 2, BESTIARY = 3, HERE = 4;
    /** goal = 0: there is nothing to count, or the total stays hidden. kind: SO_FAR and so on. way: how to get it, for who asks; null:
     *  the data has none, it makes no sense yet, it is earned, or only counts are wanted. */
    static final class Goal {
        String text, name; int kind, now, goal; boolean story, earned; Hint way; private final List<String> names = new ArrayList<>();
        /** All that the game counts here one after the other, the lowest first: {so many, 1 when it is earned}; 0 for a number that stays hidden. */
        final List<int[]> steps = new ArrayList<>();
    }
    /** What the app has to say of the goals that our data has no words for: null if it does not know one either. */
    interface Words { String of(String name, int type, int goal, boolean earned); }

    static final class Screen {
        /** false: no save is loaded, or the game has no guide yet. */
        boolean ready;
        /** I to VI. */
        int game;
        /** The flags of the game: which chests are open, and its story. */
        int[] opened = {}, story = {};
        /** Whether the thing with this flag was taken: one that is not there any more can also be lost. */
        boolean took(int flag) { return taken(opened, story, flag); }
        /** The number of the place where the party is, also while the game has not named it. */
        int area = -1;
        /** Another number after each load, also of the same save. */
        int load;
        /** A last chance is on. */
        boolean last;
        int level;
        /** Which part of the story, for the log and the tests: never for the player. cards: all that are open, side trips and branches too. */
        String card;
        final List<String> cards = new ArrayList<>();
        /** Chests of the place where the party is; all = 0: none. left: can be opened now; later: not yet, something has to happen in the story first; soon: as in Finds. */
        int found, all, left, later, soon;
        /** Of those left: on this map, on others. */
        int here, elsewhere;
        /** The same for the hidden things of this place. */
        int hiddenFound, hiddenAll, hiddenLeft, hiddenLater, hiddenSoon, hiddenHere, hiddenElsewhere;
        /** Every last chance, then at most three others, the most urgent first, then those of the lowest rank that have an end; empty: nothing to miss. extra: only on request. */
        final List<Line> lines = new ArrayList<>(), extra = new ArrayList<>();
        /** The warnings (Line.id) of which all is had: they have no line any more, and went because they are done. */
        final Set<String> done = new HashSet<>();
        /** Drawn only when the player asks, or at EVERYTHING; empty at COUNTS. */
        final List<Spot> spots = new ArrayList<>();
        /** Of the hidden things; fewer than hiddenLeft when a person has one of them. */
        final List<Spot> hiddenSpots = new ArrayList<>();
        /** null: none for this moment. others: more ways to go, side trips at the end. */
        Hint hint;
        final List<Hint> others = new ArrayList<>();
        /** Places visited, in the order of the story. */
        final List<Place> back = new ArrayList<>();
        final List<Goal> goals = new ArrayList<>();
        /** Who was never beaten, and the fewest places visited that have them all; null: the data does not know, or only counts are wanted. */
        GuideLive.Answer live;
        /** The line under the map; null: nothing to say. */
        String strip;
        /** What the last chances are about, only counts; null: none. */
        String lastOf;
    }

    private static final class Card { String key; int[] from, to; boolean optional, branch; }
    private static final class Need { char store; int[] any; }
    /** Some of what a warning is about. when: it only counts once these flags are on; late: its own end; calm: that is far away; ahead: also what cannot be reached yet. */
    private static final class Part { char store; int kind; int[] ids, when, late; int cost; boolean calm, ahead; }
    private static final class Warning {
        String id, text, one, more, within, head, headOne, sub, subAt;
        /** ahead: what is said while the party is in none of its places and the flag soon is off: the story still has to take it there, and nothing is lost by going on. */
        String ahead; int soon;
        /** Instead of more while it is a last chance; null: more says it already. */
        String now;
        /** By when, in a few words; timed: sub says it already. end: how far into the story its end lies. */
        String when;
        boolean timed;
        int end;
        int priority;
        int[] from, late, hide, done, by, last, areas, unless, maps, at, place;
        /** The places in which its end lies: who stands there with it is at the last chance. */
        int[] closes;
        boolean keep;
        final List<Part> parts = new ArrayList<>();
        List<Need> needs;
    }
    /** What is still missing of a warning, kind by kind: the numbers of the things with the letter of where they are kept. */
    private static final class Missing { final List<Set<String>> of = new ArrayList<>(), urgent = new ArrayList<>(); final Set<Integer> soon = new HashSet<>(); int left, all, cost, far, costs = TODO, farCosts = TODO; boolean single; }
    private static final class Nudge { List<Need> from, until, hide; int[] areas, at; boolean optional; Hint says; }
    private static final class Chest { int flag, area, map = -1; float x, y; boolean hidden; }
    private static final class Site { int area, look, closed = -1; int[] visited; String title; }
    /** What was in a chest that can be lost: its text in the game, empty for money. */
    private static final class Thing { String text; boolean elsewhere; }

    private final int game;
    private final List<Card> cards = new ArrayList<>();
    private final List<Warning> warnings = new ArrayList<>();
    private final List<Nudge> nudges = new ArrayList<>();
    /** How to get what no warning and no hint leads to, by the name of the goal; of several the last that makes sense already. */
    private final Map<String, List<Nudge>> known = new HashMap<>();
    private final List<Chest> chests = new ArrayList<>();
    private final List<Site> sites = new ArrayList<>();
    /** For the chests that are not open to the party at all times: the ways to them. Each has the flags of the story that are all on once it is
        open, those that are all on once it is shut again (none: it stays open), and the maps from where nobody gets to it. */
    private final Map<Integer, List<int[][]>> ways = new HashMap<>();
    private final Map<Integer, Thing> things = new HashMap<>();
    private final Set<Integer> sea = new HashSet<>();
    private final JSONObject say;
    private final Locale locale;
    private List<Goal> goals = Collections.emptyList();
    private String areas = "";
    /** From here on the number of a find is that of a flag of the story: the game keeps a few of them there. */
    private static final int STORY = 2048;
    /** The number of the land outside of all places. */
    private static final int WORLD = 1;

    /* What the game said last. bag: of the things that it was asked for, with a minus those that are not there. */
    private int[] story = new int[0], opened = story, ever = story;
    private Set<Integer> beaten = Collections.emptySet(), words = beaten, learned = beaten, bag = beaten;
    private int map, area;
    private final Set<String> open = new java.util.LinkedHashSet<>();

    private final GuideLive living;
    private GuideLive.Answer answer;
    /** For what that answer was given. */
    private List<Object> askedFor;

    Guide(String data, String language) throws JSONException {
        JSONObject o = new JSONObject(data);
        game = o.getInt("game");
        living = new GuideLive(o.optJSONArray("live"));
        say = o.getJSONObject("say").getJSONObject(o.getJSONObject("say").has(language) ? language : "en");
        locale = new Locale(language);
        JSONArray a = rows(o, "cards");
        for (int i = 0; i < a.length(); i++) {
            JSONObject c = a.getJSONObject(i);
            Card k = new Card();
            k.key = c.getString("key");
            k.from = numbers(c, "from");
            k.to = numbers(c, "to");
            k.optional = c.getBoolean("optional");
            k.branch = c.optBoolean("branch");
            cards.add(k);
        }
        a = rows(o, "warnings");
        for (int i = 0; i < a.length(); i++) warnings.add(warning(a.getJSONObject(i), language));
        a = rows(o, "hints");
        for (int i = 0; i < a.length(); i++) {
            JSONObject h = a.getJSONObject(i), t = h.getJSONObject(h.has(language) ? language : "en");
            Nudge n = new Nudge();
            n.from = needs(h, "from");
            n.until = needs(h, "until");
            n.hide = needs(h, "hide");
            n.areas = numbers(h, "areas");
            n.at = numbers(h, "at");
            n.optional = h.optBoolean("optional");
            n.says = says(t);
            nudges.add(n);
        }
        a = rows(o, "ways");
        for (int i = 0; i < a.length(); i++) {
            JSONObject h = a.getJSONObject(i);
            Nudge n = new Nudge();
            n.from = needs(h, "from");
            n.says = says(h.getJSONObject(h.has(language) ? language : "en"));
            known.computeIfAbsent(h.getString("goal"), k -> new ArrayList<>()).add(n);
        }
        for (String key : new String[] { "chests", "hidden" }) {
            a = rows(o, key);
            for (int i = 0; i < a.length(); i++) {
                JSONArray c = a.getJSONArray(i);
                Chest k = new Chest();
                k.flag = c.getInt(0);
                k.area = c.getInt(1);
                k.hidden = key.equals("hidden");
                chests.add(k);
                if (c.length() < 5) continue;
                k.map = c.getInt(2);
                k.x = c.getInt(3);
                k.y = c.getInt(4);
            }
        }
        a = rows(o, "places");
        for (int i = 0; i < a.length(); i++) {
            JSONArray p = a.getJSONArray(i);
            Site s = new Site();
            s.area = p.getInt(0);
            s.title = p.getString(1);
            s.visited = p.get(2) instanceof JSONArray ? numbers(p.getJSONArray(2)) : new int[] { p.getInt(2) };
            s.look = p.getInt(3);
            if (p.length() > 4) s.closed = p.getInt(4);
            sites.add(s);
        }
        a = rows(o, "later");
        for (int i = 0; i < a.length(); i++) {
            JSONArray l = a.getJSONArray(i);
            int[][] way = { numbers(l.getJSONArray(0)), l.length() > 2 ? numbers(l.getJSONArray(2)) : new int[0], l.length() > 3 ? numbers(l.getJSONArray(3)) : new int[0] };
            for (int f : numbers(l.getJSONArray(1))) ways.computeIfAbsent(f, k -> new ArrayList<>()).add(way);
        }
        a = rows(o, "lost");
        for (int i = 0; i < a.length(); i++) {
            JSONArray l = a.getJSONArray(i);
            Thing t = new Thing();
            t.text = l.getString(1);
            t.elsewhere = l.getInt(2) != 0;
            things.put(l.getInt(0), t);
        }
        for (int id : numbers(o, "sea")) sea.add(id);
    }

    /** What a game has none of is not in its data. */
    private static JSONArray rows(JSONObject o, String key) {
        JSONArray a = o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }
    private static Hint says(JSONObject t) throws JSONException {
        Hint h = new Hint();
        h.first = t.getString("first");
        h.answer = t.getString("answer");
        h.head = t.has("head") ? t.getString("head") : null;
        h.sub = t.has("sub") ? t.getString("sub") : null;
        return h;
    }
    private static Warning warning(JSONObject o, String language) throws JSONException {
        Warning w = new Warning();
        w.id = o.getString("id");
        w.priority = o.getInt("p");
        w.from = numbers(o, "from");
        w.late = numbers(o, "late");
        w.hide = numbers(o, "hide");
        w.done = numbers(o, "done");
        w.by = numbers(o, "by");
        w.last = numbers(o, "last");
        w.areas = numbers(o, "areas");
        w.unless = numbers(o, "unless");
        w.maps = numbers(o, "maps");
        w.at = numbers(o, "at");
        w.place = o.has("place") ? numbers(o, "place") : w.at;
        w.closes = numbers(o, "closes");
        w.soon = o.optInt("soon");
        w.within = o.has("within") ? o.getString("within") : null;
        w.needs = needs(o, "needs");
        w.keep = o.optBoolean("keep");
        w.parts.add(part(o, new int[0]));
        JSONArray a = o.optJSONArray("also");
        for (int i = 0; a != null && i < a.length(); i++) w.parts.add(part(a.getJSONObject(i), numbers(a.getJSONObject(i), "late")));
        JSONObject t = o.getJSONObject(o.has(language) ? language : "en");
        w.text = t.getString("text");
        w.one = t.has("one") ? t.getString("one") : null;
        w.more = t.has("more") ? t.getString("more") : null;
        w.now = t.has("now") ? t.getString("now") : null;
        w.when = t.has("when") ? t.getString("when") : null;
        w.timed = t.optBoolean("timed");
        w.end = o.optInt("end", Integer.MAX_VALUE);
        w.ahead = t.has("soon") ? t.getString("soon") : null;
        w.head = t.has("head") ? t.getString("head") : null;
        w.headOne = t.has("head_one") ? t.getString("head_one") : null;
        w.sub = t.has("sub") ? t.getString("sub") : null;
        w.subAt = t.has("sub_at") ? t.getString("sub_at") : null;
        return w;
    }
    private static Part part(JSONObject o, int[] late) throws JSONException {
        Part p = new Part();
        p.kind = o.getInt("kind");
        p.store = o.getString("in").charAt(0);
        p.ids = numbers(o, "ids");
        p.when = numbers(o, "if");
        p.late = late;
        p.cost = o.optInt("cost");
        p.calm = o.optBoolean("calm");
        p.ahead = o.optBoolean("ahead");
        return p;
    }
    private static List<Need> needs(JSONObject o, String key) throws JSONException {
        List<Need> to = new ArrayList<>();
        JSONArray a = o.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONArray l = a.get(i) instanceof JSONArray ? a.getJSONArray(i) : null;
            Need n = new Need();
            n.store = l == null ? 's' : l.getString(0).charAt(0);          // (a number alone is a flag of the story)
            n.any = new int[l == null ? 1 : l.length() - 1];
            for (int k = 0; k < n.any.length; k++) n.any[k] = l == null ? a.getInt(i) : l.getInt(k + 1);
            to.add(n);
        }
        return to;
    }
    private static int[] numbers(JSONObject o, String key) throws JSONException {
        JSONArray a = o.optJSONArray(key);
        return a == null ? new int[0] : numbers(a);
    }
    private static int[] numbers(JSONArray a) throws JSONException {
        int[] to = new int[a.length()];
        for (int i = 0; i < to.length; i++) to[i] = a.getInt(i);
        return to;
    }
    private static Set<Integer> set(JSONObject o, String key) throws JSONException {
        Set<Integer> to = new HashSet<>();
        for (int n : numbers(o, key)) to.add(n);
        return to;
    }
    private static int[] bits(String hex) {
        int[] to = new int[hex.length() / 8];
        for (int i = 0; i < to.length; i++) to[i] = (int) Long.parseLong(hex.substring(8 * i, 8 * i + 8), 16);
        return to;
    }

    private static boolean bit(int[] of, int n) { return n >> 5 < of.length && (of[n >> 5] >> (n & 31) & 1) != 0; }
    private static boolean taken(int[] opened, int[] story, int id) { return id < STORY ? bit(opened, id) : bit(story, id - STORY); }
    private boolean has(char store, int id) {
        switch (store) {
            case 's': return bit(story, id);
            case 'v': return bit(story, id) || bit(ever, id);       // the game takes some of these flags back: any save counts
            case 't': return taken(opened, story, id);
            case 'm': return beaten.contains(id);
            case 'w': return words.contains(id);
            case 'a': return learned.contains(id);
            case 'i': return bag.contains(id);
            default: throw new IllegalArgumentException("store " + store);
        }
    }
    /** All of them; nothing asked = yes. */
    private boolean on(int[] flags) {
        for (int f : flags) if (!bit(story, f)) return false;
        return true;
    }
    /** The same for a border that may not exist: nothing asked = no. */
    private boolean past(int[] flags) { return flags.length > 0 && on(flags); }
    private boolean met(List<Need> needs) {
        for (Need n : needs) {
            boolean any = false;
            for (int id : n.any) any |= has(n.store, id);
            if (!any) return false;
        }
        return true;
    }
    private static boolean in(int[] all, int one) {
        for (int n : all) if (n == one) return true;
        return false;
    }
    /** Too late for it, unless the party is still inside. */
    private boolean over(Warning w) { return past(w.late) && !in(w.maps, map); }
    private boolean lost(Warning w, Part p) { return on(p.when) && !past(w.done) && (over(w) || past(p.late) || (!met(w.needs) && past(w.by))); }
    private static void one(Set<String> of, String id) {
        if (of.isEmpty()) return;
        of.clear();
        of.add(id);
    }
    /** Which achievement hangs on what is kept there, by the kinds of cost_of in the data. */
    private static int achievement(char store) { return store == 't' ? CHEST : store == 'm' ? ENEMY : store == 'w' ? WORD : store == 'v' ? PLACE : TODO; }
    private boolean unsaid(Part p) {
        for (int id : p.ids) if (!bag.contains(id) && !bag.contains(-id)) return true;
        return false;
    }
    /** Without the things of which the game has not said yet whether they are in the bag; null: it asks for nothing else, or misses nothing else. */
    private Missing missing(Warning w) {
        Missing m = new Missing();
        m.single = true;
        boolean waits = false;
        for (int i = 0; i < MIXED; i++) { m.of.add(new HashSet<>()); m.urgent.add(new HashSet<>()); }
        for (Part p : w.parts) {
            if (!on(p.when) || past(p.late)) continue;
            if (p.store == 'i' && unsaid(p)) { waits = true; continue; }
            m.single &= p.kind == TODO;
            m.all += p.ids.length;
            // (one thing to do, however many flags it has, is about opening the way: then it is no matter that the way is closed)
            for (int id : p.ids) if (!has(p.store, id) && (p.store != 't' || p.kind == TODO || p.ahead || open(id))) {
                if (p.ahead && p.store == 't' && !open(id)) m.soon.add(id);
                if (!m.of.get(p.kind).add(p.store + "" + id)) continue;
                m.left++;
                int cost = p.store == 't' && id >= STORY ? 0 : p.cost;       // (those are on the game's map, but in no goal)
                if (p.calm && cost > m.far) { m.far = cost; m.farCosts = achievement(p.store); }
                if (!p.calm && cost > m.cost) { m.cost = cost; m.costs = achievement(p.store); }
                if (!p.calm) m.urgent.get(p.kind).add(p.store + "" + id);
            }
        }
        if (waits && m.left == 0) return null;
        if (m.single && m.left > 0) { one(m.of.get(TODO), w.id); one(m.urgent.get(TODO), w.id); }
        return m;
    }
    /** Whether the party can get to that chest at all by now. */
    private boolean open(int chest) {
        List<int[][]> all = ways.get(chest);
        if (all == null) return true;
        for (int[][] way : all) if (on(way[0]) && !past(way[1]) && !in(way[2], map)) return true;       // (any of them will do)
        return false;
    }
    /** Whether the story has not opened the way to it yet: wherever the party stands. */
    private boolean shut(int chest) {
        List<int[][]> all = ways.get(chest);
        if (all == null) return false;
        for (int[][] way : all) if (on(way[0]) && !past(way[1])) return false;
        return true;
    }
    /** What was shut at a place where the party has been, since this save was loaded; and what of it the player has gone back for. */
    private final Set<Integer> wereShut = new HashSet<>();
    private int freshOf = -1, freshAt = -1;
    private void fresh(Screen s, Set<Integer> gone) {
        if (s.load != freshOf) { wereShut.clear(); freshOf = s.load; }
        Map<Integer, Place> been = new HashMap<>();
        for (Place p : s.back) been.put(p.area, p);
        boolean came = freshAt != area;
        for (Chest c : chests) {
            Place p = been.get(c.area);
            if (p == null) continue;
            if (shut(c.flag)) { if (!has('t', c.flag)) wereShut.add(c.flag); continue; }
            if (!wereShut.contains(c.flag) || has('t', c.flag) || !open(c.flag)) continue;
            if (gone.contains(c.flag)) continue;
            if (came && p.here) { wereShut.remove(c.flag); continue; }
            p.fresh.add(c.flag);
        }
        freshAt = area;
    }
    /** In its time and at its place, whether or not something is missing. */
    private boolean near(Warning w) {
        return on(w.from) && !over(w) && !past(w.hide) && !past(w.done) && met(w.needs) && (w.within == null || open.contains(w.within)) && (w.areas.length == 0 || in(w.areas, area)) && !in(w.unless, area);
    }

    /** All that it asks for is had: it has not only ended because the story went on, a last chance is gone, a way is shut or the party is in another place. */
    private boolean done(Warning w) {
        if (past(w.done)) return true;
        int all = 0;
        for (Part p : w.parts) {
            if (!on(p.when)) continue;
            for (int id : p.ids) if (!has(p.store, id)) return false;
            all += p.ids.length;
        }
        return all > 0;
    }

    /**
     * What it needs named, for the game: "area:number of its text", only places where the player has been, and
     * "c&lt;flag&gt;:text" for what was in a chest there, only once it is lost; and "i&lt;number&gt;" for a thing of which it has to know whether it is in the bag.
     */
    String areas() { return areas; }
    /** How each place is drawn (GuideArt.place), by its area. */
    Map<Integer, Integer> looks() {
        Map<Integer, Integer> to = new HashMap<>();
        for (Site t : sites) to.put(t.area, t.look);
        return to;
    }

    /** The progress of the achievements, as runtime/src/achievements.c keeps it (achievements.txt). */
    void goals(String kept) throws JSONException { goals(kept, null); }
    void goals(String kept, Words words) throws JSONException {
        Map<String, List<long[]>> all = new java.util.LinkedHashMap<>();
        List<Goal> to = new ArrayList<>();
        JSONObject texts = say.getJSONObject("goals");
        int part = 0;
        boolean hidden = false;
        List<String> hides = new ArrayList<>();
        for (String l : kept.split("\n")) {                   // goal <name> <type> <goal> <now> <when>
            String[] w = l.trim().split(" ");
            if (w.length != 6 || !w[0].equals("goal")) continue;
            long[] n = { Long.parseLong(w[3]), Long.parseLong(w[4]), Long.parseLong(w[5]), Long.parseLong(w[2]) };
            if (!w[1].startsWith("scenario_")) { all.computeIfAbsent(w[1], k -> new ArrayList<>()).add(n); continue; }
            if (n[2] == 0) { hidden = true; hides.add(w[1]); continue; }
            String text = count(say.getString("story"), ++part);
            to.add(goal(text, 0, 0, true, true, Collections.emptyList()));           // (a gap would tell what is missing)
        }
        if (hidden) to.add(goal(say.getString("hidden"), 0, 0, true, false, hides));      // only one: how many are left would tell how long the story is
        List<Goal> counted = new ArrayList<>();
        for (Map.Entry<String, List<long[]>> e : all.entrySet()) {
            List<long[]> l = e.getValue();
            l.sort((a, b) -> Long.compare(a[0], b[0]));
            boolean total = e.getKey().equals("treasure_box") || e.getKey().equals("picture_book");
            long[] top = l.get(l.size() - 1), next = top;
            if (!total) for (int i = l.size() - 1; i >= 0; i--) if (l.get(i)[2] == 0) next = l.get(i);
            String text = words(texts, words, e.getKey(), next);
            if (text == null) continue;
            Goal g = goal(text, (int) Math.max(0, next[1]), next[0] > 1 ? (int) next[0] : 0, false, next[2] != 0, Collections.singletonList(e.getKey()));
            if (g.goal == 0) g.now = 0;
            g.name = e.getKey();
            for (long[] i : l) g.steps.add(new int[] { (int) i[0], i[2] > 0 ? 1 : 0 });
            g.kind = e.getKey().equals("treasure_box") ? CHESTS : e.getKey().equals("picture_book") ? BESTIARY
                    : e.getKey().startsWith("level_") || e.getKey().endsWith("_skill_master") ? LEVEL : (next[3] == 2 || next[3] == 3) ? HERE : SO_FAR;
            counted.add(g);
        }
        counted.addAll(to);
        goals = counted;
    }
    private String words(JSONObject texts, Words words, String name, long[] n) throws JSONException {
        JSONArray oneMany = texts.optJSONArray(name);
        return oneMany != null ? count(oneMany, (int) n[0]) : texts.has(name) ? count(texts.getString(name), (int) n[0]) : words == null ? null : words.of(name, (int) n[3], (int) n[0], n[2] != 0);
    }
    private static Goal goal(String text, int now, int goal, boolean story, boolean earned, List<String> names) {
        Goal g = new Goal();
        g.names.addAll(names);
        g.text = text;
        g.now = now;
        g.goal = goal;
        g.story = story;
        g.earned = earned;
        return g;
    }
    private String count(String text, int n) { return text.replace("{n}", String.format(locale, "%,d", n)); }
    private String count(JSONArray oneMany, int n) throws JSONException { return count(oneMany.getString(n == 1 ? 0 : 1), n); }
    private String optCount(JSONArray oneMany, int n) throws JSONException { return oneMany == null ? "" : count(oneMany, n); }

    Screen look(String now, int level) throws JSONException {
        Screen s = new Screen();
        JSONObject o = new JSONObject(now);
        s.level = level;
        if (!o.optBoolean("loaded") || o.getInt("game") != game) { areas = ""; return s; }
        s.ready = true;
        s.game = game;
        story = bits(o.getString("s"));
        opened = bits(o.getString("t"));
        s.opened = opened;
        s.story = story;
        ever = bits(o.optString("v"));
        beaten = set(o, "m");
        words = set(o, "w");
        learned = set(o, "a");
        bag = set(o, "i");
        map = o.getInt("map");
        area = s.area = o.getInt("area");
        s.load = o.optInt("load");

        cards(s);
        List<Missing> last = new ArrayList<>();
        Map<Line, Missing> all = new HashMap<>();
        Map<Integer, Line> soon = new HashMap<>();
        List<Line> quiet = new ArrayList<>();
        due.clear();
        for (Warning w : warnings) {
            if (w.priority > 2 || !near(w)) continue;
            Missing m = missing(w);
            if (m != null && last(w, m)) for (int f : w.late) due.add(f);
        }
        for (Warning w : warnings) {
            if (done(w)) s.done.add(w.id);
            if (!near(w)) continue;
            Missing m = missing(w);
            if (m == null || m.all > 0 && m.left == 0) continue;
            Line l = line(w, m, o.getJSONObject("areas"));
            all.put(l, m);
            for (int id : m.soon) soon.putIfAbsent(id, l);
            l.priority = w.priority;
            l.end = l.last ? w.end : 0;
            (w.priority < 3 ? s.lines : w.late.length > 0 ? quiet : s.extra).add(l);
        }
        // (as urgent as each other: in the order of the story)
        s.lines.sort((a, b) -> a.last != b.last ? (a.last ? -1 : 1) : a.end != b.end ? Integer.compare(a.end, b.end) : a.priority - b.priority);
        int most = LINES;                                               // (of the others: a last chance is never left out)
        for (Line l : s.lines) if (l.last) most++;
        while (s.lines.size() > most) s.lines.remove(most);
        s.lines.addAll(quiet);
        for (Line l : s.lines) if (l.last) { s.last = true; last.add(all.get(l)); }

        Set<Integer> gone = new HashSet<>();
        for (Warning w : warnings) for (Part p : w.parts) if (p.store == 't' && lost(w, p)) for (int id : p.ids) if (!has('t', id)) gone.add(id);
        places(s, o, gone, soon, level);
        fresh(s, gone);
        for (Line l : s.lines) if (level == COUNTS) count(l); else if (!l.ahead) where(l, all.get(l), s, o.getJSONObject("areas"));
        for (Line l : s.lines) if (l.last) for (int k : new int[] { CHEST, HIDDEN }) for (String one : all.get(l).urgent.get(k)) for (Chest c : chests) if (one.equals("t" + c.flag)) for (Place p : s.back) p.last |= p.area == c.area;
        for (Line l : s.lines) {
            l.whole = l.here && l.of[CHEST] + l.of[HIDDEN] > 0 && (l.of[CHEST] == 0 || l.of[CHEST] == s.left) && (l.of[HIDDEN] == 0 || l.of[HIDDEN] == s.hiddenLeft);
        }

        if (level > COUNTS) hints(s, o.getJSONObject("areas"));
        for (Goal g : goals) {
            Goal shown = goal(g.text, g.now, level < EVERYTHING && (g.kind == CHESTS || g.kind == BESTIARY) ? 0 : g.goal, g.story, g.earned, g.names);
            shown.kind = g.kind;
            shown.name = g.name;
            boolean hides = level < EVERYTHING && (g.kind == CHESTS || g.kind == BESTIARY);       // (the last number of these is the total)
            for (int[] i : g.steps) shown.steps.add(new int[] { hides && i[1] == 0 ? 0 : i[0], i[1] });
            if (level > COUNTS && !g.earned) for (String name : g.names) if (shown.way == null) shown.way = way(name);
            s.goals.add(shown);
        }
        if (level > COUNTS && living.knows()) s.live = live(s);
        if (s.last) s.lastOf = lastOf(last, s);
        if (s.last) s.strip = say.optString("last", "{list}").replace("{list}", s.lastOf);
        else if (s.left > 0 && s.hiddenLeft > 0) {
            String c = kind(CHEST, s.left), h = optCount(say.optJSONArray("hidden_too"), s.hiddenLeft);
            s.strip = h.isEmpty() ? c : c + ", " + h;
        }
        else if (s.left > 0) s.strip = count(say.getJSONArray("here"), s.left);
        else if (s.hiddenLeft > 0) { String h = optCount(say.optJSONArray("hidden_here"), s.hiddenLeft); s.strip = h.isEmpty() ? null : h; }
        return s;
    }

    private Set<Integer> visited(Screen s) {
        Set<Integer> to = new HashSet<>();
        for (Place p : s.back) to.add(p.area);
        return living.been(beaten, to, f -> bit(story, f));
    }
    /** Who wants only counts hears how many and how long there is time, and nothing that says where. */
    private void count(Line l) throws JSONException {
        String t = list(l.of, LINES);
        l.head = t;
        l.text = t + ".";
        l.more = null;
        l.count = l.left;
        l.sub = say.optString(l.last ? "last_short" : l.ahead ? "ahead" : "wait_short", "");
    }
    private void where(Line l, Missing m, Screen s, JSONObject names) throws JSONException {
        Map<Integer, Where> to = new java.util.TreeMap<>();
        for (int k = 0; k < MIXED; k++) {
            if (k == ENEMY || k == SEA) continue;
            for (String one : m.of.get(k)) {
                int id = one.equals(l.id) ? -1 : Integer.parseInt(one.substring(1)), place = Where.ANYWHERE;
                if (k == CHEST || k == HIDDEN) {
                    for (Chest c : chests) if (c.flag == id && place != area) {
                        if (place == Where.ANYWHERE) place = Where.UNSEEN;
                        for (Site t : sites) if (t.area == c.area && been(t) && (place == Where.UNSEEN || c.area == area)) place = c.area;
                    }
                } else if (k == PLACE) place = Where.UNSEEN;
                add(to, place, k, 1);
            }
        }
        Set<Integer> who = new HashSet<>(), visited = visited(s);
        for (int k : new int[] { ENEMY, SEA }) for (String one : m.of.get(k)) who.add(Integer.parseInt(one.substring(1)));
        int kind = l.of[SEA] > 0 ? SEA : ENEMY;
        IntPredicate on = f -> bit(story, f);
        for (int[] first : new int[][] { l.at, { area } }) for (int a : first) for (int e : new ArrayList<>(who)) if (visited.contains(a) && living.meets(e, a, on)) { who.remove(e); add(to, a, kind, 1); }
        if (!who.isEmpty()) {
            GuideLive.Answer rest = living.find(who, visited, on);
            int left = who.size() - rest.elsewhere;
            for (GuideLive.Stop p : rest.stops) { add(to, p.place, kind, p.enemies); left -= p.enemies; }
            add(to, Where.UNSEEN, kind, rest.elsewhere);
            add(to, l.at.length != 1 ? Where.ANYWHERE : visited.contains(l.at[0]) ? l.at[0] : Where.UNSEEN, kind, left);      // (one that only comes when another calls it, or that a scene brings: the sentence has its place)
        }
        for (int a : new ArrayList<>(to.keySet())) {
            if (a == Where.UNSEEN || a == Where.ANYWHERE) continue;
            String name = a > 0 ? names.optString(String.valueOf(a), "") : say.getString(-a % 2 == 0 ? "outside" : "at_sea");
            if (!name.isEmpty()) { to.get(a).name = name; continue; }
            Where w = to.remove(a);
            for (int k = 0; k < MIXED; k++) add(to, Where.UNSEEN, k, w.of[k]);
        }
        if (to.size() == 1 && to.containsKey(Where.ANYWHERE)) return;
        l.where.addAll(to.values());
        l.where.sort((a, b) -> rank(a) - rank(b));
    }
    private int rank(Where w) {
        int n = 0;
        for (int k : w.of) n += k;
        return w.place == area ? 0 : w.place == Where.UNSEEN ? 1000001 : w.place == Where.ANYWHERE ? 1000002 : 1000000 - n;
    }
    private static void add(Map<Integer, Where> to, int place, int kind, int n) {
        if (n == 0) return;
        Where w = to.computeIfAbsent(place, k -> new Where());
        w.place = place;
        w.of[kind] += n;
    }

    private GuideLive.Answer live(Screen s) {
        Set<Integer> areas = new HashSet<>();
        for (Place p : s.back) areas.add(p.area);
        List<Object> now = Arrays.asList(beaten, areas, Arrays.hashCode(story), s.level);
        if (now.equals(askedFor)) return answer;
        IntPredicate on = f -> bit(story, f);
        answer = living.ask(beaten, living.been(beaten, areas, on), on, s.level == EVERYTHING);
        askedFor = now;
        return answer;
    }
    private Hint way(String goal) {
        Hint last = null;
        List<Nudge> all = known.get(goal);
        if (all != null) for (Nudge n : all) if (met(n.from)) last = n.says;
        return last;
    }

    /** The parts that have begun and have not ended. Between two of them, still the one before. */
    private void cards(Screen s) {
        String before = null;
        boolean all = true;
        open.clear();
        for (Card c : cards) {
            if (c.from.length == 0 && c.to.length == 0) continue;       // (always there)
            boolean over = past(c.to), begun = on(c.from) && !over, way = !c.optional && !c.branch;
            if (begun) open.add(c.key);
            if (begun && way && s.card == null) s.card = c.key;
            if (over && way) before = c.key;
            all &= over || !way;
        }
        if (s.card == null && !all) s.card = before;
        if (open.isEmpty() && s.card != null) open.add(s.card);
        s.cards.addAll(open);
    }

    /** One made for the place where the party is goes first, then the first of the list; a side trip only wins by its place. */
    private void hints(Screen s, JSONObject names) throws JSONException {
        List<Nudge> fit = new ArrayList<>(), trips = new ArrayList<>();
        Nudge first = null;
        for (Nudge n : nudges) {
            if (!met(n.from) || (!n.until.isEmpty() && met(n.until)) || (!n.hide.isEmpty() && met(n.hide))) continue;
            (n.optional ? trips : fit).add(n);
            if (first == null && in(n.areas, area)) first = n;
        }
        if (first == null && !fit.isEmpty()) first = fit.get(0);
        fit.addAll(trips);
        for (Nudge n : fit) if (n != first) s.others.add(n.says);
        if (first != null) {
            s.hint = new Hint();
            s.hint.first = of(first.at, first.says.first, names);
            s.hint.answer = first.says.answer;
        }
    }

    /** Only by the flags of its visit: a thing that was found can lie in another place that counts it too. The game takes some of these flags back; from the closing flag on the record of
     *  all saves says it. */
    private boolean been(Site t) {
        boolean been = t.area == area, over = t.closed >= 0 && bit(story, t.closed);
        for (int f : t.visited) been |= bit(story, f) || over && bit(ever, f);
        return been;
    }
    /** A sentence with "here" or "this place" in it, for a party that stands elsewhere: the name of the place that it means, before it; without a name that the player knows, "Outside" or that it is still ahead. */
    private String of(int[] at, String text, JSONObject names) throws JSONException {
        if (at.length == 0 || in(at, area)) return text;
        String place = known(at, names);
        String where = !place.isEmpty() ? place : say.optString(in(at, WORLD) ? "outside" : "elsewhere", say.optString("elsewhere", ""));
        return withPlace(where, text, names);
    }
    /** Joins "Place: sentence", lowering the sentence's first letter in Spanish unless it starts with a place name. */
    private String withPlace(String where, String text, JSONObject names) {
        if (where.isEmpty()) return text;
        String t = text;
        if ("es".equals(locale.getLanguage()) && !t.isEmpty() && Character.isUpperCase(t.charAt(0)) && !properName(t, names))
            t = Character.toLowerCase(t.charAt(0)) + t.substring(1);     // (in Spanish, after "Place: " the sentence continues in lowercase)
        return where + ": " + t;
    }
    /** Whether the sentence starts with a name the game gave for a place: that keeps its capital. */
    private static boolean properName(String text, JSONObject names) {
        int space = text.indexOf(' '), end = space < 0 ? text.length() : space;
        while (end > 0 && !Character.isLetterOrDigit(text.charAt(end - 1))) end--;
        if (end == 0) return false;
        String first = text.substring(0, end);
        for (java.util.Iterator<String> it = names.keys(); it.hasNext(); ) {
            String k = it.next();
            if (k.startsWith("c")) continue;
            String name = names.optString(k, "");
            if (name.equals(first) || name.startsWith(first + " ")) return true;
        }
        return false;
    }
    /** The name of the first of these places in which the player has been; "": none, or the game has not named it. */
    private String known(int[] at, JSONObject names) {
        String place = "";
        for (int a : at) for (Site t : sites) if (place.isEmpty() && t.area == a && been(t)) place = names.optString(String.valueOf(a), "");
        return place;
    }
    /** The name of the place in which all lies that a warning misses, once the player has been there; "": there are several, or no name yet. */
    private String only(Warning w, Missing m, JSONObject names) {
        if (w.place.length == 1) return known(w.place, names);
        Set<Integer> with = new HashSet<>();
        for (Chest c : chests) if ((m.of.get(CHEST).contains("t" + c.flag) || m.of.get(HIDDEN).contains("t" + c.flag)) && in(w.place, c.area)) with.add(c.area);
        return with.size() == 1 && m.left == m.of.get(CHEST).size() + m.of.get(HIDDEN).size() ? known(new int[] { with.iterator().next() }, names) : "";
    }
    /** What stands before the sentence of a warning for a party that is elsewhere. */
    private String front(Warning w, Missing m, JSONObject names) throws JSONException {
        String place = only(w, m, names);
        if (!place.isEmpty()) return place;
        String key = in(w.at, WORLD) ? "outside" : w.at.length > 1 && !known(w.at, names).isEmpty() ? "listed" : "elsewhere";
        return say.optString(key, say.optString("elsewhere", ""));
    }
    /** The two short lines of a warning. */
    private void brief(Line l, Warning w, Missing m, JSONObject names) throws JSONException {
        int left = m.left;
        if (w.head == null || w.sub == null) return;
        String t = left == 1 && w.headOne != null ? w.headOne : w.head;
        boolean finds = t.contains("{m}") || t.contains("{p}");
        String[] marks = { "{n}", "{m}", "{p}", "{a}" };
        int[] n = { finds ? l.of[CHEST] + l.of[HIDDEN] : left, l.of[ENEMY] + l.of[SEA], l.of[PLACE], left };
        int digits = 0;
        while (digits < t.length() && Character.isDigit(t.charAt(digits))) digits++;
        l.count = digits > 0 ? Integer.parseInt(t.substring(0, digits)) : t.contains("{a}") ? left : 0;
        for (int i = 0; i < 3; i++) if (!t.contains("{a}") && t.contains(marks[i])) l.count += n[i];
        l.count = Math.max(1, l.count);
        StringBuilder b = new StringBuilder();
        for (String part : t.split(", ")) {
            boolean none = false;
            for (int i = 0; i < marks.length; i++) none |= part.contains(marks[i]) && n[i] == 0;
            if (!none) b.append(b.length() > 0 ? ", " : "").append(part);
        }
        t = b.toString();
        for (int i = 0; i < marks.length; i++) t = t.replace(marks[i], String.format(locale, "%,d", n[i]));
        l.head = t.isEmpty() ? null : t.substring(0, 1).toUpperCase(locale) + t.substring(1);
        String place = w.place.length > 0 && !in(w.place, area) ? only(w, m, names) : "";
        l.sub = !place.isEmpty() && w.subAt != null ? w.subAt.replace("{place}", place) : l.ahead ? say.getString("ahead") : w.at.length == 0 || in(w.at, area) ? w.sub : front(w, m, names);
        if (w.when != null && !l.ahead && (l.last || w.now == null && w.priority < 3) && !(w.timed && l.sub.equals(w.sub))) l.sub += "; " + w.when;
    }
    private boolean ahead(Warning w) { return w.ahead != null && !bit(story, w.soon) && !in(w.place, area); }
    /** The ends of the last chances of this moment. */
    private final Set<Integer> due = new HashSet<>();
    private boolean last(Warning w, Missing m) {
        if (ahead(w) || !(w.priority == 1 && on(w.last) || in(w.closes, area))) return false;
        if (m.all == 0) return true;
        for (Set<String> u : m.urgent) if (!u.isEmpty()) return m.left > 0;
        return false;
    }
    private Line line(Warning w, Missing m, JSONObject names) throws JSONException {
        Line l = new Line();
        int kinds = 0, urgent = 0;
        l.id = w.id;
        l.at = w.place;
        l.keep = w.keep;
        l.kind = TODO;
        for (int k = 0; k < MIXED; k++) {
            l.of[k] = m.of.get(k).size();
            l.left += l.of[k];
            urgent += m.urgent.get(k).size();
            if (l.of[k] > 0) l.kind = kinds++ == 0 ? k : MIXED;
        }
        if (l.kind == ENEMY) {
            boolean swims = true;
            for (String e : m.of.get(ENEMY)) swims &= sea.contains(Integer.parseInt(e.substring(1)));
            if (swims) { l.kind = SEA; l.of[SEA] = l.of[ENEMY]; l.of[ENEMY] = 0; }
        }
        if (l.left == 0) l.left = l.of[TODO] = 1;                       // (a warning about nothing that can be counted)
        l.all = m.single ? 0 : m.all;
        l.ahead = ahead(w);
        l.last = last(w, m);
        for (int f : w.late) l.last |= w.priority < 3 && !l.ahead && due.contains(f) && (m.all == 0 || urgent > 0);      // (what ends with a last chance is one)
        l.text = l.ahead ? w.ahead : w.at.length == 0 || in(w.at, area) ? text(w, l, m.left) : withPlace(front(w, m, names), text(w, l, m.left), names);
        l.away = w.at.length > 0 && !in(w.at, area);
        String elsewhere = say.optString("elsewhere", "");
        l.unnamed = l.away && !elsewhere.isEmpty() && l.text.startsWith(elsewhere + ":");
        Set<String> finds = new HashSet<>(m.of.get(CHEST));
        finds.addAll(m.of.get(HIDDEN));
        l.here = w.at.length == 1 && !l.away || !finds.isEmpty() && finds.size() == l.left;       // (where enemies and deeds are only the sentence says)
        for (Chest c : chests) if (c.area == area) finds.remove("t" + c.flag);
        l.here &= finds.isEmpty();
        l.more = l.ahead ? null : l.last && w.now != null ? w.now : w.more;
        JSONArray costs = say.optJSONArray("cost");
        boolean hurries = false;
        for (Set<String> u : m.urgent) hurries |= !u.isEmpty();
        l.cost = costs == null ? 0 : hurries ? m.cost : m.far;
        if (l.cost > 0) l.costs = costs.getString(l.cost - 1).replace("{what}", say.getJSONArray("cost_of").getString(hurries ? m.costs : m.farCosts));
        JSONArray brief = say.optJSONArray("cost_short");
        if (l.cost > 0 && brief != null) l.costShort = brief.getString(l.cost - 1);
        l.count = l.left;
        brief(l, w, m, names);
        return l;
    }
    /** The sentence with its numbers: {n} all that is left or, beside {m} enemies and {p} places, only the finds. Behind a colon ("chests {n}, enemies {m}.") what is at 0 is left out. */
    private String text(Warning w, Line l, int left) {
        String t = left == 1 && w.one != null ? w.one : w.text;
        boolean finds = t.contains("{m}") || t.contains("{p}");
        String[] marks = { "{n}", "{m}", "{p}" };
        int[] n = { finds ? l.of[CHEST] + l.of[HIDDEN] : left, l.of[ENEMY] + l.of[SEA], l.of[PLACE] };
        int colon = t.lastIndexOf(": ");
        if (finds && colon > 0 && colon + 2 < t.length()) {
            int end = t.length();
            char last = t.charAt(end - 1);
            String tail = last == '.' || last == '!' || last == '?' ? String.valueOf(last) : "";
            if (!tail.isEmpty()) end--;
            StringBuilder b = new StringBuilder();
            for (String part : t.substring(colon + 2, end).split(", ")) {
                boolean none = false;
                for (int i = 0; i < marks.length; i++) none |= part.contains(marks[i]) && n[i] == 0;
                if (!none) b.append(b.length() > 0 ? ", " : "").append(part);
            }
            if (b.length() > 0) t = t.substring(0, colon + 2) + b + tail;
        }
        for (int i = 0; i < marks.length; i++) t = t.replace(marks[i], String.format(locale, "%,d", n[i]));
        return t;
    }
    private String kind(int kind, int n) throws JSONException {
        JSONArray c = say.optJSONArray("count");
        JSONArray row = c != null && kind >= 0 && kind < c.length() ? c.optJSONArray(kind) : null;
        return row != null ? count(row, n) : String.format(locale, "%,d", n);
    }
    /** "3 chests, 1 enemy": at most so many kinds by name. */
    private String list(int[] of, int most) throws JSONException {
        StringBuilder b = new StringBuilder();
        int kinds = 0;
        for (int k : new int[] { CHEST, HIDDEN, ENEMY, SEA, WORD, TODO, PLACE }) {
            if (of[k] == 0) continue;
            if (kinds++ == most) return say.optString("more", "{list}").replace("{list}", b);
            String piece = k == HIDDEN && b.length() > 0 ? optCount(say.optJSONArray("hidden_too"), of[k]) : "";
            b.append(b.length() > 0 ? ", " : "").append(piece.isEmpty() ? kind(k, of[k]) : piece);
        }
        return b.toString();
    }

    private void places(Screen s, JSONObject now, Set<Integer> gone, Map<Integer, Line> soon, int level) throws JSONException {
        JSONObject names = now.getJSONObject("areas");
        Map<Integer, List<Chest>> missed = new HashMap<>();
        Map<Integer, Place> all = new HashMap<>();
        Map<Integer, Spot> left = new java.util.LinkedHashMap<>(), hidden = new java.util.LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (Chest c : chests) {
            Place in = all.computeIfAbsent(c.area, k -> new Place());
            Finds p = c.hidden ? in.hidden : in;
            boolean has = has('t', c.flag), free = !has && !gone.contains(c.flag) && open(c.flag);
            if (seen.add(c.area + ":" + c.flag)) {                      // (one can count for two places: each says it for itself)
                p.all++;
                if (has) p.found++;
                else if (gone.contains(c.flag)) { p.lost++; missed.computeIfAbsent(c.area, k -> new ArrayList<>()).add(c); }
                else if (!free) {
                    p.later++;
                    if (soon.containsKey(c.flag)) { p.soon++; in.call = soon.get(c.flag); }
                }
                else p.canOpen = true;
            }
            if (c.area != area || !free || level == COUNTS || c.map < 0) continue;
            Map<Integer, Spot> to = c.hidden ? hidden : left;
            Spot t = to.get(c.flag);
            if (t != null && t.map == map) continue;           // (a chest can be on two versions of a map)
            t = new Spot();
            t.flag = c.flag;
            t.map = c.map;
            t.x = c.x;
            t.y = c.y;
            to.put(c.flag, t);
        }
        Place at = all.get(area);
        if (at != null) {
            s.found = at.found; s.all = at.all; s.later = at.later; s.soon = at.soon;
            s.left = at.all - at.found - at.later - at.lost;
            s.hiddenFound = at.hidden.found; s.hiddenAll = at.hidden.all; s.hiddenLater = at.hidden.later; s.hiddenSoon = at.hidden.soon;
            s.hiddenLeft = at.hidden.all - at.hidden.found - at.hidden.later - at.hidden.lost;
        }
        for (Spot t : left.values()) { s.spots.add(t); if (t.map == map) s.here++; else s.elsewhere++; }
        for (Spot t : hidden.values()) { s.hiddenSpots.add(t); if (t.map == map) s.hiddenHere++; else s.hiddenElsewhere++; }

        StringBuilder ask = new StringBuilder(), chestsToo = new StringBuilder();
        for (Site t : sites) {
            Place p = all.computeIfAbsent(t.area, k -> new Place());
            p.here = t.area == area;
            if (!been(t)) continue;
            ask.append(ask.length() > 0 ? " " : "").append(t.area).append(':').append(t.title);
            p.area = t.area;
            p.name = names.optString(String.valueOf(t.area), "");
            for (Chest c : missed.getOrDefault(t.area, Collections.emptyList())) {
                Thing i = things.get(c.flag);
                if (i == null) continue;
                String name;
                if (i.text.isEmpty()) name = say.optString("money", "");
                else if (i.text.equals("-")) name = say.optString("empty", "");
                else {
                    chestsToo.append(" c").append(c.flag).append(':').append(i.text);
                    name = names.optString("c" + c.flag, "");
                }
                if (name.isEmpty()) continue;
                Finds to = c.hidden ? p.hidden : p;
                to.missed.add(name);
                if (i.elsewhere) to.missedElsewhere.add(name);
            }
            if (!p.name.isEmpty()) s.back.add(p);
        }
        Set<Integer> bag = new java.util.TreeSet<>();
        for (Warning w : warnings) if (near(w)) for (Part p : w.parts) if (p.store == 'i') for (int id : p.ids) bag.add(id);
        for (int id : bag) chestsToo.append(" i").append(id);
        areas = ask.append(chestsToo).toString().trim();
    }

    /** What the last chances are about, each thing once, although two of them can be about the same. */
    private String lastOf(List<Missing> last, Screen s) throws JSONException {
        int[] n = new int[MIXED];
        for (int k = 0; k < MIXED; k++) {
            Set<String> all = new HashSet<>();
            for (Missing m : last) all.addAll(m.urgent.get(k));
            for (String one : all) n[k == ENEMY && sea.contains(Integer.parseInt(one.substring(1))) ? SEA : k]++;
        }
        for (Missing m : last) if (m.all == 0) n[TODO]++;
        int all = 0, said = 0;
        for (int k : n) all += k;
        for (Line l : s.lines) if (l.last) said += l.count;
        if (all != said) { n = new int[MIXED]; n[TODO] = said; }       // (one sentence for several things, or several for one: the number is that of the lines)
        return list(n, LINES);
    }
}
