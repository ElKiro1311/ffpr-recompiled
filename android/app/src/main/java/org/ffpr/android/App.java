package org.ffpr.android;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.IOException;

public class App extends Application {
    // WHY: RecompSaveDoor can start this process, and Android opens it before onCreate.
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        if (getPackageName().equals(getProcessName())) finishCopies(this);
    }

    static void finishCopies(Context c) {
        for (String g : Games.KNOWN) {
            try { SaveTransfer.copies(c, g).finish(); }
            catch (IOException | RuntimeException e) { Log.w("ffpr", "the way back to older saves of " + g + " is not finished", e); }
        }
    }
}
