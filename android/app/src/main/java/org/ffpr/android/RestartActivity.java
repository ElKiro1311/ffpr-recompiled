package org.ffpr.android;

import android.app.Activity;
import android.os.Bundle;
import android.os.Process;

/** Ends the app with the game that is open and opens another one. It runs in a process of its own, to outlive the first. */
public class RestartActivity extends Activity {
    static final String EXTRA_PID = "pid";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pid = getIntent().getIntExtra(EXTRA_PID, 0);
        if (pid > 0) Process.killProcess(pid);
        startActivity(PlayActivity.intent(this, getIntent().getStringExtra(Launcher.EXTRA_PLAY)));
        finish();
        Runtime.getRuntime().exit(0);
    }
}
