package dev.vrfrida;

import android.content.Context;
import android.graphics.Typeface;

import org.json.JSONObject;

import java.util.Map;

/**
 * The app's own look + feel (Customize tab), kept in the "applook" pref next to appTheme.
 * Everything has a default, so an old / empty applook just gets today's look plus the new extras.
 */
final class AppStyle {
    // ---------------------------------------------------------------- choices (value ids + labels shown in the UI)
    // colors come from the in-game menu: "menu" follows the synced menu theme (its Material You seed / mode too),
    // the rest pin one of the menu's Material themes (same ids + seeds as THEME_REGISTRY in UniversalMenu.ts)
    static final String[] THEMES = {"menu", "materialyou", "m3meta", "m3violet", "m3rose", "m3emerald", "m3sunset", "m3ocean", "m3crimson", "m3gold", "m3mono", "wallpaper"};
    static final String[] THEME_LABELS = {"Follow menu", "Material You", "Meta blue", "Violet", "Rose", "Emerald", "Sunset", "Ocean", "Crimson", "Gold", "Mono", "Wallpaper"};
    static final int[] THEME_SEEDS = {0, 0, 0xFF0866FF, 0xFF8B5CF6, 0xFFF43F86, 0xFF10B981, 0xFFFF7A1A, 0xFF06B6D4, 0xFFE11D48, 0xFFEAB308, 0xFF808080, 0};

    static final String[] MODES = {"menu", "dark", "amoled", "light"};
    static final String[] MODE_LABELS = {"Like the menu", "Dark", "AMOLED black", "Light"};

    static final String[] DESIGNS = {"m3", "glass"};
    static final String[] DESIGN_LABELS = {"Material You", "Liquid Glass"};

    static final String[] NAV = {"left", "right", "top", "bottom"};
    static final String[] NAV_LABELS = {"Rail on the left", "Rail on the right", "Tabs on top", "Tabs at the bottom"};

    // asset:<name> = a variable font bundled in assets/fonts/<name>.ttf (weights come from its wght axis)
    static final String[] FONTS = {"sans-serif", "sans-serif-condensed", "serif", "monospace", "sans-serif-light",
            "asset:ShantellSans", "asset:Lexend", "asset:Nunito", "asset:Comfortaa", "asset:SpaceGrotesk", "asset:Outfit",
            "asset:Fredoka", "asset:Quicksand", "asset:JetBrainsMono", "asset:PixelifySans"};
    static final String[] FONT_LABELS = {"Sans", "Condensed", "Serif", "Mono", "Light",
            "Shantell Sans", "Lexend", "Nunito", "Comfortaa", "Space Grotesk", "Outfit",
            "Fredoka", "Quicksand", "JetBrains Mono", "Pixelify Sans"};

    /** set once from MainActivity.onCreate so bundled fonts can load */
    static android.content.res.AssetManager assets;
    static final Map<String, Typeface> FONT_CACHE = new java.util.HashMap<>();

