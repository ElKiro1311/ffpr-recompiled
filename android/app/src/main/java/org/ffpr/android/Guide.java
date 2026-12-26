package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the guide says at one moment: from what the game says (runtime/src/guide.c) and our own data (assets/guide/ff&lt;n&gt;.json).
 * No Android here, so that it can be tested on a PC. One thread at a time. Flags are looked at one by one, never compared as numbers.
 */
final class Guide {
    /** How much it shows: only counts, more on request, everything unasked. */
    static final int COUNTS = 0, HINTS = 1, EVERYTHING = 2;

    /** Of a chest that is left: the middle of it, in pixels of the game's map from its upper left corner. */
    static final class Spot { int flag, map; float x, y; }
    /** all = found + later + those that can be opened now. later: the way to them is still closed. */
    static final class Place { int area; String name; boolean here; int found, all, later; }
    static final class Hint { String first, answer; }
    /** What the number of a goal is: so many up to now, as far as it is at this moment, chests found, entries filled in; HERE: only since
     *  the player plays in this app, because the game keeps this number on Steam and not in its saves. */
    static final int SO_FAR = 0, LEVEL = 1, CHESTS = 2, BESTIARY = 3, HERE = 4;
    /** goal = 0: there is nothing to count, or the total stays hidden. kind: SO_FAR and so on. */
    static final class Goal { String text; int kind, now, goal; boolean story, earned; }

    static final class Screen {
        /** false: no save is loaded, or the game has no guide yet. */
        boolean ready;
        /** The number of the place where the party is, also while the game has not named it. */
        int area = -1;
        /** Chests of the place where the party is; all = 0: none. left: can be opened now; later: not yet, something has to happen in the story first. */
        int found, all, left, later;
        /** Of those left: on this map, on others. */
        int here, elsewhere;
        /** Drawn only when the player asks, or at EVERYTHING; empty at COUNTS. */
        final List<Spot> spots = new ArrayList<>();
        /** null: none for this moment. */
        Hint hint;
        /** Places visited, in the order of the story. */
        final List<Place> back = new ArrayList<>();
        final List<Goal> goals = new ArrayList<>();
        /** The line under the map; null: nothing to say. */
        String strip;
    }

    private static final class Nudge { int[] from, until, areas; boolean optional; Hint says; }
    private static final class Chest { int flag, area, map; float x, y; }
    private static final class Site { int area, look, visited; String title; }

    private final int game;
    private final List<Nudge> nudges = new ArrayList<>();
    private final List<Chest> chests = new ArrayList<>();
    private final List<Site> sites = new ArrayList<>();
    /** For the chests that are not open to the party from the start: the flags of the story that are all on once they are. */
    private final Map<Integer, int[]> ways = new HashMap<>();
    private final JSONObject say;
    private final Locale locale;
    private List<Goal> goals = Collections.emptyList();
    private String areas = "";

    /* What the game said last. */
    private int[] story = new int[0], opened = story;
    private int map, area;

