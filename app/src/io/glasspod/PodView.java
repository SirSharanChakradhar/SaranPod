package io.glasspod;

import android.bluetooth.BluetoothAdapter;
import android.content.*;
import android.content.pm.*;
import android.content.res.Resources;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.*;
import android.net.*;
import android.net.wifi.WifiManager;
import android.os.*;
import android.provider.Settings;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.*;

/**
 * The whole Pod UI, drawn on one canvas in 1024x768 design units (the Brick's screen).
 * Screens: HOME (glass menu over the album art), NOW (now playing), APPS (stacked card carousel),
 * CC (control centre of glass widget tiles). Driven only by D-pad and buttons.
 */
public class PodView extends View {
    static final float DW = 1024, DH = 768;
    static final int HOME = 0, NOW = 1, APPS = 2, CC = 3, LOCK = 4, SET = 5, WID = 6, LIB = 7;
    final Lib lib = new Lib(this);   // iPod-style music library (browses Symfonium)

    void toastMsg(String s) { toast = s; toastUntil = SystemClock.uptimeMillis() + 1800; invalidate(); }

    void openLibrary() { lib.open(); go(LIB); }
    boolean backToLib;   // Now Playing opened from the library: B returns to the list you were in
    static final String MUSIC_PKG = "app.symfonik.music.player";

    final Context ctx;
    final SharedPreferences prefs;
    final Handler ui = new Handler(Looper.getMainLooper());
    final AudioManager audio;
    final RectF screen = new RectF(0, 0, DW, DH);

    int screenId = LOCK, prevScreen = HOME;
    long helloAt = SystemClock.uptimeMillis();   // "hello" greeting plays on a cold start
    static Typeface SCRIPT;
    static final String[] HELLO = {"hello", "నమస్కారం", "வணக்கம்", "नमस्ते", "bonjour", "hola", "hello"};
    float trans = 1f;           // 0..1 screen-enter animation
    long lastFrame;

    // Home menu
    final String[] menuId = {"now", "music", "apps", "cc", "settings"};
    final String[] menuLabel = {"Now Playing", "Music", "Apps", "Control Centre", "Settings"};
    int menuSel = 0; float menuAnim = 0;

    // Media
    MediaSessionManager msm;
    MediaController mc;
    MediaMetadata meta;
    PlaybackState pstate;
    Bitmap art, artBlur, wall, wallBlur;
    float artLuma = 0.6f, artScale = 1f, wallLuma = 0.8f;
    int artTint = 0xff6a7fa8;
    String artKey = "";

    // Apps
    final List<App> apps = new ArrayList<>();
    int appSel = 0; float appAnim = 0;

    // Control centre
    final List<Tile> tiles = new ArrayList<>();
    int ccSel = 0;
    boolean wifiOn, btOn; String netLabel = "", ipLabel = "";
    int sleepMin = 0; long sleepAt = 0;
    int theme; // 0 auto, 1 light, 2 dark
    int npStyle, hintMode; boolean helloOn, lockOn;   // SaranPod settings
    int setSel = 0;

    // Status
    int battery = -1; boolean charging, notCharging;   // notCharging: plugged in but the charger is too weak
    long volumeHudUntil = 0;

    static class App { String label, pkg; ComponentName cn; Bitmap icon; int tint; }

    // Dock (iOS 27 style): favourite apps, reachable by pressing down past the last menu item
    static final String[] DOCK = {MUSIC_PKG, "org.akanework.gramophone", "com.android.documentsui", "com.gammaos.browser", "com.android.tv.settings"};
    int dockSel = 0;
    long hintAt = 0;
    static class Tile { String id; RectF r; Tile(String id, float l, float t, float rr, float b) { this.id = id; r = new RectF(l, t, rr, b); } Tile(String id, RectF r) { this.id = id; this.r = r; } }

    public PodView(Context c) {
        super(c);
        ctx = c;
        prefs = c.getSharedPreferences("pod", Context.MODE_PRIVATE);
        theme = prefs.getInt("theme", 0);
        npStyle = prefs.getInt("npStyle", 0); hintMode = prefs.getInt("hints", 0);
        if (!prefs.getBoolean("np27", false)) { npStyle = 4; prefs.edit().putInt("npStyle", 4).putBoolean("np27", true).apply(); }   // new iOS 27 look, once
        helloOn = prefs.getBoolean("hello", true); lockOn = prefs.getBoolean("lock", true);
        podName = prefs.getString("name", "SaranPod");
        glassLevel = Math.max(0, Math.min(GLASS.length - 1, prefs.getInt("glass", 2))); Gfx.TINT = GLASS_TINT[glassLevel];
        lockClock = prefs.getInt("lockClock", 0);
        COLS = prefs.getInt("cols", 5); PER = COLS * ROWS;
        iconPack = prefs.getString("iconPack", DEFAULT_PACK);
        if (!helloOn) helloAt = 0;
        audio = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        setFocusable(true); setFocusableInTouchMode(true);
        makeWallpaper();
        buildTiles();
        new Thread(() -> { final List<App> l = readApps(); ui.post(() -> { apps.clear(); apps.addAll(l); invalidate(); }); }).start();
    }

    // ------------------------------------------------------------------ lifecycle

