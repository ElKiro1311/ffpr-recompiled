package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * Which enemies are still to be met, and the fewest places to go for them ("live" in the guide's data). It only knows those that come while walking
 * about: a boss or a fight of the story is never among them, and neither is one that the story has taken away.
 */
final class GuideLive {
    /** What a place can be besides an area: the open country of a world map, and its sea. */
    static int outdoors(int map) { return -2 * map; }
    static int sea(int map) { return -2 * map - 1; }

    /** One place to go to: how many are met there that no place before it in the list has, how many of these come seldom, and on which floors
     *  (numbers of the game's names of floors; empty where a floor has no name). */
    static final class Stop { int place, enemies, rare; int[] floors; }
    static final class Answer {
        /** Only places where the player has been, and where they can be met now; the best first. */
        final List<Stop> stops = new ArrayList<>();
        /** How many live only where the player has not been, or cannot be met yet; -1: there may be some, and it is not told. */
        int elsewhere = -1;
    }
    private static final class Home { int place; int[] from, until, floors; }
    private static final class Enemy { int id; boolean rare; Home[] homes; }

    private final Enemy[] all;

    GuideLive(JSONArray rows) throws JSONException {
        all = new Enemy[rows == null ? 0 : rows.length()];
        for (int i = 0; i < all.length; i++) {
            JSONArray r = rows.getJSONArray(i);
            Enemy e = all[i] = new Enemy();
            e.id = r.getInt(0);
            e.rare = r.getInt(1) != 0;
            e.homes = new Home[r.length() - 2];
            for (int k = 0; k < e.homes.length; k++) {
                JSONArray h = r.getJSONArray(k + 2);
                Home to = e.homes[k] = new Home();
                to.place = h.getInt(0);
                to.from = flags(h.get(1));
                to.until = flags(h.get(2));
                to.floors = new int[h.length() - 3];
                for (int f = 0; f < to.floors.length; f++) to.floors[f] = h.getInt(f + 3);
            }
        }
    }
    private static int[] flags(Object o) throws JSONException {
        if (!(o instanceof JSONArray)) return new int[] { ((Number) o).intValue() };
        JSONArray a = (JSONArray) o;
        int[] to = new int[a.length()];
        for (int i = 0; i < to.length; i++) to[i] = a.getInt(i);
        return to;
    }

    boolean knows() { return all.length > 0; }
    /** The areas where the party has been, and what else must be so: the country or the sea of a world map, because somebody was beaten who can have been met nowhere else. */
    Set<Integer> been(Set<Integer> beaten, Set<Integer> areas, IntPredicate story) {
        Set<Integer> to = new HashSet<>(areas);
        for (Enemy e : all) {
            if (!beaten.contains(e.id)) continue;
            int only = 0, n = 0;
            for (Home h : e.homes) if (begun(h, story) && (h.place < 0 || areas.contains(h.place)) && (n == 0 || h.place != only)) { n++; only = h.place; }
            if (n == 1 && only < 0) to.add(only);
        }
        return to;
    }
    /** Whether this one can be met there now. */
    boolean meets(int enemy, int place, IntPredicate story) {
        for (Enemy e : all) if (e.id == enemy) for (Home h : e.homes) if (h.place == place && begun(h, story) && !gone(h, story)) return true;
        return false;
    }
    /** The same as ask, for these alone; elsewhere tells how many of them live only where the player has not been. */
    Answer find(Set<Integer> who, Set<Integer> visited, IntPredicate story) {
        Set<Integer> others = new HashSet<>();
        for (Enemy e : all) if (!who.contains(e.id)) others.add(e.id);
        return ask(others, visited, story, true);
    }
    /** beaten: as the game counts them. visited: areas, and for a world map outdoors() and sea(). story: whether a flag of the story is on.
     *  everything: the player wants to be told what is still ahead too. */
    Answer ask(Set<Integer> beaten, Set<Integer> visited, IntPredicate story, boolean everything) {
        List<Enemy> open = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        int elsewhere = 0;
        for (Enemy e : all) {
            if (beaten.contains(e.id)) continue;
            boolean here = false, ever = false;
            for (Home h : e.homes) {
                if (gone(h, story)) continue;
                ever = true;
                if (!visited.contains(h.place) || !begun(h, story)) continue;
                here = true;
                if (!places.contains(h.place)) places.add(h.place);
            }
            if (here) open.add(e); else if (ever) elsewhere++;
        }
        Collections.sort(places);
        BitSet[] who = new BitSet[places.size()];
        for (int p = 0; p < who.length; p++) {
            who[p] = new BitSet();
            for (int i = 0; i < open.size(); i++) if (home(open.get(i), places.get(p), story) != null) who[p].set(i);
        }
        Answer a = new Answer();
        if (everything) a.elsewhere = elsewhere;
        List<Integer> go = new ArrayList<>(fewest(who, open.size()));
        BitSet left = new BitSet();
        left.set(0, open.size());
        while (!go.isEmpty()) {
            int best = -1, most = 0;
            for (int p : go) {
                BitSet b = (BitSet) who[p].clone();
                b.and(left);
                if (b.cardinality() > most) { most = b.cardinality(); best = p; }
            }
            if (best < 0) break;                            // (the others of a list that is not the shortest add nobody)
            BitSet got = (BitSet) who[best].clone();
            got.and(left);
            left.andNot(got);
            Stop s = new Stop();
            s.place = places.get(best);
            s.enemies = most;
            BitSet floors = new BitSet();
            for (int i = got.nextSetBit(0); i >= 0; i = got.nextSetBit(i + 1)) {
                if (open.get(i).rare) s.rare++;
                for (int f : home(open.get(i), s.place, story).floors) if (f > 0) floors.set(f);
            }
            s.floors = floors.stream().toArray();
            a.stops.add(s);
            go.remove((Integer) best);
        }
        return a;
    }
    private static boolean gone(Home h, IntPredicate story) { for (int f : h.until) if (story.test(f)) return true; return false; }
    private static boolean begun(Home h, IntPredicate story) { for (int f : h.from) if (!story.test(f)) return false; return true; }
    private static Home home(Enemy e, int place, IntPredicate story) {
        for (Home h : e.homes) if (h.place == place && begun(h, story) && !gone(h, story)) return h;
        return null;
    }

    /** After so many tries the best answer that is known stands: everybody is in it, only not always in the fewest places. The tables of the six games need far fewer. */
    private static final int TRIES = 20_000;
    private int tries;
    private List<Integer> best;
    /** The fewest of the sets that have everybody. */
    private List<Integer> fewest(BitSet[] who, int all) {
        BitSet left = new BitSet();
        left.set(0, all);
        best = greedy(who, all);
        tries = 0;
        search(who, left, new ArrayList<>());
        return best;
    }
    /** Each time the place with the most: everybody is in it, but it is not always the shortest list. */
    private static List<Integer> greedy(BitSet[] who, int all) {
        List<Integer> to = new ArrayList<>();
        BitSet left = new BitSet();
        left.set(0, all);
        while (!left.isEmpty()) {
            int best = -1, top = 0;
            for (int p = 0; p < who.length; p++) {
                BitSet b = (BitSet) who[p].clone();
                b.and(left);
                if (b.cardinality() > top) { top = b.cardinality(); best = p; }
            }
            left.andNot(who[best]);
            to.add(best);
        }
        return to;
    }
    private void search(BitSet[] who, BitSet left, List<Integer> taken) {
        if (left.isEmpty()) {
            if (taken.size() < best.size()) best = new ArrayList<>(taken);
            return;
        }
        if (++tries > TRIES || taken.size() + 1 >= best.size()) return;
        int most = 0, hard = -1, few = Integer.MAX_VALUE;
        for (int i = left.nextSetBit(0); i >= 0; i = left.nextSetBit(i + 1)) {      // (who lives in the fewest places decides first)
            int n = 0;
            for (BitSet b : who) if (b.get(i)) n++;
            if (n < few) { few = n; hard = i; }
        }
        int[] worth = new int[who.length];
        Integer[] order = new Integer[who.length];
        for (int p = 0; p < who.length; p++) {
            BitSet b = (BitSet) who[p].clone();
            b.and(left);
            worth[p] = b.cardinality();
            most = Math.max(most, worth[p]);
            order[p] = p;
        }
        if (taken.size() + (left.cardinality() + most - 1) / most >= best.size()) return;
        Arrays.sort(order, (a, b) -> worth[b] - worth[a]);
        for (int p : order) {
            if (!who[p].get(hard)) continue;
            BitSet rest = (BitSet) left.clone();
            rest.andNot(who[p]);
            taken.add(p);
            search(who, rest, taken);
            taken.remove(taken.size() - 1);
        }
    }
}
