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
import android.graphics.RadialGradient;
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

    // Figma Glass controls (0..1, angle in degrees: where the light comes from, clockwise from the right, 225 = top left)
    static float refraction = 0.6f, depth = 0.4f, dispersion = 0.4f, lightAngle = 225, lightI = 0.7f;

    /** backdrop scale: fixed 1/6, the blur itself is a real filter now (scaling alone looked pixelated) */
    static int scale() { return 6; }

    static int[] px, tmp;

    /**
     * frost: two box blurs per axis (a tent, close to a Gaussian) on the 1/6 size backdrop, radius 0..7 px of it
     * (= 0..42 px on screen). Cheap at this size, and bilinear sampling of a blurred image upscales smoothly.
     */
    static void blur(Bitmap b) {
        int r = Math.round(blur * 7);
        if (r < 1) return;
        int w = b.getWidth(), h = b.getHeight(), n = w * h;
        if (px == null || px.length < n) { px = new int[n]; tmp = new int[n]; }
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) { box(px, tmp, w, h, r, 1, w); box(tmp, px, h, w, r, w, 1); }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }

    /**
     * one sliding-window box blur along lines: `lines` lines of `len` pixels, pixel step `step`, line step `lineStep`.
     * Edge pixels repeat. Reads src, writes dst at the same positions
     */
    static void box(int[] src, int[] dst, int len, int lines, int r, int step, int lineStep) {
        float inv = 1f / (2 * r + 1);
        for (int l = 0; l < lines; l++) {
            int o = l * lineStep, last = o + (len - 1) * step;
            int a = 0, rr = 0, g = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[o + Math.max(0, Math.min(len - 1, i)) * step];
                a += c >>> 24; rr += (c >> 16) & 255; g += (c >> 8) & 255; bb += c & 255;
            }
            for (int i = 0; i < len; i++) {
                dst[o + i * step] = (Math.round(a * inv) << 24) | (Math.round(rr * inv) << 16) | (Math.round(g * inv) << 8) | Math.round(bb * inv);
                int out = src[i - r < 0 ? o : o + (i - r) * step], in = src[i + r + 1 > len - 1 ? last : o + (i + r + 1) * step];
                a += (in >>> 24) - (out >>> 24); rr += ((in >> 16) & 255) - ((out >> 16) & 255);
                g += ((in >> 8) & 255) - ((out >> 8) & 255); bb += (in & 255) - (out & 255);
            }
        }
    }

    /**
     * Liquid Glass on the GPU (API 33+), the controls of Figma's Glass effect: rounded-rect SDF; within `depth` of
     * the edge the backdrop is displaced inward along the edge normal with a circular-arc profile (1 - sqrt(1 - u^2),
     * strongest at the silhouette: lensing); R and B sampled at scaled offsets (dispersion); vibrancy 1.28; tint;
     * a light-angle rim highlight on both the lit and the opposite border (lit side brighter) plus an inner glow band;
     * a soft inner shade on the side away from the light; a spot under the pointer. Antialiased edge from the SDF.
     */
    static final String SKSL =
            "uniform shader bg;\n" +
            "uniform float2 size; uniform float radius; uniform float2 origin; uniform float depth; uniform float refr;\n" +
            "uniform float disp; uniform float2 light; uniform float lightI; uniform float4 tint; uniform float3 ptr; uniform float dens;\n" +
            "half4 main(float2 p) {\n" +
            "  float2 h = size * 0.5; float2 c = p - h;\n" +
            "  float r = min(radius, min(h.x, h.y));\n" +
            "  float2 q = abs(c) - (h - r);\n" +
            "  float sd = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n" +
            "  float2 s = float2(c.x < 0.0 ? -1.0 : 1.0, c.y < 0.0 ? -1.0 : 1.0);\n" +
            "  float2 n = (q.x > 0.0 || q.y > 0.0) ? normalize(max(q, 0.0)) * s : (q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y));\n" +
            "  float e = -sd;\n" +
            "  float t = clamp(e / max(depth, 1.0), 0.0, 1.0); float u = 1.0 - t;\n" +
            "  float bend = 1.0 - sqrt(max(0.0, 1.0 - u * u));\n" +
            "  float2 off = -n * bend * refr;\n" +
            "  float2 bp = origin + p;\n" +
            "  float4 mid = bg.eval(bp + off);\n" +
            "  float3 col = float3(bg.eval(bp + off * (1.0 + disp)).r, mid.g, bg.eval(bp + off * (1.0 - disp)).b);\n" +
            "  float cover = mid.a;\n" +   // below 1 only with See-through on; colors are premultiplied
            "  float L = dot(col, float3(0.213, 0.715, 0.072));\n" +
            "  col = clamp(mix(float3(L), col, 1.28), 0.0, cover);\n" +
            "  col = mix(col, tint.rgb, tint.a); cover = mix(cover, 1.0, tint.a);\n" +
            "  float white = smoothstep(0.55, 0.95, dot(col, float3(0.213, 0.715, 0.072)));\n" +
            "  float al = dot(n, light);\n" +
            "  float rim = (1.0 - smoothstep(0.4 * dens, 2.2 * dens, e)) * (0.30 + 0.70 * pow(abs(al), 1.5)) * (al > 0.0 ? 1.0 : 0.6);\n" +
            "  float band = u * u * u * 0.34 * (0.25 + 0.75 * max(al, 0.0)) + 0.07 * max(0.0, dot(c / h, light));\n" +   // + a sheen across the whole pane
            "  float glint = (1.0 - smoothstep(0.0, 3.0 * dens, e)) * pow(max(al, 0.0), 12.0) * 0.7;\n" +
            "  col *= 1.0 - u * u * 0.4 * max(-al, 0.0) * lightI;\n" +
            "  col *= 1.0 - 0.22 * white * (1.0 - smoothstep(0.0, 2.0 * dens, e)) * lightI;\n" +   // a white rim is invisible on a light theme
            "  col += float3(rim * 0.9 + band + glint) * lightI * (1.0 - 0.8 * white);\n" +
            "  if (ptr.z > 0.0) { float sr = min(160.0 * dens, max(size.x, size.y) * 0.6); float dd = length(p - ptr.xy);\n" +
            "    col += float3(0.18 * ptr.z * exp(-dd * dd / (2.0 * sr * sr * 0.25))); }\n" +
            "  float a = clamp(0.5 - sd, 0.0, 1.0);\n" +
            "  col = clamp(col, 0.0, 1.0); cover = max(cover, max(col.r, max(col.g, col.b)));\n" +
            "  return half4(half3(col * a), half(cover * a));\n" +
            "}\n";

    // the pointer, in window coordinates: panes light up around it (specular spot + brighter rim on that side)
    static float lx = -1, ly = -1;
    static long lightAt;

    static void lightAt(float x, float y) { lx = x; ly = y; lightAt = android.os.SystemClock.uptimeMillis(); frame(); }

    /** 1 while the pointer moves, fades out over 1.5 s after it stops */
    static float light() {
        if (lx < 0) return 0;
        long age = android.os.SystemClock.uptimeMillis() - lightAt;
        return age < 600 ? 1 : Math.max(0, 1 - (age - 600) / 900f);
    }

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

    /** registers every glass panel in a kept view tree again (a reused tab body after clear()) */
    static void registerTree(View v) {
        if (v.getBackground() instanceof Pane) register(v);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) registerTree(g.getChildAt(i));
        }
    }

    /** the glass surface itself. radii: 8 values like GradientDrawable.setCornerRadii */
    static final class Pane extends Drawable {
        final float[] radii;
        final int tint;
        final float density;
        final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), sheen = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint shade = new Paint(Paint.ANTI_ALIAS_FLAG), spot = new Paint(Paint.ANTI_ALIAS_FLAG), rimLight = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path(), edgePath = new Path(), innerPath = new Path(), shadePath = new Path();
        float rim;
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
            shade.setStyle(Paint.Style.STROKE);
            shade.setStrokeWidth(Math.max(1, density * 1.5f));
            rimLight.setStyle(Paint.Style.STROKE);
            rimLight.setStrokeWidth(Math.max(1, density * 1.5f));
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
            edge.setShader(new LinearGradient(0, b.top, 0, b.top + Math.max(1, b.height()), new int[]{0x66FFFFFF, 0x14FFFFFF, 0x08FFFFFF, 0x22FFFFFF},
                    new float[]{0, 0.18f, 0.8f, 1}, Shader.TileMode.CLAMP));
            // the glass's thickness: a band along the edge that bends the backdrop (drawn from a wider area), and a soft
            // dark line inside the bottom edge
            rim = Math.min(14 * density, Math.min(b.width(), b.height()) / 4f);
            float[] ir = new float[8];
            for (int i = 0; i < 8; i++) ir[i] = Math.max(0, radii[i] - rim);
            innerPath.reset();
            innerPath.addRoundRect(new RectF(b.left + rim, b.top + rim, b.right - rim, b.bottom - rim), ir, Path.Direction.CW);
            float sh = shade.getStrokeWidth() * 1.5f;
            float[] sr = new float[8];
            for (int i = 0; i < 8; i++) sr[i] = Math.max(0, radii[i] - sh);
            shadePath.reset();
            shadePath.addRoundRect(new RectF(b.left + sh, b.top + sh, b.right - sh, b.bottom - sh), sr, Path.Direction.CW);
            shade.setShader(new LinearGradient(0, b.top, 0, b.bottom, new int[]{0x00000000, 0x00000000, 0x30000000},
                    new float[]{0, 0.6f, 1}, Shader.TileMode.CLAMP));
        }

        Object shader;   // RuntimeShader, API 33+ (Object so the class still loads on older Android)
        final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.Matrix m = new android.graphics.Matrix();

        /** the GPU path: true if drawn */
        boolean drawShader(Canvas c, Rect b, Bitmap bd, View v) {
            if (android.os.Build.VERSION.SDK_INT < 33 || !c.isHardwareAccelerated()) return false;
            android.graphics.RuntimeShader rs = (android.graphics.RuntimeShader) shader;
            if (rs == null) { try { shader = rs = new android.graphics.RuntimeShader(SKSL); } catch (Throwable e) { return false; } }
            android.graphics.BitmapShader bs = new android.graphics.BitmapShader(bd, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            bs.setFilterMode(android.graphics.BitmapShader.FILTER_MODE_LINEAR);
            float k = (float) Math.max(1, bgW) / bd.getWidth();   // backdrop px -> window px
            m.setScale(k, k);
            bs.setLocalMatrix(m);
            v.getLocationInWindow(loc);
            rs.setInputShader("bg", bs);
            rs.setFloatUniform("size", b.width(), b.height());
            rs.setFloatUniform("radius", radii[0]);
            rs.setFloatUniform("origin", loc[0] - bgLoc[0] + b.left, loc[1] - bgLoc[1] + b.top);
            float minH = Math.min(b.width(), b.height()) / 2f;
            float dep = Math.min(minH, density * (4 + 36 * depth));
            rs.setFloatUniform("depth", dep);
            rs.setFloatUniform("refr", dep * 3f * refraction);
            rs.setFloatUniform("disp", 0.35f * dispersion);
            double an = Math.toRadians(lightAngle);
            rs.setFloatUniform("light", (float) Math.cos(an), (float) Math.sin(an));
            rs.setFloatUniform("lightI", lightI);
            rs.setFloatUniform("tint", ((tint >> 16) & 255) / 255f, ((tint >> 8) & 255) / 255f, (tint & 255) / 255f, (tint >>> 24) / 255f);
            float lt = light();
            rs.setFloatUniform("ptr", lx - loc[0] - b.left, ly - loc[1] - b.top, lt);
            rs.setFloatUniform("dens", density);
            glass.setShader(rs);
            int save = c.save();
            c.translate(b.left, b.top);
            c.drawRect(0, 0, b.width(), b.height(), glass);
            c.restoreToCount(save);
            return true;
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            Bitmap sbd = backdrop;
            if (on && sbd != null && !sbd.isRecycled() && getCallback() instanceof View && drawShader(c, b, sbd, (View) getCallback())) return;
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
                // refraction at the rim: the band shows the backdrop squeezed from a wider area, like light bent by curved glass
                if (rim > 2 && android.os.Build.VERSION.SDK_INT >= 26) {
                    int s2 = c.save();
                    c.clipOutPath(innerPath);
                    float g = rim * 1.6f * k;
                    src.set((int) Math.floor(x0 - g), (int) Math.floor(y0 - g), (int) Math.ceil(x0 + b.width() * k + g), (int) Math.ceil(y0 + b.height() * k + g));
                    c.drawBitmap(bd, src, dst, bmp);
                    c.restoreToCount(s2);
                }
            }
            c.drawRect(b, fill);
            c.drawRect(b, sheen);
            // specular spot under the pointer
            float lt = light();
            int[] wl = null;
            if (lt > 0 && cb instanceof View) {
                ((View) cb).getLocationInWindow(loc);
                float px = lx - loc[0], py = ly - loc[1], rad = Math.min(260 * density, Math.max(b.width(), b.height()) * 0.7f);
                if (px > b.left - rad && px < b.right + rad && py > b.top - rad && py < b.bottom + rad) {
                    spot.setShader(new RadialGradient(px, py, rad, new int[]{a(0x30FFFFFF, lt), a(0x0CFFFFFF, lt), 0}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
                    c.drawRect(b, spot);
                    rimLight.setShader(new RadialGradient(px, py, rad * 1.2f, new int[]{a(0xB0FFFFFF, lt), 0}, null, Shader.TileMode.CLAMP));
                    wl = loc;
                }
            }
            c.drawPath(shadePath, shade);
            c.restoreToCount(save);
            c.drawPath(edgePath, edge);
            if (wl != null) c.drawPath(edgePath, rimLight);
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

    /** a control's fill with the same light as the panes: its edge is bright facing the light, dim at the sides, half lit opposite */
    static final class Fill extends android.graphics.drawable.GradientDrawable {
        final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final int ink;

        Fill(int[] colors, int ink, float width) {
            super(Orientation.TOP_BOTTOM, colors);
            this.ink = ink;
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(width);
        }

        @Override protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            r.set(b);
            r.inset(edge.getStrokeWidth() / 2, edge.getStrokeWidth() / 2);
            double an = Math.toRadians(lightAngle);
            float x = (float) Math.cos(an), y = (float) Math.sin(an);
            LinearGradient g = new LinearGradient(x, y, -x, -y, new int[]{a(ink, 0.6f), a(ink, 0.12f), a(ink, 0.3f)}, new float[]{0, 0.55f, 1}, Shader.TileMode.CLAMP);
            android.graphics.Matrix fit = new android.graphics.Matrix();   // stretched to the control, so a wide button keeps a lit top edge
            fit.setScale(Math.max(1, b.width()) / 2f, Math.max(1, b.height()) / 2f);
            fit.postTranslate(b.exactCenterX(), b.exactCenterY());
            g.setLocalMatrix(fit);
            edge.setShader(g);
        }

        @Override public void draw(Canvas c) {
            super.draw(c);
            float k = Math.min(getCornerRadius(), Math.min(r.width(), r.height()) / 2);
            c.drawRoundRect(r, k, k, edge);
        }
    }

    /** c with its alpha scaled by f */
    static int a(int c, float f) { return (c & 0x00FFFFFF) | (Math.round((c >>> 24) * f) << 24); }

    static float[] radii(float r) { return new float[]{r, r, r, r, r, r, r, r}; }
}
