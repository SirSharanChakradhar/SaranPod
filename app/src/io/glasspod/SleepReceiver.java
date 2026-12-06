package io.glasspod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Sleep timer end: pause whatever is playing, even if Pod's screen is not showing. */
public class SleepReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        c.getSharedPreferences("pod", Context.MODE_PRIVATE).edit().putLong("sleepAt", 0).apply();
        final PendingResult r = goAsync();
        new Thread(() -> { Root.run("cmd media_session dispatch pause"); r.finish(); }).start();
    }
}
