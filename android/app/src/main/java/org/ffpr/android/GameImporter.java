package org.ffpr.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Copies a game from the player's own PC installation (a folder they pick) into the app's storage. */
final class GameImporter {
    interface Progress { void update(String file, long done, long total, long bytesPerSecond); }

    static final class Result {
        final boolean ok; final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private static final class Doc { String id, rel; long size; boolean sized, copied; }

    private final Context ctx;
    private final ContentResolver cr;
    private final Progress progress;
    private String name;
    private long done, total, t0, lastUi;
    private final byte[] buf = new byte[1 << 20];

    GameImporter(Context ctx, Progress progress) {
        this.ctx = ctx.getApplicationContext();
        this.cr = this.ctx.getContentResolver();
        this.progress = progress;
    }

    /** Only the game itself (relative path): not the extras sold with it, nor what other programs left there. */
    private boolean skipped(String rel) {
        String l = rel.toLowerCase(Locale.ROOT), n = name.toLowerCase(Locale.ROOT);
        return !(l.equals(n + ".exe") || l.equals("unityplayer.dll") || l.equals("gameassembly.dll") || l.startsWith(n + "_data/"));
    }

    private Cursor children(Uri tree, String docId) {
        return cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), new String[] {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE }, null, null, null);
    }

    /** The game folder: the picked one if it holds X.exe and X_Data, else a sub folder that does. */
    private String findRoot(Uri tree, String docId, int depth) {
        List<String> dirs = new ArrayList<>(), exes = new ArrayList<>(), datas = new ArrayList<>();
        try (Cursor c = children(tree, docId)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String n = c.getString(1);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    dirs.add(c.getString(0));
                    if (n.endsWith("_Data")) datas.add(n.substring(0, n.length() - 5));
                } else if (n.toLowerCase(Locale.ROOT).endsWith(".exe")) exes.add(n.substring(0, n.length() - 4));
            }
        }
        for (String e : exes) if (datas.contains(e)) { name = e; return docId; }
        if (depth >= 2) return null;
        for (String d : dirs) { String r = findRoot(tree, d, depth + 1); if (r != null) return r; }
        return null;
    }

    private void list(Uri tree, String docId, String prefix, List<Doc> out) {
        List<String[]> dirs = new ArrayList<>();
        try (Cursor c = children(tree, docId)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String rel = prefix + c.getString(1);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2))) {
                    if (!skipped(rel + "/")) dirs.add(new String[] { c.getString(0), rel + "/" });
                } else if (!skipped(rel)) {
                    boolean sized = !c.isNull(3);
                    Doc d = new Doc(); d.id = c.getString(0); d.rel = rel; d.sized = sized;
                    d.size = sized ? c.getLong(3) : 0;
                    out.add(d);
                }
            }
        }
        for (String[] d : dirs) list(tree, d[0], d[1], out);
    }

    Result importTree(Uri tree) {
        return importTree(tree, false);
    }

    /** The game folder's name, once peek or importTree has looked inside it. */
    String gameName() { return name; }

    private String childId(Uri tree, String docId, String display, boolean dir) {
        try (Cursor c = children(tree, docId)) {
            if (c == null) return null;
            while (c.moveToNext()) {
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                if (display.equals(c.getString(1)) && isDir == dir) return c.getString(0);
            }
        }
        return null;
    }

    /** The versions of the game in the picked folder, before anything is copied; unreadable when it cannot be read. */
    GameVersions.Info peek(Uri tree) {
        try {
            String root = findRoot(tree, DocumentsContract.getTreeDocumentId(tree), 0);
            if (root == null) return new GameVersions.Info(null, null);
            String data = childId(tree, root, name + "_Data", true);
            String id = data == null ? null : childId(tree, data, "globalgamemanagers", false);
            if (id == null) return new GameVersions.Info(null, null);
            try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))) {
                return GameVersions.parse(GameVersions.readAll(in));
            }
        } catch (Exception e) {
            return new GameVersions.Info(null, null);
        }
    }

    /** The versions of the listed source. A file that cannot be opened fails the copy before anything is touched: taken
     *  as "another version", it would take down the copy that is there. */
    private GameVersions.Info sourceInfo(Uri tree, List<Doc> files) throws IOException {
        for (Doc d : files) {
            if (!d.rel.equals(name + "_Data/globalgamemanagers")) continue;
            try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id))) {
                if (in == null) throw new IOException(d.rel);
                return GameVersions.parse(GameVersions.readAll(in));
            }
        }
        return new GameVersions.Info(null, null);
    }

    /** The folder the copy goes into: the one that already holds this game, whatever its name (a copy brought over USB
     *  keeps the name it has on the PC), else one named after the game. */
    private File folder() {
        File own = new File(Games.root(ctx), name);
        if (own.exists()) return own;
        Games.Game there = Games.find(ctx, name);
        return there != null && there.name.equalsIgnoreCase(name) ? there.dir : own;
    }

    /** The files of the game already in a folder, half-written ones too: what another version has to take out. */
    private void gameFiles(File dir, String prefix, List<File> out) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String rel = prefix + f.getName();
            if (f.isDirectory()) {
                if (!skipped(rel + "/")) gameFiles(f, rel + "/", out);
            } else if (!skipped(rel.endsWith(".part") ? rel.substring(0, rel.length() - 5) : rel)) out.add(f);
        }
    }

    /** Without allowOld, an old copy is refused before a single file is copied; the caller tells the player first. */
    Result importTree(Uri tree, boolean allowOld) {
        try {
            String root = findRoot(tree, DocumentsContract.getTreeDocumentId(tree), 0);
            if (root == null) return new Result(false, ctx.getString(R.string.err_no_game));
            File dest = folder();
            List<Doc> files = new ArrayList<>();
            list(tree, root, "", files);
            GameVersions.Info src = sourceInfo(tree, files);
            Log.i("ffpr", "Adding " + name + ". Game version: " + (src.game != null ? src.game : "unknown")
                    + ", Unity: " + (src.unity != null ? src.unity : "unknown"));
            if (!allowOld && src.isOld(name))
                return new Result(false, GameVersions.oldMessage(ctx, src.game, src.needed(name)));
            dest.mkdirs();
            // Another version under this one: nothing of it may stay, so all its files go out before the first new one
            // comes in, and a copy cut at any point goes on without a mix. The same version goes on from where it
            // stopped, as it always did. Saves are elsewhere and are never touched here.
            GameVersions.Info held = Games.heldIn(dest, name);
            List<File> others = new ArrayList<>();
            if (held == null || GameVersions.differ(src, held)) gameFiles(dest, "", others);
            boolean replace = !others.isEmpty();
            if (replace) {
                // (a folder that is not a whole game takes nothing down)
                Set<String> listed = new HashSet<>();
                for (Doc d : files) listed.add(d.rel.toLowerCase(Locale.ROOT));
                if (!Games.wholeIn(listed, name)) return new Result(false, ctx.getString(R.string.err_no_game));
            }
            long all = 0, need = 0, freed = 0;
            boolean allKnown = true;
            int toCopy = 0;
            for (Doc d : files) {
                if (d.sized) all += d.size;
                else allKnown = false;
                File f = new File(dest, d.rel);
                boolean already = !replace && d.sized && f.isFile() && f.length() == d.size;
                if (!already) {
                    toCopy++; need += d.size;
                    if (!replace) new File(f.getPath() + ".part").delete();     // (left by a cut; it is written again)
                }
            }
            for (File f : others) freed += f.length();
            total = all;
            long markBytes = allKnown ? all : 0;
            boolean wasComplete = Games.nameIn(dest) != null && !Games.mark(dest).isFile();
            long free = new StatFs(dest.getAbsolutePath()).getAvailableBytes();
            long more = need - freed;       // the files taken out leave their room to the new ones
            if (more > 0 && more > free - (300L << 20)) {
                // An incomplete game that could not go on stays marked; a whole game is left as it was.
                if (!wasComplete && toCopy > 0) Games.writeMark(dest, files.size(), markBytes, tree.toString(), Games.markState(dest));
                return new Result(false, ctx.getString(R.string.err_no_space, more / 1e9, free / 1e9));
            }
            if (replace) {
                Games.writeMark(dest, files.size(), markBytes, tree.toString(), Games.REPLACING);
                for (File f : others) if (!f.delete() && f.exists()) throw new IOException(f.getName());
            }
            // the mark goes before the first file, and only when there is something to copy
            if (toCopy > 0) Games.writeMark(dest, files.size(), markBytes, tree.toString(), Games.copying(src));
            t0 = System.nanoTime();
            for (Doc d : files) {
                File out = new File(dest, d.rel);
                if (!replace && d.sized && out.isFile() && out.length() == d.size) { done += d.size; tick(d.rel); continue; }
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id))) { copy(in, out, d.rel); }
                d.copied = true;
            }
            // the mark goes only when every file is there and has the size it should (or was copied to the end if size is unknown)
            for (Doc d : files) {
                File f = new File(dest, d.rel);
                boolean there = d.sized ? f.isFile() && f.length() == d.size : f.isFile() && d.copied;
                if (!there) return new Result(false, ctx.getString(R.string.err_import_failed, d.rel));
            }
            if (Games.nameIn(dest) == null) return new Result(false, ctx.getString(R.string.err_no_game));
            Games.clearMark(dest);
            return new Result(true, ctx.getString(R.string.msg_import_done, name, total / 1e9));
        } catch (Exception e) {
            return new Result(false, ctx.getString(R.string.err_import_failed, String.valueOf(e.getMessage())));
        }
    }

    private void copy(InputStream in, File out, String rel) throws IOException {
        if (in == null) throw new IOException(rel);
        out.getParentFile().mkdirs();
        File part = new File(out.getPath() + ".part");
        try (OutputStream os = new FileOutputStream(part)) {
            for (int n; (n = in.read(buf)) > 0; ) { os.write(buf, 0, n); done += n; tick(rel); }
        }
        out.delete();
        if (!part.renameTo(out)) throw new IOException(rel);
    }

    private void tick(String rel) {
        long now = System.nanoTime();
        if (now - lastUi < 200_000_000L) return;
        lastUi = now;
        double s = (now - t0) / 1e9;
        progress.update(rel, done, total, s > 0 ? (long) (done / s) : 0);
    }
}
