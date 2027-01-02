package dev.vrfrida;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.SecureRandom;

/**
 * Anonymous, opt-in usage ping: one row per install, so the dev can see how many people use vrfrida, on which headsets
 * and versions. No account, no names, no package names. Consent is asked once (MainActivity.maybeTelemetry), the switch is
 * on the Updates page; nothing is sent unless "usageStats" is 1. Reuses the chat_server Worker
 * (Store.uploadUrl() + POST /v1/stat). Throttled to one ping per 24 h. Not the Quest OS "Stop telemetry" toggle
 * (QuestTools) - that is the headset's own bug-report services, unrelated to this.
 */
final class Telemetry {
    static final long EVERY_MS = 24 * 3600 * 1000L;

    static boolean enabled(Context c) { return Settings.prefs(c).getInt("usageStats", 0) == 1; }

    /** a random 16-hex install id, made once and kept (not derived from the device) */
    static String id(Context c) {
        SharedPreferences p = Settings.prefs(c);
        String id = p.getString("usageId", "");
        if (id.length() != 16) {
            byte[] b = new byte[8];
            new SecureRandom().nextBytes(b);
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(String.format("%02x", x & 0xff));
            id = s.toString();
            p.edit().putString("usageId", id).apply();
        }
        return id;
    }

    /** games this install has injected at least once (from the per-game launch stats) */
    static int injectedGames(Context c) {
        int n = 0;
        for (String k : Settings.prefs(c).getAll().keySet()) if (k.startsWith("st_inj_")) n++;
        return n;
    }

    /** keep only characters the server accepts (A-Z a-z 0-9 space . _ ( ) + -), capped; "unknown" if nothing is left */
    static String clean(String s, int max) {
        if (s == null) return "unknown";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < max; i++) {
            char ch = s.charAt(i);
            if (ch == ' ' || ch == '.' || ch == '_' || ch == '(' || ch == ')' || ch == '+' || ch == '-'
                    || (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) b.append(ch);
        }
        return b.length() == 0 ? "unknown" : b.toString();
    }

    /** background thread. sends at most once per 24 h; does nothing if telemetry is off or no server is set */
    static void ping(Context c, boolean root, long version, boolean beta) {
        if (!enabled(c)) return;
        if (Store.uploadUrl().isEmpty()) return;
        SharedPreferences p = Settings.prefs(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("usageLast", 0) < EVERY_MS) return;
        try {
            JSONObject b = new JSONObject();
            b.put("id", id(c));
            b.put("ver", version);
            b.put("dev", clean(Build.DEVICE, 48));
            b.put("model", clean(Build.MODEL, 48));
            b.put("os", clean(Build.VERSION.RELEASE, 16));
            b.put("sdk", Build.VERSION.SDK_INT);
            b.put("root", root ? 1 : 0);
            b.put("beta", beta ? 1 : 0);
            b.put("games", injectedGames(c));
            b.put("src", p.getString("heardFrom", ""));      // one of MainActivity.HEARD, "" = not answered
            byte[] body = b.toString().getBytes("UTF-8");
            HttpURLConnection con = Updater.open(Store.uploadUrl() + "/v1/stat");
            con.setRequestMethod("POST");
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setFixedLengthStreamingMode(body.length);
            try (OutputStream o = con.getOutputStream()) { o.write(body); }
            if (con.getResponseCode() < 400) p.edit().putLong("usageLast", now).apply();
        } catch (Exception ignored) {}
    }
}
