package org.ffpr.android;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import com.recomplauncher.savedoor.RecompSaveDoor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Runs the real SaveCopies and RecompSaveDoor (compiled by test_copies.sh with minimal Android
 *  substitutes) over invented saves. Exits 1 if any fix of the pull request 10 review is missing. */
public class TestCopies {
    private static final String SETTINGS = "V=SfwyU31ksiHpTxO7Rg2aBJrA18kSKvtF4jvDB4hRE=";
    private static final String LAUNCHER = "com.recomplauncher.app";
    private static final String LAUNCHER_CERT = "d8da33070e8d7a714ec7fc5af25bec00656410276c8b9b9d7d13e7996cace3c5";
    private static final String SAVES_REL = "user/FINAL FANTASY/C/Users/Player/Documents/My Games/FINAL FANTASY PR/Steam/76561197960265729";

    private static int passed, failed;

    private static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("[OK] " + name + " :: " + detail); }
        else { failed++; System.out.println("[FALLO] " + name + " :: " + detail); }
    }

    private static void write(File f, String s) throws IOException { write(f, s.getBytes(StandardCharsets.UTF_8)); }

    private static void write(File f, byte[] b) throws IOException {
        f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(b); }
    }

    private static String read(File f) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] fs = f.listFiles();
            if (fs != null) for (File c : fs) deleteRec(c);
        }
        f.delete();
    }

    /** A game in a folder of its own: user/ holds `saves` and `saves kept`. */
    private static final class Game {
        final File user, saves, kept;
        final SaveCopies copies;
        Game(File base, String name) {
            user = new File(base, name + "/user");
            saves = new File(user, "saves");
            kept = new File(user, SaveCopies.FOLDER);
            copies = new SaveCopies(user, saves, SETTINGS);
        }
    }

    private static Game game(File base, String name) { return new Game(base, name); }

    private static File craftZip(File kept, int number, Map<String, byte[]> entries) throws IOException {
        kept.mkdirs();
        File zip = new File(kept, String.format(Locale.ROOT, "%06d ", number) + "2026-01-01 00.00.00.zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(e.getKey()));
                out.write(e.getValue());
                out.closeEntry();
            }
        }
        return zip;
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    // The ordinary way back and forth still works, and the device settings stay put.
    private static void roundtrip(File base) throws Exception {
        Game g = game(base, "roundtrip");
        write(new File(g.saves, "slot1.sav"), "OLD");
        write(new File(g.saves, SETTINGS), "OWN");
        g.copies.keep();
        write(new File(g.saves, "slot1.sav"), "NEW1");
        g.copies.keep();
        g.copies.keep();        // nothing changed: no third copy
        int n = g.copies.list().size();
        g.copies.goBack(g.copies.list().get(n - 1));
        boolean back = read(new File(g.saves, "slot1.sav")).equals("OLD")
                && read(new File(g.saves, SETTINGS)).equals("OWN");
        g.copies.goBack(g.copies.list().get(0));
        boolean forth = read(new File(g.saves, "slot1.sav")).equals("NEW1")
                && read(new File(g.saves, SETTINGS)).equals("OWN");
        check("ROUNDTRIP", n == 2 && back && forth, "copies=" + n + ", back=" + back + ", forth=" + forth);
    }

    // A zip entry called like the settings file must not replace this device's settings.
    private static void zipSettings(File base) throws Exception {
        Game g = game(base, "zipsettings");
        write(new File(g.saves, "slot1.sav"), "CUR");
        write(new File(g.saves, SETTINGS), "OWN");
        g.copies.keep();
        write(new File(g.saves, "slot1.sav"), "CUR2");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("slot1.sav", bytes("FROM_ZIP"));
        entries.put(SETTINGS, bytes("EVIL"));
        g.copies.goBack(craftZip(g.kept, 99, entries));
        check("ZIP_SETTINGS_KEPT", read(new File(g.saves, "slot1.sav")).equals("FROM_ZIP")
                && read(new File(g.saves, SETTINGS)).equals("OWN"),
                "settings=" + read(new File(g.saves, SETTINGS)));

        Game h = game(base, "zipsettings-none");
        write(new File(h.saves, "slot1.sav"), "CUR");
        h.copies.keep();
        Map<String, byte[]> more = new LinkedHashMap<>();
        more.put("slot1.sav", bytes("FROM_ZIP"));
        more.put(SETTINGS, bytes("EVIL"));
        h.copies.goBack(craftZip(h.kept, 99, more));
        check("ZIP_SETTINGS_NOT_ADOPTED", read(new File(h.saves, "slot1.sav")).equals("FROM_ZIP")
                && !new File(h.saves, SETTINGS).exists(),
                "settingsExists=" + new File(h.saves, SETTINGS).exists());
    }

    // Entry names that are empty, `.`/`..`, or carry a separator or a NUL are refused before anything moves.
    private static void badNames(File base) throws Exception {
        String[] names = { "", ".", "..", "sub/nested.sav", "../escape.sav", "a\\b.sav", "x\0y.sav" };
        String[] labels = { "empty", "dot", "dotdot", "slash", "escape", "backslash", "nul" };
        for (int i = 0; i < names.length; i++) {
            Game g = game(base, "badname-" + labels[i]);
            write(new File(g.saves, "slot1.sav"), "CUR");
            write(new File(g.saves, SETTINGS), "OWN");
            g.copies.keep();
            int before = g.copies.list().size();
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put("slot1.sav", bytes("GOOD"));
            entries.put(names[i], bytes("BAD"));
            boolean refused = false;
            try { g.copies.goBack(craftZip(g.kept, 99, entries)); }
            catch (Throwable e) { refused = true; }
            // the crafted zip itself sits in `saves kept`, so it counts as before + 1
            boolean intact = read(new File(g.saves, "slot1.sav")).equals("CUR")
                    && g.copies.list().size() == before + 1
                    && !new File(g.kept, "making").exists()
                    && !new File(g.user, "escape.sav").exists();
            check("BAD_NAME_" + labels[i], refused && intact,
                    "refused=" + refused + ", intact=" + intact + ", copies=" + g.copies.list().size());
        }
    }

    // A zip past the entry or byte caps is refused whole (the test JVM runs with a small heap on purpose).
    private static void zipCaps(File base) throws Exception {
        Game g = game(base, "zipcaps-entries");
        write(new File(g.saves, "slot1.sav"), "CUR");
        g.copies.keep();
        Map<String, byte[]> many = new LinkedHashMap<>();
        for (int i = 0; i <= 200; i++) many.put(String.format(Locale.ROOT, "s%03d.sav", i), bytes("x"));
        boolean refused = false;
        String detail = "";
        try { g.copies.goBack(craftZip(g.kept, 99, many)); }
        catch (IOException e) { refused = true; }
        catch (Throwable t) { detail = t.getClass().getSimpleName(); }
        check("ZIP_CAP_ENTRIES", refused && read(new File(g.saves, "slot1.sav")).equals("CUR")
                && g.copies.list().size() == 2, "refused=" + refused + ", " + detail);

        Game h = game(base, "zipcaps-bytes");
        write(new File(h.saves, "slot1.sav"), "CUR");
        h.copies.keep();
        File bigZip = new File(h.kept, "000099 2026-01-01 00.00.00.zip");
        h.kept.mkdirs();
        byte[] three = new byte[3 << 20];
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(bigZip))) {
            for (int i = 0; i < 30; i++) {
                Arrays.fill(three, (byte) i);
                out.putNextEntry(new ZipEntry(String.format(Locale.ROOT, "big%02d.sav", i)));
                out.write(three);
                out.closeEntry();
            }
        }
        refused = false;
        detail = "";
        try { h.copies.goBack(bigZip); }
        catch (IOException e) { refused = true; }
        catch (Throwable t) { detail = t.getClass().getSimpleName(); }
        check("ZIP_CAP_BYTES", refused && read(new File(h.saves, "slot1.sav")).equals("CUR")
                && h.copies.list().size() == 2, "refused=" + refused + ", " + detail);

        Game d = game(base, "zipcaps-duplicates");
        write(new File(d.saves, "slot1.sav"), "CUR");
        d.copies.keep();
        File dupZip = new File(d.kept, "000099 2026-01-01 00.00.00.zip");
        d.kept.mkdirs();
        // Write a zip with 201 entries sharing the same name "slot1.sav" (no duplicate check in raw CEN).
        byte[] dupBytes = buildDuplicateZip("slot1.sav", 201, bytes("x"));
        write(dupZip, dupBytes);
        refused = false;
        detail = "";
        try { d.copies.goBack(dupZip); }
        catch (IOException e) { refused = true; }
        catch (Throwable t) { detail = t.getClass().getSimpleName(); }
        check("ZIP_CAP_DUPLICATES", refused && read(new File(d.saves, "slot1.sav")).equals("CUR")
                && d.copies.list().size() == 2, "refused=" + refused + ", " + detail);
    }

    // Minimal valid zip writer that allows duplicate entry names (ZipOutputStream refuses them).
    private static byte[] buildDuplicateZip(String name, int count, byte[] data) throws IOException {
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        java.util.zip.CRC32 crc32 = new java.util.zip.CRC32();
        crc32.update(data);
        int crc = (int) crc32.getValue();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream cen = new ByteArrayOutputStream();
        for (int i = 0; i < count; i++) {
            int offset = out.size();
            writeLE32(out, 0x04034b50); // local file header
            writeLE16(out, 20);         // version needed
            writeLE16(out, 0);          // flags
            writeLE16(out, 0);          // method: stored
            writeLE16(out, 0);          // mod time
            writeLE16(out, 0);          // mod date
            writeLE32(out, crc);
            writeLE32(out, data.length);
            writeLE32(out, data.length);
            writeLE16(out, nb.length);
            writeLE16(out, 0);          // extra len
            out.write(nb);
            out.write(data);

            writeLE32(cen, 0x02014b50); // central dir header
            writeLE16(cen, 20);         // version made by
            writeLE16(cen, 20);         // version needed
            writeLE16(cen, 0);          // flags
            writeLE16(cen, 0);          // method
            writeLE16(cen, 0);          // mod time
            writeLE16(cen, 0);          // mod date
            writeLE32(cen, crc);
            writeLE32(cen, data.length);
            writeLE32(cen, data.length);
            writeLE16(cen, nb.length);
            writeLE16(cen, 0);          // extra len
            writeLE16(cen, 0);          // comment len
            writeLE16(cen, 0);          // disk start
            writeLE16(cen, 0);          // internal attr
            writeLE32(cen, 0);          // external attr
            writeLE32(cen, offset);
            cen.write(nb);
        }
        int cenOffset = out.size();
        byte[] cenBytes = cen.toByteArray();
        out.write(cenBytes);
        writeLE32(out, 0x06054b50); // EOCD
        writeLE16(out, 0);
        writeLE16(out, 0);
        writeLE16(out, count);
        writeLE16(out, count);
        writeLE32(out, cenBytes.length);
        writeLE32(out, cenOffset);
        writeLE16(out, 0);
        return out.toByteArray();
    }

    private static void writeLE16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >>> 8) & 0xff);
    }

    private static void writeLE32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >>> 8) & 0xff);
        o.write((v >>> 16) & 0xff);
        o.write((v >>> 24) & 0xff);
    }

    // steady() applies the same caps before a copy is written.
    private static void steadyCaps(File base) throws Exception {
        Game g = game(base, "steadycaps-entries");
        for (int i = 0; i <= 200; i++) write(new File(g.saves, String.format(Locale.ROOT, "s%03d.sav", i)), "x");
        boolean refused = false;
        try { g.copies.keep(); }
        catch (Throwable e) { refused = e instanceof IOException; }
        check("STEADY_CAP_ENTRIES", refused && g.copies.list().isEmpty() && !new File(g.kept, "part").exists(),
                "refused=" + refused + ", copies=" + g.copies.list().size());

        Game h = game(base, "steadycaps-bytes");
        byte[] two = new byte[2 << 20];
        Arrays.fill(two, (byte) 7);
        for (int i = 0; i < 20; i++) write(new File(h.saves, String.format(Locale.ROOT, "big%02d.sav", i)), two);
        refused = false;
        try { h.copies.keep(); }
        catch (Throwable e) { refused = e instanceof IOException; }
        check("STEADY_CAP_BYTES", refused && h.copies.list().isEmpty() && !new File(h.kept, "part").exists(),
                "refused=" + refused + ", copies=" + h.copies.list().size());
    }

    // A save rewritten during the pause, keeping size and time, must stop the copy: only the bytes differ.
    private static void steadyContent(File base) throws Exception {
        Game g = game(base, "steadycontent");
        File slot = new File(g.saves, "slot1.sav");
        byte[] a = new byte[1024];
        Arrays.fill(a, (byte) 'A');
        long fixed = 1650000000000L;
        write(slot, a);
        slot.setLastModified(fixed);
        AtomicInteger writes = new AtomicInteger(0);
        AtomicBoolean metaOk = new AtomicBoolean(true);
        // Rewrite the save synchronously inside each steady() pause, keeping both size and mtime fixed,
        // so the test does not depend on thread scheduling or disk stalls during a 200 ms sleep.
        SaveCopies copies = new SaveCopies(g.user, g.saves, SETTINGS, () -> {
            int n = writes.incrementAndGet();
            byte[] next = new byte[1024];
            Arrays.fill(next, (byte) (n % 251));
            next[0] = (byte) (n >>> 24);
            next[1] = (byte) (n >>> 16);
            next[2] = (byte) (n >>> 8);
            next[3] = (byte) n;
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(slot, "rw")) {
                raf.seek(0);
                raf.write(next);
            }
            if (!slot.setLastModified(fixed) || slot.length() != 1024 || slot.lastModified() != fixed) {
                metaOk.set(false);
            }
        });
        boolean refused = false;
        String detail = "";
        try { copies.keep(); }
        catch (IOException e) {
            refused = "the game is saving".equals(e.getMessage());
            detail = String.valueOf(e.getMessage());
        }
        check("STEADY_CONTENT", refused && metaOk.get() && copies.list().isEmpty() && writes.get() == 5,
                "refused=" + refused + ", metaOk=" + metaOk.get() + ", copies=" + copies.list().size()
                        + ", writes=" + writes.get() + (detail.isEmpty() ? "" : ", msg=" + detail));
    }

    // clear() removes subfolders too, so a half-made folder does not survive finish().
    private static void clearRecursive(File base) throws Exception {
        Game g = game(base, "clear");
        write(new File(g.saves, "slot1.sav"), "CUR");
        write(new File(g.kept, "making/sub/deep/x.txt"), "x");
        write(new File(g.kept, "ready/sub/y.txt"), "y");
        g.copies.finish();
        check("CLEAR_RECURSIVE", !new File(g.kept, "making").exists() && !new File(g.kept, "ready").exists()
                && read(new File(g.saves, "slot1.sav")).equals("CUR"),
                "making=" + new File(g.kept, "making").exists() + ", ready=" + new File(g.kept, "ready").exists());
    }

    private static byte[] fromHex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static final class FakeContext extends Context {
        final File externalDir;
        final File filesDir;
        final ApplicationInfo appInfo;
        final PackageManager pm;
        FakeContext(File root, byte[] validCert, boolean[] acceptCert, ProviderInfo pi) {
            externalDir = new File(root, "external");
            filesDir = new File(root, "files");
            externalDir.mkdirs();
            filesDir.mkdirs();
            appInfo = new ApplicationInfo();
            appInfo.dataDir = root.getAbsolutePath();
            pm = new PackageManager() {
                @Override public boolean hasSigningCertificate(String pkg, byte[] cert, int type) {
                    return acceptCert[0] && LAUNCHER.equals(pkg) && type == CERT_INPUT_SHA256 && Arrays.equals(validCert, cert);
                }
                @Override public PackageInfo getPackageInfo(String pkg, int flags) throws NameNotFoundException {
                    throw new NameNotFoundException(pkg);
                }
                @Override public ProviderInfo getProviderInfo(ComponentName c, int flags) throws NameNotFoundException {
                    if (RecompSaveDoor.class.getName().equals(c.getClassName())) return pi;
                    throw new NameNotFoundException(c.getClassName());
                }
            };
        }
        @Override public String getPackageName() { return "org.ffpr.android"; }
        @Override public PackageManager getPackageManager() { return pm; }
        @Override public File getFilesDir() { return filesDir; }
        @Override public File getExternalFilesDir(String type) { return externalDir; }
        @Override public ApplicationInfo getApplicationInfo() { return appInfo; }
    }

    // While a way back is in the middle (was+ready, or making), the door refuses to write or move
    // into `saves`, but reads still go; once finish() has settled it, writes go again.
    private static void door(File base) throws Exception {
        Build.VERSION.SDK_INT = 33;
        File root = new File(base, "door");
        ProviderInfo pi = new ProviderInfo();
        pi.authority = "org.ffpr.android.savedoor";
        pi.packageName = "org.ffpr.android";
        pi.metaData = new Bundle();
        pi.metaData.putString("recomplauncher.saves", "{external}/" + SAVES_REL);
        FakeContext ctx = new FakeContext(root, fromHex(LAUNCHER_CERT), new boolean[] { true }, pi);
        RecompSaveDoor door = new RecompSaveDoor();
        door.attachInfo(ctx, pi);
        ContentProvider.fakeCallingPackage = LAUNCHER;

        File user = new File(ctx.externalDir, "user/FINAL FANTASY");
        File saves = new File(ctx.externalDir, SAVES_REL);
        File kept = new File(user, SaveCopies.FOLDER);
        write(new File(kept, "ready/slot1.sav"), "FROM_READY");
        write(new File(kept, "was/slot1.sav"), "FROM_WAS");
        SaveCopies copies = new SaveCopies(user, saves, SETTINGS);

        boolean openRefused = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav.rl-part"), "w")) {
            pfd.writeBytes(bytes("FROM_CLOUD"));
        } catch (FileNotFoundException e) { openRefused = true; }
        check("DOOR_OPEN_REFUSED_MID_BACK", openRefused && !saves.exists(),
                "refused=" + openRefused + ", savesCreated=" + saves.exists());

        // A part written just before the way back started still may not move into place mid-way.
        write(new File(saves, "cloud.sav.rl-part"), "FROM_CLOUD");
        write(new File(saves, "cloud.sav"), "FROM_CLOUD");
        Bundle moveExtras = new Bundle();
        moveExtras.putString("to", "0/cloud.sav");
        Bundle moved = door.call("move", "0/cloud.sav.rl-part", moveExtras);
        Bundle deleted = door.call("delete", "0/cloud.sav", null);
        boolean readOk = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav"), "r")) {
            readOk = pfd != null;
        } catch (FileNotFoundException e) { readOk = false; }
        check("DOOR_MOVE_DELETE_REFUSED_MID_BACK", moved != null && !moved.getBoolean("ok")
                && deleted != null && !deleted.getBoolean("ok")
                && new File(saves, "cloud.sav.rl-part").exists() && new File(saves, "cloud.sav").exists() && readOk,
                "moveOk=" + (moved == null ? "null" : moved.getBoolean("ok")) + ", readOk=" + readOk);

        // The making half of a way back refuses writes too.
        deleteRec(new File(saves, "cloud.sav.rl-part"));
        deleteRec(new File(saves, "cloud.sav"));
        deleteRec(saves);
        write(new File(kept, "making/slot1.sav"), "MAKING");
        boolean makingRefused = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav.rl-part"), "w")) {
            pfd.writeBytes(bytes("FROM_CLOUD"));
        } catch (FileNotFoundException e) { makingRefused = true; }
        deleteRec(new File(kept, "making"));

        // `ready` alone (between move(making, ready) and move(saves, was) in goBack) must refuse writes too.
        File readyOnly = new File(kept, "ready/slot1.sav");
        File wasFile = new File(kept, "was/slot1.sav");
        File wasSaved = new File(kept, "was-bak/slot1.sav");
        write(wasSaved, read(wasFile));
        deleteRec(new File(kept, "was"));
        boolean readyOnlyOpenRefused = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav.rl-part"), "w")) {
            pfd.writeBytes(bytes("FROM_CLOUD"));
        } catch (FileNotFoundException e) { readyOnlyOpenRefused = true; }
        write(new File(saves, "cloud.sav.rl-part"), "FROM_CLOUD");
        Bundle readyMove = door.call("move", "0/cloud.sav.rl-part", moveExtras);
        boolean readyOnlyMoveRefused = readyMove != null && !readyMove.getBoolean("ok");
        deleteRec(new File(saves, "cloud.sav.rl-part"));
        deleteRec(saves);
        check("DOOR_READY_ONLY_REFUSED", readyOnlyOpenRefused && readyOnlyMoveRefused,
                "openRefused=" + readyOnlyOpenRefused + ", moveRefused=" + readyOnlyMoveRefused);
        write(wasFile, read(wasSaved));
        deleteRec(new File(kept, "was-bak"));
        if (!readyOnly.exists()) write(readyOnly, "FROM_READY");

        // `was` alone (between move(ready, saves) and drop()) must refuse writes too.
        File readySaved = new File(kept, "ready-bak/slot1.sav");
        write(readySaved, read(readyOnly));
        deleteRec(new File(kept, "ready"));
        boolean wasOnlyOpenRefused = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav.rl-part"), "w")) {
            pfd.writeBytes(bytes("FROM_CLOUD"));
        } catch (FileNotFoundException e) { wasOnlyOpenRefused = true; }
        check("DOOR_WAS_ONLY_REFUSED", wasOnlyOpenRefused, "openRefused=" + wasOnlyOpenRefused);
        write(readyOnly, read(readySaved));
        deleteRec(new File(kept, "ready-bak"));

        // finish() settles was+ready: ready becomes saves, was is put aside, and the door writes again.
        copies.finish();
        boolean writesAgain = false;
        try (ParcelFileDescriptor pfd = door.openFile(Uri.parse("content://org.ffpr.android.savedoor/0/cloud.sav.rl-part"), "w")) {
            pfd.writeBytes(bytes("FROM_CLOUD"));
            writesAgain = new File(saves, "cloud.sav.rl-part").isFile();
        } catch (FileNotFoundException e) { writesAgain = false; }
        check("DOOR_REFUSED_ONLY_MID_BACK", makingRefused && writesAgain
                && read(new File(saves, "slot1.sav")).equals("FROM_READY"),
                "makingRefused=" + makingRefused + ", writesAgain=" + writesAgain
                        + ", slot=" + read(new File(saves, "slot1.sav")));
    }

    public static void main(String[] args) throws Exception {
        File base = new File(args[0]);
        deleteRec(base);
        base.mkdirs();
        roundtrip(base);
        zipSettings(base);
        badNames(base);
        zipCaps(base);
        steadyCaps(base);
        steadyContent(base);
        clearRecursive(base);
        door(base);
        System.out.println("SUMMARY: passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
