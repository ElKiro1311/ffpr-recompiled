package org.ffpr.android;

import android.animation.ValueAnimator;

/**
 * The movements of the guide's page, as the games have them: each is a row of still pictures, and nothing is blended between two of them. The page draws itself for the
 * picture that is on, so that it is laid out once for each and not in every frame. One at a time: what comes next finds the last one at its end.
 */
final class GuideFilm {
    /** What moves. By itself: a chest of this place is opened, and the last one of it; something can be lost now, all of that is done, one of several is done; a goal that
     *  has a row of its own is reached, and one that has only a coin. */
    static final int NONE = 0, CHEST = 1, LAST = 2, DOWN = 3, UP = 4, DONE = 5, GOAL = 6, COIN = 7;
    /** By the finger: another tile is chosen; the owl is asked, tells the place, goes to sleep. And when the guide opens: something opened up behind the party. */
    static final int TILE = 8, NUDGE = 9, ANSWER = 10, CLOSE = 11, NEW = 12;
    /** No picture of a movement: all is where it belongs. */
    static final int END = 99;
    /** How long each of its pictures is on, in thousandths of a second. */
    private static final int[][] LONG = {
            { },
            { 60, 80, 60, 40, 40, 40, 40, 40 },
            { 60, 80, 60, 40, 40, 40, 60, 60, 100, 60, 60, 60, 80, 80, 60 },
            { 100, 100, 40, 40, 40, 40, 60, 60, 60, 40, 40 },
            { 80, 60, 80, 80, 40, 40, 40, 40, 40, 60 },
            { 80, 60 },
            { 60, 40, 40, 60, 60, 60, 60, 60, 80, 80, 60 },
            { 60, 60, 60, 60, 80, 80, 60, 60, 60 },
            { 40, 40, 40 },
            { 60, 40, 40, 60, 40, 40, 40, 160, 60 },
            { 60, 40, 40, 40, 40, 40, 40, 40 },
            { 60, 40, 40, 40, 40, 40, 120, 120, 120 },
            { 60, 60, 60 },
    };
    /** With which picture the page, and the tiles, say what is new. */
    private static final int[] PAGE = { 0, 3, 3, 2, 0, 0, 0, 0 }, TILES = { 0, 3, 3, 2, 2, 1, 8, 4 };
    /** How long one breath of the owl is, and how long a flame stands. */
    static final int BREATH = 1200, FLAME = 600;

    private int what, shown = -1;
    private long since;
    private boolean off;

    /** Whether anything moves at all: not when the player has removed the animations, nor when one could not be drawn. */
    boolean may() { return !off && ValueAnimator.areAnimatorsEnabled(); }
    void off() { off = true; end(); }
    /** It begins so much later; until then all is as before. */
    void begin(int what, int later) {
        this.what = what;
        shown = -1;
        since = Motion.now() + later;
    }
    void end() { what = NONE; }
    boolean on() { return what != NONE; }
    private boolean own() { return what > NONE && what < TILE; }

    /** -1: it has not begun; END: it is over. */
    private int step() {
        long at = Motion.now() - since;
        if (at < 0) return -1;
        for (int i = 0; i < LONG[what].length; i++) { at -= LONG[what][i]; if (at < 0) return i; }
        return END;
    }
    /** Before each drawing: takes the picture that is due. Returns whether it is another one. */
    boolean turn() {
        if (what == NONE) return false;
        int now = step();
        if (now == shown) return false;
        shown = now;
        if (now == END) what = NONE;
        return true;
    }
    /** The picture of this movement; END when it is not the one that is on. */
    int at(int of) { return what == of ? shown : END; }
    int at(int a, int b) { return what == a || what == b ? shown : END; }
    /** Whether the page, or the tiles, are still those from before. */
    boolean before(boolean tiles) { return own() && shown < (tiles ? TILES : PAGE)[what]; }
}
