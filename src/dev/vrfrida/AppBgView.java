package dev.vrfrida;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

import java.util.Random;

/**
 * The app window's own animated background (behind the translucent surfaces): aurora blobs, drifting particles,
 * layered waves or a synthwave grid, in the current theme's colors. ~30 fps, stops drawing while not visible.
 */
final class AppBgView extends View {
    String kind = "aurora";
    float strength = 0.55f, speed = 1f;
    boolean animate = true;
    int surface, primary, secondary, tertiary;
    float px = -1, py = -1;               // pointer, the particles lean towards it a little
    boolean follow = true;                // the whole background leans (parallax) toward the pointer
    float sx = 0.5f, sy = 0.5f;           // smoothed pointer, 0..1
    int light;                            // light mode: aurora blends multiply-ish (no screen glow on white)
    // three backdrops in turn: the render thread may still be drawing the previous frame's one while this frame
    // paints the next, and painting the one it reads made the glass tear and flicker
    final android.graphics.Bitmap[] smalls = new android.graphics.Bitmap[3];
    int smallI;
    final Canvas smallC = new Canvas();

    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    final long t0 = System.currentTimeMillis();
    final float[][] dots = new float[70][5];
    final float[][] stars = new float[150][4];

    AppBgView(Context c) {
        super(c);
        Random r = new Random(7);
        for (float[] d : dots) { d[0] = r.nextFloat(); d[1] = r.nextFloat(); d[2] = 0.3f + r.nextFloat(); d[3] = r.nextFloat() * 6.28f; d[4] = r.nextFloat(); }
        for (float[] d : stars) { d[0] = r.nextFloat(); d[1] = r.nextFloat(); d[2] = r.nextFloat(); d[3] = r.nextFloat() * 6.28f; }
    }

    int onSurface, primaryContainer;
    android.graphics.Bitmap wall;         // the picture of the "wallpaper" kind, null when there is none
    MenuBgView over;                      // the synced menu background drawn on top of this view, null when it isn't picked

    void set(String kind, float strength, float speed, boolean animate, int surface, int primary, int secondary, int tertiary, int onSurface, int primaryContainer, boolean follow) {
        this.kind = kind; this.strength = strength; this.speed = speed; this.animate = animate;
        this.surface = surface; this.primary = primary; this.secondary = secondary; this.tertiary = tertiary;
        this.onSurface = onSurface; this.primaryContainer = primaryContainer; this.follow = follow;
        light = M3.luminance(surface) > 0.4 ? 1 : 0;
        invalidate();
    }

    static int alpha(int c, float a) { return (c & 0x00FFFFFF) | (Math.round(Math.max(0, Math.min(1, a)) * 255) << 24); }

