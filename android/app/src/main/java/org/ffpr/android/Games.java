package org.ffpr.android;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The games in the app's storage: files/games/&lt;any folder&gt;/ with &lt;name&gt;.exe next to &lt;name&gt;_Data, the
 * layout of a PC installation. Saves, settings and the code cache of each game go to files/user/&lt;name&gt;/.
 */
final class Games {
    static final String[] KNOWN = { "FINAL FANTASY", "FINAL FANTASY II", "FINAL FANTASY III",
            "FINAL FANTASY IV", "FINAL FANTASY V", "FINAL FANTASY VI" };

    static final class Game {
        final File dir; final String name;
        Game(File dir, String name) { this.dir = dir; this.name = name; }
    }

    private Games() { }

    static File root(Context c) { return new File(c.getExternalFilesDir(null), "games"); }
    static File userDir(Context c, String name) { return new File(c.getExternalFilesDir(null), "user/" + name); }

    /** The name of the game installed in a folder, null if it holds no complete copy of one. */
    static String nameIn(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null || !new File(dir, "UnityPlayer.dll").isFile() || !new File(dir, "GameAssembly.dll").isFile()) return null;
        for (File f : fs) {
            String n = f.getName();
            if (!n.toLowerCase(java.util.Locale.ROOT).endsWith(".exe")) continue;
            n = n.substring(0, n.length() - 4);
            if (new File(dir, n + "_Data/il2cpp_data/Metadata/global-metadata.dat").isFile()) return n;
        }
        return null;
    }

    /** For the home screen, where a name has little room: "FF4PR Recomp". */
    static String shortName(String name) {
        int i = order(name);
        return i < KNOWN.length ? "FF" + (i + 1) + "PR Recomp" : name;
    }

    static int order(String name) {
        for (int i = 0; i < KNOWN.length; i++) if (KNOWN[i].equalsIgnoreCase(name)) return i;
        return KNOWN.length;
    }

    static List<Game> list(Context c) {
        List<Game> out = new ArrayList<>();
        File[] ds = root(c).listFiles();
        if (ds != null) for (File d : ds) {
            String n = d.isDirectory() ? nameIn(d) : null;
            if (n != null) out.add(new Game(d, n));
        }
        out.sort((a, b) -> order(a.name) != order(b.name) ? order(a.name) - order(b.name) : a.name.compareTo(b.name));
        return out;
    }

    /** By name ("FINAL FANTASY II"), folder name ("ff2") or null. */
    static Game find(Context c, String key) {
        for (Game g : list(c)) if (g.name.equalsIgnoreCase(key) || g.dir.getName().equalsIgnoreCase(key)) return g;
        return null;
    }
}