    final BroadcastReceiver volRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { invalidate(); }
    };

    void resume() {
        try { ctx.registerReceiver(volRx, new IntentFilter("android.media.VOLUME_CHANGED_ACTION")); } catch (Exception ignored) {}
        try { audio.registerAudioDeviceCallback(routeCb, ui); } catch (Exception ignored) {}
        updateRoute();
        sleepAt = prefs.getLong("sleepAt", 0); sleepMin = sleepAt > System.currentTimeMillis() ? prefs.getInt("sleepMin", 0) : 0;
        if (sleepMin == 0) sleepAt = 0;
        connectMedia();
        refreshToggles();
        hintAt = SystemClock.uptimeMillis();
        ui.removeCallbacks(tick); ui.post(tick);
        requestFocus();
        invalidate();
    }

    void pause() { lib.disconnect(); ui.removeCallbacks(tick); try { ctx.unregisterReceiver(volRx); } catch (Exception ignored) {} try { audio.unregisterAudioDeviceCallback(routeCb); } catch (Exception ignored) {} }

    final Runnable tick = new Runnable() {
        @Override public void run() {
            if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) { sleepAt = 0; sleepMin = 0; }
            Date d = new Date(); timeStr = timeFmt.format(d); dateStr = dateFmt.format(d);
            if (++tickN % 30 == 0) refreshToggles();
            invalidate();
            ui.postDelayed(this, 1000);
        }
    };

    int tickN = 0;

    void setBattery(int l, boolean ch) { battery = l; charging = ch; invalidate(); }

    // ------------------------------------------------------------------ media

    final MediaController.Callback cb = new MediaController.Callback() {
        @Override public void onMetadataChanged(MediaMetadata m) { applyMeta(m); }
        @Override public void onPlaybackStateChanged(PlaybackState s) { pstate = s; invalidate(); }
        @Override public void onSessionDestroyed() { setController(null); connectMedia(); }
    };

    final MediaSessionManager.OnActiveSessionsChangedListener sessions = list -> pickController(list);

    void connectMedia() {
        try {
            if (msm == null) {
                msm = (MediaSessionManager) ctx.getSystemService(Context.MEDIA_SESSION_SERVICE);
                msm.addOnActiveSessionsChangedListener(sessions, new ComponentName(ctx, MediaListener.class), ui);
            }
            pickController(msm.getActiveSessions(new ComponentName(ctx, MediaListener.class)));
        } catch (SecurityException e) {
            msm = null; // notification access not granted yet
        }
    }

    final java.util.HashMap<String, String> labels = new java.util.HashMap<>();
    /** Friendly name of whichever app owns the current media session (Symfonium, Gramophone, VLC...). */
    String playerName() {
        if (mc == null) return "";
        String pkg = mc.getPackageName(), l = labels.get(pkg);
        if (l == null) {
            try { PackageManager pm = ctx.getPackageManager(); l = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString(); }
            catch (Exception e) { l = pkg; }
            labels.put(pkg, l);
        }
        return l;
    }

    void pickController(List<MediaController> list) {
        MediaController best = null;
        if (list != null) for (MediaController m : list) {
            PlaybackState s = m.getPlaybackState();
            if (best == null) best = m;
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { best = m; break; }
            if (MUSIC_PKG.equals(m.getPackageName()) && (best.getPlaybackState() == null
                    || best.getPlaybackState().getState() != PlaybackState.STATE_PLAYING)) best = m;
        }
        if (best != null && mc != null && best.getSessionToken().equals(mc.getSessionToken())) return;
        setController(best);
    }

    void setController(MediaController m) {
        if (mc != null) mc.unregisterCallback(cb);
        mc = m;
        if (mc != null) {
            mc.registerCallback(cb, ui);
            PlaybackState ps = mc.getPlaybackState();
            if (ps != null) pstate = ps;
            applyMeta(mc.getMetadata());
        } else applyMeta(null);
        invalidate();
    }

    // While a song changes, the player often sends empty song details for a moment (or its session blinks
    // off and on). Keep showing the last song for a few seconds instead of flashing "Not Playing".
    static final long META_HOLD = 4000, ART_HOLD = 2500;
    MediaMetadata pendingMeta;

    static boolean hasTitle(MediaMetadata m) {
        if (m == null) return false;
        CharSequence t = m.getText(MediaMetadata.METADATA_KEY_TITLE);
        return t != null && t.length() > 0;
    }

    void applyMeta(MediaMetadata m) {
        ui.removeCallbacks(dropMeta);
        if (hasTitle(m) || !hasTitle(meta)) { meta = m; if (mc == null && m == null) pstate = null; updateArt(); invalidate(); return; }
        pendingMeta = m;
        ui.postDelayed(dropMeta, META_HOLD);
    }

    final Runnable dropMeta = () -> {
        meta = mc != null ? mc.getMetadata() : pendingMeta;
        if (mc == null) pstate = null;
        updateArt(); invalidate();
    };

    final Runnable dropArt = () -> {
        if (artBitmap(meta) != null) return;
        art = null; artBlur = null; artLuma = wallLuma; artTint = Gfx.avg(wallBlur); artKey = "";
        invalidate();
    };

    static Bitmap artBitmap(MediaMetadata m) {
        if (m == null) return null;
        Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        return b;
    }

    boolean playing() {
        if (pstate == null) return false;
        switch (pstate.getState()) {   // loading or skipping to the next song still counts as playing
            case PlaybackState.STATE_PLAYING: case PlaybackState.STATE_BUFFERING: case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT: case PlaybackState.STATE_SKIPPING_TO_PREVIOUS: case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return true;
            default: return false;
        }
    }

    String metaStr(String k) {
        if (meta == null) return null;
        CharSequence s = meta.getText(k);
        return s == null ? null : s.toString();
    }

    void updateArt() {
        Bitmap b = artBitmap(meta);
        if (b == null && art != null && hasTitle(meta)) {   // the new cover usually follows a moment later
            if (!"".equals(artKey)) { artKey = ""; ui.removeCallbacks(dropArt); ui.postDelayed(dropArt, ART_HOLD); }
            return;
        }
        ui.removeCallbacks(dropArt);
        if (b == null && art != null) { artKey = null; }   // really gone: clear below
        String key = b == null ? "" : b.getWidth() + "x" + b.getHeight() + ":" + b.getGenerationId() + metaStr(MediaMetadata.METADATA_KEY_ALBUM);
        if (key.equals(artKey)) return;
        artKey = key;
        if (b == null) { art = null; artBlur = null; artLuma = wallLuma; artTint = Gfx.avg(wallBlur); return; }
        try {
            int max = 720;
            float s = Math.min(1f, (float) max / Math.max(b.getWidth(), b.getHeight()));
            Bitmap src = b.getConfig() == Bitmap.Config.HARDWARE ? b.copy(Bitmap.Config.ARGB_8888, false) : b;
            art = s < 1f ? Bitmap.createScaledBitmap(src, Math.round(src.getWidth() * s), Math.round(src.getHeight() * s), true) : src;
            artBlur = Gfx.blur(art, 3);
            artLuma = Gfx.luma(artBlur);
            artTint = Gfx.avg(artBlur);
        } catch (Throwable t) { art = null; artBlur = null; }
    }

    Bitmap bg() { return art != null ? art : wall; }

    /**
     * Full-screen album art without cropping: the whole cover, fitted to the screen height, over a blurred
     * copy of itself. align 0 = left, 0.5 = centre, 1 = right. Wallpapers still fill the screen.
     */
    void artBackdrop(Canvas c, float align) {
        if (art == null) { Gfx.cover(c, wall, screen, bmp); return; }
        bmp.setAlpha(255);
        c.drawBitmap(bgBlur(), null, screen, bmp);
        float sc = Math.min(DW / art.getWidth(), DH / art.getHeight());
        float w = art.getWidth() * sc, h = art.getHeight() * sc, x = (DW - w) * align, y = (DH - h) / 2;
        c.drawBitmap(art, null, new RectF(x, y, x + w, y + h), bmp);
        // soften the edges into the blur
        if (x > 1) c.drawRect(x - 1, 0, x + 60, DH, edgeL(x));
        if (x + w < DW - 1) c.drawRect(x + w - 60, 0, x + w + 1, DH, edgeR(x + w));
    }
    Paint edgeL(float x) { Paint p = new Paint(); p.setShader(new LinearGradient(x, 0, x + 60, 0, 0x66000000, 0x00000000, Shader.TileMode.CLAMP)); return p; }
    Paint edgeR(float x) { Paint p = new Paint(); p.setShader(new LinearGradient(x - 60, 0, x, 0, 0x00000000, 0x66000000, Shader.TileMode.CLAMP)); return p; }
    Bitmap bgBlur() { return artBlur != null ? artBlur : wallBlur; }

    /** Light or dark glass. Auto follows the picture behind it. */
    boolean dark() {
        if (theme == 1) return false;
        if (theme == 2) return true;
        return (art != null ? artLuma : wallLuma) < 0.5f;
    }

    // ------------------------------------------------------------------ wallpaper (no music)

    /** Built-in wallpapers, then any picture in WALL_DIR. Saved as the pref "wall" (built-in index or file name). */
    static final String WALL_DIR = "/sdcard/Pictures/SaranPod";
    static final String[] BUILTIN = {"Pastel", "Midnight", "Sunset", "Aqua"};
    static final int[][][] BLOBS = {
        {{20, 20, 70, 0xff7fb2ff}, {110, 15, 60, 0xffc9b8ff}, {100, 90, 70, 0xffffc2d9}, {25, 90, 60, 0xffa5e3ff}, {64, 50, 40, 0xfff4f7ff}},
        {{20, 20, 70, 0xff2a2f7a}, {110, 20, 60, 0xff5b2a86}, {100, 90, 70, 0xff0f4c75}, {25, 90, 60, 0xff1b1b3a}, {70, 55, 35, 0xff3a6ea5}},
        {{20, 20, 70, 0xffff9a5a}, {110, 15, 60, 0xffff5e7e}, {100, 90, 70, 0xff8a4fff}, {25, 90, 60, 0xffffc66b}, {64, 50, 40, 0xffff7aa2}},
        {{20, 20, 70, 0xff3dd6c6}, {110, 15, 60, 0xff4aa8ff}, {100, 90, 70, 0xff7cf2b0}, {25, 90, 60, 0xff1e90a8}, {64, 50, 40, 0xffbff6ff}}};
    static final int[] BASE = {0xffdfe8f7, 0xff101226, 0xffffb38a, 0xff9fe3ea};

    List<String> wallChoices() {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < BUILTIN.length; i++) l.add("builtin:" + i);
        java.io.File[] fs = new java.io.File(WALL_DIR).listFiles();
        if (fs != null) {
            Arrays.sort(fs);
            for (java.io.File f : fs) if (f.getName().toLowerCase(Locale.US).matches(".*\\.(jpe?g|png|webp|heic)")) l.add(f.getName());
        }
        return l;
    }

    String wallName() {
        String w = prefs.getString("wall", "builtin:0");
        if (w.startsWith("builtin:")) return BUILTIN[Math.min(BUILTIN.length - 1, Integer.parseInt(w.substring(8)))];
        String n = w.replaceFirst("\\.[^.]+$", "");
        return n.length() > 18 ? n.substring(0, 17) + "…" : n;
    }

    void stepWallpaper(int d) {
        List<String> l = wallChoices();
        int i = l.indexOf(prefs.getString("wall", "builtin:0"));
        String next = l.get(((i < 0 ? 0 : i) + d + l.size()) % l.size());
        prefs.edit().putString("wall", next).apply();
        if (l.size() <= BUILTIN.length) { toast = "Put pictures in Pictures/SaranPod"; toastUntil = SystemClock.uptimeMillis() + 2200; }
        new Thread(() -> { final Bitmap[] r = loadWallpaper(next); ui.post(() -> { setWall(r); invalidate(); }); }).start();
    }

    void setWall(Bitmap[] r) {
        if (r == null) return;
        wall = r[0]; wallBlur = r[1]; wallLuma = Gfx.luma(wallBlur);
        if (art == null) { artLuma = wallLuma; artTint = Gfx.avg(wallBlur); }
    }

    /** {wallpaper, blurred}. Pictures are centre-cropped to the screen. */
    Bitmap[] loadWallpaper(String w) {
        try {
            if (!w.startsWith("builtin:")) {
                String path = WALL_DIR + "/" + w;
                BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, o);
                if (o.outWidth > 0) {
                    int ss = 1; while (o.outWidth / (ss * 2) >= DW && o.outHeight / (ss * 2) >= DH) ss *= 2;
                    o = new BitmapFactory.Options(); o.inSampleSize = ss;
                    Bitmap src = BitmapFactory.decodeFile(path, o);
                    if (src != null) {
                        Bitmap b = Bitmap.createBitmap((int) DW, (int) DH, Bitmap.Config.ARGB_8888);
                        Gfx.cover(new Canvas(b), src, screen, new Paint(Paint.FILTER_BITMAP_FLAG));
                        src.recycle();
                        return new Bitmap[]{b, Gfx.blur(b, 3)};
                    }
                }
                w = "builtin:0";
            }
            int k = Math.min(BUILTIN.length - 1, Integer.parseInt(w.substring(8)));
            return gradientWall(k);
        } catch (Throwable t) { return gradientWall(0); }
    }

    void makeWallpaper() {
        Bitmap[] r = loadWallpaper(prefs.getString("wall", "builtin:0"));
        setWall(r);
    }

    Bitmap[] gradientWall(int k) {
        int w = 128, h = 96;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(BASE[k]);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int[] o : BLOBS[k]) {
            p.setShader(new RadialGradient(o[0], o[1], o[2], o[3], o[3] & 0x00ffffff, Shader.TileMode.CLAMP));
            c.drawCircle(o[0], o[1], o[2], p);
        }
        Bitmap wl = Bitmap.createScaledBitmap(Gfx.blur(b, 1), 256, 192, true);
        return new Bitmap[]{wl, Gfx.blur(wl, 3)};
    }

    // ------------------------------------------------------------------ apps

    void loadApps() { apps.clear(); apps.addAll(readApps()); }

    static final String DEFAULT_PACK = "com.froxot.cuscon.foss";
    String iconPack = DEFAULT_PACK;   // "" = the apps' own icons

    /** Installed icon packs (the ADW / Nova theme intents that nearly every pack declares). */
    List<String> iconPacks() {
        LinkedHashSet<String> l = new LinkedHashSet<>(); l.add("");
        PackageManager pm = ctx.getPackageManager();
        for (String a : new String[]{"org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme", "com.teslacoilsw.launcher.THEME"})
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(a), 0)) l.add(r.activityInfo.packageName);
        try { pm.getPackageInfo(DEFAULT_PACK, 0); l.add(DEFAULT_PACK); } catch (Exception ignored) {}
        return new ArrayList<>(l);
    }

    String packName() {
        if (iconPack.isEmpty()) return "App icons";
        try { PackageManager pm = ctx.getPackageManager(); return pm.getApplicationLabel(pm.getApplicationInfo(iconPack, 0)).toString(); }
        catch (Exception e) { return "App icons"; }
    }

    void stepIconPack(int d) {
        List<String> l = iconPacks();
        int i = l.indexOf(iconPack);
        iconPack = l.get(((i < 0 ? 0 : i) + d + l.size()) % l.size());
        prefs.edit().putString("iconPack", iconPack).apply();
        iconMap = null; iconRes = null;
        if (l.size() == 1) { toast = "No icon packs installed"; toastUntil = SystemClock.uptimeMillis() + 1800; }
        new Thread(() -> { final List<App> nl = readApps(); ui.post(() -> { apps.clear(); apps.addAll(nl); invalidate(); }); }).start();
    }

    /** Cuscon icon pack: appfilter.xml maps ComponentInfo{pkg/cls} to a drawable name. */
    Map<String, Integer> iconMap = null; Resources iconRes = null;

    void loadIconPack() {
        iconMap = new HashMap<>();
        final String ICON_PACK = iconPack;
        if (ICON_PACK.isEmpty()) { iconRes = null; return; }
        try {
            Context pc = ctx.createPackageContext(ICON_PACK, 0);
            iconRes = pc.getResources();
            org.xmlpull.v1.XmlPullParser x;
            int xmlId = iconRes.getIdentifier("appfilter", "xml", ICON_PACK);
            if (xmlId != 0) x = iconRes.getXml(xmlId);
            else {
                x = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser();
                x.setInput(pc.getAssets().open("appfilter.xml"), "UTF-8");
            }
            for (int e = x.getEventType(); e != org.xmlpull.v1.XmlPullParser.END_DOCUMENT; e = x.next()) {
                if (e != org.xmlpull.v1.XmlPullParser.START_TAG || !"item".equals(x.getName())) continue;
                String comp = x.getAttributeValue(null, "component"), dr = x.getAttributeValue(null, "drawable");
                if (comp == null || dr == null || !comp.startsWith("ComponentInfo{")) continue;
                String key = comp.substring(14, comp.length() - 1);
                int id = iconRes.getIdentifier(dr, "drawable", ICON_PACK);
                if (id != 0) { iconMap.put(key, id); iconMap.putIfAbsent(key.split("/")[0], id); }
            }
        } catch (Throwable t) { iconRes = null; }
    }

    Bitmap packIcon(String pkg, String cls) {
        if (iconRes == null || iconMap == null) return null;
        Integer id = iconMap.get(pkg + "/" + cls);
        if (id == null) id = iconMap.get(pkg);
        if (id == null) return null;
        try { Bitmap b = drawableToBitmap(iconRes.getDrawable(id, null), 128); return b.isMutable() ? b : b.copy(Bitmap.Config.ARGB_8888, true); } catch (Throwable t) { return null; }
    }

    List<App> readApps() {
        List<App> apps = new ArrayList<>();
        PackageManager pm = ctx.getPackageManager();
        if (iconMap == null) loadIconPack();
        Map<String, App> seen = new LinkedHashMap<>();
        for (String cat : new String[]{Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER}) {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(cat);
            for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
                String pkg = r.activityInfo.packageName;
                if (seen.containsKey(pkg) || pkg.equals(ctx.getPackageName()) || HIDE.contains(pkg)) continue;
                App a = new App();
                a.pkg = pkg; a.cn = new ComponentName(pkg, r.activityInfo.name);
                a.label = String.valueOf(r.loadLabel(pm));
                try { a.icon = cachedIcon(pm, pkg, r); a.tint = tintOf(r.loadIcon(pm)); } catch (Throwable t) { a.icon = null; }
                seen.put(pkg, a);
            }
        }
        apps.addAll(seen.values());
        Collections.sort(apps, (x, y) -> {
            int px = PIN.indexOf(x.pkg), py = PIN.indexOf(y.pkg);
            if (px >= 0 || py >= 0) return (px < 0 ? 99 : px) - (py < 0 ? 99 : py);
            return x.label.compareToIgnoreCase(y.label);
        });
        return apps;
    }

    static final List<String> PIN = Arrays.asList(MUSIC_PKG, "org.akanework.gramophone", "com.android.tv.settings");
    static final Set<String> HIDE = new HashSet<>(Arrays.asList("com.leanbitlab.ltvL", "com.froxot.cuscon.foss",
            "org.lineageos.setupwizard", "com.android.tv.provision", "com.google.android.tvlauncher",
            "com.example.sampleleanbacklauncher", "com.android.settings"));

    /** Icon on a transparent background (for glass tiles), cached as PNG so restarts are quick. */
    Bitmap cachedIcon(PackageManager pm, String pkg, ResolveInfo r) {
        long ver = 0, packVer = 0;
        try { ver = pm.getPackageInfo(pkg, 0).lastUpdateTime; } catch (Throwable ignored) {}
        String pack = iconPack;
        try { if (!pack.isEmpty()) packVer = pm.getPackageInfo(pack, 0).lastUpdateTime; } catch (Throwable ignored) {}
        java.io.File dir = new java.io.File(ctx.getFilesDir(), "icons3"); dir.mkdirs();
        java.io.File f = new java.io.File(dir, pkg + "_" + ver + "_" + (pack.isEmpty() ? "none" : pack) + "_" + packVer + ".png");
        if (f.exists()) { Bitmap b = BitmapFactory.decodeFile(f.getPath()); if (b != null) return b; }
        Bitmap b = packIcon(pkg, r.activityInfo.name);
        if (b != null) keyWhite(b);                       // Cuscon pngs: drop a white square if they have one
        else {
            Drawable d = r.loadIcon(pm);
            b = glyphOf(d);
            if (!(d instanceof android.graphics.drawable.AdaptiveIconDrawable)) keyWhite(b);
        }
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); } catch (Throwable ignored) {}
        return b;
    }

    /** Adaptive icons: only the foreground layer (the glass tile replaces their background). */
    static Bitmap glyphOf(Drawable d) {
        int S = 128;
        Bitmap b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        if (d instanceof android.graphics.drawable.AdaptiveIconDrawable && ((android.graphics.drawable.AdaptiveIconDrawable) d).getForeground() != null) {
            Drawable fg = ((android.graphics.drawable.AdaptiveIconDrawable) d).getForeground();
            fg.setBounds(-S / 4, -S / 4, S + S / 4, S + S / 4);
            fg.draw(c);
        } else { d.setBounds(0, 0, S, S); d.draw(c); }
        return b;
    }

    /** Makes a near-white background transparent (flood fill from the edges), so icons sit on glass. */
    static void keyWhite(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h]; b.getPixels(px, 0, w, 0, 0, w, h);
        boolean[] seen = new boolean[w * h];
        java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
        for (int x = 0; x < w; x++) { q.add(x); q.add((h - 1) * w + x); }
        for (int y = 0; y < h; y++) { q.add(y * w); q.add(y * w + w - 1); }
        int changed = 0;
        while (!q.isEmpty()) {
            int i = q.poll();
            if (seen[i]) continue; seen[i] = true;
            int p = px[i], a = p >>> 24, r = (p >> 16) & 255, g = (p >> 8) & 255, bl = p & 255;
            boolean white = a > 0 && r > 228 && g > 228 && bl > 228;
            if (!white && a > 8) continue;
            if (white) { px[i] = 0; changed++; }
            int x = i % w, y = i / w;
            if (x > 0) q.add(i - 1); if (x < w - 1) q.add(i + 1); if (y > 0) q.add(i - w); if (y < h - 1) q.add(i + w);
        }
        if (changed > 0) {
            if (!b.isMutable()) return;
            b.setPixels(px, 0, w, 0, 0, w, h);
        }
    }

    /** Colour for the glass tile: the adaptive icon's background colour (iOS 27 tinted glass). */
    static int tintOf(Drawable d) {
        try {
            if (d instanceof android.graphics.drawable.AdaptiveIconDrawable) {
                Drawable bg = ((android.graphics.drawable.AdaptiveIconDrawable) d).getBackground();
                if (bg != null) { Bitmap b = drawableToBitmap(bg, 16); return Gfx.avg(b); }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    App appFor(String pkg) { for (App a : apps) if (a.pkg.equals(pkg)) return a; return null; }

    /** An iOS 27-style glass app tile with the app's glyph on it. */
    void appTile(Canvas c, App a, RectF r, boolean dark, float alpha, boolean focus) {
        if (focus) Gfx.glow(c, r.centerX(), r.centerY(), r.width() * 0.95f, 0.9f);
        Gfx.glass(c, r, r.width() * 0.27f, bgBlur(), screen, dark, alpha);
        if (a != null && a.tint != 0) Gfx.pill(c, r, r.width() * 0.27f, (((int) (150 * alpha)) << 24) | (a.tint & 0xffffff));
        if (a != null && a.icon != null) {
            float in = r.width() * 0.13f;
            iconDst.set(r.left + in, r.top + in, r.right - in, r.bottom - in);
            bmp.setAlpha((int) (255 * alpha));
            c.drawBitmap(a.icon, null, iconDst, bmp);
            bmp.setAlpha(255);
        }
    }

    final RectF iconDst = new RectF();

    static Bitmap drawableToBitmap(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        return b;
    }

    void launch(String pkg) {
        Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) i = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ctx.startActivity(i); }
    }

    void launch(App a) {
        Intent i = new Intent(Intent.ACTION_MAIN).setComponent(a.cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try { ctx.startActivity(i); } catch (Exception e) { launch(a.pkg); }
    }

    void openSettings() {
        try { launch("com.android.tv.settings"); }
        catch (Exception e) { ctx.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
    }

    // ------------------------------------------------------------------ control centre

    void buildTiles() {
        tiles.clear();
        // left square: four round toggles
        // grid: 32 px from the edges, 20 px gaps; left column 320 wide, right column split into equal halves
        float E = UI_EDGE, G = UI_GAP, L0 = E, L1 = E + 320, R0 = L1 + G, R1 = DW - E, RM = (R0 + R1) / 2;
        float T0 = UI_TOP, T1 = T0 + 300, B0 = T1 + G, B1 = DH - E, MH = 140;
        float d = 116, gx = (320 - 2 * d - 28) / 2, gy = (300 - 2 * d - 28) / 2;   // the four round toggles, centred in their block
        tiles.add(new Tile("wifi", L0 + gx, T0 + gy, L0 + gx + d, T0 + gy + d));
        tiles.add(new Tile("bt", L1 - gx - d, T0 + gy, L1 - gx, T0 + gy + d));
        tiles.add(new Tile("theme", L0 + gx, T1 - gy - d, L0 + gx + d, T1 - gy));
        tiles.add(new Tile("lock", L1 - gx - d, T1 - gy - d, L1 - gx, T1 - gy));
        float TM = T0 + (T1 - T0 - G) / 2;   // iOS 27: square media module, two wide controls stacked beside it
        tiles.add(new Tile("media", R0, T0, RM - G / 2, T1));
        tiles.add(new Tile("timer", RM + G / 2, T0, R1, TM));
        tiles.add(new Tile("net", RM + G / 2, TM + G, R1, T1));
        tiles.add(new Tile("bright", L0, B0, (L0 + L1) / 2 - G / 2, B1));
        tiles.add(new Tile("vol", (L0 + L1) / 2 + G / 2, B0, L1, B1));
        tiles.add(new Tile("battery", R0, B0, RM - G / 2, B1));
        tiles.add(new Tile("storage", RM + G / 2, B0, R1, B1));
    }

    void refreshToggles() {
        try { wifiOn = ((WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE)).isWifiEnabled(); } catch (Throwable ignored) {}
        try { BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter(); btOn = a != null && a.isEnabled(); } catch (Throwable ignored) {}
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            ipLabel = "";
            if (lp != null) for (LinkAddress la : lp.getLinkAddresses())
                if (la.getAddress() instanceof java.net.Inet4Address) ipLabel = la.getAddress().getHostAddress();
        } catch (Throwable ignored) {}
        new Thread(() -> {
            String out = Root.run("cmd wifi status | grep -o 'SSID: \"[^\"]*\"' | head -1");
            final String ssid = out == null ? "" : out.replace("SSID: ", "").replace("\"", "").trim();
            ui.post(() -> { netLabel = ssid; invalidate(); });
        }).start();
    }

    void ccAction(String id) {
        switch (id) {
            case "wifi": wifiOn = !wifiOn; Root.async("svc wifi " + (wifiOn ? "enable" : "disable")); break;
            case "bt": btOn = !btOn; Root.async("svc bluetooth " + (btOn ? "enable" : "disable")); break;
            case "theme": theme = (theme + 1) % 3; prefs.edit().putInt("theme", theme).apply(); break;
            case "lock": Root.async("input keyevent 223"); break;
            case "media": go(NOW); break;
            case "timer":
                int[] steps = {0, 15, 30, 60, 90};
                int k = 0; for (int i = 0; i < steps.length; i++) if (steps[i] == sleepMin) k = i;
                sleepMin = steps[(k + 1) % steps.length];
                sleepAt = sleepMin == 0 ? 0 : System.currentTimeMillis() + sleepMin * 60000L;
                scheduleSleep();
                break;
            case "net": try { ctx.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {} break;
            case "battery": try { ctx.startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {} break;
            case "storage": try { ctx.startActivity(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {} break;
        }
        invalidate();
    }

    void scheduleSleep() {
        prefs.edit().putLong("sleepAt", sleepAt).putInt("sleepMin", sleepMin).apply();
        android.app.AlarmManager am = (android.app.AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 7,
                new Intent(ctx, SleepReceiver.class), android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
        am.cancel(pi);
        if (sleepAt > 0) am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, sleepAt, pi);
    }

    int brightCache = -1; long brightAt = 0;
    int brightness() {
        if (brightCache >= 0 && SystemClock.uptimeMillis() - brightAt < 1000) return brightCache;
        try { brightCache = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS); }
        catch (Exception e) { brightCache = 128; }
        brightAt = SystemClock.uptimeMillis();
        return brightCache;
    }

    void setBrightness(int v) {
        v = Math.max(5, Math.min(255, v));
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, v);
            brightCache = v; brightAt = SystemClock.uptimeMillis();
        } catch (Exception e) { Root.async("settings put system screen_brightness " + v); }
    }

    float volume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return max == 0 ? 0 : audio.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
    }

    void stepVolume(int d) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, d > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
        volumeHudUntil = SystemClock.uptimeMillis() + 1500;
        invalidate();
    }

    void ccMove(int dx, int dy) {
        Tile cur = tiles.get(ccSel);
        float cx = cur.r.centerX(), cy = cur.r.centerY();
        int best = -1; double bestD = 1e9;
        for (int i = 0; i < tiles.size(); i++) {
            if (i == ccSel) continue;
            RectF r = tiles.get(i).r;
            float ox = r.centerX() - cx, oy = r.centerY() - cy;
            boolean ok = dx != 0 ? (dx > 0 ? r.left >= cur.r.right - 4 : r.right <= cur.r.left + 4)
                                 : (dy > 0 ? r.top >= cur.r.bottom - 4 : r.bottom <= cur.r.top + 4);
            if (!ok) continue;
            double d = dx != 0 ? Math.abs(ox) + 2.2 * Math.abs(oy) : Math.abs(oy) + 2.2 * Math.abs(ox);
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best >= 0) { ccSel = best; invalidate(); }
    }

    // ------------------------------------------------------------------ navigation

    void go(int s) {
        if (s == screenId) return;
        if (s == HOME) backToLib = false;
        prevScreen = screenId; screenId = s; trans = 0f; hintAt = SystemClock.uptimeMillis();
        if (s == CC) refreshToggles();
        if (s == WID) fetchWeather(false);
        if (s == APPS && apps.isEmpty()) loadApps();
        invalidate();
    }

    void goHome() { backToLib = false; go(HOME); }

    /** Screen turned on: show the lock screen (like an iPhone/iPod waking up). */
    void lock() {
        if (!lockOn || screenId == LOCK || SystemClock.uptimeMillis() - switchWakeAt < 5000) return;
        prevScreen = screenId; screenId = LOCK; trans = 0f; hintAt = SystemClock.uptimeMillis(); invalidate();
    }

    // The slide switch next to the power button (a magnet sensor that sends Sleep / Wake):
    // sliding it off locks, sliding it back on unlocks straight to where you were.
    long switchWakeAt;
    void switchLock() {
        switchWakeAt = 0;
        if (screenId != LOCK) { prevScreen = screenId; screenId = LOCK; trans = 0f; }
        invalidate();
    }
    void switchUnlock() {
        switchWakeAt = SystemClock.uptimeMillis();
        if (screenId == LOCK) { helloAt = 0; go(prevScreen == LOCK ? HOME : prevScreen); }
    }

    String podName = "SaranPod";
    /** Rename the player (shown on Home and in Settings). Uses the TV keyboard, which works with the D-pad. */
    void askName() {
        final android.widget.EditText ed = new android.widget.EditText(ctx);
        ed.setText(podName); ed.setSingleLine(true); ed.selectAll(); ed.setTextSize(24);
        ed.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Name your player").setView(ed)
                .setPositiveButton("Save", (d, w) -> saveName(ed.getText().toString()))
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Reset", (d, w) -> saveName("SaranPod")).create();
        ed.setOnEditorActionListener((tv, a, ev) -> { saveName(ed.getText().toString()); dlg.dismiss(); return true; });
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dlg.show();
    }
    void saveName(String s) {
        s = s.trim();
        podName = s.isEmpty() ? "SaranPod" : s.length() > 24 ? s.substring(0, 24) : s;
        prefs.edit().putString("name", podName).apply();
        invalidate();
    }

    void back() {
        if (screenId == LIB && lib.pop()) return;
        if (screenId == NOW && backToLib) { backToLib = false; go(LIB); return; }
        if (screenId != HOME) go(HOME);
    }

    boolean consumes(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT: case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A: case KeyEvent.KEYCODE_BUTTON_B: case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_Y: case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_START: case KeyEvent.KEYCODE_BUTTON_SELECT: case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE: case KeyEvent.KEYCODE_BUTTON_L2: case KeyEvent.KEYCODE_BUTTON_R2:
            case KeyEvent.KEYCODE_BUTTON_MODE: case KeyEvent.KEYCODE_VOLUME_UP: case KeyEvent.KEYCODE_VOLUME_DOWN:
                return true;
        }
        return false;
    }

    boolean key(int code, KeyEvent e) {
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_ESCAPE;
        int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
        MediaController.TransportControls tc = mc == null ? null : mc.getTransportControls();

        android.util.Log.i("Pod", "key " + KeyEvent.keyCodeToString(code) + " screen " + screenId);
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
            stepVolume(code == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1); return true;
        }
        // screen-specific overrides of the shoulder/face buttons
        if (screenId == NOW && code == KeyEvent.KEYCODE_BUTTON_X) { customAction("shuffle"); return true; }
        if (screenId == NOW && code == KeyEvent.KEYCODE_BUTTON_Y) { customAction("favorite"); return true; }
        if (screenId == APPS && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1)) {
            int d = code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1;
            appSel = Math.max(0, Math.min(apps.size() - 1, (appSel / PER + d) * PER)); invalidate(); return true;
        }
        if (screenId == LIB && (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1)) {
            lib.page(code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1); return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2) { seek(code == KeyEvent.KEYCODE_BUTTON_L2 ? -10000 : 10000); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_MODE) { go(HOME); return true; }
        // global buttons
        if (code == KeyEvent.KEYCODE_BUTTON_START) { playPause(); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT) { go(screenId == CC ? HOME : CC); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_L1) { if (!lib.skip(-1) && tc != null) tc.skipToPrevious(); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_R1) { if (!lib.skip(1) && tc != null) tc.skipToNext(); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_X) { go(NOW); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_Y) { go(APPS); return true; }
        if (back) { if (screenId != LOCK) back(); return true; }

        if (screenId == WID) {
            if (dx != 0 || dy != 0) {
                int n = moveIn(widgets, widSel, dx, dy);
                if (n >= 0) widSel = n; else if (dx > 0) go(HOME);
                invalidate(); return true;
            }
            if (ok) { widgetAction(widgets.get(widSel).id); return true; }
            return false;
        }
        if (screenId == SET) {
            if (dy != 0) { setSel = (setSel + dy + SETTINGS.length) % SETTINGS.length; invalidate(); return true; }
            if (dx != 0 || ok) { changeSetting(setSel, dx == 0 ? 1 : dx); invalidate(); return true; }
            return false;
        }
        if (screenId == LOCK) {
            if (ok) { helloAt = 0; go(HOME); }
            return true;
        }
        if (screenId == LIB) {
            if (dy != 0) { lib.move(dy); return true; }
            if (dx != 0 && lib.sideways(dx)) return true;
            if (ok || dx > 0) { lib.enter(); return true; }
            if (dx < 0) { back(); return true; }
            return false;
        }
        switch (screenId) {
            case HOME:
                if (menuSel == menuId.length) { // in the dock
                    // the dock runs down the right edge (iPhone Duo): up/down move, left or up past the top goes back
                    if (dx < 0 || (dy < 0 && dockSel == 0)) { menuSel = menuId.length - 1; hintAt = SystemClock.uptimeMillis(); invalidate(); return true; }
                    if (dy != 0) { dockSel = Math.max(0, Math.min(DOCK.length - 1, dockSel + dy)); invalidate(); return true; }
                    if (dx > 0) return true;
                    if (ok) { App a = appFor(DOCK[dockSel]); if (a != null) launch(a); else launch(DOCK[dockSel]); return true; }
                    return dy != 0;
                }
                if (dy != 0) {
                    int n = menuSel + dy;
                    if (n >= menuId.length) { menuSel = menuId.length; hintAt = SystemClock.uptimeMillis(); }
                    else menuSel = Math.max(0, n);
                    invalidate(); return true;
                }
                if (ok || dx > 0) { openMenu(menuId[menuSel]); return true; }
                if (dx < 0) { go(WID); return true; }
                return false;
            case NOW:
                if (ok) { npActivate(); return true; }
                if (dy != 0) {
                    int[] order = npStyle == 1 ? new int[]{2, 0, 1} : npStyle == 3 || npStyle == 4 ? new int[]{1, 2, 0} : new int[]{0, 1, 2};
                    int idx = 0; for (int i = 0; i < 3; i++) if (order[i] == npRow) idx = i;
                    npRow = order[Math.max(0, Math.min(2, idx + dy))]; invalidate(); return true;
                }
                if (dx != 0) {
                    if (npRow == 1) seek(dx * 10000L);
                    else npCol = Math.max(0, Math.min(2, npCol + dx));
                    invalidate(); return true;
                }
                return false;
            case APPS:
                if (apps.isEmpty()) return dy != 0 || dx != 0 || ok;
                if (dy != 0) { int n = appSel + dy * COLS; if (n >= 0 && n < apps.size()) appSel = n; else if (dy > 0 && appSel / COLS < (apps.size() - 1) / COLS) appSel = apps.size() - 1; invalidate(); return true; }
                if (dx != 0) { appSel = Math.max(0, Math.min(apps.size() - 1, appSel + dx)); invalidate(); return true; }
                if (ok) { launch(apps.get(appSel)); return true; }
                return false;
            case CC:
                String id = tiles.get(ccSel).id;
                if (dy != 0 && id.equals("bright")) { setBrightness(brightness() - dy * 20); invalidate(); return true; }
                if (dy != 0 && id.equals("vol")) { stepVolume(-dy); return true; }
                if (dx != 0 || dy != 0) { ccMove(dx, dy); return true; }
                if (ok) { ccAction(id); return true; }
                return false;
        }
        return false;
    }

    void seek(long delta) {
        if (mc == null) return;
        mc.getTransportControls().seekTo(Math.max(0, position() + delta));
    }

    /** Symfonium exposes Favorite / Repeat / Shuffle as custom session actions. */
    void customAction(String name) {
        if (mc == null || pstate == null) return;
        for (PlaybackState.CustomAction a : pstate.getCustomActions()) {
            if (String.valueOf(a.getName()).toLowerCase(Locale.ROOT).contains(name) || a.getAction().toLowerCase(Locale.ROOT).contains(name)) {
                mc.getTransportControls().sendCustomAction(a, null);
                toast = a.getName() + ""; toastUntil = SystemClock.uptimeMillis() + 1200; invalidate();
                return;
            }
        }
    }

    String toast = ""; long toastUntil = 0;

    // Now Playing focus: row 0 = progress bar, row 1 = prev/play/next, row 2 = shuffle/repeat/love
    int npRow = 2, npCol = 1;
    float npFx = 512, npFy = 620;

    // ---- one set of sizes for every screen (iOS-style uniform layout)
    static final float UI_EDGE = 32;   // glass panels / tiles from the screen edge
    static final float UI_GAP = 20;    // between panels / tiles
    static final float UI_R = 40;      // corner radius of every panel and tile
    static final float UI_TOP = 84;    // content starts under the status row

    static final float NP_M = 48;                    // screen edge margin
    static final float NP_TITLE = 30, NP_SUB = 23, NP_CAP = 21, NP_TIME = 21;
    static final float NP_SKIP = 64, NP_PLAY = 80, NP_GAP = 150;     // transport
    static final float NP_BTN = 40, NP_GLYPH = 34, NP_BTN_GAP = 104; // round glass buttons: shuffle, repeat, heart
    static final float CL_X = 258 + 210 + 56, CL_C = (CL_X + DW - NP_M) / 2;   // classic: right column and its centre
    static final float N27_ART = 456, N27_X = NP_M + N27_ART + 56, N27_C = (N27_X + DW - NP_M) / 2;   // iOS 27 style

    /** Centres of the Now Playing controls. Row 0 = shuffle/repeat/heart, 1 = progress bar, 2 = prev/play/next. */
    float[] npPos(int row, int col) {
        if (npStyle == 1) {   // classic: art left, everything else centred in the right column
            if (row == 2) return new float[]{CL_C + (col - 1) * NP_GAP, 370};
            if (row == 0) return new float[]{CL_C + (col - 1) * NP_BTN_GAP, 482};
            return new float[]{DW / 2, 604};
        }
        if (npStyle == 3) {   // lyrics: column under the art on the left
            if (row == 1) return new float[]{LX, 474};
            if (row == 2) return new float[]{LX + (col - 1) * 130, 590};
            return new float[]{LX + (col - 1) * NP_BTN_GAP, 694};
        }
        if (npStyle == 4) {   // iOS 27 landscape: art left, controls in the right column
            if (row == 1) return new float[]{N27_C, 372};
            if (row == 2) return new float[]{N27_C + (col - 1) * 140, 492};
            return new float[]{N27_C + (col - 1) * NP_BTN_GAP, 690};
        }
        if (npStyle == 2) {   // full screen
            if (row == 0) return new float[]{DW - NP_M - NP_BTN - (2 - col) * NP_BTN_GAP, 120};
            if (row == 1) return new float[]{DW / 2, 600};
            return new float[]{DW / 2 + (col - 1) * NP_GAP, 700};
        }
        // album widget: card 600x600 centred at 512,384
        if (row == 0) return new float[]{512 + 300 - 22 - NP_BTN - (2 - col) * 92, 84 + 22 + NP_BTN};
        if (row == 1) return new float[]{512, 84 + 436};
        return new float[]{512 + (col - 1) * NP_GAP, 84 + 552};
    }

    /** Shuffle / repeat / heart: the same round glass buttons in every style. Focused = solid white, dark glyph. */
    void npButtons(Canvas c) {
        String sh = actionIcon("shuffle"), rp = actionIcon("repeat"), fv = actionIcon("favorite");
        boolean[] on = {sh != null && sh.contains("_on"), rp != null && rp.contains("_on"), fv != null && !fv.contains("border")};
        boolean rpOne = rp != null && rp.contains("one");
        String[] ids = {"shuffle", "repeat", "heart"};
        for (int i = 0; i < 3; i++) {
            float[] q = npPos(0, i);
            boolean foc = npRow == 0 && npCol == i;
            RectF bq = new RectF(q[0] - NP_BTN, q[1] - NP_BTN, q[0] + NP_BTN, q[1] + NP_BTN);
            if (foc) { Gfx.glow(c, q[0], q[1], NP_BTN * 2, 1f); Gfx.pill(c, bq, NP_BTN, 0xf2ffffff); }
            else Gfx.glass(c, bq, NP_BTN, bgBlur(), screen, true, 1f);
            Gfx.glyph(c, ids[i], q[0], q[1], NP_GLYPH, on[i] ? 0xffff375f : (foc ? 0xff1c1c1e : 0xe6ffffff));
            if (i == 1 && rpOne) c.drawText("1", q[0] + 11, q[1] - 7, Gfx.text(Gfx.BOLD, 16, 0xffff375f));
        }
    }

    /** Previous / play-pause / next, same sizes everywhere. */
    void npTransport(Canvas c) {
        float[] p0 = npPos(2, 0), p1 = npPos(2, 1), p2 = npPos(2, 2);
        if (npRow == 2) { float[] q = npPos(2, npCol); Gfx.glow(c, q[0], q[1], npCol == 1 ? 100 : 80, 1f); }
        Gfx.skip(c, p0[0], p0[1], NP_SKIP, f(2, 0), false);
        if (playing()) Gfx.pause(c, p1[0], p1[1], NP_PLAY, f(2, 1)); else Gfx.play(c, p1[0] + 5, p1[1], NP_PLAY, f(2, 1));
        Gfx.skip(c, p2[0], p2[1], NP_SKIP, f(2, 2), true);
    }

    /** Progress bar from pl to pr at py, and under it (like iOS Music): elapsed · quality pill · remaining. */
    void npProgress(Canvas c, float pl, float pr, float py) {
        boolean pf = npRow == 1;
        float h = pf ? 5 : 3, x = pl + (pr - pl) * progress();
        Gfx.pill(c, new RectF(pl, py - h, pr, py + h), h, 0x47ffffff);
        Gfx.pill(c, new RectF(pl, py - h, x, py + h), h, 0xf2ffffff);
        if (pf) { Gfx.glow(c, x, py, 40, 1f); dotPaint.setColor(Color.WHITE); c.drawCircle(x, py, 10, dotPaint); }
        TextPaint tm = Gfx.text(Gfx.SEMI, NP_TIME, 0xb3ffffff);
        String a = mmss(position()), b = "-" + mmss(Math.max(0, duration() - position()));
        c.drawText(a, pl, py + 36, tm);
        tm.setTextAlign(Paint.Align.RIGHT);
        c.drawText(b, pr, py + 36, tm);
        float room = (pr - pl) - tm.measureText(a) - tm.measureText(b) - 24;
        drawBadge(c, (pl + pr) / 2, py + 29, 1, 0.88f, room);
    }

    /** Song chip (tiny art, title, artist) used by Album widget and Full screen. */
    void npChip(Canvas c, String title, float l, float t, float maxText) {
        TextPaint tt = Gfx.text(Gfx.BOLD, 27, Color.WHITE), aa = Gfx.text(Gfx.MED, 21, 0xd9ffffff);
        float tw = Math.min(maxText, Math.max(tt.measureText(title), aa.measureText(artist())));
        RectF chip = new RectF(l, t, l + 104 + tw, t + 2 * NP_BTN);
        Gfx.glass(c, chip, NP_BTN, bgBlur(), screen, true, 1f);
        RectF mini = new RectF(chip.left + 9, chip.top + 9, chip.left + 71, chip.top + 71);
        if (art != null) Gfx.round(c, art, mini, 31, 255);
        else { Gfx.pill(c, mini, 31, 0x33ffffff); Gfx.glyph(c, "music", mini.centerX(), mini.centerY(), 30, 0xccffffff); }
        c.drawText(Gfx.fit(title, tt, tw), chip.left + 84, chip.top + 36, tt);
        c.drawText(Gfx.fit(artist(), aa, tw), chip.left + 84, chip.top + 63, aa);
    }

    String npExtra(boolean album) {
        String alb = album ? metaStr(MediaMetadata.METADATA_KEY_ALBUM) : null;
        String tail = sleepAt > 0 ? "   ·   Sleep in " + Math.max(1, (sleepAt - System.currentTimeMillis()) / 60000) + " min" : "";
        return (alb == null ? "" : alb + "   ·   ") + playerName() + tail;
    }

    // ------------------------------------------------------------------ audio output (speaker / Bluetooth / 3.5 mm / USB / HDMI)

    volatile String[] route = {"speaker", "Speaker"};

    final android.media.AudioDeviceCallback routeCb = new android.media.AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(android.media.AudioDeviceInfo[] d) { updateRoute(); }
        @Override public void onAudioDevicesRemoved(android.media.AudioDeviceInfo[] d) { updateRoute(); }
    };

    /** Android sends media to the most recently plugged "personal" output: Bluetooth > USB > 3.5 mm > HDMI > speaker. */
    void updateRoute() {
        String[] best = {"speaker", "Speaker"}; int rank = 0;
        try {
            for (android.media.AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                String pn = d.getProductName() == null ? "" : d.getProductName().toString().trim();
                if (pn.equals(android.os.Build.MODEL)) pn = "";
                int t = d.getType(), r = 0; String[] v = null;
                switch (t) {
                    case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: case 26: case 27: case 30:   // A2DP, BLE headset/speaker/broadcast
                        r = 5; v = new String[]{"bt", pn.isEmpty() ? "Bluetooth" : pn}; break;
                    case android.media.AudioDeviceInfo.TYPE_USB_HEADSET: case android.media.AudioDeviceInfo.TYPE_USB_DEVICE: case android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY:
                        r = 4; v = new String[]{"usb", pn.isEmpty() ? "USB audio" : pn}; break;
                    case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET: case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                        r = 3; v = new String[]{"headphones", "Headphones (3.5 mm)"}; break;
                    case android.media.AudioDeviceInfo.TYPE_HDMI: case android.media.AudioDeviceInfo.TYPE_HDMI_ARC: case 29:
                        r = HDMI_RANK; v = new String[]{"tv", "HDMI"}; break;
                    case android.media.AudioDeviceInfo.TYPE_LINE_ANALOG: case android.media.AudioDeviceInfo.TYPE_LINE_DIGITAL:
                        r = 2; v = new String[]{"headphones", "Line out"}; break;
                    case android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
                        r = 1; v = new String[]{"speaker", "Speaker"}; break;
                }
                if (v != null && r > rank) { rank = r; best = v; }
            }
        } catch (Throwable ignored) {}
        route = best;
        invalidate();
    }

    static final int HDMI_RANK = 2;

    /** "[icon] AirPods   ·   extra" on one line. align 0 = starts at x, 1 = centred. */
    void drawRouteLine(Canvas c, float x, float y, int align, TextPaint tp, String extra, float maxW) {
        String[] rt = route;
        String txt = extra == null || extra.isEmpty() ? rt[1] : rt[1] + "   ·   " + extra;
        float ic = tp.getTextSize() * 1.2f, gap = tp.getTextSize() * 0.45f;
        txt = Gfx.fit(txt, tp, maxW - ic - gap);
        Paint.Align old = tp.getTextAlign(); tp.setTextAlign(Paint.Align.LEFT);
        float w = ic + gap + tp.measureText(txt), l = align == 1 ? x - w / 2 : x;
        Gfx.glyph(c, rt[0], l + ic / 2, y - tp.getTextSize() * 0.36f, ic, tp.getColor());
        c.drawText(txt, l + ic + gap, y, tp);
        tp.setTextAlign(old);
    }

    // ------------------------------------------------------------------ audio quality badge

    volatile String[] quality; String qualKey = "";

    /** {label, detail} for the current song, e.g. {"Lossless", "24-bit · 44.1 kHz"}; null until known. */
    String[] quality() {
        String t = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null) return null;
        final long dur = duration();
        final String key = t + "|" + dur + "|" + (mc == null ? "" : mc.getPackageName());
        if (!key.equals(qualKey)) {
            qualKey = key; quality = null;
            final String pkg = mc == null ? "" : mc.getPackageName(), artist = artist();
            new Thread(() -> {
                String[] q = MUSIC_PKG.equals(pkg) ? symfoniumQuality(t, dur) : null;
                if (q == null) q = fileQuality(t, artist, dur);
                final String[] r = q;
                ui.post(() -> { if (key.equals(qualKey)) { quality = r; invalidate(); } });
            }).start();
        }
        return quality;
    }

    /** Symfonium keeps codec / bitrate / sample rate / bit depth for every song in its database (read with root). */
    String[] symfoniumQuality(String title, long dur) {
        try {
            java.io.File f = new java.io.File(ctx.getCacheDir(), "q.sql");
            String tq = title.replace("'", "''");
            try (java.io.FileWriter w = new java.io.FileWriter(f)) {
                w.write("select codec, bitrate, sample_rate, bits_per_sample, channel_count from songs where title = '" + tq
                        + "' order by min(abs(duration - " + dur + "), abs(duration * 1000 - " + dur + ")) limit 1;\n");
            }
            String out = Root.run("sqlite3 -readonly /data/data/" + MUSIC_PKG + "/databases/database.db < " + f.getPath(), true);
            if (out == null) return null;
            String line = null;
            for (String l : out.split("\n")) if (l.split("\\|", -1).length == 5) { line = l; break; }
            if (line == null) return null;
            String[] v = line.split("\\|", -1);
            return describe(v[0], num(v[1]), num(v[2]), num(v[3]), num(v[4]));
        } catch (Throwable e) { return null; }
    }

    static int num(String s) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; } }

    /** Other players: find the file in MediaStore and read its format. */
    String[] fileQuality(String title, String artist, long dur) {
        try (android.database.Cursor cu = ctx.getContentResolver().query(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{android.provider.MediaStore.Audio.Media.DATA, android.provider.MediaStore.Audio.Media.DURATION},
                android.provider.MediaStore.Audio.Media.TITLE + "=?", new String[]{title}, null)) {
            String path = null; long best = Long.MAX_VALUE;
            while (cu != null && cu.moveToNext()) { long d = Math.abs(cu.getLong(1) - dur); if (d < best) { best = d; path = cu.getString(0); } }
            if (path == null) return null;
            android.media.MediaExtractor ex = new android.media.MediaExtractor();
            try {
                ex.setDataSource(path);
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    android.media.MediaFormat m = ex.getTrackFormat(i);
                    String mime = m.getString(android.media.MediaFormat.KEY_MIME);
                    if (mime == null || !mime.startsWith("audio/")) continue;
                    int sr = m.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE) ? m.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) : 0;
                    int ch = m.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT) ? m.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) : 0;
                    int br = m.containsKey(android.media.MediaFormat.KEY_BIT_RATE) ? m.getInteger(android.media.MediaFormat.KEY_BIT_RATE) / 1000 : 0;
                    int bits = 0;
                    if (m.containsKey("bits-per-sample")) bits = m.getInteger("bits-per-sample");
                    else if (m.containsKey(android.media.MediaFormat.KEY_PCM_ENCODING)) {
                        int e = m.getInteger(android.media.MediaFormat.KEY_PCM_ENCODING);
                        bits = e == 21 ? 24 : e == 4 || e == 22 ? 32 : 16;
                    }
                    if (br == 0) { long bytes = new java.io.File(path).length(); if (dur > 0) br = (int) (bytes * 8 / dur); }
                    return describe(mime.substring(6), br, sr, bits, ch);
                }
            } finally { ex.release(); }
        } catch (Throwable e) { }
        return null;
    }

    /** Apple Music wording: Lossless up to 48 kHz, Hi-Res Lossless above; lossy shows codec and bitrate. */
    static String[] describe(String codec, int kbps, int sr, int bits, int ch) {
        String c = codec == null ? "" : codec.toLowerCase(Locale.US);
        String khz = sr <= 0 ? "" : (sr % 1000 == 0 ? (sr / 1000) + "" : String.format(Locale.US, "%.1f", sr / 1000f)) + " kHz";
        boolean lossless = c.contains("flac") || c.contains("alac") || c.contains("wav") || c.contains("aif") || c.contains("raw") || c.contains("pcm") || c.contains("ape") || c.contains("wv");
        String label;
        if (ch > 2) label = "Surround";
        else if (lossless) label = sr > 48000 ? "Hi-Res Lossless" : "Lossless";
        else label = c.contains("mpeg") || c.contains("mp3") ? "MP3" : c.contains("mp4") || c.contains("aac") || c.contains("m4a") ? "AAC"
                : c.contains("opus") ? "Opus" : c.contains("vorbis") || c.contains("ogg") ? "Ogg" : c.isEmpty() ? "" : c.toUpperCase(Locale.US);
        if (label.isEmpty()) return null;
        String detail;
        if (lossless || ch > 2) detail = (bits > 0 ? bits + "-bit · " : "") + khz;
        else detail = kbps > 0 ? kbps + " kbps" : khz;
        if (ch > 2) detail = ch + " channels · " + detail;
        return new String[]{label, detail.replaceAll(" · $", "")};
    }

    /** Apple-Music-style quality pill. align: 0 starts at x, 1 centred on x, 2 ends at x. Returns its width. */
    /** Home's song block: the same place and sizes whether playing or paused (pill, title, artist). */
    void homeSong(Canvas c, String title, boolean paused) {
        c.drawRect(HOME_PANEL_R, 420, DW, DH, bottomShade);
        TextPaint tt = Gfx.text(Gfx.BOLD, 38, Color.WHITE); tt.setTextAlign(Paint.Align.RIGHT);
        tt.setShadowLayer(12, 0, 2, 0x66000000);
        TextPaint aa = Gfx.text(Gfx.SEMI, 26, 0xddffffff); aa.setTextAlign(Paint.Align.RIGHT);
        aa.setShadowLayer(10, 0, 2, 0x66000000);
        drawBadge(c, DW - NP_M, 518, 2, 1f);
        c.drawText(Gfx.fit(title, tt, 520), DW - NP_M, 570, tt);
        String a = artist();
        c.drawText(Gfx.fit(paused ? (a == null || a.isEmpty() ? "Paused" : "Paused · " + a) : a, aa, 520), DW - NP_M, 606, aa);
    }

    float drawBadge(Canvas c, float x, float cy, int align, float scale) { return drawBadge(c, x, cy, align, scale, 1e9f); }

    /** As above; if it would be wider than maxW the detail ("24-bit · 44.1 kHz") is dropped. */
    float drawBadge(Canvas c, float x, float cy, int align, float scale, float maxW) {
        String[] q0 = quality();
        if (q0 == null) return 0;
        String[] q = q0;
        if (q == null) return 0;
        TextPaint lp = Gfx.text(Gfx.SEMI, 20 * scale, 0xf2ffffff), dp = Gfx.text(Gfx.MED, 18 * scale, 0xb3ffffff);
        float ic = 24 * scale, pad = 14 * scale, gap = 8 * scale;
        float w = pad + ic + gap + lp.measureText(q[0]) + (q[1].isEmpty() ? 0 : gap * 1.5f + dp.measureText(q[1])) + pad;
        if (w > maxW && scale > 0.8f) return drawBadge(c, x, cy, align, scale * 0.86f, maxW);   // a bit smaller first
        if (w > maxW && !q[1].isEmpty()) { q = new String[]{q[0], ""}; w = pad + ic + gap + lp.measureText(q[0]) + pad; }
        if (w > maxW) return 0;
        float h = 36 * scale, l = align == 1 ? x - w / 2 : align == 2 ? x - w : x;
        RectF r = new RectF(l, cy - h / 2, l + w, cy + h / 2);
        Gfx.glass(c, r, h / 2, bgBlur(), screen, true, 1f);
        Paint wp = Gfx.icon(0xf2ffffff, 2.6f * scale);    // lossless mark: a little waveform
        float bx = l + pad; float[] hs = {0.35f, 0.7f, 1f, 0.55f, 0.85f, 0.4f};
        for (int i = 0; i < hs.length; i++) { float xx = bx + i * ic / (hs.length - 1), hh = ic * 0.42f * hs[i]; c.drawLine(xx, cy - hh, xx, cy + hh, wp); }
        float tx = bx + ic + gap;
        c.drawText(q[0], tx, cy + 7 * scale, lp);
        if (!q[1].isEmpty()) c.drawText(q[1], tx + lp.measureText(q[0]) + gap * 1.5f, cy + 6.5f * scale, dp);
        return w;
    }

    /** Colour for a Now Playing control: bright when focused. */
    int f(int row, int col) { return npRow == row && npCol == col ? Color.WHITE : 0xa6ffffff; }

    final java.util.HashMap<Integer, String> iconNames = new java.util.HashMap<>();
    final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Resource name of Symfonium's icon for a custom action (e.g. ic_outline_favorite_border_24 = not loved). */
    String actionIcon(String name) {
        if (pstate == null || mc == null) return null;
        for (PlaybackState.CustomAction a : pstate.getCustomActions()) {
            if (!String.valueOf(a.getName()).toLowerCase(Locale.ROOT).contains(name)) continue;
            String n = iconNames.get(a.getIcon());
            if (n == null) {
                try { n = ctx.createPackageContext(mc.getPackageName(), 0).getResources().getResourceEntryName(a.getIcon()); }
                catch (Throwable t) { n = ""; }
                iconNames.put(a.getIcon(), n);
            }
            return n;
        }
        return null;
    }

    void npActivate() {
        if (npRow == 2) {
            MediaController.TransportControls tc = mc == null ? null : mc.getTransportControls();
            if (npCol == 1) playPause(); else if (!lib.skip(npCol == 0 ? -1 : 1) && tc != null) { if (npCol == 0) tc.skipToPrevious(); else tc.skipToNext(); }
        } else if (npRow == 0) customAction(npCol == 0 ? "shuffle" : npCol == 1 ? "repeat" : "favorite");
        else playPause();
    }

    void playPause() {
        if (mc == null) { launch(MUSIC_PKG); return; }
        if (playing()) mc.getTransportControls().pause(); else mc.getTransportControls().play();
    }

    void openMenu(String id) {
        switch (id) {
            case "now": go(NOW); break;
            case "music": openLibrary(); break;
            case "apps": go(APPS); break;
            case "cc": go(CC); break;
            case "settings": go(SET); break;
        }
    }

    // ------------------------------------------------------------------ drawing

    final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final SimpleDateFormat timeFmt = new SimpleDateFormat("h:mm", Locale.getDefault());
    final SimpleDateFormat dateFmt = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault());
    String timeStr = "", dateStr = "";

    float approach(float cur, float target, float dt, float speed) {
        float k = 1f - (float) Math.exp(-dt * speed);
        float v = cur + (target - cur) * k;
        return Math.abs(v - target) < 0.002f ? target : v;
    }

    @Override protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        boolean anim = false;

        trans = approach(trans, 1f, dt, 14f); anim |= trans < 1f;
        menuAnim = approach(menuAnim, menuSel, dt, 18f); anim |= menuAnim != menuSel;
        float pgT = appSel / PER; appAnim = approach(appAnim, pgT, dt, 12f); anim |= appAnim != pgT;
        float targetScale = playing() ? 1f : 0.88f;
        artScale = approach(artScale, targetScale, dt, 9f); anim |= artScale != targetScale;

        c.save();
        c.scale(getWidth() / DW, getHeight() / DH);

        // shared backdrop
        if (screenId == HOME) { artBackdrop(c, 1f); c.drawColor(0x33000000); }
        else if (screenId == LOCK) { artBackdrop(c, 0.5f); c.drawColor(0x8c000000); }
        else {
            bmp.setAlpha(255);
            c.drawBitmap(bgBlur(), null, screen, bmp);
            c.drawColor((screenId == APPS || screenId == SET || screenId == WID || screenId == LIB) && !dark() ? 0x33ffffff : 0x59000000);
        }

        int a = (int) (255 * trans);
        float sc = 0.965f + 0.035f * trans;
        if (trans < 1f) { c.saveLayerAlpha(0, 0, DW, DH, a); c.scale(sc, sc, DW / 2, DH / 2); }
        else c.save();
        switch (screenId) {
            case HOME: drawHome(c); break;
            case NOW: drawNow(c); anim |= lyrAnim; break;
            case APPS: drawApps(c); break;
            case CC: drawCC(c); break;
            case LOCK: anim |= drawLock(c, now); break;
            case SET: drawSettings(c); break;
            case WID: drawWidgets(c); break;
            case LIB: lib.draw(c, dark()); break;
        }
        c.restore();
        boolean hintDark = screenId == LOCK ? true : screenId == HOME ? (art != null ? artLuma : wallLuma) < 0.55f
                : ((screenId != APPS && screenId != SET && screenId != WID && screenId != LIB) || dark());
        drawHints(c, hintDark);
        drawVolumeHud(c, now);
        c.restore();
        if (screenId == NOW && npStyle == 3 && playing() && !anim) postInvalidateDelayed(200);   // keep lyrics in time
        if (anim || now < volumeHudUntil || now < toastUntil || now - hintAt < 3100) postInvalidateOnAnimation();
    }

    /** Wi-Fi icon: bright when connected, faint when on but not connected, hidden when Wi-Fi is off. */
    void drawWifi(Canvas c, float cx, float cy, int color) {
        if (!wifiOn) return;
        int col = ipLabel.isEmpty() ? (color & 0x00ffffff) | 0x59000000 : color;
        Gfx.glyph(c, "wifi", cx, cy - 1, 26, col);
    }

    void drawStatus(Canvas c, int color, boolean withTime, float y) {
        TextPaint t = Gfx.text(Gfx.BOLD, 30, color);
        if (withTime) c.drawText(timeStr, NP_M, y + 2, t);
        if (battery >= 0) {
            float bx = DW - NP_M - Gfx.BAT_W - 6;
            drawWifi(c, bx - (charging ? 40 : 26), y - 9, color);
            Gfx.battery(c, bx, y - 9, battery, charging, color);
        } else drawWifi(c, DW - NP_M - 12, y - 9, color);
    }

    // HOME --------------------------------------------------------------

    void drawHome(Canvas c) {
        boolean dark = dark();
        int fg = dark ? Color.WHITE : 0xff111114;
        int dim = dark ? 0x99ffffff : 0x8a111114;
        // iPhone Duo: status and dock live in a rail down the right edge
        RectF rail = new RectF(DW - UI_EDGE - RAIL_W, UI_EDGE, DW - UI_EDGE, DH - UI_EDGE);
        TextPaint rt = Gfx.text(Gfx.BOLD, 28, Color.WHITE); rt.setTextAlign(Paint.Align.CENTER);
        rt.setShadowLayer(8, 0, 1, 0x66000000);
        c.drawText(timeStr, rail.centerX(), rail.top + 28, rt);
        if (battery >= 0) Gfx.battery(c, rail.centerX() - Gfx.BAT_W / 2 - 2, rail.bottom - 14, battery, charging, Color.WHITE);
        drawWifi(c, rail.centerX(), rail.bottom - 50, Color.WHITE);

        // menu widget (left): name, then the five iPod rows
        float smallH = 190;
        RectF panel = new RectF(UI_EDGE, UI_EDGE, HOME_PANEL_R, DH - UI_EDGE - smallH - UI_GAP);
        Gfx.glass(c, panel, UI_R, bgBlur(), screen, dark, 1f);
        TextPaint h = Gfx.text(Gfx.SEMI, 20, dim);
        c.drawText(Gfx.fit(podName.toUpperCase(Locale.ROOT), h, panel.width() - 72), panel.left + 32, panel.top + 38, h);
        if (playing()) Gfx.play(c, panel.right - 40, panel.top + 31, 16, dim);

        float top = panel.top + 52, row = 74;
        boolean inDock = menuSel == menuId.length;
        float mAnim = Math.min(menuAnim, menuId.length - 1);
        RectF sel = new RectF(panel.left + 14, top + mAnim * row, panel.right - 14, top + mAnim * row + row - 8);
        if (!inDock) Gfx.pill(c, sel, (row - 8) / 2f, dark ? 0x2effffff : 0xf2ffffff);
        if (!dark && !inDock) { Gfx.shadow(c, sel, (row - 8) / 2f, 1f); Gfx.pill(c, sel, (row - 8) / 2f, 0xf7ffffff); }
        TextPaint lab = Gfx.text(Gfx.SEMI, 29, fg);
        for (int i = 0; i < menuId.length; i++) {
            float cy = top + i * row + (row - 8) / 2f;
            Gfx.glyph(c, menuId[i], panel.left + 62, cy, 30, fg);
            c.drawText(menuLabel[i], panel.left + 100, cy + 10, lab);
            if (i == menuSel && !inDock) {
                Paint ch = Gfx.icon(dim, 3.5f);
                float chx = panel.right - 44;
                c.drawLine(chx - 4, cy - 9, chx + 4, cy, ch); c.drawLine(chx + 4, cy, chx - 4, cy + 9, ch);
            }
        }

        // two small widgets under the menu: battery ring and calendar
        float sw = (panel.width() - UI_GAP) / 2, sy = DH - UI_EDGE - smallH;
        RectF wb = new RectF(panel.left, sy, panel.left + sw, sy + smallH), wc = new RectF(wb.right + UI_GAP, sy, panel.right, sy + smallH);
        Gfx.glass(c, wb, UI_R, bgBlur(), screen, dark, 1f);
        Gfx.glass(c, wc, UI_R, bgBlur(), screen, dark, 1f);
        if (battery >= 0) {
            float rcx = wb.centerX(), rcy = wb.centerY() - 10, rr = 52;
            Paint ring = Gfx.icon(dark ? 0x33ffffff : 0x22000000, 11f);
            c.drawCircle(rcx, rcy, rr, ring);
            ring.setColor(charging ? 0xff34c759 : battery <= 20 ? 0xffff3b30 : fg); ring.setStrokeCap(Paint.Cap.ROUND);
            c.drawArc(new RectF(rcx - rr, rcy - rr, rcx + rr, rcy + rr), -90, 360f * battery / 100f, false, ring);
            TextPaint bp = Gfx.text(Gfx.BOLD, 30, fg); bp.setTextAlign(Paint.Align.CENTER);
            c.drawText(battery + "%", rcx, rcy + 11, bp);
            TextPaint bl = Gfx.text(Gfx.SEMI, 18, dim); bl.setTextAlign(Paint.Align.CENTER);
            c.drawText(charging ? "Charging" : "Battery", rcx, wb.bottom - 22, bl);
        }
        java.util.Calendar cal = java.util.Calendar.getInstance();
        TextPaint dn = Gfx.text(Gfx.BOLD, 19, 0xffff453a);
        c.drawText(new java.text.SimpleDateFormat("EEEE", Locale.getDefault()).format(cal.getTime()).toUpperCase(Locale.ROOT), wc.left + 24, wc.top + 42, dn);
        TextPaint dnum = Gfx.text(Gfx.BOLD, 84, fg);
        c.drawText(String.valueOf(cal.get(java.util.Calendar.DAY_OF_MONTH)), wc.left + 20, wc.top + 124, dnum);
        TextPaint mo = Gfx.text(Gfx.SEMI, 19, dim);
        c.drawText(new java.text.SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(cal.getTime()), wc.left + 24, wc.bottom - 22, mo);

        // right: the iOS Music widget, or a big glass clock when nothing is loaded
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        float rl = HOME_PANEL_R + UI_GAP, rr2 = DW - UI_EDGE - RAIL_W - UI_GAP;
        if (title != null) {
            RectF w = new RectF(rl, UI_EDGE, rr2, DH - UI_EDGE);
            Gfx.glass(c, w, UI_R, bgBlur(), screen, true, 1f);
            float aS = 300, acx = w.centerX();
            RectF ar = new RectF(acx - aS / 2, w.top + 28, acx + aS / 2, w.top + 28 + aS);
            Gfx.shadow(c, ar, 24, 1.5f);
            if (art != null) Gfx.round(c, art, ar, 24, 255);
            else { Gfx.pill(c, ar, 24, 0x26ffffff); Gfx.glyph(c, "music", ar.centerX(), ar.centerY(), 90, 0xccffffff); }
            float tw = w.width() - 52;
            TextPaint tt = Gfx.text(Gfx.BOLD, 30, Color.WHITE), aa = Gfx.text(Gfx.SEMI, 23, 0xccffffff);
            tt.setTextAlign(Paint.Align.CENTER); aa.setTextAlign(Paint.Align.CENTER);
            c.drawText(Gfx.fit(title, tt, tw), acx, ar.bottom + 46, tt);
            c.drawText(Gfx.fit(playing() ? artist() : "Paused · " + artist(), aa, tw), acx, ar.bottom + 80, aa);
            drawBadge(c, acx, ar.bottom + 116, 1, 0.92f, tw);
            float pl0 = w.left + 30, pr0 = w.right - 30, py = ar.bottom + 160;
            Gfx.pill(c, new RectF(pl0, py - 3.5f, pr0, py + 3.5f), 3.5f, 0x40ffffff);
            Gfx.pill(c, new RectF(pl0, py - 3.5f, pl0 + (pr0 - pl0) * progress(), py + 3.5f), 3.5f, 0xf2ffffff);
            TextPaint tm = Gfx.text(Gfx.SEMI, 18, 0x99ffffff);
            c.drawText(mmss(position()), pl0, py + 28, tm);
            tm.setTextAlign(Paint.Align.RIGHT); c.drawText("-" + mmss(Math.max(0, duration() - position())), pr0, py + 28, tm);
            float cy = py + 82;
            Gfx.skip(c, acx - 116, cy, 46, Color.WHITE, false);
            if (playing()) Gfx.pause(c, acx, cy, 56, Color.WHITE); else Gfx.play(c, acx + 5, cy, 56, Color.WHITE);
            Gfx.skip(c, acx + 116, cy, 46, Color.WHITE, true);
            drawRouteLine(c, acx, w.bottom - 22, 1, Gfx.text(Gfx.MED, 18, 0x99ffffff), "", tw);
        } else {
            boolean onDark = (art != null ? artLuma : wallLuma) < 0.55f;
            int rf = onDark ? Color.WHITE : 0xff15151a;
            TextPaint clk = Gfx.text(Gfx.BOLD, 140, rf); clk.setTextAlign(Paint.Align.CENTER);
            float ccx = (rl + rr2) / 2;
            Gfx.glassText(c, timeStr, ccx, 340, clk, bgBlur(), screen, !onDark);
            TextPaint dd = Gfx.text(Gfx.BOLD, 34, rf); dd.setTextAlign(Paint.Align.CENTER);
            Gfx.glassText(c, dateStr, ccx, 396, dd, bgBlur(), screen, !onDark);
            TextPaint np = Gfx.text(Gfx.MED, 22, onDark ? 0xb3ffffff : 0x99000000); np.setTextAlign(Paint.Align.CENTER);
            c.drawText("Not Playing · START to play music", ccx, 470, np);
        }
        drawDock(c, dark, inDock);
    }

    static final float HOME_PANEL_R = 432, HOME_RC = (HOME_PANEL_R + DW) / 2;   // home panel's right edge, centre of the space beside it

    static TextPaint alignRight(TextPaint t) { t.setTextAlign(Paint.Align.RIGHT); return t; }

    final Paint bottomShade = new Paint() {{ setShader(new LinearGradient(0, 420, 0, DH, 0x00000000, 0x99000000, Shader.TileMode.CLAMP)); }};

    /** Floating glass dock with the favourite apps (iOS 27 style). */
    static final float RAIL_W = 98;

    /** The dock as a glass rail down the right edge (iPhone Duo style); the focused app's name shows to its left. */
    void drawDock(Canvas c, boolean dark, boolean focus) {
        float n = DOCK.length, isz = 70, gap = 16, pad = 14;
        float h = n * isz + (n - 1) * gap + 2 * pad, cx = DW - UI_EDGE - RAIL_W / 2, w = isz + 2 * pad;
        RectF d = new RectF(cx - w / 2, DH / 2 - h / 2, cx + w / 2, DH / 2 + h / 2);
        Gfx.glass(c, d, w / 2f, bgBlur(), screen, dark, 1f);
        for (int i = 0; i < DOCK.length; i++) {
            App a = appFor(DOCK[i]);
            boolean f = focus && i == dockSel;
            float s = f ? isz * 1.12f : isz;
            float y = d.top + pad + i * (isz + gap) + isz / 2, x = cx - (f ? 6 : 0);
            RectF r = new RectF(x - s / 2, y - s / 2, x + s / 2, y + s / 2);
            appTile(c, a, r, dark, 1f, f);
            if (f && a != null) {
                TextPaint t = Gfx.text(Gfx.SEMI, 19, Color.WHITE);
                float tw = t.measureText(a.label) + 28;
                RectF chip = new RectF(d.left - 12 - tw, y - 17, d.left - 12, y + 17);
                Gfx.pill(c, chip, 17, 0xcc1c1c1e);
                c.drawText(a.label, chip.left + 14, chip.top + 24, t);
            }
        }
    }

    String artist() {
        String s = metaStr(MediaMetadata.METADATA_KEY_ARTIST);
        if (s == null) s = metaStr(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        return s == null ? "" : s;
    }

    long duration() { return meta == null ? 0 : meta.getLong(MediaMetadata.METADATA_KEY_DURATION); }

    long position() {
        if (pstate == null) return 0;
        long pos = pstate.getPosition();
        if (pstate.getState() == PlaybackState.STATE_PLAYING)
            pos += (long) ((SystemClock.elapsedRealtime() - pstate.getLastPositionUpdateTime()) * pstate.getPlaybackSpeed());
        long d = duration();
        return d > 0 ? Math.max(0, Math.min(d, pos)) : Math.max(0, pos);
    }

    float progress() { long d = duration(); return d <= 0 ? 0 : position() / (float) d; }

    static String mmss(long ms) { long s = ms / 1000; return (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60); }

    // LOCK / HELLO ---------------------------------------------------------

    /** Returns true while animating. */
    boolean drawLock(Canvas c, long now) {
        long t = now - helloAt;
        long per = 1700;
        if (helloAt > 0 && t < per * HELLO.length) {
            int i = (int) (t / per);
            float u = (t % per) / (float) per;                 // 0..1 within this word
            String w = HELLO[i];
            boolean latin = w.matches("[a-z]+");
            TextPaint p = Gfx.text(latin ? (SCRIPT != null ? SCRIPT : Gfx.BOLD) : Gfx.SEMI, latin ? 150 : 96, Color.WHITE);
            p.setTextAlign(Paint.Align.CENTER);
            float tw = p.measureText(w), x0 = DW / 2 - tw / 2 - 20;
            float reveal = Math.min(1f, u / 0.55f);             // "written" left to right
            float fade = u < 0.8f ? 1f : 1f - (u - 0.8f) / 0.2f;
            p.setAlpha((int) (255 * fade));
            c.save(); c.clipRect(x0, 0, x0 + (tw + 40) * reveal, DH);
            c.drawText(w, DW / 2, 420, p);
            c.restore();
            TextPaint s2 = Gfx.text(Gfx.MED, 22, 0x99ffffff); s2.setTextAlign(Paint.Align.CENTER);
            c.drawText("Press A to begin", DW / 2, 700, s2);
            return true;
        }
        // iOS 27 lock screen: full-screen art (or wallpaper), Liquid Glass clock, media player at the bottom
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        boolean song = title != null, pl = playing();
        if (art != null && song) { c.drawRect(0, 0, DW, 200, fullTop); c.drawRect(0, 420, DW, DH, fullBot); }
        if (battery >= 0) {
            float bx = DW - NP_M - Gfx.BAT_W - 6;
            if (wifiOn && !ipLabel.isEmpty()) Gfx.glassGlyph(c, "wifi", bx - (charging ? 40 : 26), 43, 26, bgBlur(), screen, false);
            Gfx.battery(c, bx, 43, battery, charging, Color.WHITE);   // plain, so the number inside stays readable
        }
        boolean small = lockClock == 1;
        TextPaint d = Gfx.text(Gfx.SEMI, small ? 28 : 32, Color.WHITE); d.setTextAlign(Paint.Align.CENTER);
        Gfx.glassText(c, dateStr, DW / 2, small ? 92 : 104, d, bgBlur(), screen, false);
        TextPaint tp = Gfx.text(Gfx.BOLD, small ? 104 : 196, Color.WHITE); tp.setTextAlign(Paint.Align.CENTER);
        float ty = small ? 196 : 296;
        Gfx.glassText(c, timeStr, DW / 2, ty, tp, bgBlur(), screen, false);
        if (charging) {
            TextPaint ch = Gfx.text(Gfx.SEMI, 22, notCharging ? 0xffff9f0a : 0xff30d158); ch.setTextAlign(Paint.Align.CENTER);
            ch.setShadowLayer(8, 0, 1, 0x66000000);
            c.drawText((notCharging ? "Not Charging · " : "Charging · ") + battery + "%", DW / 2, ty + (small ? 44 : 52), ch);
        }

        if (song) {
            // media player: glass card with art, title, quality, progress and controls
            RectF w = new RectF(DW / 2 - 320, 452, DW / 2 + 320, 682);
            Gfx.glass(c, w, 44, bgBlur(), screen, true, 1f);
            RectF ar = new RectF(w.left + 22, w.top + 22, w.left + 94, w.top + 94);
            if (art != null) Gfx.round(c, art, ar, 14, 255);
            else { Gfx.pill(c, ar, 14, 0x26ffffff); Gfx.glyph(c, "music", ar.centerX(), ar.centerY(), 36, 0xccffffff); }
            float tx = ar.right + 18, badgeW = 0;
            TextPaint tt = Gfx.text(Gfx.SEMI, 27, Color.WHITE), aa = Gfx.text(Gfx.MED, 22, 0xb3ffffff);
            float tw = w.right - 26 - tx;
            c.drawText(Gfx.fit(title, tt, tw), tx, w.top + 52, tt);
            c.drawText(Gfx.fit(artist(), aa, tw), tx, w.top + 84, aa);
            // progress with times
            float pl0 = w.left + 26, pr0 = w.right - 26, py = w.top + 122;
            Gfx.pill(c, new RectF(pl0, py - 3, pr0, py + 3), 3, 0x40ffffff);
            Gfx.pill(c, new RectF(pl0, py - 3, pl0 + (pr0 - pl0) * progress(), py + 3), 3, 0xf2ffffff);
            TextPaint tm = Gfx.text(Gfx.SEMI, 17, 0x99ffffff);
            String ta = mmss(position()), tb = "-" + mmss(Math.max(0, duration() - position()));
            c.drawText(ta, pl0, py + 26, tm);
            tm.setTextAlign(Paint.Align.RIGHT); c.drawText(tb, pr0, py + 26, tm);
            drawBadge(c, w.centerX(), py + 20, 1, 0.8f, (pr0 - pl0) - 160);
            // controls
            float cy = w.bottom - 42;
            Gfx.skip(c, w.centerX() - 120, cy, 44, Color.WHITE, false);
            if (pl) Gfx.pause(c, w.centerX(), cy, 52, Color.WHITE); else Gfx.play(c, w.centerX() + 4, cy, 52, Color.WHITE);
            Gfx.skip(c, w.centerX() + 120, cy, 44, Color.WHITE, true);
        } else {
            TextPaint s2 = Gfx.text(Gfx.MED, 22, 0xb3ffffff); s2.setTextAlign(Paint.Align.CENTER);
            c.drawText("Press START to play music", DW / 2, 640, s2);
        }
        // bottom: unlock hint above an iOS home bar
        TextPaint u2 = Gfx.text(Gfx.MED, 20, 0xb3ffffff); u2.setTextAlign(Paint.Align.CENTER);
        u2.setShadowLayer(8, 0, 1, 0x66000000);
        c.drawText("Press A to unlock", DW / 2, 726, u2);
        Gfx.pill(c, new RectF(DW / 2 - 70, 746, DW / 2 + 70, 752), 3, 0xccffffff);
        return false;
    }

    // NOW PLAYING --------------------------------------------------------

    void drawNow(Canvas c) {
        lyrAnim = false;
        if (npStyle == 1 && metaStr(MediaMetadata.METADATA_KEY_TITLE) != null) { drawStatus(c, Color.WHITE, true, 52); drawNowClassic(c); return; }
        drawStatus(c, Color.WHITE, true, 52);
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        if (title == null) {
            TextPaint t = Gfx.text(Gfx.BOLD, 40, Color.WHITE); t.setTextAlign(Paint.Align.CENTER);
            c.drawText("Not Playing", DW / 2, 360, t);
            TextPaint s = Gfx.text(Gfx.MED, 24, 0xaaffffff); s.setTextAlign(Paint.Align.CENTER);
            c.drawText(msm == null ? "Pod needs notification access to see music" : "Press START or A to open Symfonium", DW / 2, 410, s);
            return;
        }
        if (npStyle == 2) { drawNowFull(c, title); return; }
        if (npStyle == 4) { drawNow27(c, title); return; }
        if (npStyle == 3) { drawNowLyrics(c, title); return; }
        // Album-art widget (Pinterest refs): art fills a rounded square inside a glass frame, controls on top
        float sc = 0.94f + 0.06f * artScale;
        RectF card = new RectF(DW / 2 - 300 * sc, 384 - 300 * sc, DW / 2 + 300 * sc, 384 + 300 * sc);
        RectF frame = new RectF(card.left - 14, card.top - 14, card.right + 14, card.bottom + 14);
        Gfx.glass(c, frame, 66, bgBlur(), screen, true, 1f);
        if (art != null) Gfx.round(c, art, card, 54, 255);
        else { Gfx.pill(c, card, 54, 0xff2c2c30); Gfx.glyph(c, "music", card.centerX(), card.centerY() - 40, 140, 0x55ffffff); }
        shadeTop.getShader(); c.save(); c.translate(card.left, card.top); c.scale(card.width() / 600f, card.height() / 600f);
        c.drawRoundRect(0, 0, 600, 600, 54 * 600 / card.width(), 54 * 600 / card.height(), shadeCard);
        c.restore();
        float k = card.width() / 600f, L = card.left, T = card.top;

        npChip(c, title, L + 22, T + 22, 150 * k);
        npButtons(c);
        npProgress(c, L + 36, card.right - 36, npPos(1, 0)[1]);
        npTransport(c);
        drawRouteLine(c, DW / 2, 748, 1, Gfx.text(Gfx.MED, NP_CAP, 0xb3ffffff), npExtra(true), 940);
    }

    final Paint shadeCard = new Paint(Paint.ANTI_ALIAS_FLAG) {{
        setShader(new LinearGradient(0, 0, 0, 600, new int[]{0x66000000, 0x00000000, 0x00000000, 0xb3000000},
                new float[]{0f, 0.28f, 0.55f, 1f}, Shader.TileMode.CLAMP)); }};
    final Paint shadeTop = shadeCard;

    // LYRICS NOW PLAYING (Apple Music on a big screen: art + controls left, synced lyrics right) ----

    static final float LX = 236;   // centre of the left column
    static class Lyr { long t; String s; Lyr(long t, String s) { this.t = t; this.s = s; } }
    List<Lyr> lyr; boolean lyrSynced, lyrAnim; String lyrKey = "", lyrState = "", lyrWrapKey;
    List<String[]> lyrWrap; float lyrOff = -1; TextPaint lyrDim;
    final java.util.HashMap<String, Object[]> lyrCache = new java.util.HashMap<>();

    @SuppressWarnings("unchecked")
    void ensureLyrics(final String title, final String artist, final long dur) {
        final String key = title + "|" + artist;
        if (key.equals(lyrKey)) return;
        lyrKey = key; lyr = null; lyrWrap = null; lyrOff = -1;
        Object[] hit = lyrCache.get(key);
        if (hit != null) { lyr = (List<Lyr>) hit[0]; lyrSynced = (Boolean) hit[1]; lyrState = (String) hit[2]; return; }
        lyrState = "Loading lyrics…";
        final String album = metaStr(MediaMetadata.METADATA_KEY_ALBUM);
        new Thread(() -> {
            final Object[] r = fetchLyrics(title, artist, album, dur);
            ui.post(() -> {
                lyrCache.put(key, r);
                if (key.equals(lyrKey)) { lyr = (List<Lyr>) r[0]; lyrSynced = (Boolean) r[1]; lyrState = (String) r[2]; lyrWrap = null; lyrOff = -1; }
                invalidate();
            });
        }).start();
    }

    static String http(String u) throws Exception {
        java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
        h.setConnectTimeout(8000); h.setReadTimeout(10000);
        h.setRequestProperty("User-Agent", "SaranPod (https://github.com/SirSharanChakradhar/SaranPod)");
        if (h.getResponseCode() != 200) return null;
        StringBuilder sb = new StringBuilder();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(h.getInputStream(), "UTF-8"))) {
            for (String l; (l = r.readLine()) != null; ) sb.append(l).append('\n');
        }
        return sb.toString();
    }

    static String enc(String s) { try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }

    /** Lyrics from LRCLIB (free, no key; the same source LRCGET uses). Returns {list, synced, status}. */
    static Object[] fetchLyrics(String title, String artist, String album, long dur) {
        String a1 = artist.split(",| & | feat\\.? | ft\\.? | x ")[0].trim();
        String t1 = title.replaceAll("\\s*[\\(\\[].*?[\\)\\]]", "").replaceAll("\\s+-\\s+.*$", "").trim();
        try {
            if (dur > 0) {
                String b = http("https://lrclib.net/api/get?track_name=" + enc(title) + "&artist_name=" + enc(artist)
                        + (album != null ? "&album_name=" + enc(album) : "") + "&duration=" + dur / 1000);
                if (b != null) { Object[] r = parseLrclib(new org.json.JSONObject(b)); if (r != null) return r; }
            }
            String b = http("https://lrclib.net/api/search?track_name=" + enc(t1) + "&artist_name=" + enc(a1));
            if (b != null) {
                org.json.JSONArray arr = new org.json.JSONArray(b);
                org.json.JSONObject best = null; double bestD = 1e9;
                for (int pass = 0; pass < 2 && best == null; pass++)
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject j = arr.getJSONObject(i);
                        if (pass == 0 && j.isNull("syncedLyrics")) continue;
                        if (pass == 1 && j.isNull("plainLyrics")) continue;
                        double d = dur > 0 ? Math.abs(j.optDouble("duration", 0) - dur / 1000.0) : i;
                        if (d < bestD) { bestD = d; best = j; }
                    }
                if (best != null) { Object[] r = parseLrclib(best); if (r != null) return r; }
            }
            // last try: title only, accepted only when the song length matches (artist names differ between libraries)
            if (dur > 0) {
                b = http("https://lrclib.net/api/search?q=" + enc(t1));
                if (b != null) {
                    org.json.JSONArray arr = new org.json.JSONArray(b);
                    org.json.JSONObject best = null; double bestD = 3.01;
                    for (int i = 0; i < arr.length(); i++) {
                        org.json.JSONObject j = arr.getJSONObject(i);
                        if (j.isNull("syncedLyrics") && j.isNull("plainLyrics")) continue;
                        double d = Math.abs(j.optDouble("duration", 0) - dur / 1000.0) + (j.isNull("syncedLyrics") ? 1 : 0);
                        if (d < bestD) { bestD = d; best = j; }
                    }
                    if (best != null) { Object[] r = parseLrclib(best); if (r != null) return r; }
                }
            }
            return new Object[]{null, false, "No lyrics for this song"};
        } catch (Throwable t) {
            return new Object[]{null, false, "Lyrics need the internet"};
        }
    }

    static Object[] parseLrclib(org.json.JSONObject j) {
        if (j.optBoolean("instrumental")) return new Object[]{null, false, "♪  Instrumental"};
        List<Lyr> out = new ArrayList<>();
        if (!j.isNull("syncedLyrics")) {
            java.util.regex.Pattern ts = java.util.regex.Pattern.compile("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]");
            for (String line : j.optString("syncedLyrics").split("\n")) {
                java.util.regex.Matcher m = ts.matcher(line);
                List<Long> times = new ArrayList<>(); int end = 0;
                while (m.find()) { times.add((long) (Integer.parseInt(m.group(1)) * 60000L + Double.parseDouble(m.group(2)) * 1000)); end = m.end(); }
                String text = line.substring(end).trim();
                for (long t : times) out.add(new Lyr(t, text.isEmpty() ? "♪" : text));
            }
            java.util.Collections.sort(out, (x, y) -> Long.compare(x.t, y.t));
            if (!out.isEmpty()) return new Object[]{out, true, ""};
        }
        if (!j.isNull("plainLyrics")) {
            for (String line : j.optString("plainLyrics").split("\n")) if (!line.trim().isEmpty()) out.add(new Lyr(-1, line.trim()));
            if (!out.isEmpty()) return new Object[]{out, false, ""};
        }
        return null;
    }

    static String[] wrap(String s, Paint p, float w) {
        List<String> rows = new ArrayList<>(); StringBuilder cur = new StringBuilder();
        for (String word : s.split(" ")) {
            String t = cur.length() == 0 ? word : cur + " " + word;
            if (p.measureText(t) > w && cur.length() > 0) { rows.add(cur.toString()); cur = new StringBuilder(word); }
            else { cur.setLength(0); cur.append(t); }
        }
        if (cur.length() > 0) rows.add(cur.toString());
        return rows.toArray(new String[0]);
    }

    void drawNowLyrics(Canvas c, String title) {
        c.drawColor(0x40000000);
        float sz = 250;
        RectF ar = new RectF(LX - sz / 2, 84, LX + sz / 2, 84 + sz);
        Gfx.shadow(c, ar, 22, 3f);
        if (art != null) Gfx.round(c, art, ar, 22, 255);
        else { Gfx.pill(c, ar, 22, 0xff2c2c30); Gfx.glyph(c, "music", LX, ar.centerY(), 90, 0x66ffffff); }
        TextPaint tt = Gfx.text(Gfx.BOLD, NP_TITLE, Color.WHITE); tt.setTextAlign(Paint.Align.CENTER);
        TextPaint aa = Gfx.text(Gfx.MED, NP_SUB, 0xb3ffffff); aa.setTextAlign(Paint.Align.CENTER);
        c.drawText(Gfx.fit(title, tt, 2 * (LX - NP_M)), LX, 384, tt);
        c.drawText(Gfx.fit(artist(), aa, 2 * (LX - NP_M)), LX, 416, aa);
        npProgress(c, NP_M, 2 * LX - NP_M, npPos(1, 0)[1]);
        npTransport(c);
        npButtons(c);
        drawRouteLine(c, 500, 52, 0, Gfx.text(Gfx.SEMI, 21, 0xb3ffffff), playerName(), 300);
        ensureLyrics(title, artist(), duration());
        drawLyrics(c, 500, DW - 48);
    }

    TextPaint lyrFadeP;

    void drawLyrics(Canvas c, float x0, float x1) {
        List<Lyr> L = lyr;
        if (L == null || L.isEmpty()) {
            TextPaint m = Gfx.text(Gfx.BOLD, 28, 0x80ffffff);
            c.drawText(lyrState.isEmpty() ? "No lyrics for this song" : lyrState, x0, 392, m);
            return;
        }
        TextPaint on = Gfx.text(Gfx.BOLD, 38, Color.WHITE);
        if (lyrWrap == null || !lyrKey.equals(lyrWrapKey)) {
            lyrWrap = new ArrayList<>();
            for (Lyr l : L) lyrWrap.add(wrap(l.s, on, x1 - x0));
            lyrWrapKey = lyrKey;
        }
        long pos = position();
        int cur = 0;
        if (lyrSynced) { for (int i = 0; i < L.size(); i++) { if (L.get(i).t <= pos + 250) cur = i; else break; } }
        else cur = Math.round(progress() * (L.size() - 1));
        float lh = 48, gap = 26, acc = 0;
        float[] ys = new float[L.size()];
        for (int i = 0; i < L.size(); i++) { ys[i] = acc; acc += lyrWrap.get(i).length * lh + gap; }
        float target = ys[cur];
        if (lyrOff < 0) lyrOff = target;
        else if (Math.abs(target - lyrOff) > 0.5f) { lyrOff += (target - lyrOff) * 0.16f; lyrAnim = true; }
        else lyrOff = target;
        float base = 300 - lyrOff;
        if (lyrDim == null) lyrDim = new TextPaint(on);   // own paint: Gfx.text returns one shared paint per size
        TextPaint off = lyrDim;
        c.save(); c.clipRect(x0 - 20, 76, DW, DH);
        for (int i = 0; i < L.size(); i++) {
            String[] rows = lyrWrap.get(i);
            float y = base + ys[i];
            if (y > DH + 40) break;
            if (y + rows.length * lh < 60) continue;
            Paint p = on;
            if (i != cur) {
                int d = Math.abs(i - cur);
                int al = i < cur ? Math.max(0x1a, 0x40 - d * 8) : Math.max(0x22, 0x66 - d * 10);
                off.setColor((al << 24) | 0xffffff); p = off;
            }
            for (int r = 0; r < rows.length; r++) {
                float ry = y + lh * (r + 1) - 8;
                if (ry < 150) {   // fade out under the status row instead of being cut off by it
                    if (ry < 100) continue;
                    if (lyrFadeP == null) lyrFadeP = new TextPaint(on);
                    lyrFadeP.setColor(p.getColor()); lyrFadeP.setAlpha((int) (Color.alpha(p.getColor()) * (ry - 100) / 50f));
                    c.drawText(rows[r], x0, ry, lyrFadeP);
                } else c.drawText(rows[r], x0, ry, p);
            }
        }
        c.restore();
        if (!lyrSynced) { TextPaint n = Gfx.text(Gfx.MED, 18, 0x66ffffff); c.drawText("Lyrics not time-synced", x0, DH - 24, n); }
    }

    // FULL-SCREEN NOW PLAYING (album card style stretched edge to edge for the Brick) ----

    final Paint fullTop = new Paint() {{ setShader(new LinearGradient(0, 0, 0, 200, 0x99000000, 0x00000000, Shader.TileMode.CLAMP)); }};
    final Paint fullBot = new Paint() {{ setShader(new LinearGradient(0, 420, 0, 768, 0x00000000, 0xd9000000, Shader.TileMode.CLAMP)); }};

    void drawNowFull(Canvas c, String title) {
        if (art != null) artBackdrop(c, 0.5f);
        c.drawRect(0, 0, DW, 200, fullTop);
        c.drawRect(0, 420, DW, DH, fullBot);
        drawStatus(c, Color.WHITE, true, 52);
        npChip(c, title, NP_M, 120 - NP_BTN, 400);
        npButtons(c);
        float py = npPos(1, 0)[1];
        drawRouteLine(c, DW / 2, py - 28, 1, Gfx.text(Gfx.MED, NP_CAP, 0xb3ffffff), npExtra(true), DW - 2 * NP_M);
        npProgress(c, NP_M, DW - NP_M, py);
        npTransport(c);
    }

    // iOS 27 NOW PLAYING (landscape Apple Music): blurred art behind, big art left, controls right ----

    final Paint n27Shade = new Paint() {{ setColor(0x59000000); }};

    void drawNow27(Canvas c, String title) {
        c.drawRect(0, 0, DW, DH, n27Shade);                    // deepen the blurred art so white reads
        drawStatus(c, Color.WHITE, true, 52);
        // artwork: shrinks a little when paused, like Apple Music
        float size = N27_ART * (0.88f + 0.12f * artScale), acx = NP_M + N27_ART / 2, acy = 384 + 8;
        RectF ar = new RectF(acx - size / 2, acy - size / 2, acx + size / 2, acy + size / 2);
        Gfx.shadow(c, ar, 30, 3f);
        if (art != null) Gfx.round(c, art, ar, 30, 255);
        else { Gfx.pill(c, ar, 30, 0xff2c2c30); Gfx.glyph(c, "music", acx, acy, 130, 0x66ffffff); }

        float x = N27_X, w = DW - NP_M - x;
        // title + artist, left-aligned like iOS
        TextPaint tt = Gfx.text(Gfx.BOLD, 36, Color.WHITE), aa = Gfx.text(Gfx.SEMI, 27, 0xb3ffffff);
        c.drawText(Gfx.fit(title, tt, w), x, 236, tt);
        c.drawText(Gfx.fit(artist(), aa, w), x, 276, aa);
        String alb = metaStr(MediaMetadata.METADATA_KEY_ALBUM);
        if (alb != null && !alb.equalsIgnoreCase(artist()) && !alb.equalsIgnoreCase(title)) {
            TextPaint ap = Gfx.text(Gfx.MED, NP_SUB, 0x80ffffff);
            c.drawText(Gfx.fit(alb, ap, w), x, 310, ap);
        }

        npProgress(c, x, DW - NP_M, npPos(1, 0)[1]);
        npTransport(c);

        // volume slider (the Brick's volume buttons move it)
        float vy = 590, vl = x + 40, vr = DW - NP_M - 40;
        Gfx.glyph(c, "speaker", x + 12, vy, 26, 0x99ffffff);
        Gfx.glyph(c, "speaker", DW - NP_M - 12, vy, 30, 0xccffffff);
        Gfx.pill(c, new RectF(vl, vy - 3.5f, vr, vy + 3.5f), 3.5f, 0x40ffffff);
        Gfx.pill(c, new RectF(vl, vy - 3.5f, vl + (vr - vl) * volume(), vy + 3.5f), 3.5f, 0xe6ffffff);

        npButtons(c);
        // where the sound goes, under the art
        drawRouteLine(c, acx, 690 + 8, 1, Gfx.text(Gfx.MED, NP_CAP, 0xb3ffffff), playerName(), N27_ART);
    }

    // CLASSIC NOW PLAYING (Apple Music style: art left, everything else centred on the right) ----

    void drawNowClassic(Canvas c) {
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        float size = 420 * artScale, cx = NP_M + 210, cy = 330;
        RectF ar = new RectF(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2);
        Gfx.shadow(c, ar, 26, 3f);
        if (art != null) Gfx.round(c, art, ar, 26, 255);
        else { Gfx.pill(c, ar, 26, 0xff2c2c30); Gfx.glyph(c, "music", cx, cy, 120, 0x66ffffff); }
        float w = DW - NP_M - CL_X;
        TextPaint tt = Gfx.text(Gfx.BOLD, 38, Color.WHITE); tt.setTextAlign(Paint.Align.CENTER);
        TextPaint aa = Gfx.text(Gfx.SEMI, 28, 0xccffffff); aa.setTextAlign(Paint.Align.CENTER);
        TextPaint al = Gfx.text(Gfx.MED, NP_SUB, 0x99ffffff); al.setTextAlign(Paint.Align.CENTER);
        c.drawText(Gfx.fit(title, tt, w), CL_C, 186, tt);
        c.drawText(Gfx.fit(artist(), aa, w), CL_C, 230, aa);
        c.drawText(Gfx.fit(metaStr(MediaMetadata.METADATA_KEY_ALBUM), al, w), CL_C, 266, al);
        npTransport(c);
        npButtons(c);
        npProgress(c, NP_M, DW - NP_M, npPos(1, 0)[1]);
        drawRouteLine(c, DW / 2, 724, 1, Gfx.text(Gfx.MED, NP_CAP, 0xa6ffffff), npExtra(false), DW - 2 * NP_M);
    }

    // WIDGETS (iPhone "Today" page, left of Home) ----------------------------

    static RectF cell(int col, int row, int w, int h) {
        float x = 68 + col * 228, y = 84 + row * 228;
        return new RectF(x, y, x + w * 228 - 24, y + h * 228 - 24);
    }
    final List<Tile> widgets = new ArrayList<Tile>() {{
        add(new Tile("music", cell(0, 0, 2, 2)));      // large
        add(new Tile("weather", cell(2, 0, 2, 1)));    // medium
        add(new Tile("clock", cell(2, 1, 1, 1)));      // small
        add(new Tile("battery", cell(3, 1, 1, 1)));
        add(new Tile("calendar", cell(0, 2, 1, 1)));
        add(new Tile("moon", cell(1, 2, 1, 1)));
        add(new Tile("timer", cell(2, 2, 1, 1)));
        add(new Tile("storage", cell(3, 2, 1, 1)));
    }};
    int widSel = 0;

    int moveIn(List<Tile> list, int sel, int dx, int dy) {
        RectF cur = list.get(sel).r;
        float cx = cur.centerX(), cy = cur.centerY();
        int best = -1; double bestD = 1e9;
        for (int i = 0; i < list.size(); i++) {
            if (i == sel) continue;
            RectF r = list.get(i).r;
            boolean okDir = dx != 0 ? (dx > 0 ? r.left >= cur.right - 4 : r.right <= cur.left + 4)
                                    : (dy > 0 ? r.top >= cur.bottom - 4 : r.bottom <= cur.top + 4);
            if (!okDir) continue;
            float ox = r.centerX() - cx, oy = r.centerY() - cy;
            double d = dx != 0 ? Math.abs(ox) + 2.2 * Math.abs(oy) : Math.abs(oy) + 2.2 * Math.abs(ox);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    void widgetAction(String id) {
        switch (id) {
            case "music": go(NOW); break;
            case "timer": ccAction("timer"); break;
            case "battery": ccAction("battery"); break;
            case "storage": ccAction("storage"); break;
            case "weather": fetchWeather(true); break;
        }
    }

    // weather: Open-Meteo (free, no API key); refreshed at most every 30 min. Change these to your city.
    static final String WX_PLACE = "Brisbane", WX_LAT = "-27.47", WX_LON = "153.03", WX_TZ = "Australia%2FBrisbane";
    volatile String wxTemp = "--", wxDesc = "Loading…", wxRange = "", wxRain = ""; volatile int wxCode = -1; volatile boolean wxDay = true;
    volatile String[] wxDays = new String[0]; long wxAt = 0;

    void fetchWeather(boolean force) {
        if (!force && System.currentTimeMillis() - wxAt < 30 * 60000L) return;
        wxAt = System.currentTimeMillis();
        new Thread(() -> {
            try {
                java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(
                        "https://api.open-meteo.com/v1/forecast?latitude=" + WX_LAT + "&longitude=" + WX_LON
                        + "&current=temperature_2m,weather_code,is_day&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                        + "&timezone=" + WX_TZ + "&forecast_days=4").openConnection();
                h.setConnectTimeout(8000); h.setReadTimeout(8000);
                StringBuilder sb = new StringBuilder();
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(h.getInputStream()))) {
                    for (String l; (l = r.readLine()) != null; ) sb.append(l);
                }
                org.json.JSONObject j = new org.json.JSONObject(sb.toString());
                org.json.JSONObject cur = j.getJSONObject("current"), d = j.getJSONObject("daily");
                wxTemp = Math.round(cur.getDouble("temperature_2m")) + "°";
                wxCode = cur.getInt("weather_code"); wxDay = cur.optInt("is_day", 1) == 1;
                wxDesc = wxText(wxCode);
                wxRange = "H:" + Math.round(d.getJSONArray("temperature_2m_max").getDouble(0)) + "°  L:" + Math.round(d.getJSONArray("temperature_2m_min").getDouble(0)) + "°";
                wxRain = d.getJSONArray("precipitation_probability_max").optInt(0, 0) + "% rain";
                String[] days = new String[3];
                java.text.SimpleDateFormat in = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US), out = new java.text.SimpleDateFormat("EEE", Locale.getDefault());
                for (int i = 1; i <= 3; i++) {
                    days[i - 1] = out.format(in.parse(d.getJSONArray("time").getString(i))) + "|" + d.getJSONArray("weather_code").getInt(i)
                            + "|" + Math.round(d.getJSONArray("temperature_2m_max").getDouble(i)) + "°";
                }
                wxDays = days;
            } catch (Throwable t) { android.util.Log.w("Pod", "weather " + t); wxDesc = "No connection"; wxAt = 0; }
            ui.post(this::invalidate);
        }).start();
    }

    static String wxText(int c) {
        if (c == 0) return "Clear"; if (c <= 2) return "Partly Cloudy"; if (c == 3) return "Cloudy";
        if (c <= 48) return "Fog"; if (c <= 57) return "Drizzle"; if (c <= 67) return "Rain"; if (c <= 77) return "Snow";
        if (c <= 82) return "Showers"; return "Thunderstorm";
    }

    static String wxGlyph(int c, boolean day) { return c < 0 ? "cloud" : c == 0 ? (day ? "sun" : "moon") : c <= 3 ? "cloud" : c >= 95 ? "storm" : c >= 51 ? "rain" : "cloud"; }

    void drawWidgets(Canvas c) {
        boolean dark = dark();
        int fg = dark ? Color.WHITE : 0xff111114;
        drawStatus(c, fg, true, 52);
        for (int i = 0; i < widgets.size(); i++) {
            Tile t = widgets.get(i);
            boolean foc = i == widSel;
            // iOS 27: the chosen widget lifts a little (bigger, soft shadow, bright rim) instead of a thick ring
            c.save();
            if (foc) { c.scale(1.045f, 1.045f, t.r.centerX(), t.r.centerY()); Gfx.shadow(c, t.r, 46, 2.2f); }
            Gfx.glass(c, t.r, 46, bgBlur(), screen, true, 1f);
            if (foc) c.drawRoundRect(t.r, 46, 46, Gfx.icon(0xd9ffffff, 3f));
            switch (t.id) {
                case "clock": wClock(c, t.r); break;
                case "weather": wWeather(c, t.r); break;
                case "music": wMusic(c, t.r); break;
                case "calendar": wCalendar(c, t.r); break;
                case "battery": wBattery(c, t.r); break;
                case "moon": wMoon(c, t.r); break;
                case "timer": wTimer(c, t.r); break;
                case "storage": wStorage(c, t.r); break;
            }
            c.restore();
        }
    }

    void wClock(Canvas c, RectF r) {   // iOS small analog clock
        float cx = r.centerX(), cy = r.centerY(), R = r.width() / 2 - 14;
        dotPaint.setColor(0xfff2f2f7); c.drawCircle(cx, cy, R, dotPaint);
        Paint tk = Gfx.icon(0xff1c1c1e, 3f);
        for (int i = 0; i < 12; i++) {
            double a = Math.PI * 2 * i / 12; float o = R - 8, in = R - (i % 3 == 0 ? 22 : 15);
            c.drawLine(cx + (float) Math.sin(a) * in, cy - (float) Math.cos(a) * in, cx + (float) Math.sin(a) * o, cy - (float) Math.cos(a) * o, tk);
        }
        Calendar k = Calendar.getInstance();
        float m = k.get(Calendar.MINUTE), h = k.get(Calendar.HOUR) + m / 60f;
        double ha = Math.PI * 2 * h / 12, ma = Math.PI * 2 * m / 60;
        Paint hp = Gfx.icon(0xff1c1c1e, 8f);
        c.drawLine(cx, cy, cx + (float) Math.sin(ha) * R * 0.5f, cy - (float) Math.cos(ha) * R * 0.5f, hp);
        hp.setStrokeWidth(5f);
        c.drawLine(cx, cy, cx + (float) Math.sin(ma) * R * 0.78f, cy - (float) Math.cos(ma) * R * 0.78f, hp);
        dotPaint.setColor(0xffff9f0a); c.drawCircle(cx, cy, 7, dotPaint);
        TextPaint t = Gfx.text(Gfx.SEMI, 16, 0x99000000); t.setTextAlign(Paint.Align.CENTER);
        c.drawText("BNE", cx, cy + R * 0.48f, t);
    }

    final Paint skyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    void wWeather(Canvas c, RectF r) {   // iOS medium weather, on its sky colour
        int top, bot;
        boolean rain = wxCode >= 51, cloud = wxCode >= 2 && !rain;
        if (rain) { top = wxDay ? 0xff3d4a5c : 0xff161d29; bot = wxDay ? 0xff66768a : 0xff2e3747; }
        else if (cloud) { top = wxDay ? 0xff5f7186 : 0xff1b2330; bot = wxDay ? 0xff92a3b6 : 0xff384354; }
        else { top = wxDay ? 0xff2f80d9 : 0xff0a1633; bot = wxDay ? 0xff74b8ef : 0xff27396a; }
        skyPaint.setShader(new LinearGradient(0, r.top, 0, r.bottom, top, bot, Shader.TileMode.CLAMP));
        skyPaint.setAlpha(235);
        c.drawRoundRect(r, 46, 46, skyPaint);
        TextPaint city = Gfx.text(Gfx.SEMI, 22, Color.WHITE);
        c.drawText(WX_PLACE, r.left + 24, r.top + 42, city);
        TextPaint big = Gfx.text(Gfx.REG, 62, Color.WHITE);
        c.drawText(wxTemp, r.left + 20, r.top + 108, big);
        Gfx.glyph(c, wxGlyph(wxCode, wxDay), r.left + 40, r.top + 140, 30, wxCode == 0 && wxDay ? 0xffffd60a : Color.WHITE);
        TextPaint d = Gfx.text(Gfx.SEMI, 19, Color.WHITE), m = Gfx.text(Gfx.MED, 18, 0xb3ffffff);
        c.drawText(Gfx.fit(wxDesc, d, 150), r.left + 24, r.top + 172, d);
        c.drawText(wxRange, r.left + 24, r.bottom - 10, m);
        String[] days = wxDays;
        float x0 = r.left + 210, w = (r.right - 20 - x0) / 3f;
        for (int i = 0; i < days.length; i++) {
            String[] p = days[i].split("\\|");
            float x = x0 + i * w + w / 2;
            TextPaint dn = Gfx.text(Gfx.SEMI, 18, 0xb3ffffff); dn.setTextAlign(Paint.Align.CENTER);
            c.drawText(p[0], x, r.top + 52, dn);
            int code = Integer.parseInt(p[1]);
            Gfx.glyph(c, wxGlyph(code, true), x, r.top + 100, 38, code == 0 ? 0xffffd60a : Color.WHITE);
            TextPaint tp = Gfx.text(Gfx.SEMI, 21, Color.WHITE); tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(p[2], x, r.top + 156, tp);
        }
        if (!wxRain.isEmpty()) { TextPaint rn = Gfx.text(Gfx.MED, 16, 0xff64d2ff); rn.setTextAlign(Paint.Align.RIGHT); c.drawText(wxRain, r.right - 22, r.bottom - 10, rn); }
    }

    void wMusic(Canvas c, RectF r) {
        RectF in = new RectF(r.left + 10, r.top + 10, r.right - 10, r.bottom - 10);
        if (art != null) Gfx.round(c, art, in, 38, 255); else Gfx.pill(c, in, 38, 0x33ffffff);
        c.drawRoundRect(in, 38, 38, shadeCardSmall(in));
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        TextPaint tt = Gfx.text(Gfx.BOLD, 22, Color.WHITE), aa = Gfx.text(Gfx.MED, 18, 0xccffffff);
        c.drawText(Gfx.fit(title == null ? "Not Playing" : title, tt, in.width() - 40), in.left + 20, in.bottom - 62, tt);
        c.drawText(Gfx.fit(title == null ? "Press A" : artist(), aa, in.width() - 40), in.left + 20, in.bottom - 38, aa);
        Gfx.pill(c, new RectF(in.left + 20, in.bottom - 22, in.right - 20, in.bottom - 18), 2, 0x55ffffff);
        Gfx.pill(c, new RectF(in.left + 20, in.bottom - 22, in.left + 20 + (in.width() - 40) * progress(), in.bottom - 18), 2, Color.WHITE);
        if (playing()) Gfx.pause(c, in.right - 34, in.top + 34, 26, Color.WHITE); else Gfx.play(c, in.right - 32, in.top + 34, 26, Color.WHITE);
        if (art == null) Gfx.glyph(c, "music", in.centerX(), in.centerY() - 30, 70, 0x88ffffff);
        if (title != null) drawBadge(c, in.left + 18, in.top + 34, 0, 0.85f);
    }

    final Paint shadeSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
    Paint shadeCardSmall(RectF in) {
        shadeSmall.setShader(new LinearGradient(0, in.top + in.height() * 0.45f, 0, in.bottom, 0x00000000, 0xcc000000, Shader.TileMode.CLAMP));
        return shadeSmall;
    }

    void wCalendar(Canvas c, RectF r) {   // iOS small calendar
        Date now = new Date();
        TextPaint d = Gfx.text(Gfx.SEMI, 22, 0xffff453a);
        c.drawText(new SimpleDateFormat("EEEE", Locale.getDefault()).format(now).toUpperCase(Locale.getDefault()), r.left + 22, r.top + 42, d);
        TextPaint big = Gfx.text(Gfx.REG, 84, Color.WHITE);
        c.drawText(new SimpleDateFormat("d", Locale.getDefault()).format(now), r.left + 18, r.top + 120, big);
        TextPaint ev = Gfx.text(Gfx.SEMI, 18, 0xccffffff);
        c.drawText("No events today", r.left + 22, r.top + 152, ev);
        TextPaint m = Gfx.text(Gfx.MED, 19, 0x99ffffff);
        c.drawText(new SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(now), r.left + 22, r.bottom - 22, m);
    }

    void wBattery(Canvas c, RectF r) {   // iOS small batteries ring
        int lvl = Math.max(0, battery);
        float cx = r.centerX(), cy = r.top + 92, R = 58;
        Paint ring = Gfx.icon(0x2affffff, 12f); c.drawCircle(cx, cy, R, ring);
        ring.setColor(charging ? 0xff30d158 : lvl <= 20 ? 0xffff453a : 0xff30d158); ring.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(new RectF(cx - R, cy - R, cx + R, cy + R), -90, 360f * lvl / 100f, false, ring);
        drawBrick(c, cx, cy, 0.78f);
        TextPaint t = Gfx.text(Gfx.BOLD, 30, Color.WHITE); t.setTextAlign(Paint.Align.CENTER);
        c.drawText(lvl + "%", cx, r.bottom - 22, t);
        if (charging) Gfx.battery(c, r.right - 62, r.top + 30, lvl, true, Color.WHITE);
    }

    void wMoon(Canvas c, RectF r) {   // small moon phase
        double days = (System.currentTimeMillis() / 86400000.0) - 10962.76;
        double age = ((days % 29.530588853) + 29.530588853) % 29.530588853;
        double illum = (1 - Math.cos(2 * Math.PI * age / 29.530588853)) / 2;
        String name = age < 1.85 ? "New Moon" : age < 5.54 ? "Waxing Crescent" : age < 9.23 ? "First Quarter" : age < 12.92 ? "Waxing Gibbous"
                : age < 16.61 ? "Full Moon" : age < 20.3 ? "Waning Gibbous" : age < 23.99 ? "Last Quarter" : age < 27.68 ? "Waning Crescent" : "New Moon";
        float cx = r.centerX(), cy = r.top + 82, rad = 50;
        dotPaint.setColor(0xff3a3a3c); c.drawCircle(cx, cy, rad, dotPaint);
        Path lit = new Path();
        boolean waxing = age < 14.765, gib = illum > 0.5;
        lit.arcTo(new RectF(cx - rad, cy - rad, cx + rad, cy + rad), -90, waxing ? 180 : -180);
        float ex = (float) (rad * Math.abs(1 - 2 * illum));
        lit.arcTo(new RectF(cx - ex, cy - rad, cx + ex, cy + rad), 90, (waxing == gib) ? 180 : -180);
        lit.close();
        dotPaint.setColor(0xfff2f2f7); c.drawPath(lit, dotPaint);
        TextPaint t = Gfx.text(Gfx.SEMI, 20, Color.WHITE), s2 = Gfx.text(Gfx.MED, 17, 0x99ffffff);
        t.setTextAlign(Paint.Align.CENTER); s2.setTextAlign(Paint.Align.CENTER);
        c.drawText(Gfx.fit(name, t, r.width() - 24), cx, r.bottom - 42, t);
        c.drawText(Math.round(illum * 100) + "% lit", cx, r.bottom - 18, s2);
    }

    void wTimer(Canvas c, RectF r) {
        boolean on = sleepAt > 0;
        RectF ic = new RectF(r.left + 24, r.top + 24, r.left + 80, r.top + 80);
        Gfx.pill(c, ic, 28, on ? 0xffff9f0a : 0x33ffffff);
        Gfx.glyph(c, "timer", ic.centerX(), ic.centerY(), 30, Color.WHITE);
        TextPaint t = Gfx.text(Gfx.SEMI, 24, Color.WHITE), s = Gfx.text(Gfx.MED, 19, 0x99ffffff);
        c.drawText("Sleep Timer", r.left + 24, r.bottom - 48, t);
        long left = on ? Math.max(1, (sleepAt - System.currentTimeMillis() + 59999) / 60000) : 0;
        c.drawText(on ? left + " min left" : "Off · A to set", r.left + 24, r.bottom - 20, s);
    }

    void wStorage(Canvas c, RectF r) {
        if (SystemClock.uptimeMillis() - statAt > 60000) {
            try { StatFs st = new StatFs(Environment.getExternalStorageDirectory().getPath()); statFree = st.getAvailableBytes(); statTotal = st.getTotalBytes(); } catch (Throwable ignored) {}
            statAt = SystemClock.uptimeMillis();
        }
        TextPaint big = Gfx.text(Gfx.BOLD, 54, Color.WHITE);
        String gb = (statFree / 1_000_000_000L) + "";
        c.drawText(gb, r.left + 24, r.top + 76, big);
        TextPaint u = Gfx.text(Gfx.SEMI, 21, 0xccffffff);
        c.drawText("GB free", r.left + 24, r.top + 108, u);
        float used = 1f - statFree / (float) Math.max(1, statTotal);
        Gfx.pill(c, new RectF(r.left + 24, r.bottom - 44, r.right - 24, r.bottom - 30), 7, 0x2affffff);
        Gfx.pill(c, new RectF(r.left + 24, r.bottom - 44, r.left + 24 + (r.width() - 48) * Math.max(0.03f, used), r.bottom - 30), 7, 0xff30d158);
        TextPaint s = Gfx.text(Gfx.MED, 18, 0x99ffffff);
        c.drawText("Music & apps", r.left + 26, r.bottom - 58, s);
    }

    // SARAN POD SETTINGS ----------------------------------------------------

    static final String[] SETTINGS = {"Now Playing style", "Appearance", "Wallpaper", "Icon pack", "Button hints", "Hello when waking", "Lock screen on wake", "Apps per row", "Glass", "Lock clock", "Name", "Android Settings"};
    static final String[] GLASS = {"Clear", "Light", "Balanced", "Frosted", "Tinted"};
    static final int[] GLASS_TINT = {45, 85, 120, 165, 210};
    int glassLevel = 2, lockClock, setTop;

    String settingValue(int i) {
        switch (i) {
            case 0: return new String[]{"Album widget", "Classic", "Full screen", "Lyrics", "iOS 27"}[npStyle];
            case 1: return theme == 0 ? "Auto" : theme == 1 ? "Light" : "Dark";
            case 2: return wallName();
            case 3: return packName();
            case 4: return hintMode == 0 ? "Fade away" : hintMode == 1 ? "Always" : "Off";
            case 5: return helloOn ? "On" : "Off";
            case 6: return lockOn ? "On" : "Off";
            case 7: return COLS + "";
            case 8: return GLASS[glassLevel];
            case 9: return lockClock == 0 ? "Large" : "Compact";
            case 10: return podName;
            default: return "";
        }
    }

    void changeSetting(int i, int d) {
        SharedPreferences.Editor e = prefs.edit();
        switch (i) {
            case 0: npStyle = (npStyle + (d > 0 ? 1 : 4)) % 5; e.putInt("npStyle", npStyle); npRow = 2; npCol = 1; break;
            case 1: theme = (theme + (d > 0 ? 1 : 2)) % 3; e.putInt("theme", theme); break;
            case 2: stepWallpaper(d > 0 ? 1 : -1); break;
            case 3: stepIconPack(d > 0 ? 1 : -1); break;
            case 4: hintMode = (hintMode + (d > 0 ? 1 : 2)) % 3; e.putInt("hints", hintMode); hintAt = SystemClock.uptimeMillis(); break;
            case 5: helloOn = !helloOn; e.putBoolean("hello", helloOn); break;
            case 6: lockOn = !lockOn; e.putBoolean("lock", lockOn); break;
            case 7: COLS = COLS == 5 ? 4 : 5; PER = COLS * ROWS; appSel = 0; appAnim = 0; e.putInt("cols", COLS); break;
            case 8: glassLevel = Math.max(0, Math.min(GLASS.length - 1, glassLevel + (d > 0 ? 1 : -1)));
                if (d > 0 && glassLevel == GLASS.length - 1 && Gfx.TINT == GLASS_TINT[glassLevel]) glassLevel = 0;   // A cycles round
                Gfx.TINT = GLASS_TINT[glassLevel]; e.putInt("glass", glassLevel); break;
            case 9: lockClock = 1 - lockClock; e.putInt("lockClock", lockClock); break;
            case 10: askName(); break;
            case 11: openSettings(); break;
        }
        e.apply();
    }

    static final String[] SET_ICON = {"now", "moon", "cloud", "apps", "tv", "heart", "lock", "apps", "cc", "timer", "headphones", "settings"};
    static final int[] SET_COL = {0xffff2d55, 0xff0a84ff, 0xff32ade6, 0xff5e5ce6, 0xff8e8e93, 0xffff375f, 0xffff9f0a, 0xff5856d6, 0xff30b0c7, 0xffff6b22, 0xff34c759, 0xff636366};
    static final String[] SET_INFO = {
            "How the Now Playing screen looks.",
            "Light, Dark, or Auto (dark at night, light by day).",
            "The picture behind the menus when no song art is showing.",
            "The look of the app icons in Apps and the Dock.",
            "The little button chips at the top of each screen.",
            "Say hello in six languages when the Brick wakes up.",
            "Show the lock screen after the screen has been off for 5 s.",
            "How many app icons fit in each row of Apps.",
            "How see-through the Liquid Glass panels are.",
            "The size of the clock on the lock screen.",
            "What this player is called. A to rename.",
            "Open Android's own settings. A to open."};

    /** The choices for a setting, or null when it isn't a short list (wallpaper, icon pack, name). */
    String[] setOptions(int i) {
        switch (i) {
            case 0: return new String[]{"Album widget", "Classic", "Full screen", "Lyrics", "iOS 27"};
            case 1: return new String[]{"Auto", "Light", "Dark"};
            case 4: return new String[]{"Fade away", "Always", "Off"};
            case 7: return new String[]{"4", "5"};
            case 8: return GLASS;
            case 9: return new String[]{"Large", "Compact"};
            default: return null;
        }
    }

    static boolean setIsSwitch(int i) { return i == 5 || i == 6; }

    void iosSwitch(Canvas c, float right, float cy, boolean on, boolean dark) {
        RectF r = new RectF(right - 64, cy - 19, right, cy + 19);
        Gfx.pill(c, r, 19, on ? 0xff34c759 : (dark ? 0x40ffffff : 0x29000000));
        dotPaint.setColor(Color.WHITE);
        c.drawCircle(on ? r.right - 19 : r.left + 19, cy, 16, dotPaint);
    }

    void setIcon(Canvas c, int i, RectF r) {
        Gfx.pill(c, r, r.width() * 0.24f, SET_COL[i]);
        String g = i == 1 ? (theme == 1 ? "sun" : "moon") : SET_ICON[i];
        Gfx.glyph(c, g, r.centerX(), r.centerY(), r.width() * 0.6f, Color.WHITE);
    }

    void drawSettings(Canvas c) {
        boolean dark = dark();
        int fg = dark ? Color.WHITE : 0xff111114, dim = dark ? 0x99ffffff : 0x8a111114;
        drawStatus(c, fg, true, 52);

        // sidebar (iPad style): title, name card, then the settings with coloured icons
        RectF side = new RectF(UI_EDGE, UI_TOP, 452, DH - UI_EDGE);
        Gfx.glass(c, side, UI_R, bgBlur(), screen, dark, 1f);
        TextPaint h = Gfx.text(Gfx.BOLD, 36, fg);
        c.drawText("Settings", side.left + 24, side.top + 50, h);
        RectF prof = new RectF(side.left + 14, side.top + 68, side.right - 14, side.top + 140);
        Gfx.pill(c, prof, 22, dark ? 0x1affffff : 0x80ffffff);
        RectF av = new RectF(prof.left + 12, prof.top + 10, prof.left + 64, prof.bottom - 10);
        Gfx.pill(c, av, 26, 0xff8e8e93);
        TextPaint ini = Gfx.text(Gfx.BOLD, 26, Color.WHITE); ini.setTextAlign(Paint.Align.CENTER);
        c.drawText(podName.isEmpty() ? "?" : podName.substring(0, 1).toUpperCase(Locale.ROOT), av.centerX(), av.centerY() + 9, ini);
        TextPaint pn = Gfx.text(Gfx.SEMI, 23, fg), ps = Gfx.text(Gfx.MED, 17, dim);
        c.drawText(Gfx.fit(podName, pn, prof.right - av.right - 30), av.right + 14, prof.top + 33, pn);
        c.drawText("TrimUI Brick · GammaOS", av.right + 14, prof.top + 57, ps);

        float top = prof.bottom + 12, row = 54;
        final int vis = 9;
        if (setSel < setTop) setTop = setSel;
        if (setSel >= setTop + vis) setTop = setSel - vis + 1;
        setTop = Math.max(0, Math.min(SETTINGS.length - vis, setTop));
        TextPaint lab = Gfx.text(Gfx.MED, 22, fg);
        c.save(); c.clipRect(side.left, top - 2, side.right, side.bottom - 8);
        for (int i = setTop; i < Math.min(SETTINGS.length, setTop + vis); i++) {
            float y = top + (i - setTop) * row, cy = y + row / 2;
            boolean sel = i == setSel;
            if (sel) Gfx.pill(c, new RectF(side.left + 12, y + 3, side.right - 12, y + row - 3), (row - 6) / 2f, 0xff0a84ff);
            setIcon(c, i, new RectF(side.left + 26, cy - 17, side.left + 60, cy + 17));
            lab.setColor(sel ? Color.WHITE : fg);
            c.drawText(Gfx.fit(SETTINGS[i], lab, 230), side.left + 76, cy + 8, lab);
            if (setIsSwitch(i)) {
                TextPaint v = Gfx.text(Gfx.MED, 19, sel ? 0xccffffff : dim); v.setTextAlign(Paint.Align.RIGHT);
                c.drawText(settingValue(i), side.right - 30, cy + 7, v);
            }
        }
        c.restore();
        // scroll hint
        if (SETTINGS.length > vis) {
            float th = side.bottom - 20 - top, kh = th * vis / SETTINGS.length, ky = top + th * setTop / SETTINGS.length;
            Gfx.pill(c, new RectF(side.right - 8, ky, side.right - 4, ky + kh), 2, dark ? 0x40ffffff : 0x33000000);
        }

        // detail pane for the selected setting
        int i = setSel;
        RectF det = new RectF(472, UI_TOP, DW - UI_EDGE, DH - UI_EDGE);
        Gfx.glass(c, det, UI_R, bgBlur(), screen, dark, 1f);
        float cx = det.centerX();
        setIcon(c, i, new RectF(cx - 44, det.top + 34, cx + 44, det.top + 122));
        TextPaint t = Gfx.text(Gfx.BOLD, 32, fg); t.setTextAlign(Paint.Align.CENTER);
        c.drawText(SETTINGS[i], cx, det.top + 168, t);
        TextPaint d = Gfx.text(Gfx.MED, 19, dim); d.setTextAlign(Paint.Align.CENTER);
        c.drawText(Gfx.fit(SET_INFO[i], d, det.width() - 48), cx, det.top + 200, d);

        RectF grp = new RectF(det.left + 24, det.top + 230, det.right - 24, 0);
        int grpCol = dark ? 0x1affffff : 0x99ffffff;
        TextPaint ot = Gfx.text(Gfx.MED, 23, fg);
        String[] opts = setOptions(i);
        if (opts != null) {
            float orow = Math.min(58, (det.bottom - 70 - grp.top) / opts.length);
            grp.bottom = grp.top + orow * opts.length;
            Gfx.pill(c, grp, 20, grpCol);
            String cur = settingValue(i);
            for (int k = 0; k < opts.length; k++) {
                float y = grp.top + k * orow, cy = y + orow / 2;
                c.drawText(opts[k], grp.left + 24, cy + 8, ot);
                if (opts[k].equals(cur)) {   // iOS checkmark
                    Paint ck = Gfx.icon(0xff0a84ff, 4f);
                    float kx = grp.right - 40;
                    c.drawLine(kx - 10, cy, kx - 3, cy + 8, ck); c.drawLine(kx - 3, cy + 8, kx + 11, cy - 9, ck);
                }
                if (k < opts.length - 1) { dotPaint.setColor(dark ? 0x1fffffff : 0x1f000000); c.drawRect(grp.left + 24, y + orow - 1, grp.right, y + orow, dotPaint); }
            }
        } else {
            grp.bottom = grp.top + 64;
            Gfx.pill(c, grp, 20, grpCol);
            float cy = grp.centerY();
            if (setIsSwitch(i)) {
                c.drawText(SETTINGS[i], grp.left + 24, cy + 8, ot);
                iosSwitch(c, grp.right - 20, cy, settingValue(i).equals("On"), dark);
            } else {
                String v = i == SETTINGS.length - 1 ? "Open Android Settings" : settingValue(i);
                c.drawText(Gfx.fit(v, ot, grp.width() - 90), grp.left + 24, cy + 8, ot);
                Paint ch = Gfx.icon(dim, 3f);
                float vx = grp.right - 34;
                c.drawLine(vx - 4, cy - 8, vx + 4, cy, ch); c.drawLine(vx + 4, cy, vx - 4, cy + 8, ch);
            }
        }
        TextPaint hint = Gfx.text(Gfx.MED, 18, dim); hint.setTextAlign(Paint.Align.CENTER);
        c.drawText(i >= 10 ? "A  Open" : setIsSwitch(i) ? "A or ◀ ▶  Turn on / off" : "◀ ▶  Change", cx, det.bottom - 24, hint);
    }

    // APPS ----------------------------------------------------------------

    int COLS = 5, ROWS = 3, PER = 15;

    void drawApps(Canvas c) {
        boolean dark = dark();
        int fg = dark ? Color.WHITE : 0xff111114;
        drawStatus(c, fg, true, 52);
        float pageTarget = appSel / PER;
        float gl = NP_M, gt = UI_TOP, cw = (DW - 2 * gl) / COLS, ch = 172, isz = 112;
        int pages = Math.max(1, (apps.size() + PER - 1) / PER);
        TextPaint lab = Gfx.text(Gfx.MED, 19, fg); lab.setTextAlign(Paint.Align.CENTER);
        TextPaint labSel = Gfx.text(Gfx.SEMI, 19, fg); labSel.setTextAlign(Paint.Align.CENTER);
        if (dark) { lab.setShadowLayer(6, 0, 1, 0x88000000); labSel.setShadowLayer(6, 0, 1, 0x88000000); }
        for (int i = 0; i < apps.size(); i++) {
            int pg = i / PER, k = i % PER;
            float ox = (pg - appAnim) * DW;
            if (Math.abs(ox) >= DW) continue;
            float cx = ox + gl + (k % COLS) * cw + cw / 2, cy = gt + (k / COLS) * ch + 64;
            boolean sel = i == appSel;
            float sz = sel ? isz * 1.12f : isz;
            RectF ir = new RectF(cx - sz / 2, cy - sz / 2 - 6, cx + sz / 2, cy + sz / 2 - 6);
            App a = apps.get(i);
            appTile(c, a, ir, dark, 1f, sel);
            TextPaint lp = sel ? labSel : lab;
            c.drawText(Gfx.fit(a.label, lp, cw - 14), cx, ir.bottom + 30, lp);
        }
        // page dots in a small glass capsule (iOS 27)
        float dy = 608, dw = pages * 22 + 22;
        RectF dc = new RectF(DW / 2 - dw / 2, dy - 15, DW / 2 + dw / 2, dy + 15);
        Gfx.glass(c, dc, 15, bgBlur(), screen, dark, 1f);
        float dx0 = DW / 2 - (pages - 1) * 11;
        for (int i = 0; i < pages; i++) {
            dotPaint.setColor(i == (int) pageTarget ? fg : (dark ? 0x55ffffff : 0x44111114));
            c.drawCircle(dx0 + i * 22, dy, 5.5f, dotPaint);
        }
        // floating capsule mini player, like the iOS 27 Music app
        float bw = 620, bh = 88;
        RectF bar = new RectF(DW / 2 - bw / 2, DH - UI_EDGE - bh, DW / 2 + bw / 2, DH - UI_EDGE);
        Gfx.glass(c, bar, bh / 2, bgBlur(), screen, dark, 1f);
        RectF ar = new RectF(bar.left + 14, bar.top + 12, bar.left + 14 + bh - 24, bar.bottom - 12);
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        if (art != null) Gfx.round(c, art, ar, 14, 255);
        else { Gfx.pill(c, ar, ar.height() / 2, dark ? 0x26ffffff : 0x33000000); Gfx.glyph(c, "music", ar.centerX(), ar.centerY(), 30, Color.WHITE); }
        TextPaint tt = Gfx.text(Gfx.SEMI, 23, fg), aa = Gfx.text(Gfx.MED, 19, dark ? 0x99ffffff : 0x8a111114);
        float tw = bar.right - 190 - (ar.right + 16);
        c.drawText(Gfx.fit(title == null ? "Not Playing" : title, tt, tw), ar.right + 16, bar.top + 40, tt);
        c.drawText(Gfx.fit(title == null ? "START to play" : artist(), aa, tw), ar.right + 16, bar.top + 67, aa);
        float cy = bar.centerY();
        Gfx.skip(c, bar.right - 160, cy, 30, fg, false);
        if (playing()) Gfx.pause(c, bar.right - 102, cy, 36, fg); else Gfx.play(c, bar.right - 98, cy, 36, fg);
        Gfx.skip(c, bar.right - 44, cy, 30, fg, true);
        if (apps.isEmpty()) {
            TextPaint t = Gfx.text(Gfx.SEMI, 26, fg); t.setTextAlign(Paint.Align.CENTER);
            c.drawText("Loading apps…", DW / 2, 360, t);
        }
    }

    // CONTROL CENTRE -------------------------------------------------------

    void drawCC(Canvas c) {
        drawStatus(c, Color.WHITE, true, 52);
        RectF block = new RectF(UI_EDGE, UI_TOP, UI_EDGE + 320, UI_TOP + 300);   // the 2x2 toggle block
        Gfx.glass(c, block, UI_R, bgBlur(), screen, true, 1f);
        for (int i = 0; i < tiles.size(); i++) {
            Tile t = tiles.get(i);
            boolean f = i == ccSel;
            switch (t.id) {
                case "wifi": roundToggle(c, t.r, "wifi", wifiOn, 0xff0a84ff, f); break;
                case "bt": roundToggle(c, t.r, "bt", btOn, 0xff0a84ff, f); break;
                case "theme": roundToggle(c, t.r, theme == 1 ? "sun" : "moon", theme != 0, 0xff5e5ce6, f); break;
                case "lock": roundToggle(c, t.r, "lock", false, 0xffff9f0a, f); break;
                case "media": mediaTile(c, t.r, f); break;
                case "timer": timerTile(c, t.r, f); break;
                case "net": netTile(c, t.r, f); break;
                case "bright": slider(c, t.r, "sun", brightness() / 255f, f); break;
                case "vol": slider(c, t.r, "speaker", volume(), f); break;
                case "battery": batteryTile(c, t.r, f); break;
                case "storage": storageTile(c, t.r, f); break;
            }
        }
        if (tiles.get(ccSel).id.equals("theme")) {   // what the appearance toggle is set to, centred under the block
            TextPaint hint = Gfx.text(Gfx.MED, 18, 0x99ffffff); hint.setTextAlign(Paint.Align.CENTER);
            c.drawText(theme == 0 ? "Appearance: Auto" : theme == 1 ? "Appearance: Light" : "Appearance: Dark", block.centerX(), block.bottom - 6, hint);
        }
    }

    void focusRing(Canvas c, RectF r, float rad, boolean f) {
        if (!f) return;
        Paint ring = Gfx.icon(Color.WHITE, 4f);
        RectF o = new RectF(r.left - 6, r.top - 6, r.right + 6, r.bottom + 6);
        c.drawRoundRect(o, rad + 6, rad + 6, ring);
    }

    void roundToggle(Canvas c, RectF r, String glyph, boolean on, int color, boolean f) {
        float rad = r.width() / 2;
        Gfx.pill(c, r, rad, on ? color : 0x40ffffff);
        Gfx.glyph(c, glyph, r.centerX(), r.centerY(), 50, Color.WHITE);
        focusRing(c, r, rad, f);
    }

    void tile(Canvas c, RectF r, boolean f) {
        Gfx.glass(c, r, UI_R, bgBlur(), screen, true, 1f);
        focusRing(c, r, UI_R, f);
    }

    void mediaTile(Canvas c, RectF r, boolean f) {
        tile(c, r, f);
        String title = metaStr(MediaMetadata.METADATA_KEY_TITLE);
        RectF ar = new RectF(r.left + 22, r.top + 22, r.left + 22 + 92, r.top + 22 + 92);
        if (art != null) Gfx.round(c, art, ar, 16, 255);
        else { Gfx.pill(c, ar, 16, 0x33ffffff); Gfx.glyph(c, "music", ar.centerX(), ar.centerY(), 44, 0xaaffffff); }
        Gfx.glyph(c, route[0], r.right - 42, r.top + 46, 30, 0xccffffff);   // where the sound goes, like AirPlay
        float x = r.left + 24, w = r.width() - 48;
        TextPaint t = Gfx.text(Gfx.SEMI, 26, Color.WHITE), a = Gfx.text(Gfx.MED, 21, 0x99ffffff);
        c.drawText(Gfx.fit(title == null ? "Not Playing" : title, t, w), x, ar.bottom + 40, t);
        c.drawText(Gfx.fit(title == null ? "Symfonium" : artist(), a, w), x, ar.bottom + 70, a);
        float py = r.bottom - 82;
        Gfx.pill(c, new RectF(x, py - 3, r.right - 24, py + 3), 3, 0x33ffffff);
        Gfx.pill(c, new RectF(x, py - 3, x + w * progress(), py + 3), 3, Color.WHITE);
        float cy = r.bottom - 40, cx = r.centerX();
        Gfx.skip(c, cx - 84, cy, 34, Color.WHITE, false);
        if (playing()) Gfx.pause(c, cx, cy, 42, Color.WHITE); else Gfx.play(c, cx + 4, cy, 42, Color.WHITE);
        Gfx.skip(c, cx + 84, cy, 34, Color.WHITE, true);
    }

    void wideControl(Canvas c, RectF r, boolean f, String glyph, boolean on, int color, String l1, String l2) {
        tile(c, r, f);
        float d = 72;
        RectF ic = new RectF(r.left + 22, r.centerY() - d / 2, r.left + 22 + d, r.centerY() + d / 2);
        Gfx.pill(c, ic, d / 2, on ? color : 0x33ffffff);
        Gfx.glyph(c, glyph, ic.centerX(), ic.centerY() - (glyph.equals("wifi") ? 2 : 0), 36, Color.WHITE);
        float x = ic.right + 18, w = r.right - 20 - x;
        TextPaint t = Gfx.text(Gfx.SEMI, 25, Color.WHITE), s = Gfx.text(Gfx.MED, 20, 0x99ffffff);
        c.drawText(Gfx.fit(l1, t, w), x, r.centerY() - 4, t);
        c.drawText(Gfx.fit(l2, s, w), x, r.centerY() + 26, s);
    }

    void timerTile(Canvas c, RectF r, boolean f) {
        boolean on = sleepAt > 0;
        long left = on ? Math.max(1, (sleepAt - System.currentTimeMillis() + 59999) / 60000) : 0;
        wideControl(c, r, f, "timer", on, 0xffff9f0a, "Sleep Timer", on ? left + " min left" : "Off  ·  A to set");
    }

    void netTile(Canvas c, RectF r, boolean f) {
        wideControl(c, r, f, "wifi", wifiOn, 0xff0a84ff, !wifiOn ? "Wi-Fi" : netLabel.isEmpty() ? "Wi-Fi" : netLabel,
                !wifiOn ? "Off" : ipLabel.isEmpty() ? "Not connected" : ipLabel);
    }

    void slider(Canvas c, RectF r, String glyph, float v, boolean f) {
        float rad = r.width() / 2;   // iOS 27 sliders are full capsules
        Gfx.glass(c, r, rad, bgBlur(), screen, true, 1f);
        float top = r.bottom - r.height() * Math.max(0, Math.min(1, v));
        c.save(); c.clipRect(r.left, top, r.right, r.bottom);   // rect clip is cheap
        c.drawRoundRect(r, rad, rad, fillWhite);
        c.restore();
        Gfx.glyph(c, glyph, r.centerX(), r.bottom - 60, 46, v > 0.18f ? 0xff3a3a3c : Color.WHITE);
        if (f) {
            TextPaint pct = Gfx.text(Gfx.SEMI, 22, v > 0.85f ? 0xff3a3a3c : 0xccffffff); pct.setTextAlign(Paint.Align.CENTER);
            c.drawText(Math.round(v * 100) + "%", r.centerX(), r.top + 56, pct);
        }
        focusRing(c, r, rad, f);
    }

    final Paint fillWhite = new Paint(Paint.ANTI_ALIAS_FLAG) {{ setColor(0xf2ffffff); }};

    void batteryTile(Canvas c, RectF r, boolean f) {
        tile(c, r, f);
        int lvl = Math.max(0, battery);
        float rr = 70, cx = r.centerX(), cy = r.top + 30 + rr + 10;
        Paint ring = Gfx.icon(0x2effffff, 14f);
        c.drawCircle(cx, cy, rr, ring);
        ring.setColor(lvl <= 20 ? 0xffff453a : charging ? 0xff30d158 : Color.WHITE); ring.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(new RectF(cx - rr, cy - rr, cx + rr, cy + rr), -90, 3.6f * lvl, false, ring);
        drawBrick(c, cx, cy, 1f);
        if (charging) {
            android.graphics.Path bolt = new android.graphics.Path();
            float bx = cx + rr * 0.74f, by = cy - rr * 0.74f;
            bolt.moveTo(bx + 3, by - 15); bolt.lineTo(bx - 8, by + 2); bolt.lineTo(bx - 1, by + 2);
            bolt.lineTo(bx - 3, by + 15); bolt.lineTo(bx + 8, by - 2); bolt.lineTo(bx + 1, by - 2); bolt.close();
            dotPaint.setColor(0xff30d158); c.drawPath(bolt, dotPaint);
        }
        TextPaint big = Gfx.text(Gfx.BOLD, 52, Color.WHITE); big.setTextAlign(Paint.Align.CENTER);
        c.drawText(lvl + "%", cx, r.bottom - 58, big);
        TextPaint s = Gfx.text(Gfx.MED, 20, 0x99ffffff); s.setTextAlign(Paint.Align.CENTER);
        c.drawText(charging ? podName + " · Charging" : podName, cx, r.bottom - 26, s);
    }

    /** A little Brick: body, screen, d-pad dot and two buttons (scale 1 = 52 x 64). */
    void drawBrick(Canvas c, float cx, float cy, float k) {
        c.drawRoundRect(new RectF(cx - 26 * k, cy - 32 * k, cx + 26 * k, cy + 32 * k), 10 * k, 10 * k, Gfx.icon(Color.WHITE, 4f * k));
        Gfx.pill(c, new RectF(cx - 17 * k, cy - 23 * k, cx + 17 * k, cy + k), 4 * k, Color.WHITE);
        dotPaint.setColor(Color.WHITE);
        c.drawCircle(cx - 11 * k, cy + 17 * k, 4.5f * k, dotPaint); c.drawCircle(cx + 9 * k, cy + 19 * k, 3.5f * k, dotPaint); c.drawCircle(cx + 15 * k, cy + 13 * k, 3.5f * k, dotPaint);
    }

    long statAt = -999999, statFree = 0, statTotal = 1;

    void storageTile(Canvas c, RectF r, boolean f) {
        tile(c, r, f);
        long free = 0, total = 1;
        if (SystemClock.uptimeMillis() - statAt > 60000) {
            try { StatFs s = new StatFs(Environment.getExternalStorageDirectory().getPath()); statFree = s.getAvailableBytes(); statTotal = s.getTotalBytes(); } catch (Throwable ignored) {}
            statAt = SystemClock.uptimeMillis();
        }
        free = statFree; total = Math.max(1, statTotal);
        TextPaint big = Gfx.text(Gfx.BOLD, 80, Color.WHITE);
        c.drawText((free / 1_000_000_000L) + "", r.left + 28, r.top + 112, big);
        TextPaint unit = Gfx.text(Gfx.SEMI, 30, 0xccffffff);
        c.drawText("GB", r.left + 36 + big.measureText((free / 1_000_000_000L) + ""), r.top + 112, unit);
        TextPaint s = Gfx.text(Gfx.MED, 22, 0x99ffffff);
        c.drawText("free of " + Math.round(total / 1e9) + " GB", r.left + 30, r.top + 152, s);
        // dot grid (used vs free), like the reference widgets
        int cols = 10, rows = 4; float used = 1f - free / (float) total;
        float gx = r.left + 32, gy = r.bottom - 150, step = (r.width() - 64) / cols;
        for (int i = 0; i < cols * rows; i++) {
            dotPaint.setColor(i < Math.max(1, Math.round(used * cols * rows)) ? 0xff30d158 : 0x2affffff);
            c.drawCircle(gx + (i % cols) * step + step / 2, gy + (i / cols) * 30 + 10, 9, dotPaint);
        }
    }

    static final String[][] HINTS = {
            {"A", "Open", "START", "Play", "SELECT", "Control"},
            {"✚", "Move", "A", "Select", "VOL", "Volume", "B", "Back"},
            {"A", "Open", "L1 R1", "Page", "B", "Back"},
            {"A", "Toggle", "SELECT", "Close", "B", "Back"},
            {"A", "Unlock", "START", "Play", "L1 R1", "Skip"},
            {"▲▼", "Choose", "◀▶", "Change", "B", "Back"},
            {"✚", "Move", "A", "Open", "B", "Home"},
            {"▲▼", "Choose", "A", "Open", "L1 R1", "Page", "B", "Back"}};

    /** Small button-hint chips, centred in the status row. */
    void drawHints(Canvas c, boolean dark) {
        if (hintMode == 2) return;
        long t = hintMode == 1 ? 0 : SystemClock.uptimeMillis() - hintAt;
        if (t > 3000) return;
        float ha = t < 2400 ? 1f : 1f - (t - 2400) / 600f;
        hintAlpha = ha;
        drawHintChips(c, dark);
    }

    float hintAlpha = 1f;
    static int al(int color, float a) { return ((int) ((color >>> 24) * a) << 24) | (color & 0xffffff); }

    void drawHintChips(Canvas c, boolean dark) {
        String[] h = HINTS[screenId];
        TextPaint key = Gfx.text(Gfx.BOLD, 15, al(dark ? 0xff111114 : Color.WHITE, hintAlpha));
        TextPaint lab = Gfx.text(Gfx.MED, 17, al(dark ? 0xccffffff : 0xb3111114, hintAlpha));
        float total = 0;
        for (int i = 0; i < h.length; i += 2) total += Math.max(26, key.measureText(h[i]) + 16) + 6 + lab.measureText(h[i + 1]) + 18;
        float x = DW / 2 - total / 2, cy = screenId == HOME ? 46 : 44;
        if (screenId == HOME) x = 436 + (DW - 436) / 2 - total / 2;
        if (screenId == HOME && menuSel == menuId.length) h = new String[]{"▲▼", "Move", "A", "Open", "◀", "Menu"};
        for (int i = 0; i < h.length; i += 2) {
            float kw = Math.max(26, key.measureText(h[i]) + 16);
            Gfx.pill(c, new RectF(x, cy - 13, x + kw, cy + 13), 13, al(dark ? 0xd9ffffff : 0xcc111114, hintAlpha));
            c.drawText(h[i], x + (kw - key.measureText(h[i])) / 2, cy + 5.5f, key);
            x += kw + 6;
            c.drawText(h[i + 1], x, cy + 6, lab);
            x += lab.measureText(h[i + 1]) + 18;
        }
    }

    void drawVolumeHud(Canvas c, long now) {
        if (now < toastUntil) {
            TextPaint t = Gfx.text(Gfx.SEMI, 24, Color.WHITE);
            float w = t.measureText(toast) + 56;
            RectF r = new RectF(DW / 2 - w / 2, 96, DW / 2 + w / 2, 150);
            Gfx.glass(c, r, 27, bgBlur(), screen, true, 1f);
            c.drawText(toast, r.left + 28, r.top + 35, t);
        }
        if (now >= volumeHudUntil || screenId == CC) return;
        float a = Math.min(1f, (volumeHudUntil - now) / 300f);
        RectF r = new RectF(DW - 90, 200, DW - 40, 560);
        Gfx.glass(c, r, 25, bgBlur(), screen, true, a);
        c.save(); c.clipRect(r.left, r.bottom - r.height() * volume(), r.right, r.bottom);
        fillWhite.setAlpha((int) (240 * a)); c.drawRoundRect(r, 25, 25, fillWhite); fillWhite.setAlpha(242);
        c.restore();
        Gfx.glyph(c, "speaker", r.centerX(), r.bottom - 32, 26, volume() > 0.1f ? 0xff3a3a3c : Color.WHITE);
    }
}
