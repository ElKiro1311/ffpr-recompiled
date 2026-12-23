package org.ffpr.android;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;

/** Ends the app with the game that is open and opens another one, or the list. It runs in a process of its own, to outlive the
 *  first. */
public class RestartActivity extends Activity {
    static final String EXTRA_PID = "pid";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pid = getIntent().getIntExtra(EXTRA_PID, 0);
        if (pid > 0) Process.killProcess(pid);
        String game = getIntent().getStringExtra(Launcher.EXTRA_PLAY);
        startActivity(game != null ? PlayActivity.intent(this, game)
                : new Intent(this, Launcher.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
        Runtime.getRuntime().exit(0);
    }
}
