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

/**
 * What the guide says at one moment: from what the game says (runtime/src/guide.c) and our own data (assets/guide/ff&lt;n&gt;.json).
 * No Android here, so that it can be tested on a PC. One thread at a time. Flags are looked at one by one, never compared as numbers.
 */
final class Guide {
    /** How much it shows: only counts, more on request, everything unasked. */
    static final int COUNTS = 0, HINTS = 1, EVERYTHING = 2;
    /** What a line is about. SEA: enemies that are all met at sea. */
    static final int CHEST = 0, ENEMY = 1, SEA = 2, WORD = 3, TODO = 4;
    private static final int LINES = 3;

    /** Something that can be missed. text: the sentence; more: the quiet second one, may be null; left: how many are missing, swim: how many of these at sea;
     *  last: this is the last chance; here: it is about the place where the party is; whole: its chests are those of that place; away: it is about another
     *  place, whose name stands before it. */
    static final class Line { int kind, left, swim; String text, more; boolean last, here, whole, away; }
    /** Of a chest that is left: the middle of it, in pixels of the game's map from its upper left corner. */
    static final class Spot { int flag, map; float x, y; }
    /** all = found + lost + later + those that can be opened now. later: the way to them is still closed. missed: what was in the lost ones, fewer than lost
     *  until the game has named them all; elsewhere: how many of these things other chests hold too. */
    static final class Place { int area; String name; boolean here; int found, all, lost, later, elsewhere; final List<String> missed = new ArrayList<>(); }
    static final class Hint { String first, answer; }
    static final class Screen {
        /** false: no save is loaded, or the game has no guide yet. */
        boolean ready;
        /** The number of the place where the party is, also while the game has not named it. */
        int area = -1;
        /** Chests of the place where the party is (as in Place); all = 0: none. left: can be opened now; later: not yet, something has to happen in
         *  the story first. */
        int found, all, left, later;
        /** Of those left: on this map, on others. */
        int here, elsewhere;
        /** At most three, the last chances first; empty: nothing to miss. */
        final List<Line> lines = new ArrayList<>();
        /** Drawn only when the player asks, or at EVERYTHING; empty at COUNTS. */
        final List<Spot> spots = new ArrayList<>();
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
    private static final class Warning { char store; int kind; int[] ids, from, late, hide, done, by, last, areas, unless, at; List<Need> needs; String text, one, more; }
    private static final class Nudge { List<Need> from, until; int[] areas, at; boolean optional; Hint says; }
    /** also: another version of its map. */
    private static final class Chest { int flag, area, map, also; float x, y; }
    /** closed: where the game takes the visit back, the flag that is on from then on, -1: none; the record of all saves still knows it. */
    private static final class Site { int area, look, visited, closed; String title; }
    /** What was in a chest that can be lost: its text in the game, empty for money. */
    private static final class Thing { String text; boolean elsewhere; }

    private final int game;
    private final List<Warning> warnings = new ArrayList<>();
    private final List<Nudge> nudges = new ArrayList<>();
    private final List<Chest> chests = new ArrayList<>();
    private final List<Site> sites = new ArrayList<>();
    /** For the chests that are not open to the party from the start: the flags of the story that are all on once they are. */
    private final Map<Integer, int[]> ways = new HashMap<>();
    private final Map<Integer, Thing> things = new HashMap<>();
    private final Set<Integer> sea;
    private final JSONObject say;
    private final Locale locale;
    private String areas = "";

    /* What the game said last. */
    private int[] story = new int[0], opened = story, ever = story;
    private Set<Integer> beaten, words, learned;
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
        a = o.getJSONArray("chests");
        for (int i = 0; i < a.length(); i++) {
            JSONArray c = a.getJSONArray(i);
            Chest k = chests.isEmpty() ? null : chests.get(chests.size() - 1);
            if (k != null && k.flag == c.getInt(0)) { k.also = c.getInt(2); continue; }
            k = new Chest();
            k.flag = c.getInt(0);
            k.area = c.getInt(1);
            k.map = k.also = c.getInt(2);
            k.x = c.getInt(3);
            k.y = c.getInt(4);
            chests.add(k);
        }
        a = o.getJSONArray("places");
        for (int i = 0; i < a.length(); i++) {
            JSONArray p = a.getJSONArray(i);
            Site s = new Site();
            s.area = p.getInt(0);
            s.title = p.getString(1);
            s.visited = p.getInt(2);
            s.look = p.getInt(3);
            s.closed = p.optInt(4, -1);
            sites.add(s);
        }
        a = o.getJSONArray("later");
        for (int i = 0; i < a.length(); i++) for (int f : numbers(a.getJSONArray(i).getJSONArray(1))) ways.put(f, numbers(a.getJSONArray(i).getJSONArray(0)));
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
        w.kind = o.getInt("kind");
        w.store = o.getString("in").charAt(0);
        w.ids = numbers(o, "ids");
        w.from = numbers(o, "from");
        w.late = numbers(o, "late");
        w.hide = numbers(o, "hide");
        w.done = numbers(o, "done");
        w.by = numbers(o, "by");
        w.last = numbers(o, "last");
        w.areas = numbers(o, "areas");
        w.unless = numbers(o, "unless");
        w.at = numbers(o, "at");
        w.needs = needs(o, "needs");
        JSONObject t = o.getJSONObject(o.has(language) ? language : "en");
        w.text = t.getString("text");
        w.one = t.optString("one", w.text);
        w.more = t.has("more") ? t.getString("more") : null;
        return w;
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
        case 't': return bit(opened, id);
        case 'm': return beaten.contains(id);
        case 'w': return words.contains(id);
        case 'a': return learned.contains(id);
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
        int[] way = ways.get(chest);
        return way == null || on(way);
    }
    /** Whether it is too late for a chest that is still closed. */
    private boolean gone(int chest) {
        for (Warning w : warnings) if (w.store == 't' && in(w.ids, chest) && !past(w.done) && (past(w.late) || !met(w.needs) && past(w.by))) return true;
        return false;
    }

