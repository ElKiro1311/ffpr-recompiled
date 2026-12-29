package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the guide says at one moment: from what the game says (runtime/src/guide.c) and our own data (assets/guide/ff&lt;n&gt;.json).
 * No Android here, so that it can be tested on a PC. One thread at a time. Flags are looked at one by one, never compared as numbers.
 */
final class Guide {
    /** How much it shows: only counts, more on request, everything unasked. */
    static final int COUNTS = 0, HINTS = 1, EVERYTHING = 2;
    /** What a line is about. SEA: enemies that are all met at sea. HIDDEN: things that lie hidden or that somebody gives, counted beside the chests. */
    static final int CHEST = 0, ENEMY = 1, SEA = 2, WORD = 3, TODO = 4, PLACE = 5, HIDDEN = 6;
    /** In which order a line and a list name them. */
    static final int[] ORDER = { CHEST, HIDDEN, ENEMY, SEA, WORD, TODO, PLACE };
    private static final int LINES = 3;
    /** From here on the number of a find is that of a flag of the story: the game keeps a few of them there. */
    private static final int STORY = 2048;
    /** The number of the land outside of all places. */
    private static final int WORLD = 1;

    /** Something that can be missed. text: the sentence; more: the quiet second one, may be null; left: how much is missing, of: how much of each kind, kind: the first of them;
     *  last: this is the last chance; here: it is about the place where the party is; whole: it is about all that is left to find there, and nothing else, so that the
     *  count of the place says it; keep: it says more than that count; away: it is about another place, whose name stands before it. */
    static final class Line {
        int kind, left; String text, more; boolean last, here, whole, keep, away;
        final int[] of = new int[ORDER.length];
        /** What there is no time to lose for, each with its kind before it. */
        private final Set<String> due = new HashSet<>();
        /** Whether the count of the place stands for it. */
        boolean counted() { return whole && !keep; }
    }
    /** Of a chest that is left: the middle of it, in pixels of the game's map from its upper left corner. */
    static final class Spot { int flag, map; float x, y; }
    /** The chests of a place, or its hidden things: all = found + lost + later + those that can be opened now. later: the way to them is still closed. missed: what was
     *  in the lost ones, fewer than lost until the game has named them all; elsewhere: how many of these things others hold too. */
    static class Lot {
        int found, all, lost, later, elsewhere; final List<String> missed = new ArrayList<>();
        int left() { return all - found - lost - later; }
    }
    static final class Place extends Lot { int area; String name; boolean here; final Lot hidden = new Lot(); }
    /** The same of the place where the party is; all = 0: none. left: can be opened now; later: not yet, something has to happen in the story first. */
    static class Finds {
        int found, all, left, later;
        /** Of those left: on this map, on others. Fewer than left where somebody has one of them. */
        int here, elsewhere;
        /** Drawn only when the player asks, or at EVERYTHING; empty at COUNTS. */
        final List<Spot> spots = new ArrayList<>();
    }
    static final class Hint { String first, answer; }
    /** What it finds is the chests. */
    static final class Screen extends Finds {
        /** false: no save is loaded, or the game has no guide yet. */
        boolean ready;
        /** The number of the place where the party is, also while the game has not named it. */
        int area = -1;
        final Finds hidden = new Finds();
        /** At most three, the last chances first; empty: nothing to miss. */
        final List<Line> lines = new ArrayList<>();
        /** null: none for this moment. */
        Hint hint;
        /** Places visited, in the order of the story. */
        final List<Place> back = new ArrayList<>();
        /** The line under the map; null: nothing to say. */
        String strip;

        boolean last() { return !lines.isEmpty() && lines.get(0).last; }
    }

