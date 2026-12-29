package org.ffpr.android;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class SaveCopies {
    static final Object LOCK = new Object();
    static final String FOLDER = "saves kept";
    static final int NEWEST = 10, DAYS = 10;
    // WHY: the games need room for their own saves.
    static final long ROOM = 64L << 20;
    // WHY: the largest save of the six games is below 200 KB.
    static final long LARGEST = 4L << 20;
    private static final String DATE = "yyyy-MM-dd HH.mm.ss", NAME = "\\d{6,9} \\d{4}-\\d\\d-\\d\\d \\d\\d\\.\\d\\d\\.\\d\\d\\.zip";

    private final File user, saves, kept, part, making, ready, was;
    private final String settings;

    SaveCopies(File userDir, File saves, String settings) {
        user = userDir;
        this.saves = saves;
        this.settings = settings;
        kept = new File(userDir, FOLDER);
        part = new File(kept, "part");
        making = new File(kept, "making");
        ready = new File(kept, "ready");
        was = new File(kept, "was");
    }

    List<File> list() {
        List<File> out = new ArrayList<>();
        File[] fs = kept.listFiles((d, n) -> n.matches(NAME));
        if (fs != null) out.addAll(Arrays.asList(fs));
        // WHY: the clock of a device can go back; the number only rises.
        out.sort((a, b) -> Integer.compare(number(b), number(a)));
        return out;
    }
    private static int number(File copy) { return Integer.parseInt(copy.getName().split(" ")[0]); }
    private static String date(File copy) { return copy.getName().split(" ", 2)[1]; }

    static Date dateOf(File copy) {
        try { return new SimpleDateFormat(DATE, Locale.ROOT).parse(date(copy)); }
        catch (java.text.ParseException e) { return new Date(copy.lastModified()); }
    }
    private static String today() { return new SimpleDateFormat(DATE, Locale.ROOT).format(new Date(System.currentTimeMillis())); }

    void keep() throws IOException {
        synchronized (LOCK) {
            finish();
            keep(null);
        }
    }

    private void keep(File spare) throws IOException {
        Map<String, byte[]> now = steady();
        List<File> had = list();
        if (now.isEmpty() || !had.isEmpty() && same(had.get(0), now)) return;
        kept.mkdirs();
        room(now);
        try (FileOutputStream out = new FileOutputStream(part)) {
            ZipOutputStream zip = new ZipOutputStream(out);
            for (Map.Entry<String, byte[]> e : now.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
            zip.finish();
            out.getFD().sync();
        }
        if (!same(part, now)) throw new IOException(part.getName());
        int n = had.isEmpty() ? 1 : number(had.get(0)) + 1;
        move(part, new File(kept, String.format(Locale.ROOT, "%06d ", n) + today() + ".zip"));
        thin(spare);
    }

    private void room(Map<String, byte[]> files) throws IOException {
        long size = 0;
        for (byte[] b : files.values()) size += b.length;
        if (kept.getUsableSpace() < ROOM + size) throw new IOException("less than " + (ROOM >> 20) + " MB free");
    }

    private void thin(File spare) {
        Set<String> days = new HashSet<>();
        int i = 0, older = 0;
        for (File f : list()) {
            boolean last = days.add(date(f).substring(0, 10));
            if (i++ < NEWEST || last && older++ < DAYS || f.equals(spare)) continue;
            f.delete();
        }
    }

    void goBack(File copy) throws IOException {
        synchronized (LOCK) {
            finish();
            Map<String, byte[]> then = read(copy);
            if (then.isEmpty()) throw new IOException(copy.getName());
            keep(copy);
            room(then);
            saves.mkdirs();
            making.mkdirs();
            File own = new File(saves, settings);
            if (own.isFile()) write(new File(making, settings), read(new FileInputStream(own)));
            for (Map.Entry<String, byte[]> e : then.entrySet()) write(new File(making, e.getKey()), e.getValue());
            if (was.exists()) throw new IOException(was.getName());
            move(making, ready);
            move(saves, was);
            try { move(ready, saves); }
            catch (IOException e) { move(was, saves); throw e; }
            drop();
        }
    }

    boolean unfinished() { return was.exists() && ready.exists(); }

    void finish() throws IOException {
        synchronized (LOCK) {
            if (unfinished()) {
                // WHY: RecompSaveDoor makes the folder again when it brings a file.
                if (saves.exists()) move(saves, aside());
                saves.getParentFile().mkdirs();
                move(ready, saves);
            } else if (was.exists() && !saves.exists()) move(was, saves);
            clear(making);
            clear(ready);
            drop();
        }
    }

    private void drop() {
        if (!was.exists()) return;
        boolean copied = false;
        try { copied = copied(was); }
        catch (IOException e) { Log.w("ffpr", "the newest copy cannot be read", e); }
        try {
            if (copied) clear(was);
            if (was.exists()) move(was, aside());
        } catch (IOException e) { Log.w("ffpr", "the saves of before stay in " + was, e); }
    }
    private boolean copied(File folder) throws IOException {
        List<File> copies = list();
        File[] fs = folder.listFiles();
        if (copies.isEmpty() || fs == null) return false;
        Map<String, byte[]> last = read(copies.get(0));
        for (File f : fs) {
            if (f.getName().equals(settings) || f.getName().endsWith(".rl-part")) continue;
            byte[] b = last.get(f.getName());
            if (b == null || !f.isFile() || f.length() != b.length || !Arrays.equals(read(new FileInputStream(f)), b)) return false;
        }
        return true;
    }
    private File aside() {
        File to = new File(user, "saves before " + today());
        for (int i = 2; to.exists(); i++) to = new File(user, "saves before " + today() + " " + i);
        return to;
    }
    private static void clear(File folder) {
        File[] fs = folder.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        folder.delete();
    }

    private void write(File to, byte[] b) throws IOException {
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(b);
            out.getFD().sync();
        }
        if (!Arrays.equals(read(new FileInputStream(part)), b)) throw new IOException(to.getName());
        move(part, to);
    }

    private static void move(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private List<File> files() throws IOException {
        List<File> out = new ArrayList<>();
        File[] fs = saves.listFiles(f -> f.isFile() && !f.getName().equals(settings) && !f.getName().endsWith(".rl-part"));
        if (fs == null && saves.exists()) throw new IOException(saves.getName());
        if (fs != null) for (File f : fs) {
            if (f.length() <= LARGEST) out.add(f);
            else Log.w("ffpr", "too large for a save, not copied: " + f);
        }
        return out;
    }

    private String look() throws IOException {
        List<String> s = new ArrayList<>();
        for (File f : files()) s.add(f.getName() + '/' + f.length() + '/' + f.lastModified());
        s.sort(null);
        return s.toString();
    }

    private Map<String, byte[]> steady() throws IOException {
        for (int i = 0; i < 5; i++) {
            String before = look();
            if (before.equals("[]")) return new TreeMap<>();
            Map<String, byte[]> out = new TreeMap<>();
            for (File f : files()) out.put(f.getName(), read(new FileInputStream(f)));
            try { Thread.sleep(200); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            if (look().equals(before)) return out;
        }
        throw new IOException("the game is saving");
    }

    private static byte[] read(InputStream from) throws IOException {
        try (InputStream in = from; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) {
                out.write(b, 0, n);
                if (out.size() > LARGEST) throw new IOException("too large");
            }
            return out.toByteArray();
        }
    }

    private static Map<String, byte[]> read(File copy) throws IOException {
        Map<String, byte[]> out = new TreeMap<>();
        try (ZipFile zip = new ZipFile(copy)) {
            for (Enumeration<? extends ZipEntry> es = zip.entries(); es.hasMoreElements(); ) {
                ZipEntry e = es.nextElement();
                byte[] b = read(zip.getInputStream(e));
                CRC32 sum = new CRC32();
                sum.update(b);
                if (sum.getValue() != e.getCrc() || !new File(e.getName()).getName().equals(e.getName())) throw new IOException(copy.getName());
                out.put(e.getName(), b);
            }
        } catch (RuntimeException e) { throw new IOException(copy.getName(), e); }
        return out;
    }

    private static boolean same(File copy, Map<String, byte[]> now) {
        try {
            Map<String, byte[]> had = read(copy);
            if (!had.keySet().equals(now.keySet())) return false;
            for (Map.Entry<String, byte[]> e : now.entrySet()) if (!Arrays.equals(e.getValue(), had.get(e.getKey()))) return false;
            return true;
        } catch (IOException e) { return false; }
    }
}
