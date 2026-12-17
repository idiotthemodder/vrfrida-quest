package dev.vrfrida;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Liquid Glass panels. Android can't blur the views behind a view, so AppBgView also paints the background into a tiny
 * bitmap (1/8 .. 1/24 size) every frame; a glass panel draws the part of that bitmap under itself, scaled back up with
 * bilinear filtering (that is the blur), saturated, then a translucent tint, a soft sheen and lit edges on top.
 */
final class Glass {
    static boolean on;                 // AppBgView only renders the backdrop while the Liquid Glass style is picked
    static float blur = 0.5f;          // 0..1 -> backdrop scale 1/8 .. 1/24
    static Bitmap backdrop;
    static final int[] bgLoc = new int[2];
    static int bgW = 1;                // AppBgView's width, backdrop.getWidth() / bgW = its scale
    static final List<WeakReference<View>> hosts = new ArrayList<>();

    static int scale() { return Math.round(8 + 16 * blur); }

    static void register(View v) {
        for (WeakReference<View> r : hosts) if (r.get() == v) return;
        hosts.add(new WeakReference<>(v));
    }

    /** a new backdrop frame: the panels redraw (only their own background, children keep their display lists) */
    static void frame() {
        for (int i = hosts.size() - 1; i >= 0; i--) {
            View v = hosts.get(i).get();
            if (v == null || !v.isAttachedToWindow()) hosts.remove(i);
            else v.invalidate();
        }
    }

    static void clear() { hosts.clear(); }

    /** the glass surface itself. radii: 8 values like GradientDrawable.setCornerRadii */
    static final class Pane extends Drawable {
        final float[] radii;
        final int tint;
        final float density;
        final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path(), edgePath = new Path();
        final RectF r = new RectF();
        final Rect src = new Rect();
        final RectF dst = new RectF();
        final int[] loc = new int[2];

        /** tint = the surface color with its alpha already set (how see-through the panel is) */
        Pane(float[] radii, int tint, float density) {
            this.radii = radii; this.tint = tint; this.density = density;
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(1.8f);
            bmp.setColorFilter(new ColorMatrixColorFilter(cm));
            fill.setColor(tint);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1, density));
        }

        @Override protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            r.set(b);
            r.inset(edge.getStrokeWidth() / 2, edge.getStrokeWidth() / 2);
            path.reset();
            path.addRoundRect(new RectF(b), radii, Path.Direction.CW);
            sheen.setShader(new LinearGradient(b.left, b.top, b.left + b.width() * 0.6f, b.top + b.height(), new int[]{0x1CFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x0AFFFFFF},
                    new float[]{0, 0.35f, 0.7f, 1}, Shader.TileMode.CLAMP));
            edgePath.reset();
            edgePath.addRoundRect(r, radii, Path.Direction.CW);
            edge.setShader(new LinearGradient(0, b.top, 0, b.top + Math.max(1, b.height()), new int[]{0x55FFFFFF, 0x10FFFFFF, 0x08FFFFFF, 0x18FFFFFF},
                    new float[]{0, 0.18f, 0.8f, 1}, Shader.TileMode.CLAMP));
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            int save = c.save();
            c.clipPath(path);
            Bitmap bd = backdrop;
            Object cb = getCallback();
            if (on && bd != null && !bd.isRecycled() && cb instanceof View) {
                View v = (View) cb;
                v.getLocationInWindow(loc);
                // panes are never scrolling views themselves, so bounds are plain view coordinates
                float k = (float) bd.getWidth() / Math.max(1, bgW);
                float x0 = (loc[0] - bgLoc[0] + b.left) * k, y0 = (loc[1] - bgLoc[1] + b.top) * k;
                src.set((int) Math.floor(x0), (int) Math.floor(y0), (int) Math.ceil(x0 + b.width() * k), (int) Math.ceil(y0 + b.height() * k));
                dst.set(b);
                c.drawBitmap(bd, src, dst, bmp);
            }
            c.drawRect(b, fill);
            c.drawRect(b, sheen);
            c.restoreToCount(save);
            c.drawPath(edgePath, edge);
        }

        @Override public void getOutline(Outline o) {
            float rr = radii[0];
            boolean same = true;
            for (float x : radii) if (x != rr) same = false;
            if (same) o.setRoundRect(getBounds(), rr); else o.setConvexPath(path);
            o.setAlpha(0.5f);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static float[] radii(float r) { return new float[]{r, r, r, r, r, r, r, r}; }
}
