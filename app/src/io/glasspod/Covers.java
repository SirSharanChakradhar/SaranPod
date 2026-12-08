package io.glasspod;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Album covers for the music library. Symfonium only shares its covers with Android Auto, so SaranPod
 * reads each item's cover id from Symfonium's database (root) and fetches the picture from the same
 * Subsonic/Navidrome server Symfonium uses. The login is read from Symfonium's database when needed,
 * kept only in memory, and never logged. Covers are cached in memory and in SaranPod's cache folder.
 */
final class Covers {
    static final int SIZE = 128;

    final PodView v;
    private File dir;
    File dir() { if (dir == null) { dir = new File(v.ctx.getCacheDir(), "covers"); dir.mkdirs(); } return dir; }
    final ExecutorService pool = Executors.newFixedThreadPool(2);
    final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    final Map<String, String> coverOf = new HashMap<>();      // library item id -> cover id or URL ("" = none)
    final Map<String, Boolean> pending = new HashMap<>();
    volatile String base, user, pass;
    volatile boolean credsTried;

    Covers(PodView v) {
        this.v = v;   // v.ctx isn't set yet here (Lib is built in PodView's field initialisers)
    }

    /** The picture for a library item, or null (and it starts loading in the background). */
    Bitmap get(String itemId) {
        String cover;
        synchronized (coverOf) { cover = coverOf.get(itemId); }
        if (cover == null || cover.isEmpty()) return null;
        Bitmap b = mem.get(cover);
        if (b != null) return b;
        synchronized (pending) { if (pending.containsKey(cover)) return null; pending.put(cover, true); }
        final String c = cover;
        pool.execute(() -> {
            Bitmap got = load(c);
            if (got != null) { mem.put(c, got); v.postInvalidate(); }
            else synchronized (pending) { pending.remove(c); return; }
            synchronized (pending) { pending.remove(c); }
        });
        return null;
    }

    /** Looks up the cover ids for a freshly loaded list (one database read for the whole list). */
    void lookup(final List<Lib.Item> items) {
        final StringBuilder songs = new StringBuilder(), albums = new StringBuilder(), artists = new StringBuilder(), lists = new StringBuilder();
        synchronized (coverOf) {
            for (Lib.Item it : items) {
                if (coverOf.containsKey(it.id)) continue;
                String num = it.id.substring(it.id.lastIndexOf('/') + 1);
                if (!num.matches("\\d+")) continue;
                if (it.id.startsWith("song/")) add(songs, num);
                else if (it.id.startsWith("browse_album_songs/") || it.id.startsWith("recent_album/")) add(albums, num);
                else if (it.id.startsWith("browse_albums_artists/")) add(artists, num);
                else if (it.id.startsWith("browse_playlist_action/")) add(lists, num);
            }
        }
        if (songs.length() + albums.length() + artists.length() + lists.length() == 0) return;
        pool.execute(() -> {
            StringBuilder q = new StringBuilder();
            if (songs.length() > 0) q.append("select 'song/'||s._id, coalesce(nullif(a.thumbnail,''), s.thumbnail) from songs s left join albums a on a._id = s.album_id where s._id in (").append(songs).append(");\n");
            if (albums.length() > 0) {
                q.append("select 'browse_album_songs/'||_id, thumbnail from albums where _id in (").append(albums).append(");\n");
                q.append("select 'recent_album/'||_id, thumbnail from albums where _id in (").append(albums).append(");\n");
            }
            if (artists.length() > 0) q.append("select 'browse_albums_artists/'||_id, thumbnail from artists where _id in (").append(artists).append(");\n");
            if (lists.length() > 0) q.append("select 'browse_playlist_action/'||_id, thumbnail from playlists where _id in (").append(lists).append(");\n");
            String out = query(q.toString(), "covers.sql");
            if (out == null) return;
            synchronized (coverOf) {
                for (String line : out.split("\n")) {
                    int bar = line.indexOf('|');
                    if (bar > 0) coverOf.put(line.substring(0, bar), line.substring(bar + 1).trim());
                }
                for (Lib.Item it : items) if (!coverOf.containsKey(it.id) && it.id.matches(".*/\\d+")) coverOf.put(it.id, "");
            }
            v.postInvalidate();
        });
    }

    static void add(StringBuilder b, String n) { if (b.length() > 0) b.append(','); b.append(n); }

    String query(String sql, String name) {
        try {
            File f = new File(v.ctx.getCacheDir(), name);
            try (java.io.FileWriter w = new java.io.FileWriter(f)) { w.write(sql); }
            return Root.run("sqlite3 -readonly /data/data/" + PodView.MUSIC_PKG + "/databases/database.db < " + f.getPath(), true);
        } catch (Throwable t) { return null; }
    }

    void creds() {
        if (credsTried) return;
        credsTried = true;
        String out = query("select connection_type, ip, port, coalesce(subdirectory,''), login, password from providers where api = 'Subsonic' limit 1;\n", "creds.sql");
        new File(v.ctx.getCacheDir(), "creds.sql").delete();
        if (out == null) return;
        for (String line : out.split("\n")) {
            String[] p = line.split("\\|", -1);
            if (p.length < 6 || p[1].isEmpty()) continue;
            boolean https = "1".equals(p[0].trim());
            int port = PodView.num(p[2]);
            String sub = p[3].trim();
            if (!sub.isEmpty() && !sub.startsWith("/")) sub = "/" + sub;
            boolean defPort = port <= 0 || (https && port == 443) || (!https && port == 80);
            base = (https ? "https://" : "http://") + p[1].trim() + (defPort ? "" : ":" + port) + sub + "/rest/";
            user = p[4]; pass = p[5];
            return;
        }
    }

    Bitmap load(String cover) {
        File f = new File(dir(), md5(cover) + ".jpg");
        if (f.length() > 0) {
            Bitmap b = decode(f);
            if (b != null) return b;
        }
        String url;
        if (cover.startsWith("http")) url = cover;
        else {
            creds();
            if (base == null) return null;
            String salt = Long.toHexString(new SecureRandom().nextLong());
            url = base + "getCoverArt.view?id=" + enc(cover) + "&size=" + SIZE + "&u=" + enc(user)
                    + "&t=" + md5(pass + salt) + "&s=" + salt + "&v=1.16.1&c=SaranPod";
        }
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(8000); h.setReadTimeout(12000);
            if (h.getResponseCode() != 200 || String.valueOf(h.getContentType()).contains("xml") || String.valueOf(h.getContentType()).contains("json")) { h.disconnect(); return null; }
            File tmp = new File(dir(), f.getName() + ".part");
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            }
            h.disconnect();
            Bitmap b = decode(tmp);
            if (b == null) { tmp.delete(); return null; }
            // keep the small version on disk
            try (FileOutputStream out = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 88, out); }
            tmp.delete();
            return b;
        } catch (Throwable t) { return null; }
    }

    static Bitmap decode(File f) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= SIZE) o.inSampleSize *= 2;
        Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
        if (b == null) return null;
        int s = Math.min(b.getWidth(), b.getHeight());
        if (s <= SIZE && b.getWidth() == b.getHeight()) return b;
        Bitmap sq = Bitmap.createBitmap(b, (b.getWidth() - s) / 2, (b.getHeight() - s) / 2, s, s);
        return Bitmap.createScaledBitmap(sq, SIZE, SIZE, true);
    }

    static String enc(String s) { try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; } }

    static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }
}
