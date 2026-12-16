package org.ffpr.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Copies a game from the player's own PC installation (a folder they pick) into the app's storage. */
final class GameImporter {
    interface Progress { void update(String file, long done, long total, long bytesPerSecond); }

    static final class Result {
        final boolean ok; final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    private static final class Doc { String id, rel; long size; }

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
                    Doc d = new Doc(); d.id = c.getString(0); d.rel = rel; d.size = c.isNull(3) ? 0 : c.getLong(3);
                    out.add(d);
                }
            }
        }
        for (String[] d : dirs) list(tree, d[0], d[1], out);
    }

    Result importTree(Uri tree) {
        try {
            String root = findRoot(tree, DocumentsContract.getTreeDocumentId(tree), 0);
            if (root == null) return new Result(false, ctx.getString(R.string.err_no_game));
            File dest = new File(Games.root(ctx), name);
            dest.mkdirs();
            List<Doc> files = new ArrayList<>();
            list(tree, root, "", files);
            long need = 0;
            for (Doc d : files) {
                total += d.size;
                File f = new File(dest, d.rel);
                if (!(f.isFile() && f.length() == d.size)) need += d.size;
            }
            long free = new StatFs(dest.getAbsolutePath()).getAvailableBytes();
            if (need > free - (300L << 20)) return new Result(false, ctx.getString(R.string.err_no_space, need / 1e9, free / 1e9));
            t0 = System.nanoTime();
            for (Doc d : files) {
                File out = new File(dest, d.rel);
                if (out.isFile() && out.length() == d.size) { done += d.size; tick(d.rel); continue; }
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id))) { copy(in, out, d.rel); }
            }
            if (Games.nameIn(dest) == null) return new Result(false, ctx.getString(R.string.err_no_game));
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