    /** Any of these has to be there. store: where the game keeps it (has). */
    private static final class Need { char store; int[] any; }
    /** Some of what a warning is about. when: it only counts once these flags are on; late: its own end; calm: that is far away; ahead: also what cannot be reached yet. */
    private static final class Part { char store; int kind; int[] ids, when, late; boolean calm, ahead; }
    /** maps: whoever stands on one of these is not too late yet. */
    private static final class Warning { int[] from, late, hide, done, by, last, areas, unless, maps, at; List<Need> needs; String text, one, more; boolean keep; final List<Part> parts = new ArrayList<>(); }
    private static final class Nudge { List<Need> from, until; int[] areas, at; boolean optional; Hint says; }
    /** at: its spot, one for each version of its map; none: somebody has it. */
    private static final class Chest { int flag, area; boolean hidden; final List<Spot> at = new ArrayList<>(); }
    /** closed: where the game takes the visit back, the flag that is on from then on, -1: none; the record of all saves still knows it. */
    private static final class Site { int area, look, closed; int[] visited; String title; }
    /** What was in a chest that can be lost: its text in the game, empty for money, "-" for nothing. */
    private static final class Thing { String text; boolean elsewhere; }

    private final int game;
    private final List<Warning> warnings = new ArrayList<>();
    private final List<Nudge> nudges = new ArrayList<>();
    private final List<Chest> chests = new ArrayList<>();
    private final List<Site> sites = new ArrayList<>();
    /** For the chests that are not open to the party at all times: the ways to them. Each has the flags of the story that are all on once it is open, those that
     *  are all on once it is shut again (none: it stays open), and the maps from where nobody gets to it. */
    private final Map<Integer, List<int[][]>> ways = new HashMap<>();
    /** What counts for two places: it does not say in which of them the party was. */
    private final Set<Integer> shared = new HashSet<>();
    private final Map<Integer, Thing> things = new HashMap<>();
    private final Set<Integer> sea;
    private final JSONObject say;
    private final Locale locale;
    private String areas = "";

    /* What the game said last. bag: of the things that it was asked for, with a minus those that are not there. */
    private int[] story = new int[0], opened = story, ever = story;
    private Set<Integer> beaten, words, learned, bag;
    private int map, area;

