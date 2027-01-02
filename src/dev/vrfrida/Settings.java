package dev.vrfrida;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** per-game launch settings (delay, synced look, disabled plugins); v8 / sounds / patterns / auth spoof are global */
final class Settings {
    static final int DEFAULT_DELAY = 15;

    int delay = DEFAULT_DELAY;
    boolean v8 = true, sounds = true, patterns = true, authSpoof = true;
    boolean logcatOnLaunch = true, logcatWarn = false;   // Logcat tab (global)
    boolean followGlobal = true;                 // this game gets the synced (all games) menu look on every launch
    // No-root frida-server mode: patches the game with Gadget in "listen" interaction
    // instead of auto-running libvrfrida-loader.js.so. Gadget opens 127.0.0.1:27042
    // inside the game process; attach from PC with
    //   adb forward tcp:27042 tcp:27042 && frida -H 127.0.0.1:27042
    // or any on-device frida client. Mutually exclusive with the auto-menu (one or
    // the other per Gadget config); flip off to get the menu back on next patch.
    boolean fridaServer = false;
    int fridaServerPort = 27042;
    Set<String> disabledPlugins = new HashSet<>();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("vrfrida", Context.MODE_PRIVATE); }

    static Settings load(Context c, String pkg) {
        SharedPreferences p = prefs(c);
        Settings s = new Settings();
        s.delay = p.getInt("delay:" + pkg, p.getInt("delay", DEFAULT_DELAY));
        s.v8 = p.getBoolean("v8", true);
        s.sounds = p.getBoolean("sounds", true);
        s.patterns = p.getBoolean("patterns", true);
        s.authSpoof = p.getBoolean("authSpoof", true);
        s.followGlobal = p.getBoolean("followGlobal:" + pkg, true);
        s.logcatOnLaunch = p.getBoolean("logcatOnLaunch", true);
        s.logcatWarn = p.getBoolean("logcatWarn", false);
        s.fridaServer = p.getBoolean("fridaServer:" + pkg, p.getBoolean("fridaServer", false));
        s.fridaServerPort = p.getInt("fridaServerPort", 27042);
        s.disabledPlugins = new HashSet<>(p.getStringSet("plugoff:" + pkg, new HashSet<>()));
        return s;
    }

    void save(Context c, String pkg) {
        prefs(c).edit().putInt("delay:" + pkg, delay).putInt("delay", delay)
                .putBoolean("v8", v8).putBoolean("sounds", sounds).putBoolean("patterns", patterns).putBoolean("authSpoof", authSpoof)
                .putBoolean("logcatOnLaunch", logcatOnLaunch).putBoolean("logcatWarn", logcatWarn)
                .putBoolean("followGlobal:" + pkg, followGlobal)
                .putBoolean("fridaServer:" + pkg, fridaServer).putBoolean("fridaServer", fridaServer)
                .putInt("fridaServerPort", fridaServerPort)
                .putStringSet("plugoff:" + pkg, new HashSet<>(disabledPlugins)).apply();
    }

    // ---- favorites (pinned to the top of the games list) ----
    static Set<String> favorites(Context c) { return new HashSet<>(prefs(c).getStringSet("favs", new HashSet<>())); }

    static void setFavorite(Context c, String pkg, boolean on) {
        Set<String> f = favorites(c);
        if (on) f.add(pkg); else f.remove(pkg);
        prefs(c).edit().putStringSet("favs", f).apply();
    }

    // ---- the synced menu look: a settings.json "menu" block applied to every game that follows it ----
    static String globalLook(Context c) { return prefs(c).getString("globalLook", "{}"); }
    static void saveGlobalLook(Context c, String json) { prefs(c).edit().putString("globalLook", json).apply(); }
}