    // Background frame rate (Customize > Background > Frame rate): ms between frames, 0 = still.
    // holdUntil: the app parks the background while a list scrolls / flings so the scroll gets the whole frame.
    static int frameMs = 33;
    static long holdUntil;
    static void hold(long ms) { holdUntil = Math.max(holdUntil, System.currentTimeMillis() + ms); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float t = animate ? (System.currentTimeMillis() - t0) / 1000f * speed : 12f;
        float tx = follow && px >= 0 ? px / Math.max(1, w) : 0.5f, ty = follow && py >= 0 ? py / Math.max(1, h) : 0.5f;
        sx += (tx - sx) * 0.06f; sy += (ty - sy) * 0.06f;
        boolean leaning = Math.abs(tx - sx) > 0.002f || Math.abs(ty - sy) > 0.002f;
        float d = getResources().getDisplayMetrics().density, ox = (sx - 0.5f) * 60 * d, oy = (sy - 0.5f) * 60 * d;
        scene(c, w, h, t, ox, oy);
        // Liquid Glass: the same frame at 1/6 size, blurred (Glass.blur), panels sample their part of it
        if (Glass.on && w > 0 && h > 0) {
            int k = Glass.scale(), bw = Math.max(1, Math.round(w / k)), bh = Math.max(1, Math.round(h / k));
            smallI = (smallI + 1) % smalls.length;
            android.graphics.Bitmap small = smalls[smallI];
            if (small == null || small.getWidth() != bw || small.getHeight() != bh) small = smalls[smallI] = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888);
            small.eraseColor(0);          // a see-through surface would pile up on the last frame
            smallC.setBitmap(small);
            smallC.save();
            smallC.scale(bw / w, bh / h);
            scene(smallC, w, h, t, ox, oy);
            if (over != null) {
                smallC.saveLayerAlpha(0, 0, w, h, Math.round(over.getAlpha() * 255));
                over.paint(smallC);
                smallC.restore();
            }
            smallC.restore();
            smallC.setBitmap(null);
            Glass.blur(small);
            Glass.backdrop = small;
            Glass.bgW = (int) w;
            getLocationInWindow(Glass.bgLoc);
            Glass.frame();
        }
        boolean moving = animate && frameMs > 0 && !kind.equals("off") && (!kind.equals("menu") || Glass.on) && (!kind.equals("wallpaper") || follow);
        long wait = Math.max(frameMs > 0 ? frameMs : 33, holdUntil - System.currentTimeMillis());
        if ((moving || leaning) && isShown()) postInvalidateDelayed(wait);
    }

    void scene(Canvas c, float w, float h, float t, float ox, float oy) {
        c.drawColor(surface);
        if (kind.equals("off") || kind.equals("menu") || w <= 0) return;
        float s = strength;
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        float d = getResources().getDisplayMetrics().density;
        switch (kind) {
            case "ribbons": {     // aurora curtains in the scheme colors, with stars drifting up behind
                drawStars(c, w, h, t, ox, oy, 0.45f * s, d);
                int[] cols = {primary, tertiary, secondary};
                for (int i = 0; i < 3; i++) {
                    path.reset();
                    float y0 = h * (0.25f + i * 0.18f) + oy;
                    path.moveTo(0, h);
                    for (int x = 0; x <= 60; x++) {
                        float fx = x / 60f * w;
                        path.lineTo(fx + ox, y0 + (float) Math.sin(fx * 0.004 / d * 1.5 + t * (0.3 + i * 0.1) + i * 2) * 90 * d * 0.7f + (float) Math.sin(fx * 0.011 / d * 1.5 - t * 0.5) * 30 * d * 0.7f);
                    }
                    path.lineTo(w, h);
                    path.close();
                    p.setShader(new LinearGradient(0, y0 - 120 * d, 0, y0 + 260 * d, new int[]{alpha(cols[i], 0), alpha(cols[i], 0.28f * s), alpha(cols[i], 0)},
                            new float[]{0, 0.3f, 1}, Shader.TileMode.CLAMP));
                    c.drawPath(path, p);
                }
                break;
            }
            case "material": {    // M3 Expressive shapes (cookie, clover, flower, burst...) drifting, turning and morphing
                float m = Math.min(w, h);
                int[] cols = {primaryContainer, tertiary, secondary, primary};
                for (int i = 0; i < SHAPES.length; i++) {
                    float[] o = SHAPES[i];
                    float cx = w * o[0] + m * 0.05f * (float) Math.sin(t * 0.13 + i * 1.9) + ox * (1 + i * 0.4f);
                    float cy = h * o[1] + m * 0.05f * (float) Math.cos(t * 0.11 + i * 2.7) + oy * (1 + i * 0.4f);
                    float r = m * o[2] * (1 + 0.04f * (float) Math.sin(t * 0.6 + i));
                    // morph shape i -> shape i+1 and back, slowly, each at its own pace
                    float k = 0.5f - 0.5f * (float) Math.cos(t * 0.35 * (0.7 + 0.15 * i) + i);
                    shapePath(path, cx, cy, r, SHAPE_N[i % SHAPE_N.length], SHAPE_A[i % SHAPE_A.length],
                            SHAPE_N[(i + 1) % SHAPE_N.length], SHAPE_A[(i + 1) % SHAPE_A.length], k, t * 9 * (i % 2 == 0 ? 1 : -1) * (0.6f + i * 0.1f));
                    p.setColor(alpha(cols[i % cols.length], s * (light == 1 ? 0.38f : 0.68f) * (0.7f + 0.3f * (1 - o[2]))));
                    c.drawPath(path, p);
                }
                break;
            }
            case "wallpaper":
                if (wall == null) break;
                p.setColor(alpha(0xFFFFFFFF, s * (surface >>> 24) / 255f));
                p.setFilterBitmap(true);
                Wallpaper.draw(c, wall, w, h, 15 * d, ox / 2, oy / 2, p);
                break;
            case "stars": drawStars(c, w, h, t, ox, oy, 0.9f * s, d); break;
            case "spiral": {      // the menu's Spiral Rings feel: rings breathing out of a point
                float cx = w * 0.6f + ox * 2, cy = h * 0.5f + oy * 2, step = 44 * d, max = 26 * step;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(10 * d);
                for (int i = 1; i < 26; i++) {
                    float r = (i * step + t * 40 * d) % max;
                    p.setColor(alpha(primary, 0.16f * s * (1 - r / max)));
                    c.drawCircle(cx, cy, r, p);
                }
                p.setStyle(Paint.Style.FILL);
                break;
            }
            case "blobs": {       // big soft blobs drifting around (lava lamp)
                int[] cols = {primary, tertiary, primaryContainer, secondary};
                float m = Math.min(w, h);
                for (int i = 0; i < 4; i++) {
                    float cx = w * (0.5f + 0.35f * (float) Math.sin(t * 0.21 + i * 1.7)) + ox * 3, cy = h * (0.5f + 0.3f * (float) Math.cos(t * 0.17 + i * 2.3)) + oy * 3;
                    float r = m * (0.18f + 0.05f * (float) Math.sin(t * 0.5 + i)) * 1.8f;
                    p.setShader(new RadialGradient(cx, cy, r, new int[]{alpha(cols[i], 0.42f * s), alpha(cols[i], 0.25f * s), alpha(cols[i], 0)}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
                    c.drawCircle(cx, cy, r, p);
                }
                break;
            }
            case "aurora": {
                int[] cols = {primary, tertiary, secondary, primary};
                for (int i = 0; i < 4; i++) {
                    float cx = w * (0.5f + 0.42f * (float) Math.sin(t * 0.11 * (1 + i * 0.37) + i * 1.7));
                    float cy = h * (0.5f + 0.40f * (float) Math.cos(t * 0.09 * (1 + i * 0.29) + i * 2.3));
                    float r = Math.max(w, h) * (0.38f + 0.08f * (float) Math.sin(t * 0.2 + i));
                    p.setShader(new RadialGradient(cx, cy, r, alpha(cols[i], 0.34f * s), alpha(cols[i], 0), Shader.TileMode.CLAMP));
                    c.drawCircle(cx, cy, r, p);
                }
                break;
            }
            case "particles": {
                for (float[] o : dots) {
                    float x = (o[0] + t * 0.012f * o[2]) % 1f, y = (o[1] - t * 0.02f * o[2] + 10) % 1f;
                    x = x * w + (float) Math.sin(t * 0.6 + o[3]) * 12 * d;
                    y = y * h;
                    if (px >= 0) { float dx = px - x, dy = py - y, dist = (float) Math.hypot(dx, dy); if (dist < 220 * d) { float k = (1 - dist / (220 * d)) * 18 * d; x += dx / Math.max(1, dist) * k; y += dy / Math.max(1, dist) * k; } }
                    float tw = 0.5f + 0.5f * (float) Math.sin(t * 1.5 + o[3] * 3);
                    int col = o[4] < 0.5f ? primary : o[4] < 0.8f ? tertiary : secondary;
                    float r = (1.2f + o[2] * 2.2f) * d;
                    p.setShader(new RadialGradient(x, y, r * 4, alpha(col, 0.5f * s * tw), alpha(col, 0), Shader.TileMode.CLAMP));
                    c.drawCircle(x, y, r * 4, p);
                    p.setShader(null);
                    p.setColor(alpha(col, (0.45f + 0.5f * tw) * s));
                    c.drawCircle(x, y, r, p);
                }
                break;
            }
            case "waves": {
                int[] cols = {tertiary, secondary, primary};
                for (int i = 0; i < 3; i++) {
                    path.reset();
                    float base = h * (0.58f + i * 0.13f), amp = h * (0.05f + i * 0.015f);
                    path.moveTo(0, h);
                    for (int x = 0; x <= 48; x++) {
                        float fx = x / 48f * w;
                        float y = base + amp * (float) Math.sin(fx / w * 6.28 * (1.2 + i * 0.4) + t * (0.5 + i * 0.25) + i * 2)
                                + amp * 0.4f * (float) Math.sin(fx / w * 6.28 * 3.1 - t * 0.7);
                        path.lineTo(fx, y);
                    }
                    path.lineTo(w, h);
                    path.close();
                    p.setShader(new LinearGradient(0, base - amp, 0, h, alpha(cols[i], (0.22f + i * 0.08f) * s), alpha(cols[i], 0.03f * s), Shader.TileMode.CLAMP));
                    c.drawPath(path, p);
                }
                break;
            }
            case "grid": {
                float horizon = h * 0.42f;
                p.setShader(new LinearGradient(0, 0, 0, horizon, alpha(tertiary, 0), alpha(primary, 0.28f * s), Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, horizon, p);
                p.setShader(null);
                // sun
                float sr = h * 0.16f;
                p.setShader(new LinearGradient(0, horizon - sr, 0, horizon, alpha(tertiary, 0.55f * s), alpha(primary, 0.35f * s), Shader.TileMode.CLAMP));
                c.drawCircle(w / 2, horizon, sr, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Math.max(1, getResources().getDisplayMetrics().density * 1.2f));
                p.setColor(alpha(primary, 0.4f * s));
                c.drawLine(0, horizon, w, horizon, p);
                float scroll = (t * 0.35f) % 1f;
                for (int i = 0; i < 14; i++) {
                    float z = (i + scroll) / 14f, y = horizon + (h - horizon) * z * z;
                    p.setColor(alpha(primary, 0.38f * s * z));
                    c.drawLine(0, y, w, y, p);
                }
                for (int i = -12; i <= 12; i++) {
                    p.setColor(alpha(primary, 0.3f * s));
                    c.drawLine(w / 2 + i * w * 0.03f, horizon, w / 2 + i * w * 0.22f, h, p);
                }
                p.setStyle(Paint.Style.FILL);
                break;
            }
        }
        p.setShader(null);
    }

    /** twinkling stars drifting upward, nearer ones faster, bigger and more parallax */
    // material: {x, y, size} of each shape, and the shape families as polar waves r = 1 + a*cos(n*theta)
    static final float[][] SHAPES = {{0.12f, 0.2f, 0.34f}, {0.85f, 0.15f, 0.22f}, {0.7f, 0.78f, 0.38f}, {0.3f, 0.85f, 0.18f}, {0.5f, 0.45f, 0.12f}, {0.95f, 0.55f, 0.16f}, {0.05f, 0.6f, 0.14f}};
    static final int[] SHAPE_N = {9, 4, 6, 12, 5, 8, 3};                       // cookie9, clover, flower, burst, pentagon, sunny, triangle
    static final float[] SHAPE_A = {0.08f, 0.2f, 0.13f, 0.05f, 0.09f, 0.06f, 0.12f};

    /** a closed polar shape blended between two waves (k 0..1), rotated by rot degrees */
    static void shapePath(Path path, float cx, float cy, float r, int n1, float a1, int n2, float a2, float k, float rot) {
        path.reset();
        for (int deg = 0; deg <= 360; deg += 2) {
            double th = Math.toRadians(deg);
            double rr = r * ((1 - k) * (1 + a1 * Math.cos(n1 * th)) + k * (1 + a2 * Math.cos(n2 * th))) / (1 + Math.max(a1, a2));
            double ang = th + Math.toRadians(rot);
            float x = cx + (float) (Math.cos(ang) * rr), y = cy + (float) (Math.sin(ang) * rr);
            if (deg == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
    }

    void drawStars(Canvas c, float w, float h, float t, float ox, float oy, float a, float d) {
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        for (float[] o : stars) {
            float z = o[2], y = ((o[1] - t * (0.006f + z * 0.02f)) % 1f + 1f) % 1f;
            float x = o[0] * w + ox * z, yy = y * h + oy * z;
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * 2 + o[3]));
            p.setColor(alpha(z > 0.8f ? primary : onSurface, a * tw));
            c.drawCircle(x, yy, (0.6f + z * 1.6f) * d, p);
        }
    }

    @Override protected void onVisibilityChanged(View v, int vis) { super.onVisibilityChanged(v, vis); if (vis == VISIBLE) invalidate(); }
}
