package dev.vrfrida;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Your own pictures as a background, for this app (Customize) and the in-game menu (Menu Look). They live in
 * /sdcard/vrfrida/wallpapers and are named "wallpapers/<file>", the same way the menu names them.
 */
final class Wallpaper {
    static final int MAX_SIDE = 2048;
    static final long MENU_MAX = 4L << 20;      // the menu skips bigger files

    static final LruCache<String, Bitmap> CACHE = new LruCache<>(2);      // the app's own and the menu's

    static boolean isImage(String n) { return n.matches("(?i).*\\.(png|jpe?g|webp)"); }

    /** the ones already in the folder, newest first (png / jpg only, the menu can't read others) */
    static List<File> files() {
        File[] fs = Paths.WALLPAPERS.listFiles((d, n) -> n.matches("(?i).*\\.(png|jpe?g)"));
        List<File> out = new ArrayList<>(fs == null ? new ArrayList<>() : Arrays.asList(fs));
        out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return out;
    }

    static Bitmap decode(File f) throws Exception {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(f), (d, info, src) -> {
            d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);      // the glass backdrop draws it on a software canvas
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            float k = (float) MAX_SIDE / Math.max(w, h);
            if (k < 1) d.setTargetSize(Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)));
        });
    }

    /** null when nothing is picked or the file is gone.
     *  shortcut: the first load after an app start decodes on the ui thread, move it to io if the start feels slow */
    static synchronized Bitmap load(String rel) {
        if (!rel.matches("(wallpapers|patterns)/[^/]+")) return null;
        Bitmap b = CACHE.get(rel);
        File f = new File(Paths.ROOT, rel);
        if (b != null || !f.isFile()) return b;
        try { CACHE.put(rel, b = decode(f)); } catch (Exception e) { return null; }
        return b;
    }

    /** f as a file in the wallpapers folder: itself when it's there already, else a copy the menu can read (jpg, at most 2048 px) */
    static File usable(File f) throws Exception {
        if (Paths.WALLPAPERS.equals(f.getParentFile()) && f.length() <= MENU_MAX) return f;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        decode(f).compress(Bitmap.CompressFormat.JPEG, 90, o);
        byte[] data = o.toByteArray();
        Paths.WALLPAPERS.mkdirs();
        String base = f.getName().replaceFirst("\\.[^.]+$", "");
        for (int n = 1; ; n++) {
            File to = new File(Paths.WALLPAPERS, base + (n == 1 ? "" : "_" + n) + ".jpg");
            if (!to.exists()) { Files.write(to, data); return to; }
            if (Arrays.equals(Files.read(to), data)) return to;      // the same picture picked again
        }
    }

    /** the color the picture gives the theme, 0 when it has none: the same 24 x 24 points as the menu's picSeedFrom */
    static int seed(Bitmap b) {
        int[] px = new int[24 * 24];
        for (int i = 0; i < px.length; i++) px[i] = b.getPixel((int) ((i % 24 + 0.5f) / 24 * b.getWidth()), (int) ((i / 24 + 0.5f) / 24 * b.getHeight()));
        return M3.seedOf(px);
    }

    /** cropped to fill w x h, with slack px extra on every side so it can shift by ox / oy */
    static void draw(Canvas c, Bitmap b, float w, float h, float slack, float ox, float oy, Paint p) {
        float k = Math.max((w + 2 * slack) / b.getWidth(), (h + 2 * slack) / b.getHeight());
        Matrix m = new Matrix();
        m.setScale(k, k);
        m.postTranslate((w - b.getWidth() * k) / 2 + ox, (h - b.getHeight() * k) / 2 + oy);
        c.drawBitmap(b, m, p);
    }
}
