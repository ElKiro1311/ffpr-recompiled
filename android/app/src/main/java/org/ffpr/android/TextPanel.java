package org.ffpr.android;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

/**
 * Where the player types a name: a text box at the top of the screen, which the device's keyboard never
 * covers. The games only read a physical keyboard, so GameActivity gives them the finished text and Enter.
 */
final class TextPanel extends LinearLayout {
    interface Listener { void onText(String text); }

    private final EditText edit;
    private final Listener listener;

    TextPanel(Context c, Listener l) {
        super(c);
        listener = l;
        float dp = getResources().getDisplayMetrics().density;
        int pad = Math.round(10 * dp);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(pad * 2, pad / 2, pad, pad / 2);
        GradientDrawable box = new GradientDrawable();
        box.setColor(Color.rgb(20, 20, 110));
        box.setStroke(Math.round(2 * dp), Color.WHITE);
        box.setCornerRadius(6 * dp);
        setBackground(box);

        edit = new EditText(c);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setHint(R.string.text_hint);
        edit.setTextColor(Color.WHITE);
        edit.setHintTextColor(Color.argb(160, 255, 255, 255));
        edit.setOnEditorActionListener((v, id, e) -> {
            if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) accept();
            return true;
        });
        addView(edit, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

        Button ok = new Button(c);
        ok.setText(android.R.string.ok);
        ok.setFocusable(false);
        ok.setOnClickListener(v -> accept());
        addView(ok, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    private InputMethodManager keyboard() { return (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE); }

    void open() {
        edit.requestFocus();
        edit.post(() -> keyboard().showSoftInput(edit, 0));
    }

    void close() { keyboard().hideSoftInputFromWindow(getWindowToken(), 0); }

    void accept() { listener.onText(edit.getText().toString().trim()); }

    /** Leaves the name as it was. */
    void cancel() { listener.onText(""); }
}
