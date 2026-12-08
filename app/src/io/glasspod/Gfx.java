package io.glasspod;

import android.graphics.*;
import android.text.TextPaint;
import android.text.TextUtils;

/** Drawing helpers: cheap "baked" Liquid Glass, blur, text, and small vector icons. */
final class Gfx {
    private Gfx() {}

    static Typeface REG, MED, SEMI, BOLD, ROUND;

    private static final java.util.HashMap<String, TextPaint> TP = new java.util.HashMap<>();

    /** Cached text paints (no allocation per frame). Align/shadow are reset on every call. */
    static TextPaint text(Typeface tf, float size, int color) {
        String k = System.identityHashCode(tf) + ":" + size;
        TextPaint p = TP.get(k);
        if (p == null) {
            p = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            p.setTypeface(tf); p.setTextSize(size);
            TP.put(k, p);
        }
        p.setColor(color); p.setTextAlign(Paint.Align.LEFT); p.clearShadowLayer();
        return p;
    }

    static String fit(String s, TextPaint p, float w) {
        if (s == null) return "";
        return TextUtils.ellipsize(s, p, w, TextUtils.TruncateAt.END).toString();
    }

    /** Small, very blurred copy of a bitmap (about 64 px wide). Drawn stretched it looks like frosted glass. */
    static Bitmap blur(Bitmap src, int passes) {
        if (src == null) return null;
        int w = 64, h = Math.max(1, Math.round(64f * src.getHeight() / src.getWidth()));
        Bitmap b = Bitmap.createScaledBitmap(src.getConfig() == Bitmap.Config.HARDWARE
                ? src.copy(Bitmap.Config.ARGB_8888, false) : src, w, h, true);
        if (!b.isMutable() || b.getConfig() != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, true);
        int[] px = new int[w * h], tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < passes; i++) { box(px, tmp, w, h, 3, true); box(tmp, px, w, h, 3, false); }
        b.setPixels(px, 0, w, 0, 0, w, h);
        return b;
    }

    private static void box(int[] in, int[] out, int w, int h, int r, boolean horiz) {
        int n = horiz ? w : h, lines = horiz ? h : w;
        for (int l = 0; l < lines; l++) {
            for (int i = 0; i < n; i++) {
                int a = 0, rr = 0, g = 0, bb = 0, c = 0;
                for (int k = -r; k <= r; k++) {
                    int j = Math.min(n - 1, Math.max(0, i + k));
                    int p = horiz ? in[l * w + j] : in[j * w + l];
                    a += p >>> 24; rr += (p >> 16) & 255; g += (p >> 8) & 255; bb += p & 255; c++;
                }
                int o = horiz ? l * w + i : i * w + l;
                out[o] = ((a / c) << 24) | ((rr / c) << 16) | ((g / c) << 8) | (bb / c);
            }
        }
    }

    /** Average luminance 0..1 of a (small) bitmap. */
    static float luma(Bitmap b) {
        if (b == null) return 0.6f;
        int w = b.getWidth(), h = b.getHeight();
        long sum = 0; int n = 0;
        for (int y = 0; y < h; y += 2) for (int x = 0; x < w; x += 2) {
            int p = b.getPixel(x, y);
            sum += (((p >> 16) & 255) * 299 + ((p >> 8) & 255) * 587 + (p & 255) * 114) / 1000; n++;
        }
        return n == 0 ? 0.5f : sum / (255f * n);
    }

    /** Average colour of a small bitmap, for tinting. */
    static int avg(Bitmap b) {
        if (b == null) return 0xff8899bb;
        long r = 0, g = 0, bl = 0; int n = 0;
        for (int y = 0; y < b.getHeight(); y += 3) for (int x = 0; x < b.getWidth(); x += 3) {
            int p = b.getPixel(x, y); r += (p >> 16) & 255; g += (p >> 8) & 255; bl += p & 255; n++;
        }
        return Color.rgb((int) (r / n), (int) (g / n), (int) (bl / n));
    }

    /** Draws bitmap to fill dst ("cover"), cropping the centre. */
    static void cover(Canvas c, Bitmap b, RectF dst, Paint p) {
        if (b == null) return;
        float bw = b.getWidth(), bh = b.getHeight(), ar = dst.width() / dst.height();
        Rect src;
        if (bw / bh > ar) { int cw = (int) (bh * ar); src = new Rect((int) (bw - cw) / 2, 0, (int) (bw + cw) / 2, (int) bh); }
        else { int ch = (int) (bw / ar); src = new Rect(0, (int) (bh - ch) / 2, (int) bw, (int) (bh + ch) / 2); }
        c.drawBitmap(b, src, dst, p);
    }

    private static final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private static final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path clip = new Path();

    // ---- glass, drawn with shaders (no clipPath, no shadow layers: much cheaper on the Brick's GPU)
    private static Bitmap backdropBmp; private static final Paint backdrop = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private static final Matrix m = new Matrix();
    private static final LinearGradient rimLight = new LinearGradient(0, 0, 1, 1,
            new int[]{0xe6ffffff, 0x19ffffff, 0x8cffffff}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    private static final LinearGradient rimDark = new LinearGradient(0, 0, 1, 1,
            new int[]{0x78ffffff, 0x14ffffff, 0x3cffffff}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
    private static final LinearGradient sheen = new LinearGradient(0, 0, 0, 1,
            new int[]{0x40ffffff, 0x00ffffff}, new float[]{0f, 0.5f}, Shader.TileMode.CLAMP);

    static void setBackdrop(Bitmap b, RectF screen) {
        if (b == backdropBmp) return;
        backdropBmp = b;
        if (b == null) { backdrop.setShader(null); return; }
        BitmapShader bs = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix lm = new Matrix(); lm.setScale(screen.width() / b.getWidth(), screen.height() / b.getHeight());
        bs.setLocalMatrix(lm);
        backdrop.setShader(bs);
    }

    private static void unit(Shader sh, RectF r) { m.setScale(r.width(), r.height()); m.postTranslate(r.left, r.top); sh.setLocalMatrix(m); }

    /** Soft fake shadow: two faint rounded rects below the shape. */
    static void shadow(Canvas c, RectF r, float rad, float alpha) {
        shadow.setShader(null); shadow.setStyle(Paint.Style.FILL);
        for (int i = 1; i <= 2; i++) {
            shadow.setColor(Color.argb((int) (16 * alpha), 0, 0, 0));
            c.drawRoundRect(r.left - 2 * i, r.top + 4 * i, r.right + 2 * i, r.bottom + 6 * i, rad + 3 * i, rad + 3 * i, shadow);
        }
    }

    /**
     * A Liquid Glass panel: the blurred backdrop shown through a rounded rect, a tint, a top sheen
     * and a bright specular rim that fades from the top-left.
     */
    /** Liquid Glass strength, like iOS 27's slider: low = clear, high = tinted (set from SaranPod's Settings). */
    static int TINT = 120;

    static void glass(Canvas c, RectF r, float rad, Bitmap blurred, RectF screen, boolean dark, float alpha) {
        int a = (int) (255 * alpha);
        shadow(c, r, rad, alpha);
        setBackdrop(blurred, screen);
        backdrop.setAlpha(a);
        c.drawRoundRect(r, rad, rad, backdrop);
        fill.setShader(null); fill.setStyle(Paint.Style.FILL);
        fill.setColor(dark ? Color.argb((int) (TINT * alpha), 22, 22, 26) : Color.argb((int) (TINT * alpha), 255, 255, 255));
        c.drawRoundRect(r, rad, rad, fill);
        unit(sheen, r); fill.setShader(sheen); fill.setAlpha((int) (a * 0.55f));   // iOS 27: calmer highlights
        c.drawRoundRect(r, rad, rad, fill);
        fill.setShader(null);
        stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(2f);
        LinearGradient rim = dark ? rimDark : rimLight;
        unit(rim, r); stroke.setShader(rim); stroke.setAlpha(a);
        c.drawRoundRect(r.left + 1, r.top + 1, r.right - 1, r.bottom - 1, rad - 1, rad - 1, stroke);
        stroke.setShader(null);
    }

    // ---- rounded bitmaps through a cached BitmapShader (no clipPath)
    private static final java.util.WeakHashMap<Bitmap, BitmapShader> BS = new java.util.WeakHashMap<>();
    private static final Paint rb = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    /** Draws all of b inside dst with rounded corners (never cropped: a non-square cover keeps its shape). */
    static void round(Canvas c, Bitmap b, RectF dst, float rad, int alpha) {
        if (b == null) return;
        BitmapShader s = BS.get(b);
        if (s == null) { s = new BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); BS.put(b, s); }
        float sc = Math.min(dst.width() / b.getWidth(), dst.height() / b.getHeight());
        float fw = b.getWidth() * sc, fh = b.getHeight() * sc;
        dst = new RectF(dst.centerX() - fw / 2, dst.centerY() - fh / 2, dst.centerX() + fw / 2, dst.centerY() + fh / 2);
        m.setScale(sc, sc);
        m.postTranslate(dst.centerX() - b.getWidth() * sc / 2, dst.centerY() - b.getHeight() * sc / 2);
        s.setLocalMatrix(m);
        rb.setShader(s); rb.setAlpha(alpha);
        c.drawRoundRect(dst, rad, rad, rb);
    }

    /** Soft white glow (for focus). */
    private static final Paint glowP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final RadialGradient glowG = new RadialGradient(0, 0, 1, 0x66ffffff, 0x00ffffff, Shader.TileMode.CLAMP);
    static void glow(Canvas c, float cx, float cy, float r, float alpha) {
        m.setScale(r, r); m.postTranslate(cx, cy); glowG.setLocalMatrix(m);
        glowP.setShader(glowG); glowP.setAlpha((int) (255 * alpha));
        c.drawCircle(cx, cy, r, glowP);
    }

    /** Solid rounded fill (selection pills, tiles). */
    static void pill(Canvas c, RectF r, float rad, int color) {
        fill.setShader(null); fill.setStyle(Paint.Style.FILL); fill.setColor(color);
        c.drawRoundRect(r, rad, rad, fill);
    }

    // ---------------------------------------------------------------- icons (drawn, size ~ s, centred cx,cy)

    static Paint icon(int color, float w) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color); p.setStrokeWidth(w); p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }

    static void playRaw(Canvas c, float cx, float cy, float s, int color) {
        Paint p = icon(color, 0); p.setStyle(Paint.Style.FILL);
        Path t = new Path();
        t.moveTo(cx - s * 0.32f, cy - s * 0.42f); t.lineTo(cx + s * 0.45f, cy); t.lineTo(cx - s * 0.32f, cy + s * 0.42f); t.close();
        p.setPathEffect(new CornerPathEffect(s * 0.08f));
        c.drawPath(t, p);
    }

    static void pauseRaw(Canvas c, float cx, float cy, float s, int color) {
        Paint p = icon(color, 0); p.setStyle(Paint.Style.FILL);
        float bw = s * 0.22f, h = s * 0.42f;
        c.drawRoundRect(new RectF(cx - s * 0.3f, cy - h, cx - s * 0.3f + bw, cy + h), bw / 3, bw / 3, p);
        c.drawRoundRect(new RectF(cx + s * 0.3f - bw, cy - h, cx + s * 0.3f, cy + h), bw / 3, bw / 3, p);
    }

    static void skipRaw(Canvas c, float cx, float cy, float s, int color, boolean fwd) {
        Paint p = icon(color, 0); p.setStyle(Paint.Style.FILL);
        p.setPathEffect(new CornerPathEffect(s * 0.06f));
        float d = fwd ? 1 : -1;
        for (int i = 0; i < 2; i++) {
            float ox = cx + d * (i == 0 ? -s * 0.22f : s * 0.22f);
            Path t = new Path();
            t.moveTo(ox - d * s * 0.25f, cy - s * 0.3f); t.lineTo(ox + d * s * 0.25f, cy); t.lineTo(ox - d * s * 0.25f, cy + s * 0.3f); t.close();
            c.drawPath(t, p);
        }
    }

    // ---- glyph cache: each vector icon is rasterised once, then drawn as a bitmap (path effects are slow on the Brick)
    private static final java.util.HashMap<String, Bitmap> GC = new java.util.HashMap<>();
    private static final Paint gp = new Paint(Paint.FILTER_BITMAP_FLAG);

    private static void cached(Canvas c, String id, float cx, float cy, float s, int color) {
        String k = id + "|" + s + "|" + color;
        Bitmap b = GC.get(k);
        if (b == null) {
            if (GC.size() > 300) GC.clear();
            int n = (int) Math.ceil(s * 1.4f) + 4;
            b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            Canvas bc = new Canvas(b);
            float h = n / 2f;
            switch (id) {
                case "#play": playRaw(bc, h, h, s, color); break;
                case "#pause": pauseRaw(bc, h, h, s, color); break;
                case "#next": skipRaw(bc, h, h, s, color, true); break;
                case "#prev": skipRaw(bc, h, h, s, color, false); break;
                default: glyphRaw(bc, id, h, h, s, color);
            }
            GC.put(k, b);
        }
        c.drawBitmap(b, cx - b.getWidth() / 2f, cy - b.getHeight() / 2f, gp);
    }

    static void play(Canvas c, float cx, float cy, float s, int color) { cached(c, "#play", cx, cy, s, color); }
    static void pause(Canvas c, float cx, float cy, float s, int color) { cached(c, "#pause", cx, cy, s, color); }
    static void skip(Canvas c, float cx, float cy, float s, int color, boolean fwd) { cached(c, fwd ? "#next" : "#prev", cx, cy, s, color); }
    static void glyph(Canvas c, String id, float cx, float cy, float s, int color) { cached(c, id, cx, cy, s, color); }

    /** Menu glyphs. */
    static void glyphRaw(Canvas c, String id, float cx, float cy, float s, int color) {
        Paint p = icon(color, s * 0.11f);
        switch (id) {
            case "now": {
                c.drawCircle(cx, cy, s * 0.46f, p);
                playRaw(c, cx + s * 0.04f, cy, s * 0.5f, color);
                break;
            }
            case "music": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawOval(new RectF(cx - s * 0.42f, cy + s * 0.12f, cx - s * 0.06f, cy + s * 0.42f), f);
                c.drawOval(new RectF(cx + s * 0.08f, cy + s * 0.02f, cx + s * 0.44f, cy + s * 0.32f), f);
                c.drawLine(cx - s * 0.08f, cy + s * 0.26f, cx - s * 0.08f, cy - s * 0.38f, p);
                c.drawLine(cx + s * 0.42f, cy + s * 0.16f, cx + s * 0.42f, cy - s * 0.48f, p);
                p.setStrokeWidth(s * 0.16f);
                c.drawLine(cx - s * 0.08f, cy - s * 0.36f, cx + s * 0.42f, cy - s * 0.46f, p);
                break;
            }
            case "apps": {
                float q = s * 0.36f, g = s * 0.1f;
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 4; i++) {
                    float x = cx + (i % 2 == 0 ? -q - g / 2 : g / 2), y = cy + (i < 2 ? -q - g / 2 : g / 2);
                    c.drawRoundRect(new RectF(x, y, x + q, y + q), q * 0.3f, q * 0.3f, f);
                }
                break;
            }
            case "cc": {
                float h = s * 0.3f;
                c.drawRoundRect(new RectF(cx - s * 0.48f, cy - s * 0.42f, cx + s * 0.48f, cy - s * 0.42f + h), h / 2, h / 2, p);
                c.drawRoundRect(new RectF(cx - s * 0.48f, cy + s * 0.12f, cx + s * 0.48f, cy + s * 0.12f + h), h / 2, h / 2, p);
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawCircle(cx + s * 0.48f - h / 2, cy - s * 0.42f + h / 2, h * 0.42f, f);
                c.drawCircle(cx - s * 0.48f + h / 2, cy + s * 0.12f + h / 2, h * 0.42f, f);
                break;
            }
            case "settings": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 8; i++) {
                    c.save(); c.rotate(i * 45, cx, cy);
                    c.drawRoundRect(new RectF(cx - s * 0.1f, cy - s * 0.5f, cx + s * 0.1f, cy - s * 0.25f), s * 0.04f, s * 0.04f, f);
                    c.restore();
                }
                p.setStrokeWidth(s * 0.14f);
                c.drawCircle(cx, cy, s * 0.3f, p);
                break;
            }
            case "wifi": {
                p.setStrokeWidth(s * 0.12f);
                for (int i = 0; i < 3; i++) {
                    float r = s * (0.18f + i * 0.2f);
                    c.drawArc(new RectF(cx - r, cy + s * 0.3f - r, cx + r, cy + s * 0.3f + r), 225, 90, false, p);
                }
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + s * 0.3f, s * 0.08f, f);
                break;
            }
            case "bt": {
                p.setStrokeWidth(s * 0.1f);
                Path b = new Path();
                b.moveTo(cx - s * 0.25f, cy - s * 0.2f); b.lineTo(cx + s * 0.22f, cy + s * 0.22f); b.lineTo(cx, cy + s * 0.45f);
                b.lineTo(cx, cy - s * 0.45f); b.lineTo(cx + s * 0.22f, cy - s * 0.22f); b.lineTo(cx - s * 0.25f, cy + s * 0.2f);
                c.drawPath(b, p);
                break;
            }
            case "moon": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                Path m = new Path();
                m.addCircle(cx, cy, s * 0.42f, Path.Direction.CW);
                Path cut = new Path(); cut.addCircle(cx + s * 0.24f, cy - s * 0.2f, s * 0.36f, Path.Direction.CW);
                m.op(cut, Path.Op.DIFFERENCE);
                c.drawPath(m, f);
                break;
            }
            case "sun": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, s * 0.2f, f);
                p.setStrokeWidth(s * 0.09f);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    c.drawLine(cx + (float) Math.cos(a) * s * 0.32f, cy + (float) Math.sin(a) * s * 0.32f,
                            cx + (float) Math.cos(a) * s * 0.45f, cy + (float) Math.sin(a) * s * 0.45f, p);
                }
                break;
            }
            case "headphones": {
                p.setStrokeWidth(s * 0.09f);
                c.drawArc(new RectF(cx - s * 0.4f, cy - s * 0.42f, cx + s * 0.4f, cy + s * 0.38f), 180, 180, false, p);
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(cx - s * 0.46f, cy - s * 0.02f, cx - s * 0.22f, cy + s * 0.42f), s * 0.08f, s * 0.08f, f);
                c.drawRoundRect(new RectF(cx + s * 0.22f, cy - s * 0.02f, cx + s * 0.46f, cy + s * 0.42f), s * 0.08f, s * 0.08f, f);
                break;
            }
            case "usb": {
                p.setStrokeWidth(s * 0.08f);
                c.drawLine(cx, cy - s * 0.32f, cx, cy + s * 0.38f, p);
                c.drawLine(cx, cy + s * 0.1f, cx - s * 0.26f, cy - s * 0.08f, p); c.drawLine(cx - s * 0.26f, cy - s * 0.08f, cx - s * 0.26f, cy - s * 0.2f, p);
                c.drawLine(cx, cy + s * 0.2f, cx + s * 0.26f, cy + s * 0.02f, p); c.drawLine(cx + s * 0.26f, cy + s * 0.02f, cx + s * 0.26f, cy - s * 0.1f, p);
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                Path t = new Path(); t.moveTo(cx, cy - s * 0.46f); t.lineTo(cx - s * 0.11f, cy - s * 0.28f); t.lineTo(cx + s * 0.11f, cy - s * 0.28f); t.close();
                c.drawPath(t, f);
                c.drawCircle(cx - s * 0.26f, cy - s * 0.24f, s * 0.07f, f);
                c.drawRect(cx + s * 0.19f, cy - s * 0.2f, cx + s * 0.33f, cy - s * 0.08f, f);
                c.drawCircle(cx, cy + s * 0.4f, s * 0.09f, f);
                break;
            }
            case "tv": {
                p.setStrokeWidth(s * 0.08f);
                c.drawRoundRect(new RectF(cx - s * 0.46f, cy - s * 0.34f, cx + s * 0.46f, cy + s * 0.22f), s * 0.08f, s * 0.08f, p);
                c.drawLine(cx - s * 0.2f, cy + s * 0.4f, cx + s * 0.2f, cy + s * 0.4f, p);
                break;
            }
            case "speaker": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                Path sp = new Path();
                sp.moveTo(cx - s * 0.45f, cy - s * 0.14f); sp.lineTo(cx - s * 0.25f, cy - s * 0.14f); sp.lineTo(cx, cy - s * 0.38f);
                sp.lineTo(cx, cy + s * 0.38f); sp.lineTo(cx - s * 0.25f, cy + s * 0.14f); sp.lineTo(cx - s * 0.45f, cy + s * 0.14f); sp.close();
                c.drawPath(sp, f);
                p.setStrokeWidth(s * 0.08f);
                c.drawArc(new RectF(cx - s * 0.1f, cy - s * 0.22f, cx + s * 0.34f, cy + s * 0.22f), -50, 100, false, p);
                c.drawArc(new RectF(cx - s * 0.2f, cy - s * 0.42f, cx + s * 0.5f, cy + s * 0.42f), -50, 100, false, p);
                break;
            }
            case "timer": {
                c.drawCircle(cx, cy + s * 0.05f, s * 0.4f, p);
                c.drawLine(cx, cy + s * 0.05f, cx, cy - s * 0.18f, p);
                c.drawLine(cx, cy + s * 0.05f, cx + s * 0.16f, cy + s * 0.14f, p);
                c.drawLine(cx - s * 0.12f, cy - s * 0.48f, cx + s * 0.12f, cy - s * 0.48f, p);
                break;
            }
            case "lock": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                c.drawRoundRect(new RectF(cx - s * 0.32f, cy - s * 0.05f, cx + s * 0.32f, cy + s * 0.42f), s * 0.08f, s * 0.08f, f);
                p.setStrokeWidth(s * 0.1f);
                c.drawArc(new RectF(cx - s * 0.2f, cy - s * 0.42f, cx + s * 0.2f, cy + s * 0.02f), 180, 180, false, p);
                c.drawLine(cx - s * 0.2f, cy - s * 0.2f, cx - s * 0.2f, cy - s * 0.05f, p);
                c.drawLine(cx + s * 0.2f, cy - s * 0.2f, cx + s * 0.2f, cy - s * 0.05f, p);
                break;
            }
            case "shuffle": {
                p.setStrokeWidth(s * 0.09f);
                Path a = new Path(); a.moveTo(cx - s * 0.48f, cy - s * 0.28f); a.cubicTo(cx - s * 0.05f, cy - s * 0.28f, cx + s * 0.05f, cy + s * 0.28f, cx + s * 0.42f, cy + s * 0.28f);
                Path b = new Path(); b.moveTo(cx - s * 0.48f, cy + s * 0.28f); b.cubicTo(cx - s * 0.05f, cy + s * 0.28f, cx + s * 0.05f, cy - s * 0.28f, cx + s * 0.42f, cy - s * 0.28f);
                c.drawPath(a, p); c.drawPath(b, p);
                c.drawLine(cx + s * 0.3f, cy - s * 0.42f, cx + s * 0.46f, cy - s * 0.28f, p); c.drawLine(cx + s * 0.3f, cy - s * 0.14f, cx + s * 0.46f, cy - s * 0.28f, p);
                c.drawLine(cx + s * 0.3f, cy + s * 0.14f, cx + s * 0.46f, cy + s * 0.28f, p); c.drawLine(cx + s * 0.3f, cy + s * 0.42f, cx + s * 0.46f, cy + s * 0.28f, p);
                break;
            }
            case "repeat": {
                p.setStrokeWidth(s * 0.09f);
                RectF r = new RectF(cx - s * 0.44f, cy - s * 0.3f, cx + s * 0.44f, cy + s * 0.3f);
                c.drawRoundRect(r, s * 0.18f, s * 0.18f, p);
                c.drawLine(cx + s * 0.08f, cy - s * 0.44f, cx + s * 0.22f, cy - s * 0.3f, p); c.drawLine(cx + s * 0.08f, cy - s * 0.16f, cx + s * 0.22f, cy - s * 0.3f, p);
                break;
            }
            case "heart": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                Path h = new Path();
                h.moveTo(cx, cy + s * 0.42f);
                h.cubicTo(cx - s * 0.6f, cy, cx - s * 0.42f, cy - s * 0.5f, cx, cy - s * 0.22f);
                h.cubicTo(cx + s * 0.42f, cy - s * 0.5f, cx + s * 0.6f, cy, cx, cy + s * 0.42f);
                c.drawPath(h, f);
                break;
            }
            case "cloud": case "rain": case "storm": {
                Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
                float oy = id.equals("cloud") ? 0 : -s * 0.12f;
                c.drawCircle(cx - s * 0.18f, cy + oy, s * 0.22f, f);
                c.drawCircle(cx + s * 0.08f, cy - s * 0.08f + oy, s * 0.28f, f);
                c.drawRoundRect(new RectF(cx - s * 0.45f, cy + oy, cx + s * 0.45f, cy + s * 0.22f + oy), s * 0.11f, s * 0.11f, f);
                if (id.equals("rain")) { p.setStrokeWidth(s * 0.07f); p.setColor(0xff64d2ff); for (int i = -1; i <= 1; i++) c.drawLine(cx + i * s * 0.2f, cy + s * 0.22f, cx + i * s * 0.2f - s * 0.06f, cy + s * 0.42f, p); }
                if (id.equals("storm")) { Paint y = icon(0xffffd60a, 0); y.setStyle(Paint.Style.FILL); Path z = new Path(); z.moveTo(cx + s * 0.02f, cy + s * 0.12f); z.lineTo(cx - s * 0.12f, cy + s * 0.34f); z.lineTo(cx, cy + s * 0.32f); z.lineTo(cx - s * 0.06f, cy + s * 0.5f); z.lineTo(cx + s * 0.12f, cy + s * 0.26f); z.lineTo(cx, cy + s * 0.28f); z.close(); c.drawPath(z, y); }
                break;
            }
            default: c.drawCircle(cx, cy, s * 0.4f, p);
        }
    }

    /** iOS-style battery: rounded outline with fill and nub. */
    static final float BAT_W = 50, BAT_H = 24;

    /** iOS-style battery: the percentage sits inside the icon, cut out of the filled part. */
    static void battery(Canvas c, float x, float cy, int level, boolean charging, int color) {
        float w = BAT_W, h = BAT_H, r = 7.5f;
        level = Math.max(0, Math.min(100, level));
        RectF o = new RectF(x, cy - h / 2, x + w, cy + h / 2);
        Paint f = icon(color, 0); f.setStyle(Paint.Style.FILL);
        f.setAlpha(90);
        c.drawRoundRect(o, r, r, f);                                                      // empty part
        c.drawRoundRect(new RectF(x + w + 2, cy - 4.5f, x + w + 5.5f, cy + 4.5f), 2, 2, f); // cap
        int fillCol = charging ? 0xff34c759 : (level <= 20 ? 0xffff3b30 : color);
        float fx = x + w * Math.max(6, level) / 100f;
        c.save(); c.clipRect(x, o.top, fx, o.bottom);
        f.setColor(fillCol); c.drawRoundRect(o, r, r, f);
        c.restore();
        // the number: dark where it sits on the fill, light on the empty part
        TextPaint t = text(BOLD, level == 100 ? 14.5f : 16, 0);
        t.setTextAlign(Paint.Align.CENTER);
        String n = String.valueOf(level);
        float ty = cy + 5.8f;
        boolean lightFill = Color.luminance(fillCol) > 0.5f;
        c.save(); c.clipRect(x, o.top, fx, o.bottom);
        t.setColor(lightFill ? 0xff111114 : Color.WHITE); c.drawText(n, x + w / 2, ty, t);
        c.restore();
        c.save(); c.clipRect(fx, o.top, x + w, o.bottom);
        t.setColor(color); c.drawText(n, x + w / 2, ty, t);
        c.restore();
        if (charging) {   // small bolt just left of the icon, like iOS
            float bx = x - 11, s = h * 0.42f;
            Path z = new Path();
            z.moveTo(bx + s * 0.18f, cy - s); z.lineTo(bx - s * 0.42f, cy + s * 0.12f); z.lineTo(bx - s * 0.02f, cy + s * 0.12f);
            z.lineTo(bx - s * 0.18f, cy + s); z.lineTo(bx + s * 0.42f, cy - s * 0.12f); z.lineTo(bx + s * 0.02f, cy - s * 0.12f); z.close();
            Paint b = icon(color, 0); b.setStyle(Paint.Style.FILL); c.drawPath(z, b);
        }
    }

    // ---------------------------------------------------------------- Liquid Glass shapes (clock, date, icons)

    /** Draws a shape in one colour, offset by dx,dy (screen coordinates). */
    interface Shape { void draw(Canvas c, float dx, float dy, int color); }

    private static final java.util.LinkedHashMap<String, Bitmap> GLASS = new java.util.LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Bitmap> e) { return size() > 24; }
    };

    /**
     * Liquid Glass version of any shape: the blurred backdrop seen through it, frosted, with a top sheen,
     * a bright top-left edge, a faint lower edge and a soft shadow. Built once (software canvas) and cached.
     */
    static void glassShape(Canvas c, String key, RectF b, Bitmap blurred, RectF screen, boolean light, Shape s) {
        String k = key + "|" + System.identityHashCode(blurred) + "|" + light;
        Bitmap out = GLASS.get(k);
        if (out == null) {
            out = buildGlass(b, blurred, screen, light, s);
            if (out == null) return;
            GLASS.put(k, out);
        }
        c.drawBitmap(out, b.left - GPAD, b.top - GPAD, gp);
    }

    static final int GPAD = 16;

    private static Bitmap buildGlass(RectF b, Bitmap blurred, RectF screen, boolean light, Shape s) {
        int w = (int) Math.ceil(b.width()) + 2 * GPAD, h = (int) Math.ceil(b.height()) + 2 * GPAD;
        if (w <= 0 || h <= 0) return null;
        float ox = b.left - GPAD, oy = b.top - GPAD;
        RectF all = new RectF(ox, oy, ox + w, oy + h);
        // 1. the glass body
        Bitmap body = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(body); bc.translate(-ox, -oy);
        s.draw(bc, 0, 0, Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (blurred != null) {
            BitmapShader bs = new BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix lm = new Matrix(); lm.setScale(screen.width() / blurred.getWidth(), screen.height() / blurred.getHeight());
            bs.setLocalMatrix(lm);
            p.setShader(bs);
            ColorMatrix cm = new ColorMatrix(new float[]{1.15f, 0, 0, 0, 28, 0, 1.15f, 0, 0, 28, 0, 0, 1.15f, 0, 28, 0, 0, 0, 1, 0});
            ColorMatrix sat = new ColorMatrix(); sat.setSaturation(1.5f); cm.preConcat(sat);
            p.setColorFilter(new ColorMatrixColorFilter(cm));
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
            bc.drawRect(all, p);
        }
        p.setShader(null); p.setColorFilter(null);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
        p.setColor(light ? 0x3dffffff : 0x70ffffff);                 // frost
        bc.drawRect(all, p);
        p.setColor(Color.WHITE);
        p.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[]{0x8cffffff, 0x00ffffff, 0x00ffffff, 0x26ffffff},
                new float[]{0f, 0.48f, 0.8f, 1f}, Shader.TileMode.CLAMP));                       // sheen + lower glow
        bc.drawRect(all, p);
        p.setShader(null);
        float e = Math.max(1.5f, b.height() * 0.018f);
        bc.drawBitmap(edge(b, ox, oy, w, h, s, e, e), ox, oy, alphaPaint(235));     // bright top-left rim
        bc.drawBitmap(edge(b, ox, oy, w, h, s, -e * 0.8f, -e * 0.8f), ox, oy, alphaPaint(110));   // faint lower-right rim
        // 2. shadow under it, then the body
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas oc = new Canvas(out);
        Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
        sh.setMaskFilter(new BlurMaskFilter(Math.max(4f, b.height() * 0.06f), BlurMaskFilter.Blur.NORMAL));
        int[] off = new int[2];
        Bitmap a = body.extractAlpha(sh, off);
        sh.setMaskFilter(null); sh.setColor(light ? 0x59000000 : 0x40000000);
        oc.drawBitmap(a, off[0], off[1] + Math.max(2f, b.height() * 0.03f), sh);
        a.recycle();
        oc.drawBitmap(body, 0, 0, null);
        body.recycle();
        return out;
    }

    private static Paint alphaPaint(int a) {
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)); p.setAlpha(a);
        return p;
    }

    /** The shape minus itself shifted by (sx, sy): a thin crescent on one side, used as the glass rim. */
    private static Bitmap edge(RectF b, float ox, float oy, int w, int h, Shape s, float sx, float sy) {
        Bitmap e = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(e); c.translate(-ox, -oy);
        s.draw(c, 0, 0, Color.WHITE);
        Bitmap cut = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cc = new Canvas(cut); cc.translate(-ox, -oy);
        s.draw(cc, sx, sy, Color.WHITE);
        Paint p = new Paint(); p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        c.translate(ox, oy); c.drawBitmap(cut, 0, 0, p);
        cut.recycle();
        return e;
    }

    /** Glass text. Font, size and alignment come from tmpl. */
    static void glassText(Canvas c, String str, float x, float y, TextPaint tmpl, Bitmap blurred, RectF screen, boolean light) {
        if (str == null || str.isEmpty()) return;
        final TextPaint tp = new TextPaint(tmpl); tp.clearShadowLayer();
        float tw = tp.measureText(str);
        Paint.FontMetrics fm = tp.getFontMetrics();
        float l = tp.getTextAlign() == Paint.Align.CENTER ? x - tw / 2 : tp.getTextAlign() == Paint.Align.RIGHT ? x - tw : x;
        RectF b = new RectF(l - 4, y + fm.ascent * 0.8f, l + tw + 4, y + fm.descent);
        String k = "t|" + str + "|" + x + "|" + y + "|" + tp.getTextSize() + "|" + System.identityHashCode(tp.getTypeface()) + "|" + tp.getTextAlign();
        glassShape(c, k, b, blurred, screen, light, (cv, dx, dy, col) -> { tp.setColor(col); cv.drawText(str, x + dx, y + dy, tp); });
    }

    /** Glass version of one of the drawn icons (see glyphRaw / playRaw). */
    static void glassGlyph(Canvas c, String id, float cx, float cy, float s, Bitmap blurred, RectF screen, boolean light) {
        RectF b = new RectF(cx - s * 0.7f, cy - s * 0.7f, cx + s * 0.7f, cy + s * 0.7f);
        glassShape(c, "g|" + id + "|" + cx + "|" + cy + "|" + s, b, blurred, screen, light, (cv, dx, dy, col) -> {
            switch (id) {
                case "#play": playRaw(cv, cx + dx, cy + dy, s, col); break;
                case "#pause": pauseRaw(cv, cx + dx, cy + dy, s, col); break;
                default: glyphRaw(cv, id, cx + dx, cy + dy, s, col);
            }
        });
    }

    /** Glass battery (level only; charging is said in words on the lock screen). */
    static void glassBattery(Canvas c, float x, float cy, int level, Bitmap blurred, RectF screen, boolean light) {
        RectF b = new RectF(x - 2, cy - 14, x + BAT_W + 8, cy + 14);
        glassShape(c, "b|" + x + "|" + cy + "|" + level, b, blurred, screen, light, (cv, dx, dy, col) -> battery(cv, x + dx, cy + dy, level, false, col));
    }
}