    Guide(String data, String language) throws JSONException {
        JSONObject o = new JSONObject(data);
        game = o.getInt("game");
        say = o.getJSONObject("say").getJSONObject(o.getJSONObject("say").has(language) ? language : "en");
        locale = new Locale(language);
        JSONArray a = o.getJSONArray("hints");
        for (int i = 0; i < a.length(); i++) {
            JSONObject h = a.getJSONObject(i), t = h.getJSONObject(h.has(language) ? language : "en");
            Nudge n = new Nudge();
            n.from = numbers(h, "from");
            n.until = numbers(h, "until");
            n.areas = numbers(h, "areas");
            n.optional = h.optBoolean("optional");
            n.says = new Hint();
            n.says.first = t.getString("first");
            n.says.answer = t.getString("answer");
            nudges.add(n);
        }
        a = o.getJSONArray("chests");
        for (int i = 0; i < a.length(); i++) {
            JSONArray c = a.getJSONArray(i);
            Chest k = new Chest();
            k.flag = c.getInt(0);
            k.area = c.getInt(1);
            k.map = c.getInt(2);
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
            sites.add(s);
        }
        a = o.getJSONArray("later");
        for (int i = 0; i < a.length(); i++) for (int f : numbers(a.getJSONArray(i).getJSONArray(1))) ways.put(f, numbers(a.getJSONArray(i).getJSONArray(0)));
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
    private static boolean in(int[] all, int one) {
        for (int n : all) if (n == one) return true;
        return false;
    }
    /** Whether the party can get to that chest at all by now. */
    private boolean open(int chest) {
        int[] way = ways.get(chest);
        return way == null || on(way);
    }

    /** What it needs named, for the game: "area:number of its text", only places where the player has been. */
    String areas() { return areas; }
    /** How each place is drawn (GuideArt.place), by its area. */
    Map<Integer, Integer> looks() {
        Map<Integer, Integer> to = new HashMap<>();
        for (Site t : sites) to.put(t.area, t.look);
        return to;
    }

    /** The progress of the achievements, as runtime/src/achievements.c keeps it (achievements.txt). */
    void goals(String kept) throws JSONException {
        Map<String, List<long[]>> all = new java.util.LinkedHashMap<>();
        List<Goal> to = new ArrayList<>();
        JSONObject texts = say.getJSONObject("goals");
        int part = 0;
        boolean hidden = false;
        for (String l : kept.split("\n")) {                   // goal <name> <type> <goal> <now> <when>
            String[] w = l.trim().split(" ");
            if (w.length != 6 || !w[0].equals("goal")) continue;
            long[] n = { Long.parseLong(w[3]), Long.parseLong(w[4]), Long.parseLong(w[5]), Long.parseLong(w[2]) };
            if (!w[1].startsWith("scenario_")) { all.computeIfAbsent(w[1], k -> new ArrayList<>()).add(n); continue; }
            if (n[2] == 0) hidden = true; else to.add(goal(count(say.getString("story"), ++part), 0, 0, true, true));      // (a gap would tell what is missing)
        }
        if (hidden) to.add(goal(say.getString("hidden"), 0, 0, true, false));      // only one: how many are left would tell how long the story is
        List<Goal> counted = new ArrayList<>();
        for (Map.Entry<String, List<long[]>> e : all.entrySet()) {
            if (!texts.has(e.getKey())) continue;
            List<long[]> l = e.getValue();
            l.sort((a, b) -> Long.compare(a[0], b[0]));
            boolean total = e.getKey().equals("treasure_box") || e.getKey().equals("picture_book");
            long[] top = l.get(l.size() - 1), next = top;
            if (!total) for (int i = l.size() - 1; i >= 0; i--) if (l.get(i)[2] == 0) next = l.get(i);
            Goal g = goal(count(texts.getString(e.getKey()), (int) next[0]), (int) Math.max(0, next[1]), next[0] > 1 ? (int) next[0] : 0, false, next[2] != 0);
            if (g.goal == 0) g.now = 0;
            g.kind = e.getKey().equals("treasure_box") ? CHESTS : e.getKey().equals("picture_book") ? BESTIARY : e.getKey().startsWith("level_") ? LEVEL : next[3] == 2 || next[3] == 3 ? HERE : SO_FAR;
            counted.add(g);
        }
        counted.addAll(to);
        goals = counted;
    }
    private static Goal goal(String text, int now, int goal, boolean story, boolean earned) {
        Goal g = new Goal();
        g.text = text;
        g.now = now;
        g.goal = goal;
        g.story = story;
        g.earned = earned;
        return g;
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
        map = o.getInt("map");
        area = s.area = o.getInt("area");

        places(s, o, level);
        if (level > COUNTS) hints(s);
        for (Goal g : goals) {
            Goal shown = goal(g.text, g.now, level < EVERYTHING && (g.kind == CHESTS || g.kind == BESTIARY) ? 0 : g.goal, g.story, g.earned);
            shown.kind = g.kind;
            s.goals.add(shown);
        }
        if (s.left > 0) s.strip = count(say.getJSONArray("here"), s.left);
        return s;
    }

    /** One made for the place where the party is goes first, then the first of the list; a side trip only wins by its place. */
    private void hints(Screen s) {
        Nudge first = null, way = null;
        for (Nudge n : nudges) {
            if (!on(n.from) || on(n.until)) continue;
            if (way == null && !n.optional) way = n;
            if (first == null && in(n.areas, area)) first = n;
        }
        if (first == null) first = way;
        if (first != null) s.hint = first.says;
    }

    private void places(Screen s, JSONObject now, int level) throws JSONException {
        JSONObject names = now.getJSONObject("areas");
        Map<Integer, Place> all = new HashMap<>();
        for (Chest c : chests) {
            Place p = all.computeIfAbsent(c.area, k -> new Place());
            boolean has = bit(opened, c.flag), free = !has && open(c.flag);
            p.all++;
            if (has) p.found++; else if (!free) p.later++;
            if (c.area != area || !free || level == COUNTS) continue;
            Spot t = new Spot();
            t.flag = c.flag;
            t.map = c.map;
            t.x = c.x;
            t.y = c.y;
            s.spots.add(t);
            if (t.map == map) s.here++; else s.elsewhere++;
        }
        Place at = all.get(area);
        if (at != null) {
            s.found = at.found; s.all = at.all; s.later = at.later;
            s.left = at.all - at.found - at.later;
        }

        StringBuilder ask = new StringBuilder();
        for (Site t : sites) {
            Place p = all.computeIfAbsent(t.area, k -> new Place());
            p.here = t.area == area;
            if (!p.here && p.found == 0 && !bit(story, t.visited)) continue;
            ask.append(ask.length() > 0 ? " " : "").append(t.area).append(':').append(t.title);
            p.area = t.area;
            p.name = names.optString(String.valueOf(t.area), "");
            if (!p.name.isEmpty()) s.back.add(p);
        }
        areas = ask.toString();
    }
}
