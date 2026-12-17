package org.ffpr.android;

import android.app.Activity;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import org.json.JSONException;

import java.nio.charset.StandardCharsets;

/**
 * The panel on the second screen of the consoles that have one (such as the AYN Thor): a window of its own that never
 * takes the focus, so that the pad stays with the game and the game does not pause. It only exists while the game is
 * in front, and the game is only asked for its data while it exists.
 */
final class Deck implements DisplayManager.DisplayListener {
    private static final String TAG = "ffpr.deck";
    private static final int EVERY_MS = 50;

    private final Activity activity;
    private final DisplayManager displays;
    private Presentation window;
    private DeckView view;
    private HandlerThread thread;
    private Handler reader;
    private boolean front, hidden;

    Deck(Activity a) {
        activity = a;
        displays = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        displays.registerDisplayListener(this, null);
    }

    /** The screen for the panel: another one of the device itself, null if there is none (or it is off). */
    private static Display second(Activity a) { return find(a, false); }
    /** Whether the device has such a screen, on or off. */
    static boolean has(Activity a) { return find(a, true) != null; }
    private static Display find(Activity a, boolean off) {
        DisplayManager m = (DisplayManager) a.getSystemService(Context.DISPLAY_SERVICE);
        int own = a.getWindowManager().getDefaultDisplay().getDisplayId();
        for (Display d : m.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION))
            if (d.getDisplayId() != own && (off || d.getState() != Display.STATE_OFF) && builtIn(d)) return d;
        return null;
    }
    /** Not a television, a monitor or a wireless screen: Android copies the game to those, and stops as soon as an app
     *  shows something of its own there. */
    private static boolean builtIn(Display d) {
        try {
            return (Integer) Display.class.getMethod("getType").invoke(d) == 1;     // (hidden: Display.TYPE_INTERNAL)
        } catch (ReflectiveOperationException | RuntimeException e) {
            return d.toString().contains("type INTERNAL");
        }
    }

    /** The game comes to the front: the panel is shown again even if the player had hidden it. */
    void resume() {
        front = true;
        hidden = false;
        update();
    }
    void pause() {
        front = false;
        update();
    }
    void close() {
        displays.unregisterDisplayListener(this);
        pause();
    }
    private void hide() {
        hidden = true;
        update();
    }

    @Override public void onDisplayAdded(int id) { update(); }
    @Override public void onDisplayRemoved(int id) { update(); }
    @Override public void onDisplayChanged(int id) { update(); }

    private void update() {
        Display d = front && !hidden ? second(activity) : null;
        if (window != null && (d == null || !window.isShowing() || window.getDisplay().getDisplayId() != d.getDisplayId())) remove();
        if (window == null && d != null) show(d);
    }

    private void show(Display d) {
        Presentation p = new Presentation(activity, d);
        Window w = p.getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        WindowManager.LayoutParams at = w.getAttributes();
        for (Display.Mode m : d.getSupportedModes())
            if (m.getPhysicalWidth() == d.getMode().getPhysicalWidth() && Math.abs(m.getRefreshRate() - 60) < 1) at.preferredDisplayModeId = m.getModeId();
        w.setAttributes(at);
        DeckView v = new DeckView(p.getContext(), new DeckView.Listener() {
            @Override public void onOrder(String order) { nativeDo(order); }
            @Override public void onWant(boolean items) { if (window != null) nativeWant(items ? 3 : 1); }
            @Override public void onHide() { hide(); }
        });
        v.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        p.setContentView(v);
        p.setCancelable(false);                     // (the back gesture on that screen would close it)
        try {
            p.show();
        } catch (WindowManager.InvalidDisplayException | WindowManager.BadTokenException e) {
            Log.w(TAG, "the second screen went away", e);
            return;
        }
        window = p;
        view = v;
        thread = new HandlerThread("deck");
        thread.start();
        reader = new Handler(thread.getLooper());
        reader.post(new Reader(v, reader));
        nativeWant(1);
        Log.i(TAG, "second screen: " + d.getName());
    }

    private void remove() {
        nativeWant(0);
        thread.quit();
        window.dismiss();
        window = null;
        view = null;
    }

    /** Takes what the runtime leaves and hands it to the view. */
    private static final class Reader implements Runnable {
        private final DeckView view;
        private final Handler handler;
        private boolean first = true;
        private int picture;

        Reader(DeckView v, Handler h) { view = v; handler = h; }

        @Override public void run() {
            try {
                byte[] now = nativeRead(0, first), bag = nativeRead(1, first);
                first = false;
                if (bag != null) {
                    String s = new String(bag, StandardCharsets.UTF_8);
                    java.util.List<DeckState.Item> items = DeckState.items(s, "items"), keys = DeckState.items(s, "keys");
                    view.post(() -> view.showItems(items, keys));
                }
                if (now != null) {
                    DeckState s = DeckState.parse(new String(now, StandardCharsets.UTF_8));
                    if (s.picture != 0 && s.picture != picture) {
                        Bitmap b = Bitmap.createBitmap(s.mapW, s.mapH, Bitmap.Config.RGB_565);
                        if (nativePicture(s.picture, b)) {
                            picture = s.picture;
                            Rect part = s.towns.isEmpty() ? DeckView.part(b) : new Rect(0, 0, s.mapW, s.mapH);
                            view.post(() -> view.showMap(s.picture, b, part));
                        }
                    }
                    view.post(() -> view.show(s));
                }
            } catch (JSONException e) {
                Log.w(TAG, "not understood", e);
            }
            handler.postDelayed(this, EVERY_MS);
        }
    }

    /** 0 = no panel, 1 = the panel, 3 = and the items. */
    private static native void nativeWant(int want);
    private static native void nativeDo(String order);
    /** The last answer (0 = the moment, 1 = the items) in UTF-8, null if it was already given. */
    private static native byte[] nativeRead(int which, boolean again);
    private static native boolean nativePicture(int id, Bitmap to);
}
