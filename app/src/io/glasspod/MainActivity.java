package io.glasspod;

import android.app.Activity;
import android.content.*;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Bundle;
import android.view.*;

public class MainActivity extends Activity {
    private PodView pod;

    private final BroadcastReceiver battery = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
            // the Brick reports "discharging" even on USB power, so trust "plugged" too
            boolean plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            if (pod != null && l >= 0) { pod.notCharging = plugged && !ch; pod.setBattery(l * 100 / s, plugged || ch); }
        }
    };

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        long offAt = 0;
        @Override public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) { offAt = android.os.SystemClock.elapsedRealtime(); return; }
            // only a real sleep locks: chargers and brief blinks also send SCREEN_ON
            if (pod != null && offAt > 0 && android.os.SystemClock.elapsedRealtime() - offAt > 5000) pod.lock();
            offAt = 0;
        }
    };

    /**
     * The Brick's slide switch: trimui_inputd passes it on as SW_TABLET_MODE on its virtual
     * "Xbox Wireless Controller" (1 = slid to lock, 0 = back). Android ignores that switch, so
     * SaranPod reads it as root: lock turns the screen off and locks, unlock wakes straight back.
     */
    /** One root shell kept open, so a command runs at once instead of starting su each time. */
    private static Process rootSh; private static java.io.OutputStream rootIn;
    static synchronized void rootCmd(String cmd) {
        try {
            if (rootSh == null || !rootSh.isAlive()) { rootSh = new ProcessBuilder("su").redirectErrorStream(true).start(); rootIn = rootSh.getOutputStream(); }
            rootIn.write((cmd + "\n").getBytes()); rootIn.flush();
        } catch (Throwable t) { rootSh = null; Root.run(cmd, false); }
    }

    private static Thread switchThread;
    private static android.os.PowerManager.WakeLock switchHold, screenWake;
    private void watchSwitch() {
        if (switchThread != null) return;
        switchHold = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SaranPod:switch");
        switchHold.setReferenceCounted(false);
        @SuppressWarnings("deprecation") int wakeFlags = android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP;
        screenWake = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(wakeFlags, "SaranPod:wake");
        screenWake.setReferenceCounted(false);
        switchThread = new Thread(() -> {
            while (true) {
                try {
                    String dev = null, name = null;
                    for (String line : new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/proc/bus/input/devices"))).split("\n")) {
                        if (line.startsWith("N: Name=")) name = line;
                        else if (line.startsWith("H: Handlers=") && name != null && name.contains("Xbox Wireless Controller")) {
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("event\\d+").matcher(line);
                            if (m.find()) dev = "/dev/input/" + m.group();
                        }
                    }
                    if (dev != null) {
                        Process p = new ProcessBuilder("su", "-c", "exec getevent -l " + dev).redirectErrorStream(true).start();
                        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                        for (String line; (line = in.readLine()) != null; ) {
                            if (!line.contains("SW_TABLET_MODE")) continue;
                            final boolean locked = line.trim().endsWith("00000001");
                            android.util.Log.i("PodSwitch", locked ? "switch: lock" : "switch: unlock");
                            // keep the CPU awake while switch-locked so sliding back can still wake it (deep sleep
                            // freezes trimui_inputd); capped at an hour so a forgotten Brick still sleeps
                            if (locked) rootCmd("cmd input keyevent SLEEP");   // first, before anything else
                            if (!locked) screenWake.acquire(3000);   // turn the screen on right away (an `input` command takes seconds)
                            if (locked) switchHold.acquire(60 * 60 * 1000L); else if (switchHold.isHeld()) switchHold.release();
                            runOnUiThread(() -> { if (pod != null) { if (locked) pod.switchLock(); else pod.switchUnlock(); } });

                        }
                    }
                } catch (Throwable t) { android.util.Log.w("PodSwitch", "switch watcher error", t); }
                try { Thread.sleep(10000); } catch (InterruptedException e) { return; }   // device came back (e.g. after a controller restart)
            }
        }, "switch");
        switchThread.setDaemon(true);
        switchThread.start();
        new Thread(() -> rootCmd("true"), "root-warm").start();   // open the root shell ahead of time
    }

    @Override protected void onDestroy() { try { unregisterReceiver(screenOn); } catch (Exception ignored) {} super.onDestroy(); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Gfx.REG == null) {
            // SF Pro if you dropped it into app/assets/fonts (see README), otherwise the system font
            Gfx.REG = font("regular.otf", "sans-serif", Typeface.NORMAL);
            Gfx.MED = font("medium.otf", "sans-serif-medium", Typeface.NORMAL);
            Gfx.SEMI = font("semibold.otf", "sans-serif-medium", Typeface.NORMAL);
            Gfx.BOLD = font("bold.otf", "sans-serif", Typeface.BOLD);
            Gfx.ROUND = font("rounded.otf", "sans-serif", Typeface.BOLD);
            try { PodView.SCRIPT = Typeface.createFromFile("/system/fonts/DancingScript-Regular.ttf"); } catch (Throwable ignored) {}
        }
        pod = new PodView(this);
        setContentView(pod);
        IntentFilter sf = new IntentFilter(Intent.ACTION_SCREEN_ON); sf.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screenOn, sf);
        watchSwitch();
        immersive();
    }

    private Typeface font(String file, String family, int style) {
        try { return Typeface.createFromAsset(getAssets(), "fonts/" + file); }
        catch (Exception e) { return Typeface.create(family, style); }
    }

    private void immersive() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }

    @Override protected void onResume() {
        super.onResume();
        registerReceiver(battery, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        pod.resume();
    }

    @Override protected void onPause() {
        super.onPause();
        try { unregisterReceiver(battery); } catch (Exception ignored) {}
        pod.pause();
    }

    /** HOME pressed while we are the launcher: go back to the main menu. */
    /** HOME press -> Home. "am start ... --es screen now" opens Now Playing (handy for testing from adb). */
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.hasExtra("style")) pod.npStyle = Math.max(0, Math.min(4, i.getIntExtra("style", 0)));   // preview only, not saved
        if (i.getStringExtra("play") != null) pod.lib.playId(i.getStringExtra("play"));   // test helper
        String scr = i.getStringExtra("screen");
        if ("now".equals(scr)) { pod.helloAt = 0; pod.go(PodView.NOW); }
        else if ("music".equals(scr)) { pod.helloAt = 0; pod.openLibrary(); }
        else if ("lock".equals(scr)) { pod.helloAt = 0; pod.switchLock(); }   // preview the lock screen
        else if ("apps".equals(scr)) { pod.helloAt = 0; pod.go(PodView.APPS); }
        else if ("cc".equals(scr)) { pod.helloAt = 0; pod.go(PodView.CC); }
        else if ("set".equals(scr)) { pod.helloAt = 0; pod.go(PodView.SET); }
        else if ("wid".equals(scr)) { pod.helloAt = 0; pod.go(PodView.WID); }
        else pod.goHome();
    }

    @Override public void onBackPressed() { pod.back(); }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && pod.key(e.getKeyCode(), e)) return true;
        if (e.getAction() == KeyEvent.ACTION_UP && pod.consumes(e.getKeyCode())) return true;
        return super.dispatchKeyEvent(e);
    }
}