    Guide(String data, String language) throws JSONException {
        JSONObject o = new JSONObject(data);
        game = o.getInt("game");
        say = o.getJSONObject("say").getJSONObject(o.getJSONObject("say").has(language) ? language : "en");
        locale = new Locale(language);
        sea = set(o, "sea");
        JSONArray a = rows(o, "warnings");
        for (int i = 0; i < a.length(); i++) warnings.add(warning(a.getJSONObject(i), language));
        a = o.getJSONArray("hints");
        for (int i = 0; i < a.length(); i++) {
            JSONObject h = a.getJSONObject(i), t = h.getJSONObject(h.has(language) ? language : "en");
            Nudge n = new Nudge();
            n.from = needs(h, "from");
            n.until = needs(h, "until");
            n.areas = numbers(h, "areas");
            n.at = numbers(h, "at");
            n.optional = h.optBoolean("optional");
            n.says = new Hint();
            n.says.first = t.getString("first");
            n.says.answer = t.getString("answer");
            nudges.add(n);
        }
        for (String key : new String[] { "chests", "hidden" }) {
            a = rows(o, key);
            Chest k = null;
            for (int i = 0; i < a.length(); i++) {
                JSONArray c = a.getJSONArray(i);
                if (k == null || k.flag != c.getInt(0) || k.area != c.getInt(1)) {
                    k = new Chest();
                    k.flag = c.getInt(0);
                    k.area = c.getInt(1);
                    k.hidden = key.equals("hidden");
                    for (Chest other : chests) if (other.flag == k.flag) shared.add(k.flag);
                    chests.add(k);
                }
                if (c.length() < 5) continue;
                Spot t = new Spot();
                t.flag = k.flag;
                t.map = c.getInt(2);
                t.x = c.getInt(3);
                t.y = c.getInt(4);
                k.at.add(t);
            }
        }
        a = o.getJSONArray("places");
        for (int i = 0; i < a.length(); i++) {
            JSONArray p = a.getJSONArray(i);
            Site s = new Site();
            s.area = p.getInt(0);
            s.title = p.getString(1);
            s.visited = p.optJSONArray(2) == null ? new int[] { p.getInt(2) } : numbers(p.getJSONArray(2));
            s.look = p.getInt(3);
            s.closed = p.optInt(4, -1);
            sites.add(s);
        }
        a = o.getJSONArray("later");
        for (int i = 0; i < a.length(); i++) {
            JSONArray l = a.getJSONArray(i);
            int[][] way = { numbers(l.getJSONArray(0)), numbers(l, 2), numbers(l, 3) };
            for (int f : numbers(l.getJSONArray(1))) ways.computeIfAbsent(f, k -> new ArrayList<>()).add(way);
        }
        a = rows(o, "lost");
        for (int i = 0; i < a.length(); i++) {
            Thing t = new Thing();
            t.text = a.getJSONArray(i).getString(1);
            t.elsewhere = a.getJSONArray(i).getInt(2) != 0;
            things.put(a.getJSONArray(i).getInt(0), t);
        }
    }
    private static Warning warning(JSONObject o, String language) throws JSONException {
        Warning w = new Warning();
        w.parts.add(part(o));
        w.parts.get(0).late = new int[0];                                   // (that of the warning is the end of all of it)
        JSONArray also = rows(o, "also");
        for (int i = 0; i < also.length(); i++) w.parts.add(part(also.getJSONObject(i)));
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
        w.keep = o.optBoolean("keep");
        w.needs = needs(o, "needs");
        JSONObject t = o.getJSONObject(o.has(language) ? language : "en");
        w.text = t.getString("text");
        w.one = t.optString("one", w.text);
        w.more = t.has("more") ? t.getString("more") : null;
        return w;
    }
    private static Part part(JSONObject o) throws JSONException {
        Part p = new Part();
        p.kind = o.getInt("kind");
        p.store = o.getString("in").charAt(0);
        p.ids = numbers(o, "ids");
        p.when = numbers(o, "if");
        p.late = numbers(o, "late");
        p.calm = o.optBoolean("calm");
        p.ahead = o.optBoolean("ahead");
        return p;
    }
    private static List<Need> needs(JSONObject o, String key) throws JSONException {
        List<Need> to = new ArrayList<>();
        JSONArray a = rows(o, key);
        for (int i = 0; i < a.length(); i++) {
            JSONArray l = a.optJSONArray(i);
            Need n = new Need();
            n.store = l == null ? 's' : l.getString(0).charAt(0);          // (a number alone is a flag of the story)
            n.any = new int[l == null ? 1 : l.length() - 1];
            for (int k = 0; k < n.any.length; k++) n.any[k] = l == null ? a.getInt(i) : l.getInt(k + 1);
            to.add(n);
        }
        return to;
    }