    /** What it needs named, for the game: "area:number of its text", only places where the player has been, and "c&lt;flag&gt;:text" for what was in a
     *  chest there, only once it is lost. */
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
        map = o.getInt("map");
        area = s.area = o.getInt("area");

        for (Warning w : warnings) {
            Line l = line(w, o.getJSONObject("areas"));
            if (l != null) s.lines.add(l);
        }
        s.lines.sort((a, b) -> Boolean.compare(b.last, a.last));    // (as urgent as each other: in the order of the story)
        while (s.lines.size() > LINES) s.lines.remove(LINES);
        places(s, o, level);
        if (level > COUNTS) hints(s, o.getJSONObject("areas"));
        if (s.last()) s.strip = lastOf(s.lines);
        else if (s.left > 0) s.strip = count(say.getJSONArray("here"), s.left);
        return s;
    }

    private boolean been(Site t) {
        for (Chest c : chests) if (c.area == t.area && bit(opened, c.flag)) return true;
        return t.area == area || bit(story, t.visited) || t.closed >= 0 && bit(story, t.closed) && bit(ever, t.visited);
    }
    /** A sentence with "here" or "this place" in it, for a party that stands elsewhere: the name of the place that it means, before it; without a name that the player knows, "Once you are there". */
    private String of(int[] at, String text, JSONObject names) throws JSONException {
        if (at.length == 0 || in(at, area)) return text;
        String place = "";
        for (int a : at) for (Site t : sites) if (place.isEmpty() && t.area == a && been(t)) place = names.optString(String.valueOf(a), "");
        return (place.isEmpty() ? say.getString("elsewhere") : place) + ": " + text;
    }
    /** null: it is not its time, or nothing is missing. */
    private Line line(Warning w, JSONObject names) throws JSONException {
        if (!on(w.from) || past(w.late) || past(w.hide) || past(w.done) || !met(w.needs) || w.areas.length > 0 && !in(w.areas, area) || in(w.unless, area)) return null;
        Line l = new Line();
        // (one thing to do can be about opening the way to chests: then it is no matter that they are still closed)
        for (int id : w.ids) if (!has(w.store, id) && (w.kind != CHEST || open(id))) {
            l.left++;
            if (sea.contains(id)) l.swim++;
        }
        if (l.left == 0) return null;
        if (w.kind == TODO) l.left = 1;
        l.kind = w.kind == ENEMY && l.swim == l.left ? SEA : w.kind;
        l.text = of(w.at, count(l.left == 1 ? w.one : w.text, l.left), names);
        l.away = w.at.length > 0 && !in(w.at, area);
        l.more = w.more;
        l.last = past(w.last);
        for (Chest c : chests) l.whole |= w.kind == CHEST && c.area == area && in(w.ids, c.flag);
        l.here = l.whole || w.at.length > 0 && !l.away;
        return l;
    }
    /** "Last chance: 3 chests, 1 enemy": what is missing, by its kind, at most three of them. */
    private String lastOf(List<Line> lines) throws JSONException {
        int[] n = new int[TODO + 1];
        for (Line l : lines) if (l.last) {
            n[l.kind] += l.left;
            if (l.kind == ENEMY) { n[ENEMY] -= l.swim; n[SEA] += l.swim; }
        }
        String all = "";
        int kinds = 0;
        for (int k = 0; k < n.length; k++) {
            if (n[k] == 0) continue;
            if (kinds++ == LINES) { all = say.getString("more").replace("{list}", all); break; }
            all += (all.isEmpty() ? "" : ", ") + count(say.getJSONArray("count").getJSONArray(k), n[k]);
        }
        return say.getString("last").replace("{list}", all);
    }

    /** One made for the place where the party is goes first, then the first of the list; a side trip only wins by its place. */
    private void hints(Screen s, JSONObject names) throws JSONException {
        Nudge first = null, way = null;
        for (Nudge n : nudges) {
            if (!met(n.from) || met(n.until)) continue;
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
            Place p = all.computeIfAbsent(c.area, k -> new Place());
            boolean has = bit(opened, c.flag), gone = !has && gone(c.flag), free = !has && !gone && open(c.flag);
            p.all++;
            if (has) p.found++; else if (gone) p.lost++; else if (!free) p.later++;
            if (c.area != area || !free || level == COUNTS) continue;
            Spot t = new Spot();
            t.flag = c.flag;
            t.map = c.also == map ? map : c.map;
            t.x = c.x;
            t.y = c.y;
            s.spots.add(t);
            if (t.map == map) s.here++; else s.elsewhere++;
        }
        Place at = all.get(area);
        if (at != null) {
            s.found = at.found; s.all = at.all; s.later = at.later;
            s.left = at.all - at.found - at.lost - at.later;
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
            if (p.lost > 0) for (Chest c : chests) if (c.area == t.area && !bit(opened, c.flag) && gone(c.flag)) {
                Thing i = things.get(c.flag);
                String name = i.text.isEmpty() ? say.getString("money") : names.optString("c" + c.flag, "");
                if (!i.text.isEmpty()) inChests.append(" c").append(c.flag).append(':').append(i.text);
                if (name.isEmpty()) continue;
                p.missed.add(name);
                if (i.elsewhere) p.elsewhere++;
            }
        }
        areas = ask.append(inChests).toString();
    }
}
