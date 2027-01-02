package org.ffpr.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Process;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.RelativeLayout;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLControllerManager;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/**
 * Runs one game: SDL3 hosts the window, input and audio; libmain.so is the Win64 runtime that runs the
 * player's own game modules (recompiled on the device) with Direct3D 11 through DXVK.
 */
public class GameActivity extends SDLActivity {
    static final String EXTRA_DIR = "dir", EXTRA_NAME = "name";
    /** Longest side of the render surface when the player asks for a reduced resolution. */
    static final int RENDER_MAX = 1280;

    /** The game that this process runs, null until one starts. */
    static volatile String running;

    static Intent intent(Context c, Games.Game g) {
        c.getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).edit().putString(Launcher.PREF_LAST, g.name).apply();
        return new Intent(c, GameActivity.class).putExtra(EXTRA_DIR, g.dir.getAbsolutePath()).putExtra(EXTRA_NAME, g.name);
    }

    @Override protected String[] getLibraries() { return new String[] { "SDL3", "main" }; }

    @Override protected String[] getArguments() {
        File user = Games.userDir(this, String.valueOf(getIntent().getStringExtra(EXTRA_NAME)));
        user.mkdirs();
        readySaves();
        return new String[] { String.valueOf(getIntent().getStringExtra(EXTRA_DIR)), user.getAbsolutePath() };
    }

    /** On-screen pad state for XInput pad 0 (PadView); implemented in android_main.c. */
    static native void nativeSetPad(int buttons, int lt, int rt, int lx, int ly, int rx, int ry);
    /** A click at a relative position of the game surface. */
    static native void nativeTap(float x, float y);
    /** The text for the game's active field, followed by Enter ("": only Enter, which leaves what it had). */
    static native void nativeText(String text);
    /** The game sees the pad at rest while the player writes. */
    static native void nativeMutePad(boolean mute);

    private TextPanel panel;
    private boolean wantsText;
    private int padDown;

    /** Called by android_main.c when a text field of the game opens or closes. */
    void textInput(boolean on) {
        runOnUiThread(() -> {
            wantsText = on;
            if (on) openPanel(); else closePanel();
        });
    }

    private void openPanel() {
        if (panel != null || mLayout == null) return;
        panel = new TextPanel(this, text -> {
            closePanel();
            nativeText(text);
            // (a field that is still open would leave the player without a keyboard)
            mLayout.postDelayed(() -> { if (wantsText) openPanel(); }, 2000);
        });
        RelativeLayout.LayoutParams at = new RelativeLayout.LayoutParams(mLayout.getWidth() * 3 / 5, ViewGroup.LayoutParams.WRAP_CONTENT);
        at.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        at.addRule(RelativeLayout.CENTER_HORIZONTAL);
        at.topMargin = mLayout.getHeight() / 50;
        mLayout.addView(panel, at);
        padDown = 0;
        nativeMutePad(true);
        panel.open();
    }

    private void closePanel() {
        if (panel == null) return;
        panel.close();
        mLayout.removeView(panel);
        panel = null;
        mSurface.requestFocus();
        nativeMutePad(false);
    }

    /** With the panel open, the pad only accepts (A, Start) or leaves (B). SDL still has to see every event. */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (panel == null) return super.dispatchKeyEvent(e);
        int key = e.getKeyCode();
        boolean pad = KeyEvent.isGamepadButton(key) || e.isFromSource(InputDevice.SOURCE_GAMEPAD);
        if (!pad && key != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e);
        if (pad) handleKeyEvent(mSurface, key, e, null);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) padDown = key;
        } else if (padDown == key) {
            padDown = 0;
            if (key == KeyEvent.KEYCODE_BUTTON_A || key == KeyEvent.KEYCODE_BUTTON_START) panel.accept();
            else if (key == KeyEvent.KEYCODE_BUTTON_B || key == KeyEvent.KEYCODE_BACK) panel.cancel();
        }
        return true;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (panel != null && e.isFromSource(InputDevice.SOURCE_JOYSTICK)) return SDLControllerManager.handleJoystickMotionEvent(e);
        return super.dispatchGenericMotionEvent(e);
    }

    static boolean hasGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && !d.isVirtual() && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return true;
        }
        return false;
    }

    private EarnedNotice earned;
    /** The game is on no screen: the notices of the achievements wait. */
    private boolean unseen;

    @Override protected void onStart() {
        super.onStart();
        unseen = false;
        if (earned != null) earned.hold(false);
    }

    @Override protected void onStop() {
        if (running != null && getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_COPIES, false)) {
            SaveCopies copies = SaveTransfer.copies(this, running);
            new Thread(() -> copySaves(copies), "ffpr-copies").start();
        }
        unseen = true;
        if (earned != null) earned.hold(true);
        super.onStop();
    }

    private void copySaves(SaveCopies copies) {
        if (!getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_COPIES, false)) return;
        try { copies.keep(); }
        catch (Throwable t) { Log.w("ffpr", "no copy of the saves", t); }
    }

    private boolean stuck;

    private void readySaves() {
        SaveCopies copies = SaveTransfer.copies(this, running);
        for (String why; (why = finish(copies)) != null; ) askAgain(why);
        copySaves(copies);
    }
    private static String finish(SaveCopies copies) {
        try { copies.finish(); return null; }
        catch (IOException | RuntimeException e) { return String.valueOf(e.getMessage()); }
    }
    private void askAgain(String why) {
        CountDownLatch again = new CountDownLatch(1);
        runOnUiThread(() -> {
            stuck = true;
            if (isDestroyed()) { close(); return; }
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage(getString(R.string.copies_stuck, running, why))
                    .setPositiveButton(R.string.btn_try_again, (d, w) -> { stuck = false; again.countDown(); })
                    .setNegativeButton(R.string.btn_close, (d, w) -> close())
                    .setOnCancelListener(d -> close())
                    .show();
        });
        try { again.await(); }
        catch (InterruptedException ignored) { }
    }
    private void close() {
        finish();
        Process.killProcess(Process.myPid());
    }

    /** Called by android_main.c when the game gives an achievement, or several at once (a save brought from a PC): the first is named. */
    void achievementEarned(String name, int goal, int count) {
        runOnUiThread(() -> {
            if (running == null || mLayout == null || isDestroyed()) return;
            String text = null;
            if (count == 1) {
                List<Achievements.Goal> all = Achievements.of(this, running);
                for (Achievements.Goal g : all) if (g.name.equals(name) && g.goal == goal) text = Achievements.text(this, all, g);
            }
            String heading = getString(text != null ? R.string.ach_earned : R.string.btn_achievements);
            if (text == null) text = getResources().getQuantityString(R.plurals.ach_earned_many, count, count);
            if (earned == null) {
                earned = new EarnedNotice(this, mLayout, getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_NOTICE_TOP, false));
                earned.hold(unseen);
            }
            earned.say(heading, text);
        });
    }

    private PadView touchPad;
    private final InputManager.InputDeviceListener padWatch = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { showTouchPad(); }
        @Override public void onInputDeviceRemoved(int id) { showTouchPad(); }
        @Override public void onInputDeviceChanged(int id) { showTouchPad(); }
    };

    /** The on-screen pad is there while no gamepad is connected, and always if the player asks for it. */
    private void showTouchPad() {
        boolean want = !hasGamepad() || getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_TOUCH_PAD, false);
        if (mLayout == null || want == (touchPad != null)) return;
        if (want) {
            touchPad = new PadView(this);
            touchPad.onChange = () -> { if (earned != null) earned.padChanged(); };
            // Right above the game's surface, under the text panel.
            mLayout.addView(touchPad, mLayout.indexOfChild(mSurface) + 1,
                    new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            touchPad.release();
            mLayout.removeView(touchPad);
            touchPad = null;
        }
        if (earned != null) earned.padChanged();
    }

    /** The games run at 60 frames per second. On a screen at 60 Hz each frame stays for the same time; with any other
     *  rate that is not a multiple some stay longer, and a faster screen only uses more power. */
    private void askFor60Hz() {
        Display d = getWindowManager().getDefaultDisplay();
        Display.Mode now = d.getMode(), best = null;
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == now.getPhysicalWidth() && m.getPhysicalHeight() == now.getPhysicalHeight()
                    && Math.abs(m.getRefreshRate() - 60f) < 1f) best = m;
        Log.i("ffpr", "screen at " + now.getRefreshRate() + " Hz" + (best == null ? ", no mode of 60 Hz" : ""));
        if (best == null || best.getModeId() == now.getModeId()) return;
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.preferredDisplayModeId = best.getModeId();
        getWindow().setAttributes(p);
    }

    /** The panel of the second screen, if the player wants it. */
    private Deck deck;

    private volatile boolean inFront;

    @Override protected void onResume() {
        super.onResume();
        inFront = true;
        if (deck != null) deck.resume();
    }

    @Override protected void onPause() {
        inFront = false;
        if (deck != null) deck.pause();
        super.onPause();
    }

    /** Called by android_main.c when the game has failed, just before the process ends. A game opened from the list has the list
     *  under it; one opened by a shortcut or a front end has nothing, so the list is brought up to say what happened. */
    void gameFailed() {
        if (!inFront || !isTaskRoot()) return;
        startActivity(new Intent(this, RestartActivity.class).putExtra(RestartActivity.EXTRA_PID, Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    @Override protected void onDestroy() {
        if (stuck) Process.killProcess(Process.myPid());
        if (deck != null) deck.close();
        getSystemService(InputManager.class).unregisterInputDeviceListener(padWatch);
        super.onDestroy();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (mSurface == null) return;
        running = getIntent().getStringExtra(EXTRA_NAME);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        // (Android paints a strip behind each system bar, and the upper one can stay over the game after the bar has gone)
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        askFor60Hz();
        showTouchPad();
        if (getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_DECK, false)) deck = new Deck(this);
        getSystemService(InputManager.class).registerInputDeviceListener(padWatch, null);
        VulkanDriverManager.Config vk = VulkanDriverManager.load(this, Launcher.PREFS);
        nativeSetenv("NINAH_VK_DRIVER", vk.mode);
        nativeSetenv("NINAH_VK_DRIVER_DIR", vk.dir);
        nativeSetenv("NINAH_VK_DRIVER_LIB", vk.lib);
        nativeSetenv("NINAH_VK_DRIVER_NAME", vk.name);
        nativeSetenv("NINAH_VK_TEMP_DIR", VulkanDriverManager.tempDir(this).getAbsolutePath());
        nativeSetenv("W64_LANG", Locale.getDefault().stripExtensions().toLanguageTag());
        if (Games.order(running) < Games.KNOWN.length) {
            String walk = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getString(Launcher.PREF_WALK, "");
            if (walk.equals("60") || walk.equals("80") || walk.equals("120")) nativeSetenv("W64_WALK", walk);
            if (getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_WIDE_FONT, false))
                nativeSetenv("W64_WIDE_FONT", "1");
        }
        nativeSetenv("W64_FONT_DIR", new File(getFilesDir(), "fonts").getAbsolutePath());
        // The whole display, not the view's size at this point: the system bars are still visible now.
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int w = Math.max(dm.widthPixels, dm.heightPixels), h = Math.min(dm.widthPixels, dm.heightPixels);
        if (w > RENDER_MAX && getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).getBoolean(Launcher.PREF_LOW_RES, false)) {
            // Both sides a multiple of 16: with an odd height the compositor can corrupt scaled swap chains.
            h = Math.round((float) h * RENDER_MAX / w / 16f) * 16;
            w = RENDER_MAX;
            mSurface.setLayoutParams(new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mSurface.getHolder().setFixedSize(w, h);
        }
        Log.i("ffpr", "render surface " + w + "x" + h + " (display " + dm.widthPixels + "x" + dm.heightPixels + ")");
        nativeSetenv("W64_RENDER_SIZE", w + "x" + h);
    }
}
