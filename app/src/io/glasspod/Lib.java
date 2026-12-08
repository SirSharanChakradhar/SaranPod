package io.glasspod;

import android.content.ComponentName;
import android.graphics.*;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * iPod-style music library inside SaranPod. It browses Symfonium through its MediaBrowserService
 * (the same tree Android Auto sees) and asks Symfonium to play what you pick.
 */
final class Lib {
    static final String SERVICE = "app.symfonik.core.playback.service.PlayerService";
    static final String OPEN_APP = "#open";

    static final class Item {
        final String id, title, sub, glyph; final boolean dir, playable;
        Item(String id, String title, String sub, boolean dir, boolean playable, String glyph) {
            this.id = id; this.title = title; this.sub = sub; this.dir = dir; this.playable = playable; this.glyph = glyph;
        }
    }

    static final class Node {
        final String id, title; List<Item> items; int sel; float scroll = -1; boolean loading; String error;
        Node(String id, String title) { this.id = id; this.title = title; }
    }

    final PodView v;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ArrayList<Node> stack = new ArrayList<>();
    final Map<String, List<Item>> cache = new LinkedHashMap<String, List<Item>>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Item>> e) { return size() > 10; }
    };
    MediaBrowser mb;
    boolean connecting;

    final Covers covers;
    Lib(PodView v) { this.v = v; covers = new Covers(v); }

    // ---------------------------------------------------------------- the top menu (fixed, so it shows instantly)

    static List<Item> rootItems() {
        List<Item> l = new ArrayList<>();
        l.add(new Item("browse_playlist", "Playlists", null, true, false, "music"));
        l.add(new Item("browse_album_artists", "Artists", null, true, false, "headphones"));
        l.add(new Item("browse_albums", "Albums", null, true, false, "now"));
        l.add(new Item("browse_favorite_songs", "Favourite Songs", null, true, false, "heart"));
        l.add(new Item("browse_recent_played", "Recently Played", null, true, false, "timer"));
        l.add(new Item("browse_recent_added", "Recently Added", null, true, false, "sun"));
        l.add(new Item("browse_genres", "Genres", null, true, false, "cloud"));
        l.add(new Item("songs_mix/", "Shuffle All", null, false, true, "shuffle"));
        l.add(new Item(OPEN_APP, "Open Symfonium", null, false, false, "apps"));
        return l;
    }

    void open() {
        if (stack.isEmpty()) {
            Node root = new Node("", "Music");
            root.items = rootItems();
            stack.add(root);
        }
        connect();
    }

    Node top() { return stack.get(stack.size() - 1); }

    // ---------------------------------------------------------------- Symfonium connection

    void connect() {
        if (mb != null && (mb.isConnected() || connecting)) return;
        connecting = true;
        mb = new MediaBrowser(v.ctx, new ComponentName(PodView.MUSIC_PKG, SERVICE), new MediaBrowser.ConnectionCallback() {
            @Override public void onConnected() {
                connecting = false;
                if (pendingPlay != null) { playId(pendingPlay); pendingPlay = null; }
                for (Node n : stack) if (n.loading) load(n);
                v.invalidate();
            }
            @Override public void onConnectionFailed() { connecting = false; mb = null; fail("Symfonium isn't running. Choose Open Symfonium."); }
            @Override public void onConnectionSuspended() { connecting = false; mb = null; }
        }, null);
        try { mb.connect(); } catch (Throwable t) { connecting = false; mb = null; fail("Couldn't reach Symfonium"); }
    }

    String pendingPlay;
    /** Plays one item by Symfonium media id (used by the test launch option --es play song/N). */
    void playId(String id) {
        if (mb == null || !mb.isConnected()) { pendingPlay = id; connect(); return; }
        vq = null;
        new MediaController(v.ctx, mb.getSessionToken()).getTransportControls().playFromMediaId(id, null);
    }

    void disconnect() {
        try { if (mb != null) mb.disconnect(); } catch (Throwable ignored) {}
        mb = null; connecting = false;
    }

    void fail(String msg) {
        for (Node n : stack) if (n.loading) { n.loading = false; n.error = msg; }
        v.invalidate();
    }

    /** Loads one folder. Subscribes only long enough to get the list, then lets go (less work for Symfonium). */
    void load(final Node n) {
        List<Item> hit = cache.get(n.id);
        if (hit != null) { n.items = hit; n.loading = false; return; }
        n.loading = true; n.error = null;
        if (mb == null || !mb.isConnected()) { connect(); return; }
        final long started = SystemClock.uptimeMillis();
        mb.subscribe(n.id, new MediaBrowser.SubscriptionCallback() {
            @Override public void onChildrenLoaded(String parentId, List<MediaBrowser.MediaItem> kids) {
                List<Item> l = new ArrayList<>();
                for (MediaBrowser.MediaItem k : kids) {
                    CharSequence t = k.getDescription().getTitle(), s = k.getDescription().getSubtitle();
                    String id = k.getMediaId() == null ? "" : k.getMediaId();
                    String title = t == null ? "" : t.toString().trim();
                    String glyph = id.startsWith("song/") ? "music" : title.equals("Shuffle") ? "shuffle" : title.equals("Play") ? "#play" : null;
                    l.add(new Item(id, title.isEmpty() ? "Unknown" : title, s == null ? null : s.toString(), k.isBrowsable(), k.isPlayable(), glyph));
                }
                cache.put(parentId, l);
                covers.lookup(l);
                for (Node m : stack) if (m.id.equals(parentId)) { m.items = l; m.loading = false; m.error = null; if (m.sel >= l.size()) m.sel = 0; }
                try { mb.unsubscribe(parentId); } catch (Throwable ignored) {}
                v.invalidate();
            }
            @Override public void onError(String parentId) {
                for (Node m : stack) if (m.id.equals(parentId)) { m.loading = false; m.error = "Couldn't load this list"; }
                v.invalidate();
            }
        });
        // Symfonium can be slow on the Brick; say so instead of looking frozen
        ui.postDelayed(() -> { if (n.loading && SystemClock.uptimeMillis() - started > 14000) { n.loading = false; n.error = "Symfonium is taking too long. Press A to try again."; v.invalidate(); } }, 15000);
    }

    // ---------------------------------------------------------------- keys

    /** Albums and playlists start with "Play" and "Shuffle": shown side by side as two big buttons (iOS 27 style). */
    static boolean pair(Node n) {
        return n.items != null && n.items.size() >= 2 && "Play".equals(n.items.get(0).title) && "Shuffle".equals(n.items.get(1).title)
                && !n.items.get(0).dir && !n.items.get(1).dir;
    }
    static int vrow(Node n, int i) { return pair(n) ? Math.max(0, i - 1) : i; }
    static int vrows(Node n) { return n.items == null ? 0 : pair(n) ? n.items.size() - 1 : n.items.size(); }

    void move(int d) {
        Node n = top();
        if (n.items == null || n.items.isEmpty()) return;
        int size = n.items.size();
        if (pair(n)) {
            int r = vrow(n, n.sel) + d, rows = vrows(n);
            r = r < 0 ? rows - 1 : r >= rows ? 0 : r;
            n.sel = r == 0 ? 0 : r + 1;
        } else {
            int s = n.sel + d;
            n.sel = s < 0 ? size - 1 : s >= size ? 0 : s;     // wraps like the iPod click wheel
        }
        v.invalidate();
    }

    /** LEFT / RIGHT between Play and Shuffle. Returns false when it isn't on them (LEFT then goes back). */
    boolean sideways(int dx) {
        Node n = top();
        if (!pair(n) || n.sel > 1) return false;
        if (dx > 0 && n.sel == 0) { n.sel = 1; v.invalidate(); return true; }
        if (dx < 0 && n.sel == 1) { n.sel = 0; v.invalidate(); return true; }
        return dx > 0 && n.sel == 1;   // RIGHT on Shuffle: stay
    }

    void page(int d) {
        Node n = top();
        if (n.items == null || n.items.isEmpty()) return;
        int r = Math.max(0, Math.min(vrows(n) - 1, vrow(n, n.sel) + d * ROWS));
        n.sel = pair(n) && r > 0 ? r + 1 : r;
        v.invalidate();
    }

    /** B / LEFT. Returns false at the top menu (the caller then goes Home). */
    boolean pop() {
        if (stack.size() <= 1) return false;
        stack.remove(stack.size() - 1);
        v.invalidate();
        return true;
    }

    void enter() {
        Node n = top();
        if (n.error != null && n.items == null) { load(n); v.invalidate(); return; }
        if (n.items == null || n.items.isEmpty()) return;
        Item it = n.items.get(n.sel);
        if (OPEN_APP.equals(it.id)) { v.launch(PodView.MUSIC_PKG); return; }
        if (it.dir && !it.id.startsWith("recent_album/")) {
            Node c = new Node(it.id, it.title);
            stack.add(c);
            load(c);
            v.invalidate();
            return;
        }
        if (it.playable || it.dir) play(it, n);
    }

    // ---------------------------------------------------------------- playing

    String pendingSongId, pendingTitle, oldQueueSig; int pendingIndex = -1, pendingCount; long pendingUntil;

    static String queueSig(List<MediaSession.QueueItem> q) {
        if (q == null || q.isEmpty()) return "0";
        StringBuilder b = new StringBuilder().append(q.size());
        for (int i = 0; i < Math.min(3, q.size()); i++) b.append('|').append(q.get(i).getDescription().getTitle());
        return b.toString();
    }

    /**
     * A song picked inside an album or playlist plays the whole list from that song (like an iPod):
     * play the list's "Play" entry, wait until Symfonium has swapped in that list as its queue,
     * then jump to the song in it.
     */
    void play(Item it, Node n) {
        if (mb == null || !mb.isConnected()) { connect(); v.toastMsg("Connecting to Symfonium…"); return; }
        MediaController mc = new MediaController(v.ctx, mb.getSessionToken());
        Item container = null; int index = 0, count = 0;
        if (it.id.startsWith("song/") && n.items != null) {
            for (Item o : n.items) if (o.playable && !o.dir && "Play".equals(o.title) && !o.id.startsWith("song/")) { container = o; break; }
            boolean before = true;
            for (Item o : n.items) { if (o == it) before = false; if (o.id.startsWith("song/")) { count++; if (before) index++; } }
        }
        if (container == null || index == 0 || !it.id.startsWith("song/")) vq = null;   // a new choice ends SaranPod's own queue
        if (container != null && index > 0) {
            oldQueueSig = queueSig(mc.getQueue());
            mc.getTransportControls().playFromMediaId(container.id, null);
            pendingSongId = it.id; pendingTitle = it.title; pendingIndex = index; pendingCount = count;
            pendingUntil = SystemClock.uptimeMillis() + 15000;
            ui.postDelayed(() -> jumpInQueue(mc), 300);
        } else if (container == null && it.id.startsWith("song/") && count > 1) {
            // Lists without a "Play" entry (Favourite Songs): SaranPod keeps the queue itself
            List<Item> songs = new ArrayList<>();
            for (Item o : n.items) if (o.id.startsWith("song/")) songs.add(o);
            startOwnQueue(mc, songs, index);
        } else {
            mc.getTransportControls().playFromMediaId(container != null ? container.id : it.id, null);
        }
        v.go(PodView.NOW);
        v.backToLib = true;
    }

    void jumpInQueue(MediaController mc) {
        if (pendingIndex < 0) return;
        List<MediaSession.QueueItem> q = mc.getQueue();
        boolean fresh = q != null && !q.isEmpty() && (!queueSig(q).equals(oldQueueSig) || q.size() == pendingCount);
        if (fresh) {
            MediaSession.QueueItem hit = null;
            for (MediaSession.QueueItem qi : q) {   // by id or title, searching from the expected spot
                CharSequence t = qi.getDescription().getTitle();
                if (pendingSongId.equals(qi.getDescription().getMediaId()) || (t != null && t.toString().trim().equals(pendingTitle))) { hit = qi; break; }
            }
            if (hit == null && q.size() == pendingCount && pendingIndex < q.size()) hit = q.get(pendingIndex);
            if (hit != null) {
                mc.getTransportControls().skipToQueueItem(hit.getQueueId());
                android.util.Log.i("PodLib", "jumped to " + hit.getDescription().getTitle() + " in queue of " + q.size());
                pendingIndex = -1;
                return;
            }
        }
        if (SystemClock.uptimeMillis() < pendingUntil) ui.postDelayed(() -> jumpInQueue(mc), 300);
        else { android.util.Log.i("PodLib", "gave up: queue " + queueSig(q)); pendingIndex = -1; }
    }

    // ---------------------------------------------------------------- SaranPod's own queue
    // Symfonium plays a single song from a list that has no "Play" entry and ignores "add to queue",
    // so SaranPod plays the next song itself when one ends, and Next/Previous step through the list.

    List<Item> vq; int vqPos; MediaController vqMc; String vqTitle;
    long vqStarted, vqLastPos, vqDur; boolean vqSawPlaying;

    void startOwnQueue(MediaController mc, List<Item> songs, int pos) {
        vq = songs; vqMc = mc;
        playOwn(pos);
        ui.removeCallbacks(vqWatch);
        ui.postDelayed(vqWatch, 1000);
    }

    void playOwn(int pos) {
        vqPos = pos; vqTitle = vq.get(pos).title; vqSawPlaying = false; vqLastPos = 0; vqDur = 0;
        vqStarted = SystemClock.uptimeMillis();
        vqMc.getTransportControls().playFromMediaId(vq.get(pos).id, null);
    }

    static String norm(CharSequence t) { return t == null ? "" : t.toString().trim(); }

    final Runnable vqWatch = new Runnable() {
        @Override public void run() {
            if (vq == null || vqMc == null) return;
            android.media.MediaMetadata m = vqMc.getMetadata();
            android.media.session.PlaybackState ps = vqMc.getPlaybackState();
            String title = m == null ? "" : norm(m.getDescription().getTitle());
            boolean settling = SystemClock.uptimeMillis() - vqStarted < 12000;
            if (!title.isEmpty() && !title.equals(vqTitle)) {
                if (!settling) { vq = null; return; }      // something else is playing now: let it be
            } else if (ps != null) {
                int st = ps.getState();
                if (st == android.media.session.PlaybackState.STATE_PLAYING) {
                    vqSawPlaying = true;
                    vqLastPos = ps.getPosition() + (long) ((SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
                    if (m != null) vqDur = m.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
                } else if (vqSawPlaying && st != android.media.session.PlaybackState.STATE_BUFFERING
                        && st != android.media.session.PlaybackState.STATE_CONNECTING) {
                    boolean ended = st == android.media.session.PlaybackState.STATE_STOPPED || st == android.media.session.PlaybackState.STATE_NONE
                            || (vqDur > 0 && Math.max(vqLastPos, ps.getPosition()) >= vqDur - 4000);
                    if (ended) {
                        if (vqPos + 1 < vq.size()) playOwn(vqPos + 1); else { vq = null; return; }
                    }
                }
            }
            ui.postDelayed(this, 1000);
        }
    };

    /** Next/Previous while SaranPod's own queue is playing. Returns false when it isn't. */
    boolean skip(int d) {
        if (vq == null || vqMc == null) return false;
        if (d < 0) {
            android.media.session.PlaybackState ps = vqMc.getPlaybackState();
            if ((ps != null && ps.getPosition() > 3000) || vqPos == 0) { vqMc.getTransportControls().seekTo(0); return true; }
        }
        int n = vqPos + d;
        if (n >= 0 && n < vq.size()) playOwn(n);
        return true;
    }

    // ---------------------------------------------------------------- drawing (same sizes as Home and Settings)

    static final float ROW = 68, TOP = 172;   // draw() uses taller rows on album pages
    static final int ROWS = 7;

    void draw(Canvas c, boolean dark) {
        int fg = dark ? Color.WHITE : 0xff111114, dim = dark ? 0x99ffffff : 0x8a111114;
        v.drawStatus(c, fg, true, 52);
        Node n = top();
        int count = 0;
        if (n.items != null) { if (pair(n)) { for (Item o : n.items) if (o.id.startsWith("song/")) count++; } else count = n.items.size(); }
        String back = stack.size() > 1 ? "‹ " + stack.get(stack.size() - 2).title : null;
        // iOS 27 album / playlist page (iPad layout): big cover and title on the left, songs on the right
        boolean page = stack.size() > 1 && n.items != null && pair(n);
        float TOP = page ? 92 : Lib.TOP, ROW = page ? 78 : 68;
        RectF card;
        if (page) {
            float lx = PodView.UI_EDGE, lw = 330, cs = 290;
            RectF cr = new RectF(lx + (lw - cs) / 2, 84, lx + (lw + cs) / 2, 84 + cs);
            Bitmap hc = covers.get(n.id);
            Gfx.shadow(c, cr, 18, 1.6f);
            if (hc != null) Gfx.round(c, hc, cr, 18, 255);
            else { Gfx.pill(c, cr, 18, dark ? 0x26ffffff : 0x1a000000); Gfx.glyph(c, "music", cr.centerX(), cr.centerY(), 90, dim); }
            float tx = lx + lw / 2;
            TextPaint h = Gfx.text(Gfx.BOLD, 28, fg); h.setTextAlign(Paint.Align.CENTER);
            c.drawText(Gfx.fit(n.title, h, lw), tx, cr.bottom + 46, h);
            TextPaint red = Gfx.text(Gfx.SEMI, 22, RED); red.setTextAlign(Paint.Align.CENTER);
            c.drawText(Gfx.fit(back, red, lw), tx, cr.bottom + 80, red);
            TextPaint sub = Gfx.text(Gfx.MED, 19, dim); sub.setTextAlign(Paint.Align.CENTER);
            c.drawText(count + (count == 1 ? " song" : " songs"), tx, cr.bottom + 110, sub);
            card = new RectF(lx + lw + 20, TOP - 8, PodView.DW - PodView.UI_EDGE, TOP + ROWS * ROW + 8);
        } else {
            Bitmap hc = stack.size() > 1 ? covers.get(n.id) : null;
            float hx = PodView.NP_M;
            if (hc != null) { Gfx.round(c, hc, new RectF(hx, 72, hx + 86, 158), 14, 255); hx += 106; }
            TextPaint h = Gfx.text(Gfx.BOLD, 46, fg);
            c.drawText(Gfx.fit(n.title, h, PodView.DW - PodView.NP_M - hx), hx, 124, h);
            String crumb = back != null ? back : "Symfonium library";
            TextPaint sub = Gfx.text(back != null ? Gfx.SEMI : Gfx.MED, 21, back != null ? RED : dim);
            c.drawText(Gfx.fit(crumb, sub, 600), hx, 156, sub);
            if (n.items != null && stack.size() > 1) {
                TextPaint cn = Gfx.text(Gfx.MED, 21, dim);
                c.drawText("   ·   " + count + (count == 1 ? " item" : " items"), hx + sub.measureText(Gfx.fit(crumb, sub, 600)), 156, cn);
            }
            card = new RectF(PodView.UI_EDGE, TOP - 8, PodView.DW - PodView.UI_EDGE, TOP + ROWS * ROW + 8);
        }
        Gfx.glass(c, card, PodView.UI_R, v.bgBlur(), v.screen, dark, 1f);

        if (n.items == null || n.items.isEmpty()) {
            TextPaint m = Gfx.text(Gfx.SEMI, 28, dim); m.setTextAlign(Paint.Align.CENTER);
            String msg = n.error != null ? n.error : n.loading || n.items == null ? "Loading…" : "Nothing here";
            c.drawText(Gfx.fit(msg, m, card.width() - 80), card.centerX(), card.centerY() + 10, m);
            return;
        }
        // keep the selection in view, scrolling smoothly
        int rows = vrows(n);
        float target = Math.max(0, Math.min(rows - ROWS, vrow(n, n.sel) - ROWS / 2));
        if (n.scroll < 0) n.scroll = target;
        else if (Math.abs(n.scroll - target) > 0.01f) { n.scroll += (target - n.scroll) * 0.3f; v.postInvalidateOnAnimation(); }
        else n.scroll = target;

        TextPaint lab = Gfx.text(Gfx.SEMI, 29, fg), lab2 = Gfx.text(Gfx.SEMI, 26, fg), s2 = Gfx.text(Gfx.MED, 21, dim);
        float textX = card.left + 92, textW = card.right - 70 - textX;
        c.save(); c.clipRect(card.left, card.top + 4, card.right, card.bottom - 4);
        boolean pr = pair(n);
        int first = Math.max(0, (int) Math.floor(n.scroll)), last = Math.min(rows - 1, first + ROWS);
        if (pr && first == 0) {   // Play | Shuffle as two big buttons
            float y = TOP - n.scroll * ROW, gap = 12, bw = (card.width() - 24 - gap) / 2;
            for (int k = 0; k < 2; k++) {
                RectF b = new RectF(card.left + 12 + k * (bw + gap), y + 6, card.left + 12 + k * (bw + gap) + bw, y + ROW - 6);
                boolean on = n.sel == k;
                if (on && !dark) Gfx.shadow(c, b, b.height() / 2, 1f);
                Gfx.pill(c, b, b.height() / 2, on ? RED : (dark ? 0x24ffffff : 0x14000000));
                int col = on ? Color.WHITE : RED;
                TextPaint bl = Gfx.text(Gfx.BOLD, 27, col);
                String word = k == 0 ? "Play" : "Shuffle";
                float tw = bl.measureText(word), gx = b.centerX() - (tw + 40) / 2;
                if (k == 0) Gfx.play(c, gx + 12, b.centerY(), 24, col); else Gfx.glyph(c, "shuffle", gx + 12, b.centerY(), 28, col);
                c.drawText(word, gx + 40, b.centerY() + 10, bl);
            }
        }
        for (int vr = Math.max(first, pr ? 1 : 0); vr <= last; vr++) {
            int i = pr ? vr + 1 : vr;
            Item it = n.items.get(i);
            float y = TOP + (vr - n.scroll) * ROW, cy = y + ROW / 2;
            boolean sel = i == n.sel;
            if (sel) {
                RectF r = new RectF(card.left + 12, y + 4, card.right - 12, y + ROW - 4);
                if (!dark) Gfx.shadow(c, r, (ROW - 8) / 2f, 1f);
                Gfx.pill(c, r, (ROW - 8) / 2f, dark ? 0x2effffff : 0xf2ffffff);
            }
            // icon: a glyph, or the letter for A-Z index folders
            float ix = card.left + 50; Bitmap cov;
            boolean letter = it.dir && it.glyph == null && (it.title.length() == 1 || it.title.equals("123"));
            if (letter) {
                Gfx.pill(c, new RectF(ix - 24, cy - 24, ix + 24, cy + 24), 24, dark ? 0x26ffffff : 0x1a000000);
                TextPaint lp = Gfx.text(Gfx.BOLD, it.title.length() > 1 ? 17 : 24, fg); lp.setTextAlign(Paint.Align.CENTER);
                c.drawText(it.title, ix, cy + (it.title.length() > 1 ? 6 : 9), lp);
            } else if ((cov = covers.get(it.id)) != null) {
                float cz = Math.min(29, ROW / 2 - 6);
                Gfx.round(c, cov, new RectF(ix - cz, cy - cz, ix + cz, cy + cz), 10, 255);
            } else if ("#play".equals(it.glyph)) Gfx.play(c, ix + 2, cy, 26, fg);
            else if (it.glyph != null) Gfx.glyph(c, it.glyph, ix, cy, 30, stack.size() == 1 ? RED : fg);
            else Gfx.glyph(c, it.dir ? "now" : "music", ix, cy, 28, dim);

            if (it.sub == null || it.sub.isEmpty() || letter) c.drawText(Gfx.fit(it.title, lab, textW), textX, cy + 10, lab);
            else {
                c.drawText(Gfx.fit(it.title, lab2, textW), textX, cy - 2, lab2);
                c.drawText(Gfx.fit(it.sub, s2, textW), textX, cy + 25, s2);
            }
            if (it.dir) {
                Paint ch = Gfx.icon(sel ? fg : dim, 3.5f);
                float chx = card.right - 46;
                c.drawLine(chx - 4, cy - 9, chx + 4, cy, ch); c.drawLine(chx + 4, cy, chx - 4, cy + 9, ch);
            }
            if (!sel && i + 1 != n.sel && i < n.items.size() - 1 && !(pr && i == 1)) {
                v.dotPaint.setColor(dark ? 0x1fffffff : 0x1f000000);
                c.drawRect(textX, y + ROW - 1, card.right - 40, y + ROW, v.dotPaint);
            }
        }
        c.restore();
        miniPlayer(c, dark, fg, dim);
        // scroll bar for long lists
        if (rows > ROWS) {
            float tr = card.height() - 48, th = Math.max(40, tr * ROWS / rows);
            float ty = card.top + 24 + (tr - th) * (n.scroll / Math.max(1, rows - ROWS));
            Gfx.pill(c, new RectF(card.right - 14, ty, card.right - 9, ty + th), 3, dark ? 0x66ffffff : 0x55000000);
        }
    }

    static final int RED = 0xfffa2d48;   // Apple Music red

    /** iOS 27 Music's floating capsule player, under the list. */
    void miniPlayer(Canvas c, boolean dark, int fg, int dim) {
        String title = v.metaStr(android.media.MediaMetadata.METADATA_KEY_TITLE);
        if (title == null) return;
        float bw = 560, bh = 72;
        RectF bar = new RectF(PodView.DW / 2 - bw / 2, PodView.DH - PodView.UI_EDGE - bh + 8, PodView.DW / 2 + bw / 2, PodView.DH - PodView.UI_EDGE + 8);
        Gfx.glass(c, bar, bh / 2, v.bgBlur(), v.screen, dark, 1f);
        RectF ar = new RectF(bar.left + 12, bar.top + 10, bar.left + 12 + bh - 20, bar.bottom - 10);
        if (v.art != null) Gfx.round(c, v.art, ar, 10, 255); else Gfx.pill(c, ar, 10, dark ? 0x26ffffff : 0x1a000000);
        TextPaint tt = Gfx.text(Gfx.SEMI, 21, fg), aa = Gfx.text(Gfx.MED, 17, dim);
        float tx = ar.right + 14, tw = bar.right - 170 - tx;
        c.drawText(Gfx.fit(title, tt, tw), tx, bar.top + 32, tt);
        c.drawText(Gfx.fit(v.artist(), aa, tw), tx, bar.top + 56, aa);
        float cy = bar.centerY();
        Gfx.skip(c, bar.right - 146, cy, 26, fg, false);
        if (v.playing()) Gfx.pause(c, bar.right - 92, cy, 32, fg); else Gfx.play(c, bar.right - 88, cy, 32, fg);
        Gfx.skip(c, bar.right - 40, cy, 26, fg, true);
    }
}
