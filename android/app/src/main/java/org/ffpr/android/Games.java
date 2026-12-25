package org.ffpr.android;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The games in the app's storage: files/games/&lt;any folder&gt;/ with &lt;name&gt;.exe next to &lt;name&gt;_Data, the
 * layout of a PC installation. Saves, settings and the code cache of each game go to files/user/&lt;name&gt;/.
 */
final class Games {
    static final String[] KNOWN = { "FINAL FANTASY", "FINAL FANTASY II", "FINAL FANTASY III",
            "FINAL FANTASY IV", "FINAL FANTASY V", "FINAL FANTASY VI" };

    /**
     * Files inside &lt;name&gt;_Data that the six games have and need to start. Copies interrupted before the mark existed
     * (older versions or a folder copied by cable) are recognised by these as well.
     */
    static final String[] CORE = {
            "boot.config",
            "globalgamemanagers",
            "globalgamemanagers.assets",
            "level0",
            "resources.assets",
            "sharedassets0.assets",
            "Plugins/x86_64/DiskUtilsWinAPI.dll",
            "Plugins/x86_64/sead.dll",
            "Plugins/x86_64/steam_api64.dll",
            "Resources/unity default resources",
            "Resources/unity_builtin_extra",
            "StreamingAssets/aa/catalog.json",
            "StreamingAssets/aa/settings.json"
    };

    /** Left in the game folder while a copy is unfinished: "files=<count>", "bytes=<total>" and "tree=<source folder>". */
    static final String COPY_MARK = ".copy-in-progress";

    static final class Game {
        final File dir; final String name;
        /** True: every file is there and no copy is pending. */
        final boolean complete;
        /** For an unfinished copy: bytes already in the folder, and the total (or -1 when it is not known). */
        final long have, total;
        /** An old copy (see GameVersions), with the versions read from it and the one the app needs. */
        final boolean old;
        final String found, needed, unity;
        Game(File dir, String name, boolean complete, long have, long total, GameVersions.Info v) {
            this.dir = dir; this.name = name; this.complete = complete; this.have = have; this.total = total;
            this.old = v.isOld(name); this.found = v.game; this.needed = GameVersions.neededFor(name); this.unity = v.unity;
        }
    }

    private Games() { }

    /** The versions of the copy in a folder, unreadable when its globalgamemanagers is not there or says nothing. */
    static GameVersions.Info infoOf(File dir, String name) {
        return GameVersions.read(new File(new File(dir, name + "_Data"), "globalgamemanagers"));
    }

    /** True when a list of files (from the game's folder, in lower case) holds all that nameIn asks of a whole game. */
    static boolean wholeIn(Set<String> rels, String name) {
        String n = name.toLowerCase(Locale.ROOT), data = n + "_data/";
        if (!rels.contains(n + ".exe") || !rels.contains("unityplayer.dll") || !rels.contains("gameassembly.dll")
                || !rels.contains(data + "il2cpp_data/metadata/global-metadata.dat")) return false;
        for (String rel : CORE) if (!rels.contains(data + rel.toLowerCase(Locale.ROOT))) return false;
        return true;
    }

    static File root(Context c) { return new File(c.getExternalFilesDir(null), "games"); }
    static File userDir(Context c, String name) { return new File(c.getExternalFilesDir(null), "user/" + name); }

    private static boolean complete(File dir, String name) {
        if (!new File(dir, name + ".exe").isFile()) return false;
        File data = new File(dir, name + "_Data");
        if (!new File(data, "il2cpp_data/Metadata/global-metadata.dat").isFile()) return false;
        for (String rel : CORE) if (!new File(data, rel).isFile()) return false;
        return true;
    }

