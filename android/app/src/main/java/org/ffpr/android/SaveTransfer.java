package org.ffpr.android;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Saves from and to a PC. The games write the same files on both sides; on the PC they are in
 * Documents/My Games/FINAL FANTASY … PR/Steam/&lt;account&gt;/.
 */
final class SaveTransfer {
    /** The account folder the runtime gives the games (OFFLINE_STEAMID in runtime/src/steam.c). */
    private static final String ACCOUNT = "76561197960265729";
    /** The settings of the device (language, screen, volume, buttons), under the same name in all the games. They stay
     *  where they are: with the PC's, a game that was muted there would be mute here. */
    private static final String SETTINGS = "V=SfwyU31ksiHpTxO7Rg2aBJrA18kSKvtF4jvDB4hRE=";
    /** The account folder the saves came from: the copy for the PC uses it again. */
    private static final String PREF_ACCOUNT = "pc_account";
    private static final Pattern GAME = Pattern.compile("(FINAL FANTASY(?: [IVX]+)?) PR"), DIGITS = Pattern.compile("\\d{5,}");

    private static final class Doc {
        final String id, name; final boolean dir; final long time;
        Doc(String id, String name, boolean dir, long time) { this.id = id; this.name = name; this.dir = dir; this.time = time; }
    }
    private static final class Found { String account; List<Doc> files; long time; }

    private final Context ctx;
    private final ContentResolver cr;
    private final byte[] buf = new byte[1 << 16];

    SaveTransfer(Context ctx) { this.ctx = ctx.getApplicationContext(); this.cr = this.ctx.getContentResolver(); }

    private static File myGames(Context c, String game) { return new File(Games.userDir(c, game), "C/Users/Player/Documents/My Games/" + game + " PR/Steam/" + ACCOUNT); }

    static SaveCopies copies(Context c, String game) { return new SaveCopies(Games.userDir(c, game), myGames(c, game), SETTINGS); }

    private List<Doc> children(Uri tree, String id) {
        List<Doc> out = new ArrayList<>();
        try (Cursor c = cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), new String[] {
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED }, null, null, null)) {
            while (c != null && c.moveToNext())
                out.add(new Doc(c.getString(0), c.getString(1), Document.MIME_TYPE_DIR.equals(c.getString(2)), c.isNull(3) ? 0 : c.getLong(3)));
        }
        return out;
    }

    /** Looks for the games' folders; game: the one this folder belongs to. With several accounts, the last one played. */
    private void find(Uri tree, String id, String name, String game, int depth, Map<String, Found> out) {
        Matcher m = GAME.matcher(name);
        if (m.matches()) game = m.group(1);
        List<Doc> ds = children(tree, id);
        if (game != null && DIGITS.matcher(name).matches()) {
            Found f = new Found();
            f.account = name;
            f.files = new ArrayList<>();
            for (Doc d : ds) if (!d.dir && !d.name.endsWith(".vdf") && !d.name.equals(SETTINGS)) { f.files.add(d); f.time = Math.max(f.time, d.time); }
            Found had = out.get(game);
            if (!f.files.isEmpty() && (had == null || f.time > had.time)) out.put(game, f);
            return;
        }
        if (depth < 5) for (Doc d : ds) if (d.dir) find(tree, d.id, d.name, game, depth + 1, out);
    }

    String bring(Uri tree) throws IOException { synchronized (SaveCopies.LOCK) { return bringAll(tree); } }
    private String bringAll(Uri tree) throws IOException {
        Map<String, Found> found = new LinkedHashMap<>();
        String id = DocumentsContract.getTreeDocumentId(tree), game = null, last = "";
        // (the folder picked can be inside a game's: its path says which)
        for (String s : id.split("[:/]")) { Matcher m = GAME.matcher(s); if (m.matches()) game = m.group(1); last = s; }
        find(tree, id, last, game, 0, found);
        if (found.isEmpty()) return ctx.getString(R.string.err_no_saves);
        StringBuilder names = new StringBuilder();
        boolean kept = false;
        for (int i = 0; i < Games.KNOWN.length; i++) {
            String g = Games.KNOWN[i];
            Found f = found.get(g);
            if (f == null) continue;
            copies(ctx, g).finish();
            File dest = myGames(ctx, g), part = new File(dest.getPath() + ".part");
            clear(part);
            part.mkdirs();
            for (Doc d : f.files) {
                File o = new File(part, d.name);
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id)); OutputStream os = new FileOutputStream(o)) { copy(in, os, d.name); }
                if (d.time > 0) o.setLastModified(d.time);
            }
            File own = new File(dest, SETTINGS);
            if (own.isFile()) try (InputStream in = new FileInputStream(own); OutputStream os = new FileOutputStream(new File(part, SETTINGS))) { copy(in, os, SETTINGS); }
            String[] had = dest.list();
            if (had != null && had.length > 0) {
                File keep = new File(Games.userDir(ctx, g), "saves before " + new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(new Date()));
                if (!dest.renameTo(keep)) throw new IOException(keep.getName());
                kept = true;
            } else dest.delete();
            if (!part.renameTo(dest)) throw new IOException(dest.getName());
            ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).edit().putString(PREF_ACCOUNT, f.account).apply();
            if (names.length() > 0) names.append(", ");
            names.append(g);
        }
        return ctx.getString(R.string.msg_saves_in, names) + (kept ? " " + ctx.getString(R.string.msg_saves_kept) : "");
    }

    private Doc child(Uri tree, String id, String name) { for (Doc d : children(tree, id)) if (d.name.equals(name)) return d; return null; }
    private String folder(Uri tree, String parent, String name) throws IOException {
        Doc d = child(tree, parent, name);
        if (d != null) return d.id;
        Uri u = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, parent), Document.MIME_TYPE_DIR, name);
        if (u == null) throw new IOException(name);
        return DocumentsContract.getDocumentId(u);
    }

    String take(Uri tree) throws IOException { synchronized (SaveCopies.LOCK) { return takeAll(tree); } }
    private String takeAll(Uri tree) throws IOException {
        String account = ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).getString(PREF_ACCOUNT, ACCOUNT);
        StringBuilder names = new StringBuilder();
        for (String g : Games.KNOWN) {
            copies(ctx, g).finish();
            File[] fs = myGames(ctx, g).listFiles(f -> f.isFile() && !f.getName().equals(SETTINGS));
            if (fs == null || fs.length == 0) continue;
            String to = folder(tree, folder(tree, folder(tree, DocumentsContract.getTreeDocumentId(tree), g + " PR"), "Steam"), account);
            List<Doc> there = children(tree, to);
            for (File f : fs) {
                Uri u = null;
                for (Doc d : there) if (d.name.equals(f.getName())) u = DocumentsContract.buildDocumentUriUsingTree(tree, d.id);
                if (u == null) u = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, to), "application/octet-stream", f.getName());
                if (u == null) throw new IOException(f.getName());
                try (InputStream in = new FileInputStream(f); OutputStream os = cr.openOutputStream(u, "wt")) { copy(in, os, f.getName()); }
            }
            if (names.length() > 0) names.append(", ");
            names.append(g);
        }
        return names.length() == 0 ? ctx.getString(R.string.err_no_saves_here) : ctx.getString(R.string.msg_saves_out, names);
    }

    private void copy(InputStream in, OutputStream os, String name) throws IOException {
        if (in == null || os == null) throw new IOException(name);
        for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
    }
    private static void clear(File dir) { File[] fs = dir.listFiles(); if (fs != null) for (File f : fs) f.delete(); dir.delete(); }
}
