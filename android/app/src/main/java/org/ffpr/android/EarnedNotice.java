package org.ffpr.android;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.util.ArrayDeque;

/**
 * Says in a corner of the game, on the right, that an achievement has been earned. It takes neither the touches nor the focus, and it
 * leaves the buttons of the on-screen pad uncovered.
 */
final class EarnedNotice extends LinearLayout {
    private static final int SLIDE_MS = 300, STAY_MS = 5000;

    private final ArrayDeque<String[]> next = new ArrayDeque<>();
    private final LinearLayout box, lines;
    private final ImageView cup;
    private final GradientDrawable back;
    private final TextView title, text;
    private final boolean top;
    private final float u;
    private final int margin, away, widest;
    private final Runnable leave = this::leave;
    /** The notice on the screen, until it starts to leave. */
    private String[] now;
    private boolean held;

    /** Its sizes follow the width of the game, as those of the game's own windows do. */
    EarnedNotice(Context c, ViewGroup game, boolean top) {
        super(c);
        this.top = top;
        u = game.getWidth() / 480f;
        widest = game.getWidth() / 3;
        margin = Math.round(8 * u);
        away = widest + margin;
        setClipToPadding(false);
        // WHY: Android works out at layout time what covers the game's surface. This view stays in its place and counts as drawn
        // while the box inside slides; if it slid itself, it would be laid out off the screen and never be seen.
        setWillNotDraw(false);
        setVisibility(GONE);
        box = new LinearLayout(c);
        back = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] { DeckView.TOP, DeckView.BOTTOM });
        box.setBackground(back);
        box.setGravity(Gravity.CENTER_VERTICAL);
        addView(box);
        cup = new ImageView(c);
        cup.setImageResource(R.drawable.ic_trophy);
        box.addView(cup, new LayoutParams(1, 1));
        lines = new LinearLayout(c);
        lines.setOrientation(VERTICAL);
        box.addView(lines);
        title = line(lines, 0, DeckView.GOLD, 0);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text = line(lines, 0, Color.WHITE, 0);
        size(1f);

        RelativeLayout.LayoutParams at = new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        at.addRule(top ? RelativeLayout.ALIGN_PARENT_TOP : RelativeLayout.ALIGN_PARENT_BOTTOM);
        at.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        game.addView(this, at);
    }

    /** The sizes of the box and of its lines, from the width of the game and shrink by k when the screen is too low for them. */
    private void size(float k) {
        float s = u * k;
        int pad = Math.round(5 * s), icon = Math.round(16 * s), widestText = widest - icon - 3 * pad;
        box.setPadding(pad, pad, pad, pad);
        LayoutParams iconAt = (LayoutParams) cup.getLayoutParams();
        iconAt.width = icon;
        iconAt.height = icon;
        cup.setLayoutParams(iconAt);
        lines.setPadding(pad, 0, 0, 0);
        back.setStroke(Math.max(1, Math.round(s)), DeckView.EDGE);
        back.setCornerRadius(2 * s);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 7 * s);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, 8.5f * s);
        title.setMaxWidth(Math.max(0, widestText));
        text.setMaxWidth(Math.max(0, widestText));
    }

    private static TextView line(LinearLayout in, float px, int color, int widest) {
        TextView t = new TextView(in.getContext());
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
        t.setTextColor(color);
        t.setMaxWidth(widest);
        in.addView(t);
        return t;
    }

    void say(String heading, String what) {
        next.add(new String[] { heading, what });
        if (getVisibility() != VISIBLE) step();
    }

    /** While nobody sees the game the notices wait. The one that had not started to leave comes out again. */
    void hold(boolean on) {
        held = on;
        if (!on) {
            if (getVisibility() != VISIBLE) step();
            return;
        }
        removeCallbacks(leave);
        box.animate().cancel();
        if (now != null) next.addFirst(now);
        now = null;
        setVisibility(GONE);
    }

    private void step() {
        String[] s = held ? null : next.poll();
        now = s;
        setVisibility(s != null ? VISIBLE : GONE);
        if (s == null) return;
        title.setText(s[0]);
        text.setText(s[1]);
        place();
        announceForAccessibility(s[0] + ": " + s[1]);
        box.setTranslationX(away);
        box.animate().translationX(0).setDuration(SLIDE_MS);
        postDelayed(leave, SLIDE_MS + STAY_MS);
    }

    /**
     * In its corner; with the on-screen pad there, within the rows that its buttons leave free. It is asked for every notice, because
     * the pad comes and goes with the gamepad. On a screen so low that the box and its distance to the corner do not fit between the
     * buttons, the distance is what gets smaller; and if the box does not fit even with no distance, the box is made smaller until it
     * does.
     */
    private void place() {
        ViewGroup game = (ViewGroup) getParent();
        int height = game.getHeight(), from = 0, to = height;
        for (int i = 0; i < game.getChildCount(); i++) {
            if (!(game.getChildAt(i) instanceof PadView)) continue;
            int[] rows = ((PadView) game.getChildAt(i)).freeRows(game.getWidth(), height);
            from = rows[0];
            to = rows[1];
        }
        int avail = Math.max(1, to - from);
        float k = 1f;
        size(k);
        box.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        for (int i = 0; i < 12 && box.getMeasuredHeight() > avail; i++) {
            k *= (float) avail / box.getMeasuredHeight();
            size(k);
            box.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        }
        int gap = Math.max(0, Math.min(margin, avail - box.getMeasuredHeight()));
        setPadding(0, top ? gap : 0, margin, top ? 0 : gap);
        RelativeLayout.LayoutParams at = (RelativeLayout.LayoutParams) getLayoutParams();
        at.topMargin = top ? from : 0;
        at.bottomMargin = top ? 0 : height - to;
        setLayoutParams(at);
    }

    /** The pad came or went, or its buttons were shown or put away: a notice on the screen moves at once. */
    void padChanged() {
        if (now != null && getVisibility() == VISIBLE) place();
    }

    private void leave() {
        now = null;
        box.animate().translationX(away).withEndAction(this::step);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(leave);
        box.animate().cancel();
        next.clear();
        now = null;
        super.onDetachedFromWindow();
    }
}
