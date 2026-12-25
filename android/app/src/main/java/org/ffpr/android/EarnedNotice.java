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

/** Says in a corner of the game, on the right, that an achievement has been earned. It takes neither the touches nor the focus. */
final class EarnedNotice extends LinearLayout {
    private static final int SLIDE_MS = 300, STAY_MS = 5000;

    private final ArrayDeque<String[]> next = new ArrayDeque<>();
    private final LinearLayout box;
    private final TextView title, text;
    private final int away;
    private final Runnable leave = this::leave;

    /** Its sizes follow the width of the game, as those of the game's own windows do. */
    EarnedNotice(Context c, ViewGroup game, boolean top) {
        super(c);
        float u = game.getWidth() / 480f;
        int pad = Math.round(5 * u), icon = Math.round(16 * u), margin = Math.round(8 * u), widest = game.getWidth() / 3;
        away = widest + margin;
        setPadding(0, top ? margin : 0, margin, top ? 0 : margin);
        setClipToPadding(false);
        // WHY: Android works out at layout time what covers the game's surface. This view stays in its place and counts as drawn
        // while the box inside slides; if it slid itself, it would be laid out off the screen and never be seen.
        setWillNotDraw(false);
        setVisibility(GONE);
        box = new LinearLayout(c);
        GradientDrawable back = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] { DeckView.TOP, DeckView.BOTTOM });
        back.setStroke(Math.round(u), DeckView.EDGE);
        back.setCornerRadius(2 * u);
        box.setBackground(back);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        addView(box);
        ImageView cup = new ImageView(c);
        cup.setImageResource(R.drawable.ic_trophy);
        box.addView(cup, new LayoutParams(icon, icon));
        LinearLayout lines = new LinearLayout(c);
        lines.setOrientation(VERTICAL);
        lines.setPadding(pad, 0, 0, 0);
        box.addView(lines);
        title = line(lines, 7 * u, DeckView.GOLD, widest - icon - 3 * pad);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text = line(lines, 8.5f * u, Color.WHITE, widest - icon - 3 * pad);

        RelativeLayout.LayoutParams at = new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        at.addRule(top ? RelativeLayout.ALIGN_PARENT_TOP : RelativeLayout.ALIGN_PARENT_BOTTOM);
        at.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        game.addView(this, at);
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

    private void step() {
        String[] s = next.poll();
        setVisibility(s != null ? VISIBLE : GONE);
        if (s == null) return;
        title.setText(s[0]);
        text.setText(s[1]);
        announceForAccessibility(s[0] + ": " + s[1]);
        box.setTranslationX(away);
        box.animate().translationX(0).setDuration(SLIDE_MS);
        postDelayed(leave, SLIDE_MS + STAY_MS);
    }

    private void leave() { box.animate().translationX(away).withEndAction(this::step); }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(leave);
        box.animate().cancel();
        next.clear();
        super.onDetachedFromWindow();
    }
}
