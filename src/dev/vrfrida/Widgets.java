package dev.vrfrida;

import android.content.Context;
import android.graphics.BitmapShader;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import java.util.Map;
import java.util.function.Consumer;

/** the app's hand-drawn widgets: switch, slider, logo, game icon. Material You draws them like the menu's m3* widgets. */
final class Widgets {
    /** one clock for every looping animation: the UI is rebuilt on each tab switch, and a per-view start time made
     *  the logo, loading shape and patterns jump back to their first frame every time */
    static final long T0 = System.currentTimeMillis();

    private Widgets() {}

    static int a(int c, float alpha) { return (c & 0x00FFFFFF) | (Math.round(Math.max(0, Math.min(1, alpha)) * 255) << 24); }

    /** critically-damped-ish spring; bounce 0 = no overshoot, 1 = wobbly. step() returns true while still moving */
    static final class Spring {
        float x, v, target;
        float bounce = 0.6f, speed = 1f;
        Spring(float x) { this.x = x; this.target = x; }
        boolean step(float dt) {
            float zeta = 1f - 0.78f * bounce, w = 26f * speed;    // damping ratio, natural frequency (rad/s)
            dt = Math.min(dt, 0.032f);
            for (int i = 0; i < 4; i++) {                          // substeps keep stiff springs stable
                float h = dt / 4, acc = -w * w * (x - target) - 2 * zeta * w * v;
                v += acc * h; x += v * h;
            }
            if (Math.abs(x - target) < 0.001f && Math.abs(v) < 0.01f) { x = target; v = 0; return false; }
            return true;
        }
    }

    // ================================================================ switch
    /** M3 switch exactly like the menu's m3Switch (track, outline, growing thumb, check / cross icon in the thumb), or iOS-style glass */
    static final class Switch extends View {
        final Map<String, Integer> S;
        final boolean glass, icons;
        boolean on;
        final Spring pos, grow = new Spring(0);
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path tick = new Path();
        final RectF rf = new RectF();
        long last;
        final float d;

        Switch(Context c, Map<String, Integer> S, boolean on, boolean glass, boolean icons, float bounce, float speed) {
            super(c);
            this.S = S; this.on = on; this.glass = glass; this.icons = icons;
            pos = new Spring(on ? 1 : 0);
            pos.bounce = grow.bounce = bounce; pos.speed = grow.speed = speed;
            d = c.getResources().getDisplayMetrics().density;
            setDuplicateParentStateEnabled(true);    // the row's pressed / hovered state makes the thumb grow
        }

        int col(String k) { Integer v = S.get(k); return v == null ? 0xFFFF00FF : v; }

        void set(boolean v) { on = v; pos.target = v ? 1 : 0; kick(); }

        void kick() { last = 0; postInvalidateOnAnimation(); }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            float t = isPressed() ? 1f : isHovered() ? 0.35f : 0f;
            if (t != grow.target) { grow.target = t; kick(); }
        }

        @Override protected void onDraw(Canvas c) {
            long now = System.nanoTime();
            float dt = last == 0 ? 0.016f : (now - last) / 1e9f;
            last = now;
            boolean moving = pos.step(dt) | grow.step(dt);
            float w = getWidth(), h = getHeight(), k = Math.max(0, Math.min(1, pos.x)), ko = pos.x, g = grow.x;
            if (glass) drawGlass(c, w, h, k, ko, g); else drawM3(c, w, h, k, ko, g);
            if (moving) postInvalidateOnAnimation(); else last = 0;
        }

