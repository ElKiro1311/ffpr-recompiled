package org.ffpr.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.format.DateUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Start screen: the installed games, adding one from a folder, and the settings.
 * For front ends: am start -n org.ffpr.android/.Launcher --es play "FINAL FANTASY IV"
 */
public class Launcher extends Activity {
    private static final int PICK_FOLDER = 1, PICK_VK_DRIVER = 2, EXPORT_LOG = 3, SAVES_IN = 4, SAVES_OUT = 5;
    static final String PREFS = "ffpr", PREF_LOW_RES = "low_res", PREF_TOUCH_PAD = "touch_pad", PREF_NOTICE_TOP = "notice_top", PREF_DECK = "second_screen", PREF_GUIDE = "guide", PREF_LAST = "last", PREF_TREE = "tree", PREF_WALK = "walk_speed", PREF_COPIES = "save_copies", PREF_WIDE_FONT = "wide_font";
    /** A game by its name or its folder, to open it without showing this list. */
    static final String EXTRA_PLAY = "play";
    /** A game whose copy is unfinished, to say so when a shortcut brings the list up. */
    static final String EXTRA_UNFINISHED = "unfinished";
    private static final int SIDE = 32;     // dp left free at each side of the list
    private static final int FG = Color.rgb(230, 232, 238), DIM = Color.rgb(150, 160, 180), ACCENT = Color.rgb(120, 190, 255), BG = Color.rgb(12, 16, 28);

