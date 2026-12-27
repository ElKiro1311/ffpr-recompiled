package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** What the game says of itself at one moment (runtime/src/deck.c). */
final class DeckState {
    static final int MOVING = 1, PLAYER = 3, BATTLE = 13;

    static final class Unit {
        String name, ailments = "";
        int level, hp, maxHp, mp, maxMp;
        /** Magic in uses per level (FF I and III): left and most, of levels 1 to 8. */
        int[] uses;
    }
    static final class Icon { float x, y; int type; }
    /** A place on the map of the world. */
    static final class Town { float x, y; boolean visited; String name; }
    /** A help that the game itself offers: on or off, or how many times more. */
    static final class Boost { String id, name; boolean onOff; float value; }
    static final class Item { String name, about; int count, equipped, type; }

    int state = -1, gil, steps;
    long seconds;
    String place = "";
    final List<Unit> party = new ArrayList<>(), foes = new ArrayList<>();
    final List<Icon> icons = new ArrayList<>();
    final List<Town> towns = new ArrayList<>();
    /** The picture of the map (0 = none), its size, where the party is on it and which way it looks; scale = its pixels per pixel of the game. */
    int picture, mapW, mapH;
    /** The game's own number of that map. */
    int mapId;
    float x, y, dx, dy, scale = 1;
    final List<Boost> boosts = new ArrayList<>();
    /** The game's own words: "hp", "mp", "lv" (empty in FF II, which has no levels), "gil", "keys", and the multipliers: "x0", "x0.5"… */
    JSONObject words = new JSONObject();

    boolean playing() { return !party.isEmpty(); }

    static DeckState parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        DeckState s = new DeckState();
        s.state = o.optInt("state", -1);
        s.place = o.optString("place");
        s.gil = o.optInt("gil");
        s.steps = o.optInt("steps");
        s.seconds = o.optLong("time");
        units(o.optJSONArray("party"), s.party);
        units(o.optJSONArray("foes"), s.foes);
        JSONObject m = o.optJSONObject("map");
        if (m != null) {
            s.picture = m.getInt("pic");
            s.mapId = m.optInt("id");
            s.mapW = m.getInt("w");
            s.mapH = m.getInt("h");
            s.scale = (float) m.getDouble("k");
            s.x = (float) m.getDouble("x");
            s.y = (float) m.getDouble("y");
            s.dx = (float) m.getDouble("dx");
            s.dy = (float) m.getDouble("dy");
            JSONArray a = m.getJSONArray("ic");
            for (int i = 0; i < a.length(); i++) {
                Icon c = new Icon();
                c.x = (float) a.getJSONArray(i).getDouble(0);
                c.y = (float) a.getJSONArray(i).getDouble(1);
                c.type = a.getJSONArray(i).getInt(2);
                s.icons.add(c);
            }
            a = m.optJSONArray("towns");
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONArray t = a.getJSONArray(i);
                Town c = new Town();
                c.x = (float) t.getDouble(0);
                c.y = (float) t.getDouble(1);
                c.visited = t.getInt(3) != 0;
                c.name = t.getString(4);
                s.towns.add(c);
            }
        }
        if (o.has("words")) s.words = o.getJSONObject("words");
        JSONArray l = o.optJSONArray("boosts");
        for (int i = 0; l != null && i < l.length(); i++) {
            Boost b = new Boost();
            b.id = l.getJSONArray(i).getString(0);
            b.onOff = l.getJSONArray(i).getInt(1) != 0;
            b.value = (float) l.getJSONArray(i).getDouble(2);
            b.name = l.getJSONArray(i).getString(3);
            s.boosts.add(b);
        }
        return s;
    }

    private static void units(JSONArray a, List<Unit> to) throws JSONException {
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Unit u = new Unit();
            u.name = o.getString("n");
            u.level = o.getInt("lv");
            u.hp = o.getInt("hp");
            u.maxHp = o.getInt("mhp");
            u.mp = o.getInt("mp");
            u.maxMp = o.getInt("mmp");
            u.ailments = o.getJSONArray("st").join(", ").replace("\"", "");
            JSONArray l = o.optJSONArray("use");
            if (l != null) {
                u.uses = new int[l.length()];
                for (int k = 0; k < u.uses.length; k++) u.uses[k] = l.getInt(k);
            }
            to.add(u);
        }
    }

    static List<Item> items(String json, String which) throws JSONException {
        List<Item> to = new ArrayList<>();
        JSONArray a = new JSONObject(json).optJSONArray(which);
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            Item t = new Item();
            t.name = o.getString("n");
            t.about = o.getString("d");
            t.count = o.getInt("c");
            t.equipped = o.getInt("e");
            t.type = o.getInt("t");
            to.add(t);
        }
        return to;
    }
}