        void drawM3(Canvas c, float w, float h, float k, float ko, float g) {
            float th = h;
            rf.set(0, 0, w, th);
            p.setStyle(Paint.Style.FILL);
            p.setColor(M3.mix(col("surfaceContainerHighest"), col("primary"), k));
            c.drawRoundRect(rf, th / 2, th / 2, p);
            if (k < 1) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d);
                p.setColor(a(col("outline"), 1 - k));
                rf.inset(d, d);
                c.drawRoundRect(rf, th / 2 - d, th / 2 - d, p);
            }
            // thumb: 16dp off (24 with icons), 24 on, 28 while held; travels with overshoot (ko)
            float small = icons ? 0.75f : 0.5f, base = th * (small + (0.75f - small) * k), dia = base + (th * 0.875f - base) * Math.min(1, g);
            float cx = th / 2 + ko * (w - th), cy = th / 2;
            p.setStyle(Paint.Style.FILL);
            int thumbOn = g > 0.3f ? col("primaryContainer") : col("onPrimary");
            p.setColor(M3.mix(col("outline"), thumbOn, k));
            c.drawCircle(cx, cy, dia / 2, p);
            if (!icons) return;
            // icons drawn around the thumb's own center (the mockup's offset-check bug can't happen here)
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeWidth(2 * d);
            float s = dia * 0.36f;
            if (k > 0.5f) {
                p.setColor(a(col("onPrimaryContainer"), (k - 0.5f) * 2));
                tick.reset();
                tick.moveTo(cx - s * 0.95f, cy + s * 0.02f); tick.lineTo(cx - s * 0.28f, cy + s * 0.68f); tick.lineTo(cx + s * 0.98f, cy - s * 0.62f);
                c.drawPath(tick, p);
            } else {
                p.setColor(a(col("surfaceContainerHighest"), (0.5f - k) * 2));
                float x = s * 0.7f;
                c.drawLine(cx - x, cy - x, cx + x, cy + x, p);
                c.drawLine(cx - x, cy + x, cx + x, cy - x, p);
            }
        }

        void drawGlass(Canvas c, float w, float h, float k, float ko, float g) {
            rf.set(0, 0, w, h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(M3.mix(0x52787880, col("success"), k));
            c.drawRoundRect(rf, h / 2, h / 2, p);
            // white pill thumb, stretches + turns see-through while held (the "liquid" lens)
            float th = h - 4 * d, tw = th * 1.45f + th * 0.4f * g, tx = 2 * d + ko * (w - 4 * d - tw), cy = h / 2, grow = th * 0.22f * g;
            rf.set(tx - grow / 2, cy - th / 2 - grow, tx + tw + grow / 2, cy + th / 2 + grow);
            p.setColor(0x40000000);
            rf.offset(0, 1.5f * d);
            c.drawRoundRect(rf, rf.height() / 2, rf.height() / 2, p);
            rf.offset(0, -1.5f * d);
            p.setColor(a(0xFFFFFFFF, 1f - 0.4f * g));
            c.drawRoundRect(rf, rf.height() / 2, rf.height() / 2, p);
            if (g > 0.05f) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(d);
                p.setColor(a(0xFFFFFFFF, 0.8f * g));
                c.drawRoundRect(rf, rf.height() / 2, rf.height() / 2, p);
            }
        }
    }

    // ================================================================ slider
    /**
     * M3 expressive slider (16dp track, 4dp bar handle with a gap on both sides, handle thins while held) or the
     * glass one (thin track, round white knob that swells). Value 0..1; the caller quantizes.
     */
    static final class Slider extends View {
        final Map<String, Integer> S;
        final boolean glass;
        final Spring shown, held = new Spring(0);
        float value;
        Consumer<Float> onChange;
        Runnable onRelease;
        boolean dragging;
        long last;
        final float d;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF rf = new RectF();
        int[] hueStops;          // non-null: the track is a hue rainbow (seed hue slider)

        Slider(Context c, Map<String, Integer> S, float value, boolean glass, float bounce, float speed) {
            super(c);
            this.S = S; this.glass = glass; this.value = value;
            shown = new Spring(value);
            shown.bounce = held.bounce = bounce * 0.6f; shown.speed = held.speed = speed;
            d = c.getResources().getDisplayMetrics().density;
        }

        int col(String k) { Integer v = S.get(k); return v == null ? 0xFFFF00FF : v; }

        void setValue(float v) { value = Math.max(0, Math.min(1, v)); shown.target = value; if (dragging) { shown.x = value; shown.v = 0; } postInvalidateOnAnimation(); }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            float pad = glass ? 16 * d : 2 * d, v = (e.getX() - pad) / Math.max(1, getWidth() - 2 * pad);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = false; held.target = 1;
                    value = Math.max(0, Math.min(1, v)); shown.target = value;      // a tap springs there
                    if (onChange != null) onChange.accept(value);
                    last = 0; postInvalidateOnAnimation();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    setValue(v);
                    if (onChange != null) onChange.accept(value);
                    return true;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                    dragging = false; held.target = 0;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    if (onRelease != null) onRelease.run();
                    last = 0; postInvalidateOnAnimation();
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override protected void onDraw(Canvas c) {
            long now = System.nanoTime();
            float dt = last == 0 ? 0.016f : (now - last) / 1e9f;
            last = now;
            boolean moving = shown.step(dt) | held.step(dt);
            float w = getWidth(), h = getHeight(), cy = h / 2, g = Math.max(0, held.x);
            float pad = glass ? 16 * d : 2 * d, span = w - 2 * pad, x = pad + span * Math.max(-0.02f, Math.min(1.02f, shown.x));
            p.setStyle(Paint.Style.FILL);
            if (glass) {
                float t = 3 * d;
                rf.set(pad, cy - t, pad + span, cy + t);
                p.setColor(0x29FFFFFF);
                if (hueStops != null) p.setShader(new android.graphics.LinearGradient(pad, 0, pad + span, 0, hueStops, null, Shader.TileMode.CLAMP));
                c.drawRoundRect(rf, t, t, p);
                p.setShader(null);
                if (hueStops == null) { rf.set(pad, cy - t, x, cy + t); p.setColor(col("primary")); c.drawRoundRect(rf, t, t, p); }
                float r = 14 * d + 5 * d * g;
                p.setColor(0x55000000);
                c.drawCircle(x, cy + 1.5f * d, r, p);
                p.setColor(a(0xFFFFFFFF, 1f - 0.35f * g));
                c.drawCircle(x, cy, r, p);
            } else {
                float t = 8 * d, gap = 6 * d, hw = (4 - 2 * g) * d / 2;
                if (hueStops != null) {
                    rf.set(pad, cy - t, pad + span, cy + t);
                    p.setShader(new android.graphics.LinearGradient(pad, 0, pad + span, 0, hueStops, null, Shader.TileMode.CLAMP));
                    c.drawRoundRect(rf, t, t, p);
                    p.setShader(null);
                } else {
                    if (x - gap > pad + d) { rf.set(pad, cy - t, x - gap, cy + t); p.setColor(col("primary")); drawTrack(c, rf, t, 2 * d); }
                    if (x + gap < pad + span - d) { rf.set(x + gap, cy - t, pad + span, cy + t); p.setColor(col("secondaryContainer")); drawTrack(c, rf, 2 * d, t); }
                }
                rf.set(x - hw, cy - h * 0.46f, x + hw, cy + h * 0.46f);
                p.setColor(hueStops != null ? col("onSurface") : col("primary"));
                c.drawRoundRect(rf, hw, hw, p);
            }
            if (moving) postInvalidateOnAnimation(); else last = 0;
        }

        /** a track piece with different outer / inner corner radii (M3: round outside, tight next to the handle) */
        void drawTrack(Canvas c, RectF r, float left, float right) {
            Path path = new Path();
            path.addRoundRect(r, new float[]{left, left, right, right, right, right, left, left}, Path.Direction.CW);
            c.drawPath(path, p);
        }
    }

    // ================================================================ logo
    /** the launcher icon itself, duotoned in the scheme's primary, floating a little */
    /** the app mark: the v in an M3 cookie shape (same as the launcher icon and the boot screen), turning and morphing slowly */
    static final class Logo extends View {
        int container, ink;
        boolean animate;
        float speed = 1f;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Path shape = new android.graphics.Path(), v = new android.graphics.Path();
        final long t0 = T0;

        Logo(Context c, int container, int ink, boolean animate) {
            super(c);
            this.container = container; this.ink = ink; this.animate = animate;
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), t = animate ? (System.currentTimeMillis() - t0) / 1000f * speed : 0;
            float s = Math.min(w, h) / 2, cx = w / 2, cy = h / 2;
            // cookie, breathing a little toward the flower
            float k = animate ? 0.5f - 0.5f * (float) Math.cos(t * 0.8) : 0;
            AppBgView.shapePath(shape, cx, cy, s, AppBgView.SHAPE_N[0], AppBgView.SHAPE_A[0], AppBgView.SHAPE_N[2], AppBgView.SHAPE_A[2], k, t * 12);
            p.setStyle(Paint.Style.FILL);
            p.setColor(container);
            c.drawPath(shape, p);
            float m = s * 0.4f;
            v.reset();
            v.moveTo(cx - m, cy - m * 0.62f); v.lineTo(cx, cy + m * 0.72f); v.lineTo(cx + m, cy - m * 0.62f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s * 0.17f);
            p.setColor(ink);
            c.drawPath(v, p);
            if (animate && isShown()) postInvalidateDelayed(33);
        }
    }

    // ================================================================ M3 Expressive loading indicator
    /** a shape that keeps turning and morphing through the expressive shapes (cookie, clover, flower, burst...), in a container circle */
    /** skeleton placeholder: `rows` fake list rows (icon + two text bars) with a highlight sweeping across; stops when hidden */
    static final class Shimmer extends View {
        final int rows, base, shine;
        final boolean icons;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), s = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final Matrix m = new Matrix();
        final long t0 = T0;
        android.graphics.LinearGradient grad;

        Shimmer(Context c, int rows, boolean icons, int base, int shine) { super(c); this.rows = rows; this.icons = icons; this.base = base; this.shine = shine; }

        @Override protected void onMeasure(int wm, int hm) {
            float d = getResources().getDisplayMetrics().density;
            setMeasuredDimension(MeasureSpec.getSize(wm), Math.round(rows * 64 * d));
        }

        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density, w = getWidth(), rh = 64 * d;
            if (grad == null) grad = new android.graphics.LinearGradient(0, 0, 160 * d, 0, new int[]{base, shine, base}, null, Shader.TileMode.CLAMP);
            float t = ((System.currentTimeMillis() - t0) % 1400) / 1400f;
            m.setTranslate(-160 * d + t * (w + 160 * d), 0);
            grad.setLocalMatrix(m);
            p.setColor(base);
            s.setShader(grad);
            for (int i = 0; i < rows; i++) {
                float y = i * rh + 10 * d, x = 12 * d;
                if (icons) { r.set(x, y, x + 44 * d, y + 44 * d); bar(c, r, 12 * d); x += 56 * d; }
                float tw = (w - x - 16 * d) * (0.75f - 0.12f * (i % 3));
                r.set(x, y + 6 * d, x + tw, y + 20 * d); bar(c, r, 7 * d);
                r.set(x, y + 28 * d, x + tw * 0.55f, y + 38 * d); bar(c, r, 5 * d);
            }
            if (isShown()) postInvalidateOnAnimation();
        }

        void bar(Canvas c, RectF r, float rad) { c.drawRoundRect(r, rad, rad, p); c.drawRoundRect(r, rad, rad, s); }
    }

    static final class Loading extends View {
        static final int[] N = {9, 4, 6, 12, 5, 8};
        static final float[] A = {0.08f, 0.2f, 0.13f, 0.05f, 0.1f, 0.06f};
        final int color, container;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final long t0 = T0;

        Loading(Context c, int color, int container) { super(c); this.color = color; this.container = container; }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), R = Math.min(w, h) / 2, cx = w / 2, cy = h / 2;
            if (container != 0) { p.setColor(container); c.drawCircle(cx, cy, R, p); }
            float t = (System.currentTimeMillis() - t0) / 1000f, beat = t / 0.65f;
            int step = (int) beat;
            float f = beat - step;
            float k = 1 - (float) (Math.exp(-f * 9) * Math.cos(f * 11));       // springy morph into the next shape (overshoots a little)
            p.setColor(color);
            AppBgView.shapePath(path, cx, cy, R * (container != 0 ? 0.64f : 0.92f), N[step % N.length], A[step % A.length],
                    N[(step + 1) % N.length], A[(step + 1) % A.length], k, t * 110 + step * 50 + k * 40);
            c.drawPath(path, p);
            if (isShown()) postInvalidateOnAnimation();
        }
    }

    // ================================================================ game icon in a scalloped "cookie" shape
    /** M3 expressive shape: the game's icon in a slowly turning 12-scallop cookie (the icon itself stays upright) */
    static final class Cookie extends View {
        final Bitmap icon;
        final int fill, ink;
        final String letter;
        boolean animate;
        float speed = 1f;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Path shape = new Path();
        final Matrix m = new Matrix();
        final long t0 = T0;

        Cookie(Context c, Bitmap icon, String letter, int fill, int ink, boolean animate) {
            super(c);
            this.icon = icon; this.letter = letter; this.fill = fill; this.ink = ink; this.animate = animate;
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2, cx = w / 2, cy = h / 2;
            float rot = animate ? ((System.currentTimeMillis() - t0) / 1000f * speed * 15f) % 360f : 0;
            shape.reset();
            int n = 12;
            for (int i = 0; i <= 360; i += 3) {
                double a = Math.toRadians(i + rot), rr = r * (0.92 + 0.08 * Math.cos(Math.toRadians(i) * n));
                float x = cx + (float) (Math.cos(a) * rr), y = cy + (float) (Math.sin(a) * rr);
                if (i == 0) shape.moveTo(x, y); else shape.lineTo(x, y);
            }
            shape.close();
            if (icon != null) {
                BitmapShader bs = new BitmapShader(icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                m.setScale(w / icon.getWidth(), h / icon.getHeight());
                bs.setLocalMatrix(m);
                p.setShader(bs);
                c.drawPath(shape, p);
                p.setShader(null);
            } else {
                p.setColor(fill);
                c.drawPath(shape, p);
                p.setColor(ink);
                p.setTextSize(r * 0.9f);
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText(letter, cx, cy + r * 0.32f, p);
            }
            if (animate && isShown()) postInvalidateDelayed(33);
        }
    }
}