    /** The name of the game installed in a folder, null if it holds no complete copy of one. */
    static String nameIn(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null || !new File(dir, "UnityPlayer.dll").isFile() || !new File(dir, "GameAssembly.dll").isFile()) return null;
        for (File f : fs) {
            String n = f.getName();
            if (!n.toLowerCase(Locale.ROOT).endsWith(".exe")) continue;
            n = n.substring(0, n.length() - 4);
            if (complete(dir, n)) return n;
        }
        return null;
    }

    /** A folder that looks like a game, whole or not, so an interrupted copy can be shown in the list. */
    private static String candidateIn(File dir) {
        String full = nameIn(dir);
        if (full != null) return full;
        File[] fs = dir.listFiles();
        if (fs == null) return null;
        for (File f : fs) {
            String n = f.getName();
            if (f.isFile() && n.toLowerCase(Locale.ROOT).endsWith(".exe")) return n.substring(0, n.length() - 4);
        }
        for (File f : fs) {
            if (f.isDirectory() && f.getName().endsWith("_Data")) return f.getName().substring(0, f.getName().length() - 5);
        }
        if (mark(dir).isFile() && !dir.getName().startsWith(".")) return dir.getName();
        return null;
    }

    static File mark(File dir) { return new File(dir, COPY_MARK); }

    /** Writes the mark before the first file of a copy. */
    static void writeMark(File dir, int files, long bytes) throws IOException {
        writeMark(dir, files, bytes, null);
    }

    /** Writes the mark before the first file of a copy, with the folder the copy comes from. */
    static void writeMark(File dir, int files, long bytes, String tree) throws IOException {
        writeMark(dir, files, bytes, tree, "");
    }

    /** The same, saying what the folder holds meanwhile: copying(...), REPLACING or what markState read. */
    static void writeMark(File dir, int files, long bytes, String tree, String state) throws IOException {
        dir.mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(mark(dir)), StandardCharsets.UTF_8)) {
            w.write("files=" + files + "\nbytes=" + bytes + "\n");
            if (tree != null && !tree.isEmpty()) w.write("tree=" + tree.replace('\n', ' ').replace('\r', ' ') + "\n");
            w.write(state);
        }
    }

    /** In the mark while the files of another version are being taken out. */
    static final String REPLACING = "replacing=1\n";

    /** In the mark while a copy is under way: the version of the files being copied. */
    static String copying(GameVersions.Info v) {
        return "game=" + (v.game != null ? v.game : "") + "\nunity=" + (v.unity != null ? v.unity : "") + "\n";
    }

    /** The lines of the mark that say what is in the folder; "" when it says nothing or there is none. */
    static String markState(File dir) {
        StringBuilder s = new StringBuilder();
        if (mark(dir).isFile()) try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(mark(dir)), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.startsWith("game=") || l.startsWith("unity=") || l.startsWith("replacing=")) s.append(l).append('\n');
            }
        } catch (IOException ignored) { }
        return s.toString();
    }

    /**
     * The version of what a folder holds: the one its unfinished copy noted (its globalgamemanagers may not be there
     * yet), else the one in its globalgamemanagers. Null when the app stopped while taking a version out: what is left
     * is of no version.
     */
    static GameVersions.Info heldIn(File dir, String name) {
        String game = null, unity = null;
        boolean noted = false;
        for (String l : markState(dir).split("\n")) {
            if (l.startsWith("replacing=")) return null;
            if (l.startsWith("game=") && l.length() > 5) game = l.substring(5);
            if (l.startsWith("unity=")) { noted = true; if (l.length() > 6) unity = l.substring(6); }
        }
        return noted ? new GameVersions.Info(game, unity) : infoOf(dir, name);
    }

    /** The source folder saved with an unfinished copy, or null when the mark does not have one. */
    static String readTree(File dir) {
        File m = mark(dir);
        if (!m.isFile()) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(m), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.startsWith("tree=")) return l.substring(5).trim();
            }
        } catch (IOException ignored) { }
        return null;
    }

    /** {files, bytes} of the mark, -1 where it is not known, or null when there is no mark. */
    static long[] readMark(File dir) {
        File m = mark(dir);
        if (!m.isFile()) return null;
        long files = -1, bytes = -1;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(m), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                int eq = l.indexOf('=');
                if (eq < 0) continue;
                String k = l.substring(0, eq), v = l.substring(eq + 1).trim();
                try {
                    if (k.equals("files")) files = Long.parseLong(v);
                    else if (k.equals("bytes")) bytes = Long.parseLong(v);
                } catch (NumberFormatException ignored) { }
            }
        } catch (IOException ignored) {
            return new long[] { -1, -1 };
        }
        return new long[] { files, bytes };
    }

    static void clearMark(File dir) { mark(dir).delete(); }

    /** Everything already copied into a game folder, without the mark or half-written .part files. */
    private static long bytesIn(File f) {
        if (f.isFile()) {
            String n = f.getName();
            return n.equals(COPY_MARK) || n.endsWith(".part") ? 0 : f.length();
        }
        File[] fs = f.listFiles();
        long s = 0;
        if (fs != null) for (File x : fs) s += bytesIn(x);
        return s;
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

    /** Whole and unfinished copies, so an interrupted one is never offered as a game. */
    static List<Game> list(Context c) {
        List<Game> out = new ArrayList<>();
        File[] ds = root(c).listFiles();
        if (ds != null) for (File d : ds) {
            if (!d.isDirectory()) continue;
            String n = nameIn(d);
            boolean marked = mark(d).isFile();
            if (n != null && !marked) {
                out.add(new Game(d, n, true, 0, -1, infoOf(d, n)));
                continue;
            }
            String cand = n != null ? n : candidateIn(d);
            if (cand == null) continue;
            long[] m = readMark(d);
            long total = m != null && m[1] > 0 ? m[1] : -1;
            long have = bytesIn(d);
            if (total >= 0 && have > total) have = total;
            out.add(new Game(d, cand, false, have, total, infoOf(d, cand)));
        }
        out.sort((a, b) -> order(a.name) != order(b.name) ? order(a.name) - order(b.name) : a.name.compareTo(b.name));
        return out;
    }

    /** By name ("FINAL FANTASY II"), folder name ("ff2") or null. Includes unfinished copies. */
    static Game find(Context c, String key) {
        for (Game g : list(c)) if (g.name.equalsIgnoreCase(key) || g.dir.getName().equalsIgnoreCase(key)) return g;
        return null;
    }
}