    /** a bundled variable font at one weight; falls back to system sans when it can't load */
    static Typeface asset(String name, int weight) {
        String k = name + "@" + weight;
        Typeface t = FONT_CACHE.get(k);
        if (t != null) return t;
        try { t = new Typeface.Builder(assets, "fonts/" + name + ".ttf").setFontVariationSettings("'wght' " + weight).setWeight(weight).build(); }
        catch (Exception e) { t = null; }
        if (t == null) t = Typeface.create("sans-serif", weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        FONT_CACHE.put(k, t);
        return t;
    }

    static final String[] BGS = {"material", "off", "ribbons", "stars", "aurora", "blobs", "particles", "waves", "spiral", "grid", "wallpaper", "menu"};
    static final String[] BG_LABELS = {"Material shapes (new)", "Off (flat)", "Aurora", "Stars", "Glow", "Blobs", "Particles", "Waves", "Spiral", "Synthwave grid", "Wallpaper (your picture)", "Synced menu background"};

    static final String[] PACKS = {"material", "soft", "glass", "wood", "minimal", "scifi", "bubble", "retro"};
    static final String[] PACK_LABELS = {"Material (new)", "Soft (marimba)", "Glass (bells)", "Wood (plucked)", "Minimal (quiet taps)", "Sci-fi", "Bubble", "Retro (8-bit)"};

    static final String[] CURSORS = {"off", "dot", "ring", "crosshair", "arrow", "reticle", "diamond"};
    static final String[] CURSOR_LABELS = {"Off (Quest pointer only)", "Dot", "Ring", "Crosshair", "Arrow", "Reticle", "Diamond"};

    static final String[] CURSOR_COLORS = {"accent", "white", "tertiary", "rainbow"};
    static final String[] CURSOR_COLOR_LABELS = {"Accent", "White", "Tertiary", "Rainbow"};

    static final String[] BOOTS = {"material", "orbit", "glitch", "pulse", "off"};
    static final String[] BOOT_LABELS = {"Material (new)", "Orbit", "Glitch", "Pulse", "Off"};

    final JSONObject o;

    AppStyle(JSONObject o) { this.o = o; }

    // ---------------------------------------------------------------- reads (with defaults)
    String theme() { return pick(THEMES, "appTheme", "menu"); }
    String mode() { return pick(MODES, "mode", "menu"); }
    int hue() { return o.optInt("hue", 280); }
    int chroma() { return (int) clamp(o.optInt("chroma", 60), 0, 110); }
    String design() { return pick(DESIGNS, "design", "m3"); }
    boolean glass() { return design().equals("glass"); }
    float glassBlur() { return (float) clamp(o.optDouble("glassBlur", 0.5), 0, 1); }
    float glassTint() { return (float) clamp(o.optDouble("glassTint", 0.3), 0, 1); }
    // Figma's Glass effect controls: refraction, depth, dispersion, light angle + intensity (frost = glassBlur)
    float glassRefraction() { return (float) clamp(o.optDouble("glassRefraction", 0.6), 0, 1); }
    float glassDepth() { return (float) clamp(o.optDouble("glassDepth", 0.4), 0, 1); }
    float glassDispersion() { return (float) clamp(o.optDouble("glassDispersion", 0.4), 0, 1); }
    float glassLightAngle() { return (float) clamp(o.optDouble("glassLightAngle", 225), 0, 360); }
    float glassLight() { return (float) clamp(o.optDouble("glassLight", 0.7), 0, 1); }
    /** how much of whatever is behind the app's window shows through its background, 0 = solid */
    float seeThrough() { return (float) clamp(o.optDouble("seeThrough", 0), 0, 1); }
    float bounce() { return (float) clamp(o.optDouble("bounce", 0.6), 0, 1); }
    float density() { return (float) clamp(o.optDouble("density", 1), 0.6, 1.6); }
    boolean swIcons() { return o.optBoolean("swIcons", true); }
    boolean bgFollow() { return o.optBoolean("bgFollow", true); }
    String nav() { return pick(NAV, "nav", "left"); }
    boolean navLabels() { return o.optBoolean("navLabels", true); }
    float uiScale() { return (float) clamp(o.optDouble("uiScale", 1), 0.7, 1.5); }
    boolean fitWindow() { return o.optBoolean("fitWindow", false); }
    /** the window's size next to the one the app opens with (AndroidManifest: 1480 x 920 dp) */
    static float fit = 1f;
    static float fitFor(int wDp, int hDp) { return (float) clamp(Math.min(wDp / 1480.0, hDp / 920.0), 0.6, 2); }
    /** what every size is multiplied with: UI size, and the window's size when Scale with window is on */
    float scale() { return uiScale() * (fitWindow() ? fit : 1f); }
    float corners() { return (float) clamp(o.optDouble("corners", 1), 0, 2.5); }
    String font() { return pick(FONTS, "font", "sans-serif"); }
    String bg() { return pick(BGS, "appBg", "material"); }
    /** "wallpapers/<file>", empty = none picked */
    String wall() { return o.optString("wall", ""); }
    float bgStrength() { return (float) clamp(o.optDouble("bgStrength", 0.55), 0, 1); }
    float bgSpeed() { return (float) clamp(o.optDouble("bgSpeed", 1), 0.1, 3); }
    boolean bgAnimate() { return o.optBoolean("animate", true); }
    static final String[] BG_RATES = {"full", "half", "still"}, BG_RATE_LABELS = {"Full", "Half", "Still"};
    String bgRate() { String v = o.optString("bgRate", "full"); return java.util.Arrays.asList(BG_RATES).contains(v) ? v : "full"; }
    boolean motion() { return o.optBoolean("motion", true); }
    float motionSpeed() { return (float) clamp(o.optDouble("motionSpeed", 1), 0.3, 3); }
    boolean sfx() { return o.optBoolean("sfx", true); }
    float sfxVol() { return (float) clamp(o.optDouble("sfxVol", 0.35), 0, 1); }
    String sfxPack() { return pick(PACKS, "sfxPack", "material"); }
    boolean sfxHover() { return o.optBoolean("sfxHover", false); }
    String cursor() { return pick(CURSORS, "cursor", "ring"); }
    int cursorSize() { return (int) clamp(o.optInt("cursorSize", 20), 8, 48); }
    String cursorColor() { return pick(CURSOR_COLORS, "cursorColor", "accent"); }
    boolean cursorTrail() { return o.optBoolean("cursorTrail", false); }
    boolean hidePointer() { return o.optBoolean("hidePointer", true); }
    String boot() { return pick(BOOTS, "boot", "material"); }

    Typeface typeface(boolean medium) {
        String f = font();
        if (f.startsWith("asset:")) return asset(f.substring(6), medium ? 500 : 400);
        if (medium && f.equals("sans-serif")) return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        if (medium && f.equals("sans-serif-light")) return Typeface.create("sans-serif", Typeface.NORMAL);
        return Typeface.create(f, medium ? Typeface.BOLD : Typeface.NORMAL);
    }

    /** M3 Expressive "emphasized" type: the same family one weight up (bold for medium roles) */
    Typeface emphasized() { if (font().startsWith("asset:")) return asset(font().substring(6), 700); return Typeface.create(Typeface.create(font().equals("sans-serif-light") ? "sans-serif" : font(), Typeface.NORMAL), 700, false); }

    void put(String k, Object v) { try { o.put(k, v); } catch (Exception ignored) {} }

    String pick(String[] allowed, String key, String def) {
        String v = o.optString(key, def);
        for (String a : allowed) if (a.equals(v)) return v;
        return def;
    }

    static int index(String[] a, String v) { for (int i = 0; i < a.length; i++) if (a[i].equals(v)) return i; return 0; }
    static double clamp(double v, double lo, double hi) { return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v)); }

    // ---------------------------------------------------------------- the color scheme
    /**
     * M3 roles, always from the in-game menu. "menu": the synced menu theme with the menu's own Material You seed + mode
     * (menu.m3.hue / chroma / mode); a classic menu theme uses the M3* colors the menu derives for it (assets/menu/themes.json).
     * A pinned theme uses this app's seed / mode instead. Same math as m3Scheme() in UniversalMenu.ts.
     */
    Map<String, Integer> scheme(Context c, MenuLook look, MenuCfg menu) {
        JSONObject m3 = menu != null && menu.menu() != null ? menu.menu().optJSONObject("m3") : null;
        if (m3 == null) m3 = new JSONObject();
        String t = theme(), md = mode();
        int menuMode = (int) clamp(m3.optInt("mode", 0), 0, 2);
        int mode = md.equals("menu") ? menuMode : md.equals("dark") ? 0 : md.equals("amoled") ? 1 : 2;
        double hue = hue(), chroma = chroma();
        if (t.equals("menu")) {
            String id = menu != null ? menu.str("theme") : "materialyou";
            if (look.aliases.containsKey(id)) id = look.aliases.get(id);
            hue = m3.optDouble("hue", 280); chroma = m3.optDouble("chroma", 60);
            if (index(THEMES, id) > 0) t = id;                       // a Material theme: computed live like the menu does
            else if (id.equals(MenuLook.UXPATCHER) && MenuLook.hasUxpatcher(c)) return M3.scheme(c, "uxpatcher");
            else if (id.equals("m3game") || id.equals("m3picture")) {   // seed lives in the game; the menu saves the picture seed
                String pic = m3.optString("pic", "");
                int seed = pic.matches("#[0-9a-fA-F]{6}") ? 0xFF000000 | Integer.parseInt(pic.substring(1), 16) : M3.tone(hue, chroma + 10, 55);
                Map<String, Integer> s = M3.fromSeed(seed, mode != 2, 5);
                if (mode == 1) amoled(s);
                return s;
            } else return fromMenuColors(look.colors(id, c, (float) menu.root.optDouble("rainbowSpeed", 0.05)));
        }
        boolean dark = mode != 2;
        Map<String, Integer> s;
        if (t.equals("m3mono")) s = mono(dark);
        else if (t.equals("materialyou")) s = M3.fromSeed(M3.tone(hue, chroma + 10, 55), dark, 5);
        else if (t.equals("wallpaper")) s = M3.fromSeed(o.optInt("wallSeed", M3.META_BLUE), dark, 5);
        else s = M3.fromSeed(THEME_SEEDS[index(THEMES, t)], dark, 5);
        if (mode == 1) amoled(s);
        return s;
    }

    /** a classic menu theme: its exported M3* colors over a seed scheme (fills roles the menu doesn't export) */
    static Map<String, Integer> fromMenuColors(Map<String, float[]> mc) {
        float[] pr = mc.get("M3Primary"), sf = mc.get("M3Surface");
        Map<String, Integer> s = M3.fromSeed(pr != null ? MenuLook.argb(pr) : M3.META_BLUE, sf == null || M3.luminance(MenuLook.argb(sf)) < 0.18, 5);
        for (Map.Entry<String, float[]> e : mc.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("M3") && k.length() > 2) s.put(Character.toLowerCase(k.charAt(2)) + k.substring(3), MenuLook.argb(e.getValue()) | 0xFF000000);
        }
        if (pr != null) { s.put("onError", M3.onColor(s.get("error"))); }
        return s;
    }

    static Map<String, Integer> mono(boolean dark) {
        Map<String, Integer> s = M3.fromSeed(0xFF808080, dark, 0);
        double h = 0;
        if (dark) {
            s.put("primary", M3.tone(h, 0, 92)); s.put("onPrimary", M3.tone(h, 0, 10));
            s.put("primaryContainer", M3.tone(h, 0, 30)); s.put("onPrimaryContainer", M3.tone(h, 0, 92));
            s.put("secondary", M3.tone(h, 0, 78)); s.put("secondaryContainer", M3.tone(h, 0, 26)); s.put("onSecondaryContainer", M3.tone(h, 0, 92));
            s.put("tertiary", M3.tone(h, 0, 70)); s.put("tertiaryContainer", M3.tone(h, 0, 34)); s.put("onTertiaryContainer", M3.tone(h, 0, 92));
        } else {
            s.put("primary", M3.tone(h, 0, 15)); s.put("onPrimary", 0xFFFFFFFF);
            s.put("primaryContainer", M3.tone(h, 0, 85)); s.put("onPrimaryContainer", M3.tone(h, 0, 10));
            s.put("secondary", M3.tone(h, 0, 35)); s.put("secondaryContainer", M3.tone(h, 0, 88)); s.put("onSecondaryContainer", M3.tone(h, 0, 10));
            s.put("tertiary", M3.tone(h, 0, 45)); s.put("tertiaryContainer", M3.tone(h, 0, 82)); s.put("onTertiaryContainer", M3.tone(h, 0, 10));
        }
        return s;
    }

    /** true black surfaces, containers a few tones up so cards still read */
    static void amoled(Map<String, Integer> s) {
        double h = M3.lch(s.get("primary"))[2];
        s.put("surface", 0xFF000000); s.put("surfaceContainerLowest", 0xFF000000);
        s.put("surfaceContainerLow", M3.tone(h, 4, 4)); s.put("surfaceContainer", M3.tone(h, 4, 7));
        s.put("surfaceContainerHigh", M3.tone(h, 4, 11)); s.put("surfaceContainerHighest", M3.tone(h, 4, 16));
    }

    /** swatch colors for a theme choice in the picker: primary, secondaryContainer, tertiary, surfaceContainerHighest */
    int[] swatch(Context c, MenuLook look, MenuCfg menu, String theme) {
        AppStyle tmp = new AppStyle(copy());
        tmp.put("appTheme", theme);
        Map<String, Integer> s = tmp.scheme(c, look, menu);
        return new int[]{s.get("primary"), s.get("secondaryContainer"), s.get("tertiary"), s.get("surfaceContainerHighest")};
    }

    JSONObject copy() { try { return new JSONObject(o.toString()); } catch (Exception e) { return new JSONObject(); } }
}