    private LinearLayout gamesCol;
    private String shown;
    private TextView status;
    private ProgressBar bar;
    private Button importBtn;
    private Button backBtn;
    private Spinner vkSpinner;
    private List<VulkanDriverManager.Option> vkOptions;
    private LinearLayout walkBox;
    private Spinner walkSpinner;
    private String[] walkValues;
    private GameImporter importer;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
    private SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }

    private TextView text(String s, int sp, int color, int top) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); t.setTextColor(color); t.setPadding(dp(4), dp(top), 0, dp(4));
        return t;
    }
    private Button button(int res, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(res); b.setAllCaps(false); b.setOnClickListener(l);
        return b;
    }
    private void row(LinearLayout col, Button... bs) {
        LinearLayout r = new LinearLayout(this);
        for (Button b : bs) r.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(r);
    }

    private void option(LinearLayout col, String label, String pref) {
        CheckBox c = new CheckBox(this);
        c.setText(label);
        c.setTextColor(FG);
        c.setChecked(prefs().getBoolean(pref, false));
        c.setOnCheckedChangeListener((v, on) -> prefs().edit().putBoolean(pref, on).apply());
        col.addView(c);
    }

    /** Something big that is off until the player turns it on: above the games, to choose it before adding or opening one. */
    private Switch mode(LinearLayout col, int label, int help, String pref) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        s.setTextColor(FG);
        s.setPadding(dp(4), dp(12), dp(4), 0);
        s.setChecked(prefs().getBoolean(pref, false));
        s.setOnCheckedChangeListener((v, on) -> prefs().edit().putBoolean(pref, on).apply());
        col.addView(s);
        col.addView(text(getString(help), 13, DIM, 0));
        return s;
    }
    /** The dual-screen mode and, only while it is on, the guide: it lives on that screen. */
    private void dualScreen(LinearLayout col) {
        Switch deck = mode(col, R.string.opt_deck, R.string.opt_deck_help, PREF_DECK);
        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        guide.setVisibility(deck.isChecked() ? View.VISIBLE : View.GONE);
        mode(guide, R.string.opt_guide, R.string.opt_guide_help, PREF_GUIDE);
        touches(guide);
        col.addView(guide);
        deck.setOnCheckedChangeListener((v, on) -> {
            prefs().edit().putBoolean(PREF_DECK, on).apply();
            guide.setVisibility(on ? View.VISIBLE : View.GONE);
        });
    }

    /** What a touch on the guide answers with. */
    private void touches(LinearLayout col) {
        col.addView(text(getString(R.string.touch_title), 14, ACCENT, 10));
        String[] names = { getString(R.string.touch_silent), getString(R.string.touch_vibration), getString(R.string.touch_sound) };
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Spinner s = new Spinner(this);
        s.setAdapter(ad);
        s.setSelection(prefs().getInt(DeckView.PREF_TOUCH, DeckView.SILENT), false);
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View view, int pos, long id) {
                if (view instanceof TextView) ((TextView) view).setTextColor(FG);
                prefs().edit().putInt(DeckView.PREF_TOUCH, pos).apply();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        col.addView(s);
        col.addView(text(getString(R.string.touch_help), 13, DIM, 0));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (playFrom(getIntent())) return;
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction()) && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        Games.root(this).mkdirs();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(SIDE), dp(20), dp(SIDE), dp(20));
        TextView title = text(getString(R.string.app_name), 28, FG, 0);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        col.addView(text(getString(R.string.subtitle, BuildConfig.VERSION_NAME), 13, DIM, 0));

        if (Deck.has(this)) dualScreen(col);
        gamesCol = new LinearLayout(this);
        gamesCol.setOrientation(LinearLayout.VERTICAL);
        gamesCol.setPadding(0, dp(10), 0, 0);
        col.addView(gamesCol);
        status = text("", 14, FG, 8);
        col.addView(status);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
        importBtn = button(R.string.btn_add_game, v -> pickFolder(PICK_FOLDER));
        row(col, importBtn);
        row(col, button(R.string.btn_saves_in, v -> pickFolder(SAVES_IN)), button(R.string.btn_saves_out, v -> pickFolder(SAVES_OUT)));
        backBtn = button(R.string.btn_saves_back, v -> chooseCopy());
        row(col, backBtn);
        row(col, button(R.string.btn_achievements, v -> Achievements.choose(this)));

        option(col, getString(R.string.opt_low_res, GameActivity.RENDER_MAX), PREF_LOW_RES);
        option(col, getString(R.string.opt_touch_pad), PREF_TOUCH_PAD);
        option(col, getString(R.string.opt_copies), PREF_COPIES);
        option(col, getString(R.string.opt_notice_top), PREF_NOTICE_TOP);

        walkBox = new LinearLayout(this);
        walkBox.setOrientation(LinearLayout.VERTICAL);
        walkBox.addView(text(getString(R.string.walk_title), 14, ACCENT, 10));
        walkSpinner = new Spinner(this);
        walkSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View view, int pos, long id) {
                if (view instanceof TextView) ((TextView) view).setTextColor(FG);
                if (walkValues != null && pos >= 0 && pos < walkValues.length)
                    prefs().edit().putString(PREF_WALK, walkValues[pos]).apply();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        walkBox.addView(walkSpinner);
        walkBox.addView(text(getString(R.string.walk_help), 13, DIM, 0));
        col.addView(walkBox);

        option(col, getString(R.string.opt_wide_font), PREF_WIDE_FONT);
        col.addView(text(getString(R.string.opt_wide_font_help), 13, DIM, 0));

        col.addView(text(getString(R.string.vk_section_title), 14, ACCENT, 10));
        vkSpinner = new Spinner(this);
        vkSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View view, int pos, long id) {
                if (view instanceof TextView) ((TextView) view).setTextColor(FG);
                if (vkOptions != null && pos >= 0 && pos < vkOptions.size()) VulkanDriverManager.setMode(Launcher.this, PREFS, vkOptions.get(pos).mode);
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        col.addView(vkSpinner);
        row(col, button(R.string.vk_btn_import, v -> openDocument(PICK_VK_DRIVER)),
                button(R.string.vk_btn_remove, v -> { VulkanDriverManager.removeCustomDriver(this, PREFS); refreshDrivers(); }),
                button(R.string.btn_export_log, v -> exportLog()));
        col.addView(text(getString(R.string.help, Games.root(this).getAbsolutePath(), new File(getExternalFilesDir(null), "user").getAbsolutePath()), 12, DIM, 14));
        row(col, button(R.string.btn_about, v -> showAbout()));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(BG);
        sv.addView(col);
        setContentView(sv);
        refreshDrivers();
        refreshWalk();
        refresh();
        sayUnfinished(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (!playFrom(i)) sayUnfinished(i); }
    @Override protected void onResume() {
        super.onResume();
        if (gamesCol == null || importer != null || isFinishing()) return;
        refresh();
        sayFailure();
    }

    @Override protected void onDestroy() {
        if (notice != null) notice.dismiss();       // (not closed by the player: it is said again)
        super.onDestroy();
    }

    private AlertDialog notice;

    /** The last game did not get to its first image: why, once. Not while it is still running in this process. It counts as said
     *  when the player closes the notice, so it comes back if Android rebuilds the list under it. */
    private void sayFailure() {
        if (GameActivity.running != null || notice != null && notice.isShowing()) return;
        String game = prefs().getString(PREF_LAST, "");
        Failure f = Failure.unsaid(this, game);
        if (f == null) return;
        notice = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(f.title(this))
                .setMessage(f.message(this))
                .setPositiveButton(R.string.btn_export_log, (d, w) -> { Failure.told(this, game); exportLog(); })
                .setNegativeButton(R.string.btn_close, (d, w) -> Failure.told(this, game))
                .setOnCancelListener(d -> Failure.told(this, game))
                .show();
        notice.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    /** A shortcut opened a game that is not whole: the list says why and offers to continue the copy. */
    private void sayUnfinished(Intent i) {
        if (i == null) return;
        String name = i.getStringExtra(EXTRA_UNFINISHED);
        if (name == null) return;
        i.removeExtra(EXTRA_UNFINISHED);
        Games.Game g = Games.find(this, name);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.partial_title)
                .setMessage(getString(R.string.partial_notice, name))
                .setPositiveButton(R.string.btn_continue_copy, (d, w) -> continueCopy(g))
                .setNegativeButton(R.string.btn_close, null)
                .show().getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }

    /** A front end asked for a game: leaving it goes back there, not to this list. */
    private boolean playFrom(Intent i) {
        String key = i.getStringExtra(EXTRA_PLAY);
        if (key == null) return false;
        startActivity(PlayActivity.intent(this, key));
        finish();
        return true;
    }

    /** Asks the home screen for a shortcut to a game; Android shows it to the player before adding it. */
    private void pin(Games.Game g) {
        Bitmap icon = GameIcon.of(g);
        ShortcutInfo s = new ShortcutInfo.Builder(this, g.name).setShortLabel(Games.shortName(g.name)).setLongLabel(g.name)
                .setIcon(icon != null ? Icon.createWithAdaptiveBitmap(icon) : Icon.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(PlayActivity.intent(this, g.name)).build();
        ShortcutManager home = getSystemService(ShortcutManager.class);
        if (!home.isRequestPinShortcutSupported() || !home.requestPinShortcut(s, null)) status.setText(R.string.err_shortcut);
    }

    private void refresh() {
        List<Games.Game> gs = Games.list(this);
        boolean anyKnown = false;
        for (Games.Game g : gs) if (Games.order(g.name) < Games.KNOWN.length) anyKnown = true;
        walkBox.setVisibility(anyKnown ? View.VISIBLE : View.GONE);
        StringBuilder now = new StringBuilder();
        for (Games.Game g : gs) now.append(g.dir).append('|').append(g.complete).append('|').append(g.have).append('/').append(g.total)
                .append('|').append(g.old).append('|').append(g.found).append('|').append(g.needed).append('\n');
        if (now.toString().equals(shown)) return;       // (the focus stays where it was)
        shown = now.toString();
        String last = prefs().getString(PREF_LAST, "");
        gamesCol.removeAllViews();
        int room = dp(getResources().getConfiguration().screenWidthDp - 2 * SIDE);
        boolean under = false;
        for (Games.Game g : gs) {
            if (!g.complete) {
                gamesCol.addView(partialRow(g, room));
                continue;
            }
            if (g.old) {
                boolean focus = g.name.equals(last) || gamesCol.getChildCount() == 0;
                gamesCol.addView(oldRow(g, room, focus));
                continue;
            }
            Button b = new Button(this);
            b.setText(g.name); b.setAllCaps(false); b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            b.setOnClickListener(v -> launch(g));
            Bitmap icon = GameIcon.of(g);
            if (icon != null) {
                Drawable d = Icon.createWithAdaptiveBitmap(icon).loadDrawable(this);
                d.setBounds(0, 0, dp(40), dp(40));
                b.setCompoundDrawables(d, null, null, null);
            }
            LinearLayout r = new LinearLayout(this);
            r.setBaselineAligned(false);
            r.addView(b, new LinearLayout.LayoutParams(0, dp(56), 1f));
            Button shortcut = button(R.string.btn_shortcut, v -> pin(g));
            r.addView(shortcut, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));
            gamesCol.addView(r);
            if (g.name.equals(last) || gamesCol.getChildCount() == 1) b.requestFocus();
            b.measure(0, 0);        // (unbounded: the width of each with its text on one line)
            shortcut.measure(0, 0);
            under |= b.getMeasuredWidth() + shortcut.getMeasuredWidth() > room;
        }
        // one name without room (a narrow upright phone, large text) and every row does the same
        if (under) for (int i = 0; i < gamesCol.getChildCount(); i++) {
            Object child = gamesCol.getChildAt(i);
            if (child instanceof LinearLayout && ((LinearLayout) child).getChildAt(0) instanceof Button
                    && ((LinearLayout) child).getChildAt(1) instanceof Button
                    && ((Button) ((LinearLayout) child).getChildAt(1)).getText().toString().equals(getString(R.string.btn_shortcut)))
                shortcutUnder((LinearLayout) child);
        }
        status.setText(gs.isEmpty() ? getString(R.string.status_no_games) : "");
    }

    /** A game whose copy stopped: its icon is dimmed, it cannot be opened, and the copy can go on. */
    private LinearLayout partialRow(Games.Game g, int room) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setBaselineAligned(false);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        Button b = new Button(this);
        b.setText(g.name); b.setAllCaps(false); b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setEnabled(false);
        b.setAlpha(0.45f);
        Bitmap icon = GameIcon.of(g);
        if (icon != null) {
            Drawable d = Icon.createWithAdaptiveBitmap(icon).loadDrawable(this);
            d.setBounds(0, 0, dp(40), dp(40));
            d.setAlpha(110);
            b.setCompoundDrawables(d, null, null, null);
        }
        info.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        String statusText = g.total > 0 ? getString(R.string.partial_bytes, g.have / 1e9, g.total / 1e9)
                : getString(R.string.partial_unknown);
        TextView st = text(statusText, 14, DIM, 2);
        info.addView(st);
        r.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button cont = button(R.string.btn_continue_copy, v -> continueCopy(g));
        r.addView(cont, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));
        b.measure(0, 0);
        cont.measure(0, 0);
        if (b.getMeasuredWidth() + cont.getMeasuredWidth() > room) {
            r.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            end.gravity = Gravity.END;
            cont.setLayoutParams(end);
        }
        return r;
    }

    private void launch(Games.Game g) {
        startActivity(GameActivity.running == null ? GameActivity.intent(this, g) : PlayActivity.intent(this, g.name));
    }

    /** The old-version notice: the main button leaves it alone; the quieter one goes on anyway. */
    private AlertDialog oldNotice(String message, int anyway, Runnable onAnyway) {
        AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(R.string.old_title)
                .setMessage(message)
                .setPositiveButton(R.string.btn_close, null)
                .setNegativeButton(anyway, (d2, w) -> onAnyway.run())
                .show();
        d.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(DIM);
        d.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
        return d;
    }

    private void showOldForOpen(Games.Game g) {
        oldNotice(GameVersions.oldMessage(this, g.found, g.needed), R.string.btn_open_anyway, () -> launch(g));
    }

    /** A whole game of an old version: it opens like any other, but its row says so and touching it warns first. */
    private LinearLayout oldRow(Games.Game g, int room, boolean focus) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setBaselineAligned(false);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        Button b = new Button(this);
        b.setText(g.name); b.setAllCaps(false); b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        b.setOnClickListener(v -> showOldForOpen(g));
        Bitmap icon = GameIcon.of(g);
        if (icon != null) {
            Drawable d = Icon.createWithAdaptiveBitmap(icon).loadDrawable(this);
            d.setBounds(0, 0, dp(40), dp(40));
            b.setCompoundDrawables(d, null, null, null);
        }
        info.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        String statusText = g.needed != null ? getString(R.string.old_row_needed, g.needed) : getString(R.string.old_row);
        TextView st = text(statusText, 14, DIM, 2);
        info.addView(st);
        r.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button shortcut = button(R.string.btn_shortcut, v -> pin(g));
        r.addView(shortcut, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));
        b.measure(0, 0);
        shortcut.measure(0, 0);
        if (b.getMeasuredWidth() + shortcut.getMeasuredWidth() > room) {
            r.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            // (as in shortcutUnder: large text makes the name take two lines, and the button grows with it)
            b.setMinHeight(dp(56));
            b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            end.gravity = Gravity.END;
            shortcut.setLayoutParams(end);
        }
        if (focus) b.requestFocus();
        return r;
    }

    /** Goes on copying that game from the folder its unfinished copy came from, when Android still lets the app read it. */
    private void continueCopy(Games.Game g) {
        String saved = g != null ? Games.readTree(g.dir) : null;
        // An old copy without a mark has no folder saved with it; the last one chosen is all the app knows.
        if (saved == null && g != null && !Games.mark(g.dir).isFile()) saved = prefs().getString(PREF_TREE, "");
        if (saved != null && !saved.isEmpty()) {
            Uri uri = Uri.parse(saved);
            for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions()) {
                if (p.getUri().equals(uri) && p.isReadPermission()) { importFrom(uri); return; }
            }
        }
        pickFolder(PICK_FOLDER);
    }

    /** The shortcut under its game instead of beside it; the game takes the whole width and grows if its name needs two lines. */
    private void shortcutUnder(LinearLayout r) {
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, 0, 0, dp(12));      // (each shortcut reads as the one of the game above it)
        Button game = (Button) r.getChildAt(0);
        game.setMinHeight(dp(56));
        game.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams end = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        end.gravity = Gravity.END;
        r.getChildAt(1).setLayoutParams(end);
    }

    private AlertDialog.Builder dialog(CharSequence title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(title).setNegativeButton(R.string.btn_close, null);
    }

    private void chooseCopy() {
        List<String> games = new ArrayList<>();
        for (String g : Games.KNOWN) if (!SaveTransfer.copies(this, g).list().isEmpty()) games.add(g);
        if (games.isEmpty()) dialog(getString(R.string.btn_saves_back)).setMessage(R.string.copies_none).show();
        else if (games.size() == 1) chooseCopy(games.get(0));
        else dialog(getString(R.string.btn_saves_back)).setItems(games.toArray(new String[0]), (d, i) -> chooseCopy(games.get(i))).show();
    }

    private void chooseCopy(String game) {
        if (game.equals(GameActivity.running)) { dialog(game).setMessage(R.string.copies_open).show(); return; }
        List<File> copies = SaveTransfer.copies(this, game).list();
        String[] dates = new String[copies.size()];
        for (int i = 0; i < dates.length; i++) dates[i] = DateUtils.formatDateTime(this, SaveCopies.dateOf(copies.get(i)).getTime(),
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL);
        dialog(game).setItems(dates, (d, i) -> dialog(dates[i]).setMessage(getString(R.string.copies_ask, game))
                .setPositiveButton(R.string.btn_go_back, (d2, w) -> goBack(game, copies.get(i), dates[i]))
                .show().getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()).show();
    }

    private void goBack(String game, File copy, String date) {
        backBtn.setEnabled(false);
        Context app = getApplicationContext();
        new Thread(() -> {
            SaveCopies copies = SaveTransfer.copies(app, game);
            String msg;
            try {
                synchronized (SaveCopies.LOCK) {
                    if (game.equals(GameActivity.running)) msg = app.getString(R.string.copies_open);
                    else {
                        copies.goBack(copy);
                        msg = app.getString(R.string.copies_back, game, date);
                    }
                }
            } catch (Throwable t) { msg = copies.unfinished() ? app.getString(R.string.copies_stuck, game, t.getMessage()) : app.getString(R.string.copies_failed, t.getMessage()); }
            String m = msg;
            ui.post(() -> { backBtn.setEnabled(true); status.setText(m); });
        }, "ffpr-io").start();
    }

    private void refreshWalk() {
        walkValues = null;
        String[] vals = { "", "80", "60", "120" };
        int[] labels = { R.string.walk_as_game, R.string.walk_smooth_same, R.string.walk_smooth_75, R.string.walk_smooth_150 };
        String[] names = new String[labels.length];
        for (int i = 0; i < labels.length; i++) names[i] = getString(labels[i]);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        walkSpinner.setAdapter(ad);
        String cur = prefs().getString(PREF_WALK, "");
        int sel = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i].equals(cur)) sel = i;
        walkSpinner.setSelection(sel, false);
        walkValues = vals;
    }

    private void refreshDrivers() {
        VulkanDriverManager.Config cfg = VulkanDriverManager.load(this, PREFS);
        vkOptions = null;
        List<VulkanDriverManager.Option> opts = VulkanDriverManager.buildOptions(this, cfg);
        String[] labels = new String[opts.size()];
        int sel = 0;
        for (int i = 0; i < labels.length; i++) { labels[i] = opts.get(i).label; if (opts.get(i).mode.equals(cfg.mode)) sel = i; }
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        vkSpinner.setAdapter(ad);
        vkSpinner.setSelection(sel, false);
        vkOptions = opts;
    }

    /** Opens in Download: that is where a folder copied from a PC can go (Android does not let anybody pick the storage root). */
    private void pickFolder(int req) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")), req);
    }
    private void openDocument(int req) {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), req);
    }
    private void showAbout() {
        StringBuilder t = new StringBuilder(getString(R.string.about)).append("\n\n");
        try (java.io.InputStream in = getAssets().open("licenses.txt"); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            t.append(out.toString("UTF-8"));
        } catch (java.io.IOException e) { t.append(e.getMessage()); }
        new android.app.AlertDialog.Builder(this).setTitle(R.string.btn_about).setMessage(t).setPositiveButton(android.R.string.ok, null).show();
    }

    private void exportLog() {
        String name = "ffpr-log-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date()) + ".txt";
        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, name), EXPORT_LOG);
    }

    /** Device, driver and the end of the last game's runtime.log; the folder names in it are the app's own. */
    private String diagnosticLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("APK ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n");
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE).append('\n');
        String last = prefs().getString(PREF_LAST, "");
        Failure failure = Failure.last(this, last);
        if (failure != null) sb.append(failure.forLog(this));
        sb.append("Driver: ").append(VulkanDriverManager.describeActive(this, VulkanDriverManager.load(this, PREFS))).append('\n');
        sb.append("Game: ").append(last).append("\n");
        Games.Game gv = last.isEmpty() ? null : Games.find(this, last);
        sb.append("Game version: ").append(gv != null && gv.found != null ? gv.found : "unknown")
                .append(", Unity: ").append(gv != null && gv.unity != null ? gv.unity : "unknown").append("\n\n");
        try (RandomAccessFile f = new RandomAccessFile(new File(Games.userDir(this, last), "runtime.log"), "r")) {
            long from = Math.max(0, f.length() - (4L << 20));
            f.seek(from);
            byte[] b = new byte[(int) (f.length() - from)];
            f.readFully(b);
            sb.append(new String(b, StandardCharsets.UTF_8));
        } catch (Exception e) { sb.append("no runtime.log\n"); }
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new ProcessBuilder("logcat", "-d", "-t", "300", "-s", "ffpr:V", "AndroidRuntime:E", "DEBUG:V")
                .start().getInputStream(), StandardCharsets.UTF_8))) {
            sb.append("--- logcat ---\n");
            for (String l; (l = br.readLine()) != null; ) sb.append(l).append('\n');
        } catch (Exception ignored) { }
        return sb.toString();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        Uri uri = res == RESULT_OK && data != null ? data.getData() : null;
        if (uri == null) return;
        if (req == PICK_FOLDER) {
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) { }
            prefs().edit().putString(PREF_TREE, uri.toString()).apply();
            importFrom(uri);
            return;
        }
        Context app = getApplicationContext();
        new Thread(() -> {
            String msg;
            try {
                if (req == EXPORT_LOG) {
                    try (OutputStream os = app.getContentResolver().openOutputStream(uri)) { os.write(diagnosticLog().getBytes(StandardCharsets.UTF_8)); }
                    msg = getString(R.string.msg_log_exported);
                } else if (req == SAVES_IN) msg = new SaveTransfer(app).bring(uri);
                else if (req == SAVES_OUT) msg = new SaveTransfer(app).take(uri);
                else msg = getString(R.string.vk_status_imported, VulkanDriverManager.importFromUri(this, PREFS, uri));
            } catch (Throwable t) { msg = getString(R.string.err_failed, String.valueOf(t.getMessage())); }
            final String m = msg;
            ui.post(() -> {
                refreshDrivers();
                if (req == SAVES_IN || req == SAVES_OUT) status.setText(m);
                else Toast.makeText(app, m, Toast.LENGTH_LONG).show();
            });
        }, "ffpr-io").start();
    }

    private void importFrom(Uri tree) {
        startImport(tree, false);
    }

    /** Looks at the version before copying anything: an old copy is warned about, and only copied on the player's say-so. */
    private void startImport(Uri tree, boolean allowOld) {
        importBtn.setEnabled(false);
        bar.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        importer = new GameImporter(this, (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            status.setText(getString(R.string.status_copying, file, done / 1e9, total / 1e9, bps / 1e6));
        }));
        final GameImporter imp = importer;
        new Thread(() -> {
            GameVersions.Info v = allowOld ? null : imp.peek(tree);
            if (v != null && v.isOld(imp.gameName())) {
                final String gname = imp.gameName();
                ui.post(() -> {
                    importer = null;
                    bar.setVisibility(View.GONE);
                    importBtn.setEnabled(true);
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    if (isFinishing() || isDestroyed()) return;     // (left while it was being read: nowhere to ask)
                    oldNotice(GameVersions.oldMessage(this, v.game, v.needed(gname)), R.string.btn_add_anyway,
                            () -> startImport(tree, true));
                });
                return;
            }
            GameImporter.Result r = imp.importTree(tree, allowOld);
            ui.post(() -> {
                importer = null;
                bar.setVisibility(View.GONE);
                importBtn.setEnabled(true);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                refresh();
                status.setText(r.message);
            });
        }, "ffpr-import").start();
    }
}
