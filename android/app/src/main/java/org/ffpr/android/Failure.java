package org.ffpr.android;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Why a game did not get to its first image: the file that runtime/src/failure.c leaves in the game's folder, one "name=value"
 * per line. The list says it once; after that the file is only kept for the log.
 */
final class Failure {
    private static final String WAITING = "failure.txt", SEEN = "failure-seen.txt";

    /** True: there is no Direct3D device. False: the game closed, or the process died, before its first image. */
    private boolean device;
    private boolean custom, noGpu;
    private String gpu = "", driver = "", vulkan = "", error = "", msgbox = "", game = "";
    private final List<String> features = new ArrayList<>(), extensions = new ArrayList<>();

    private Failure() { }

    /** The last attempt of this game failed and the player has not been told. */
    static boolean waiting(Context c, String game) {
        return new File(Games.userDir(c, game), WAITING).isFile();
    }

    /** What has to be told about this game, null if nothing. */
    static Failure unsaid(Context c, String game) {
        Failure f = read(new File(Games.userDir(c, game), WAITING));
        if (f != null) f.game = game;
        return f;
    }

    /** The player has closed the notice: it does not come back. */
    static void told(Context c, String game) {
        File waiting = new File(Games.userDir(c, game), WAITING);
        if (waiting.isFile() && !waiting.renameTo(new File(waiting.getParentFile(), SEEN))) waiting.delete();
    }

    /** What happened the last time, told or not, for the log. */
    static Failure last(Context c, String game) {
        Failure f = read(new File(Games.userDir(c, game), WAITING));
        if (f == null) f = read(new File(Games.userDir(c, game), SEEN));
        if (f != null) f.game = game;
        return f;
    }

    private static Failure read(File file) {
        if (!file.isFile()) return null;
        Failure f = new Failure();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String l; (l = in.readLine()) != null; ) {
                int eq = l.indexOf('=');
                if (eq < 0) continue;
                String name = l.substring(0, eq), value = l.substring(eq + 1);
                switch (name) {
                    case "kind": f.device = value.equals("gpu"); break;
                    case "custom": f.custom = value.equals("1"); break;
                    case "nogpu": f.noGpu = value.equals("1"); break;
                    case "gpu": f.gpu = value; break;
                    case "driver": f.driver = value; break;
                    case "vulkan": f.vulkan = value; break;
                    case "error": f.error = value; break;
                    case "msgbox": f.msgbox = value; break;
                    case "feature": f.features.add(value); break;
                    case "extension": f.extensions.add(value); break;
                    default: break;
                }
            }
        } catch (IOException e) {
            return null;
        }
        return f;
    }

    private List<String> missing() {
        List<String> all = new ArrayList<>(features);
        all.addAll(extensions);
        return all;
    }

    /** The copy of the game that failed, when it is of an old version; else null. */
    private Games.Game oldCopy(Context c) {
        Games.Game g = game.isEmpty() ? null : Games.find(c, game);
        return g != null && g.old ? g : null;
    }

    String title(Context c) {
        // (with an old copy, the verdict on the device does not go ahead of the version)
        return c.getString(device && oldCopy(c) == null ? R.string.fail_device_title : R.string.fail_closed_title);
    }

    /** The text of the notice. The names of Vulkan stay as they are, on a line of their own. */
    String message(Context c) {
        StringBuilder m = new StringBuilder();
        // An old copy first, ahead of the graphics: it is why it closed, whatever the graphics say.
        Games.Game old = oldCopy(c);
        if (old != null) paragraph(m, GameVersions.oldMessage(c, old.found, old.needed));
        if (custom) paragraph(m, c.getString(R.string.fail_custom_driver));
        if (!device) paragraph(m, c.getString(R.string.fail_closed));
        if (!gpu.isEmpty()) paragraph(m, c.getString(R.string.fail_gpu, gpu));
        if (device) {
            // (with a driver of their own it may well be a setting; with an old copy, it cannot be said of the copy)
            if (old == null) paragraph(m, c.getString(custom ? R.string.fail_not_your_copy : R.string.fail_not_your_fault));
            List<String> lacks = missing();
            if (!lacks.isEmpty()) paragraph(m, c.getString(R.string.fail_lacks) + "\n" + String.join(", ", lacks));
            else paragraph(m, c.getString(noGpu ? R.string.fail_no_gpu : R.string.fail_no_driver));
        } else if (!msgbox.isEmpty()) paragraph(m, c.getString(R.string.fail_said, msgbox));
        return m.toString();
    }

    private static void paragraph(StringBuilder to, String s) {
        if (to.length() > 0) to.append("\n\n");
        to.append(s);
    }

    /** For the top of the exported log. */
    String forLog(Context c) {
        StringBuilder s = new StringBuilder("No image: ").append(device ? "no Direct3D device" : "the game closed").append('\n');
        line(s, "GPU", gpu);
        line(s, "GPU driver", driver);
        line(s, "Vulkan", vulkan);
        line(s, "Missing features", String.join(", ", features));
        line(s, "Missing extensions", String.join(", ", extensions));
        line(s, "Error", error);
        line(s, "Message of the game", msgbox);
        return s.toString();
    }

    private static void line(StringBuilder to, String name, String value) {
        if (!value.isEmpty()) to.append(name).append(": ").append(value).append('\n');
    }
}
