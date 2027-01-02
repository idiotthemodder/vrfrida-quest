package dev.vrfrida;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-game launch stats (injects, crashes after an inject, the last bridge that stayed loaded for a minute) and plugin
 * "what's new" lines, read from the plugins' own "// v3.8: ..." comments. Everything lives in the app's prefs.
 */
final class Stats {
    static final long GOOD_AFTER_MS = 60_000;      // menu stayed loaded this long = that bridge works
    static final Map<String, Long> loadedSince = new HashMap<>();

    static SharedPreferences sp(Context c) { return Settings.prefs(c); }

    static void inject(Context c, String pkg) {
        SharedPreferences p = sp(c);
        p.edit().putInt("st_inj_" + pkg, p.getInt("st_inj_" + pkg, 0) + 1).apply();
    }

    /** called from the status poll (background thread) with each game's state. true = it just crashed */
    static boolean poll(Context c, String pkg, boolean running, boolean injected, boolean root, Bridge.Log log) {
        long now = System.currentTimeMillis();
        Long since = loadedSince.get(pkg);
        if (injected) {
            if (since == null) { loadedSince.put(pkg, now); return false; }
            if (since > 0 && now - since > GOOD_AFTER_MS) {
                String fp = Bridge.savedFingerprint(pkg);
                if (!fp.isEmpty()) sp(c).edit().putString("st_good_" + pkg, fp).putLong("st_goodAt_" + pkg, now).apply();
                loadedSince.put(pkg, -since);   // negative = already recorded this session
            }
            return false;
        }
        if (since == null) return false;
        loadedSince.remove(pkg);
        if (running || !root) return false;                 // still open (menu unloaded) or no way to read tombstones
        // the game is gone: a crash only if a tombstone for it was written after the menu loaded (closing it leaves none)
        long t = Math.abs(since) / 1000;
        String q = Root.q(">>> " + pkg + " <<<");
        Root.Result r = Root.sh("cd /data/tombstones 2>/dev/null && for f in $(ls -t | grep -E '^tombstone_[0-9]+$' | head -5); do"
                + " [ \"$(stat -c %Y \"$f\")\" -ge " + t + " ] && grep -q -F " + q + " \"$f\" && { echo hit; break; }; done");
        if (!r.out.contains("hit")) return false;
        SharedPreferences p = sp(c);
        p.edit().putInt("st_crash_" + pkg, p.getInt("st_crash_" + pkg, 0) + 1).apply();
        log.log(pkg + " crashed with the menu loaded (tombstone written), counted in its launch stats");
        return true;
    }

    static String line(Context c, String pkg) {
        SharedPreferences p = sp(c);
        int inj = p.getInt("st_inj_" + pkg, 0), cr = p.getInt("st_crash_" + pkg, 0);
        String good = p.getString("st_good_" + pkg, "");
        long at = p.getLong("st_goodAt_" + pkg, 0);
        return inj + " inject" + (inj == 1 ? "" : "s") + "   ·   " + cr + " crash" + (cr == 1 ? "" : "es")
                + "   ·   last good bridge " + (good.isEmpty() ? "none yet" : good.substring(0, Math.min(12, good.length()))
                + "  (" + android.text.format.DateFormat.format("MMM d, HH:mm", at) + ")");
    }

    static void reset(Context c, String pkg) {
        sp(c).edit().remove("st_inj_" + pkg).remove("st_crash_" + pkg).remove("st_good_" + pkg).remove("st_goodAt_" + pkg).apply();
    }

    // ---------------------------------------------------------------- plugin changelogs
    static final Pattern VER = Pattern.compile("^//\\s*v(\\d+(?:\\.\\d+)*)\\b(?:[^:\\n]{0,40}:|\\s{2,})\\s*(.*)$");   // "// v3.8: text" or a header list "//   v3.21     text"

    static int cmp(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int u = i < x.length ? Integer.parseInt(x[i]) : 0, v = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (u != v) return Integer.compare(u, v);
        }
        return 0;
    }

    /** [version, text] for every "// vX.Y: ..." comment (plus up to 2 continuation comment lines) */
    static List<String[]> changelog(File f) {
        List<String[]> out = new ArrayList<>();
        String[] lines;
        try { lines = new String(Files.read(f), "UTF-8").split("\n"); } catch (Exception e) { return out; }
        for (int i = 0; i < lines.length; i++) {
            Matcher m = VER.matcher(lines[i].trim());
            if (!m.matches()) continue;
            StringBuilder t = new StringBuilder(m.group(2).trim());
            for (int k = i + 1; k < lines.length && k <= i + 2; k++) {
                String n = lines[k].trim();
                if (!n.startsWith("//") || VER.matcher(n).matches()) break;
                t.append(' ').append(n.substring(2).trim());
            }
            out.add(new String[]{m.group(1), t.toString()});
        }
        return out;
    }

    /** news since the version last seen per plugin file; a plugin seen for the first time is just recorded */
    static String whatsNew(Context c) {
        SharedPreferences p = sp(c);
        SharedPreferences.Editor ed = p.edit();
        StringBuilder sb = new StringBuilder();
        for (File f : Core.allPlugins()) {
            List<String[]> cl = changelog(f);
            if (cl.isEmpty()) continue;
            String top = cl.get(0)[0];
            for (String[] e : cl) if (cmp(e[0], top) > 0) top = e[0];
            String key = "cl_" + f.getName(), seen = p.getString(key, null);
            ed.putString(key, top);
            if (seen == null || cmp(top, seen) <= 0) continue;
            sb.append(f.getName().replaceAll("\\.js$", "")).append("  (v").append(seen).append(" → v").append(top).append(")\n");
            for (String[] e : cl) if (cmp(e[0], seen) > 0) sb.append("  • v").append(e[0]).append(": ").append(e[1]).append('\n');
            sb.append('\n');
        }
        ed.apply();
        return sb.toString().trim();
    }
}