    /** What a game has none of is not in its data. */
    private static JSONArray rows(JSONObject o, String key) {
        JSONArray a = o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    private static int[] numbers(JSONObject o, String key) throws JSONException { return numbers(rows(o, key)); }
    private static int[] numbers(JSONArray a, int at) throws JSONException { return a.length() > at ? numbers(a.getJSONArray(at)) : new int[0]; }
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

    private static boolean bit(int[] of, int n) { return n / 32 < of.length && (of[n / 32] >> (n % 32) & 1) != 0; }
    /** All of them; nothing asked = yes. */
    private boolean on(int[] flags) {
        for (int f : flags) if (!bit(story, f)) return false;
        return true;
    }
    /** The same for a border that may not exist: nothing asked = no. */
    private boolean past(int[] flags) { return flags.length > 0 && on(flags); }
    private boolean has(char store, int id) {
        switch (store) {
        case 's': return bit(story, id);
        case 'v': return bit(story, id) || bit(ever, id);           // the game takes some of these flags back: any save counts
        case 't': return id < STORY ? bit(opened, id) : bit(story, id - STORY);
        case 'm': return beaten.contains(id);
        case 'w': return words.contains(id);
        case 'a': return learned.contains(id);
        case 'i': return bag.contains(id);
        default: throw new IllegalArgumentException("store " + store);
        }
    }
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
    /** Whether the party can get to that chest at all by now. */
    private boolean open(int chest) {
        List<int[][]> all = ways.get(chest);
        if (all == null) return true;
        for (int[][] way : all) if (on(way[0]) && !past(way[1]) && !in(way[2], map)) return true;
        return false;
    }
    /** Too late for all of it. */
    private boolean over(Warning w) { return past(w.late) && !in(w.maps, map); }
    /** Whether it is too late for a chest that is still closed. */
    private boolean gone(int chest) {
        for (Warning w : warnings) for (Part p : w.parts)
            if (p.store == 't' && in(p.ids, chest) && on(p.when) && !past(w.done) && (over(w) || past(p.late) || !met(w.needs) && past(w.by))) return true;
        return false;
    }

    /** What it needs named, for the game: "area:number of its text", only places where the player has been, and "c&lt;flag&gt;:text" for what was in a
     *  chest there, only once it is lost; and "i&lt;number&gt;" for a thing of which it has to know whether it is in the bag. */
    String areas() { return areas; }
    /** How each place is drawn (GuideArt.place), by its area. */
    Map<Integer, Integer> looks() {
        Map<Integer, Integer> to = new HashMap<>();
        for (Site t : sites) to.put(t.area, t.look);
        return to;
    }

    private String count(String text, int n) { return text.replace("{n}", String.format(locale, "%,d", n)); }
    private String count(JSONArray oneMany, int n) throws JSONException { return count(oneMany.getString(n == 1 ? 0 : 1), n); }

    Screen look(String now, int level) throws JSONException {
        Screen s = new Screen();
        JSONObject o = new JSONObject(now);
        if (!o.optBoolean("loaded") || o.getInt("game") != game) { areas = ""; return s; }
        s.ready = true;
        story = bits(o.getString("s"));
        opened = bits(o.getString("t"));
        ever = bits(o.optString("v"));
        beaten = set(o, "m");
        words = set(o, "w");
        learned = set(o, "a");
        bag = set(o, "i");
        map = o.getInt("map");
        area = s.area = o.getInt("area");

        places(s, o, level);
        Set<Integer> asked = new TreeSet<>();
        for (Warning w : warnings) {
            if (!near(w)) continue;
            Line l = line(w, s, o.getJSONObject("areas"));
            if (l != null) s.lines.add(l);
            for (Part p : w.parts) if (p.store == 'i') for (int id : p.ids) asked.add(id);
        }
        for (int id : asked) areas += (areas.isEmpty() ? "i" : " i") + id;
        s.lines.sort((a, b) -> Boolean.compare(b.last, a.last));    // (as urgent as each other: in the order of the story)
        while (s.lines.size() > LINES) s.lines.remove(LINES);
        if (level > COUNTS) hints(s, o.getJSONObject("areas"));
        if (s.last()) s.strip = lastOf(s.lines);
        else if (s.left > 0 && s.hidden.left > 0) s.strip = kind(CHEST, s.left) + ", " + count(say.getJSONArray("hidden_too"), s.hidden.left);
        else if (s.left > 0) s.strip = count(say.getJSONArray("here"), s.left);
        else if (s.hidden.left > 0) s.strip = count(say.getJSONArray("hidden_here"), s.hidden.left);
        return s;
    }

    private boolean been(Site t) {
        for (Chest c : chests) if (c.area == t.area && has('t', c.flag) && !shared.contains(c.flag)) return true;
        boolean been = t.area == area, closed = t.closed >= 0 && bit(story, t.closed);
        for (int f : t.visited) been |= bit(story, f) || closed && bit(ever, f);
        return been;
    }
    /** A sentence with "here" or "this place" in it, for a party that stands elsewhere: the name of the place that it means, before it; without a name that the player knows, "Outside" or "Once you are there". */
    private String of(int[] at, String text, JSONObject names) throws JSONException {
        if (at.length == 0 || in(at, area)) return text;
        String place = "";
        for (int a : at) for (Site t : sites) if (place.isEmpty() && t.area == a && been(t)) place = names.optString(String.valueOf(a), "");
        return (!place.isEmpty() ? place : say.getString(in(at, WORLD) ? "outside" : "elsewhere")) + ": " + text;
    }
    /** In its time and at its place, whether or not something is missing. */
    private boolean near(Warning w) {
        return on(w.from) && !over(w) && !past(w.hide) && !past(w.done) && met(w.needs) && (w.areas.length == 0 || in(w.areas, area)) && !in(w.unless, area);
    }
    /** null: nothing is missing, or the game has not said yet whether a thing is in the bag. */
    private Line line(Warning w, Screen s, JSONObject names) throws JSONException {
        Line l = new Line();
        Set<Integer> finds = new HashSet<>();
        int asked = 0, missing = 0;
        boolean deed = true;                                                // (one thing to do can have many flags)
        for (Part p : w.parts) {
            if (!on(p.when) || past(p.late)) continue;
            asked += p.ids.length;
            deed &= p.kind == TODO;
            if (p.store == 'i') for (int id : p.ids) if (!bag.contains(id) && !bag.contains(-id)) return null;
            // (one thing to do can be about opening the way to chests: then it is no matter that they are still closed)
            for (int id : p.ids) if (!has(p.store, id) && (p.store != 't' || p.kind == TODO || p.ahead || open(id))) {
                int kind = p.kind == ENEMY && sea.contains(id) ? SEA : p.kind;
                missing++;
                l.of[kind]++;
                if (kind == CHEST || kind == HIDDEN) finds.add(id);
                if (!p.calm) l.due.add(kind + " " + p.store + id);
            }
        }
        if (asked > 0 && missing == 0) return null;
        if (deed) {
            l.of[TODO] = 1;
            l.due.clear();
            l.due.add(TODO + " " + w.text);
        }
        for (int i = ORDER.length - 1; i >= 0; i--) if (l.of[ORDER[i]] > 0) { l.kind = ORDER[i]; l.left += l.of[l.kind]; }
        l.text = of(w.at, sentence(missing == 1 ? w.one : w.text, missing, l.of), names);
        l.away = w.at.length > 0 && !in(w.at, area);
        l.more = w.more;
        l.last = past(w.last) && !l.due.isEmpty();
        l.keep = w.keep;
        boolean only = !finds.isEmpty() && finds.size() == l.left;          // (where enemies and deeds are only the sentence says)
        for (Chest c : chests) if (c.area == area) finds.remove(c.flag);
        l.here = (only || in(w.at, area)) && finds.isEmpty();
        l.whole = l.here && only && (l.of[CHEST] == 0 || l.of[CHEST] == s.left) && (l.of[HIDDEN] == 0 || l.of[HIDDEN] == s.hidden.left);
        return l;
    }
    /** With its numbers: {n} is all that is missing or, beside {m} enemies and {p} places, only the finds. A list behind a colon ("chests {n}, enemies {m}.") leaves out what is at 0. */
    private String sentence(String t, int missing, int[] of) {
        boolean apart = t.contains("{m}") || t.contains("{p}");
        String[] marks = { "{n}", "{m}", "{p}" };
        int[] n = { apart ? of[CHEST] + of[HIDDEN] : missing, of[ENEMY] + of[SEA], of[PLACE] };
        int list = t.lastIndexOf(": ") + 2;
        if (apart && list > 1 && t.endsWith("}.")) {
            String kept = "";
            for (String part : t.substring(list, t.length() - 1).split(", ")) {
                boolean none = false;
                for (int i = 0; i < marks.length; i++) none |= n[i] == 0 && part.contains(marks[i]);
                if (!none) kept += (kept.isEmpty() ? "" : ", ") + part;
            }
            t = t.substring(0, list) + kept + ".";
        }
        for (int i = 0; i < marks.length; i++) t = t.replace(marks[i], String.format(locale, "%,d", n[i]));
        return t;
    }
    private String kind(int kind, int n) throws JSONException { return count(say.getJSONArray("count").getJSONArray(kind), n); }
    /** "Last chance: 3 chests, 1 enemy": what is missing, by its kind, at most three of them; each thing once, although two lines can be about the same. */
    private String lastOf(List<Line> lines) throws JSONException {
        Set<String> due = new HashSet<>();
        for (Line l : lines) if (l.last) due.addAll(l.due);
        int[] n = new int[ORDER.length];
        for (String one : due) n[one.charAt(0) - '0']++;
        String all = "";
        int kinds = 0;
        for (int k : ORDER) {
            if (n[k] == 0) continue;
            if (kinds++ == LINES) { all = say.getString("more").replace("{list}", all); break; }
            all += (all.isEmpty() ? "" : ", ") + (k == HIDDEN && !all.isEmpty() ? count(say.getJSONArray("hidden_too"), n[k]) : kind(k, n[k]));
        }
        return say.getString("last").replace("{list}", all);
    }

    /** One made for the place where the party is goes first, then the first of the list; a side trip only wins by its place. */
    private void hints(Screen s, JSONObject names) throws JSONException {
        Nudge first = null, way = null;
        for (Nudge n : nudges) {
            if (!met(n.from) || !n.until.isEmpty() && met(n.until)) continue;
            if (way == null && !n.optional) way = n;
            if (first == null && in(n.areas, area)) first = n;
        }
        if (first == null) first = way;
        if (first != null) {
            s.hint = new Hint();
            s.hint.first = of(first.at, first.says.first, names);
            s.hint.answer = first.says.answer;
        }
    }

    private void places(Screen s, JSONObject now, int level) throws JSONException {
        JSONObject names = now.getJSONObject("areas");
        Map<Integer, Place> all = new HashMap<>();
        for (Chest c : chests) {
            Place in = all.computeIfAbsent(c.area, k -> new Place());
            Lot p = c.hidden ? in.hidden : in;
            boolean has = has('t', c.flag), gone = !has && gone(c.flag), free = !has && !gone && open(c.flag);
            p.all++;
            if (has) p.found++; else if (gone) p.lost++; else if (!free) p.later++;
            if (c.area != area || !free || level == COUNTS || c.at.isEmpty()) continue;
            Spot t = c.at.get(0);
            for (Spot i : c.at) if (i.map == map) t = i;
            Finds of = c.hidden ? s.hidden : s;
            of.spots.add(t);
            if (t.map == map) of.here++; else of.elsewhere++;
        }
        Place at = all.get(area);
        if (at != null) {
            count(s, at);
            count(s.hidden, at.hidden);
        }

        StringBuilder ask = new StringBuilder(), inChests = new StringBuilder();
        for (Site t : sites) {
            Place p = all.computeIfAbsent(t.area, k -> new Place());
            p.here = t.area == area;
            if (!been(t)) continue;
            ask.append(ask.length() > 0 ? " " : "").append(t.area).append(':').append(t.title);
            p.area = t.area;
            p.name = names.optString(String.valueOf(t.area), "");
            if (!p.name.isEmpty()) s.back.add(p);
            if (p.lost + p.hidden.lost > 0) for (Chest c : chests) if (c.area == t.area && !has('t', c.flag) && gone(c.flag)) {
                Thing i = things.get(c.flag);
                boolean named = i.text.startsWith("MSG");
                String name = named ? names.optString("c" + c.flag, "") : say.getString(i.text.isEmpty() ? "money" : "empty");
                if (named) inChests.append(" c").append(c.flag).append(':').append(i.text);
                if (name.isEmpty()) continue;
                Lot of = c.hidden ? p.hidden : p;
                of.missed.add(name);
                if (i.elsewhere) of.elsewhere++;
            }
        }
        areas = ask.append(inChests).toString();
    }
    private static void count(Finds to, Lot of) {
        to.found = of.found;
        to.all = of.all;
        to.later = of.later;
        to.left = of.left();
    }
}
