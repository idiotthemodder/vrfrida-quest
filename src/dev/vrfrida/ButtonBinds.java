package dev.vrfrida;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Buttons that work in every app (root): the controllers are normal Linux input devices, so getevent sees every press
 * no matter which game is open. A combo is every button held at that moment: "BTN_TL+BTN_X".
 */
final class ButtonBinds {
    static final Pattern KEY = Pattern.compile("\\[\\s*([\\d.]+)\\] \\S+ EV_KEY\\s+(\\S+)\\s+(DOWN|UP)");
    static final double CHATTER_S = 0.05;   // a half squeezed grip lets go and presses again every 10-20 ms

    final TreeSet<String> held = new TreeSet<>();
    final Map<String, Double> released = new HashMap<>();
    final Consumer<String> pressed;   // gets the combo, on the reader thread
    private Process proc;

    ButtonBinds(Consumer<String> pressed) { this.pressed = pressed; }

    synchronized void start() {
        if (proc != null) return;
        try { proc = new ProcessBuilder("su", "-mm", "-c", "getevent -lt").redirectErrorStream(true).start(); }
        catch (Exception e) { android.util.Log.w("vrfrida", "button binds: " + e); return; }
        Process mine = proc;
        Thread t = new Thread(() -> {
            held.clear();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(mine.getInputStream()))) {
                for (String l; (l = in.readLine()) != null; ) { String c = feed(l); if (c != null) pressed.accept(c); }
            } catch (Exception ignored) { }   // stop() closes the stream
            synchronized (this) { if (proc == mine) proc = null; }
        }, "button-binds");
        t.setDaemon(true);
        t.start();
    }

    synchronized void stop() { if (proc != null) { proc.destroy(); proc = null; } }

    /** one getevent line: the combo a new press makes, else null */
    String feed(String line) {
        if (line.contains(" device ")) { held.clear(); return null; }   // a controller came or went: its releases may never arrive
        Matcher m = KEY.matcher(line);
        if (!m.find()) return null;
        double at = Double.parseDouble(m.group(1));
        String key = m.group(2);
        if (m.group(3).equals("UP")) { held.remove(key); released.put(key, at); return null; }
        held.add(key);
        return at - released.getOrDefault(key, -1.0) < CHATTER_S ? null : String.join("+", held);
    }

    static final String[][] NAMES = {{"BTN_TL2", "L trigger"}, {"BTN_TR2", "R trigger"}, {"BTN_TL", "L grip"}, {"BTN_TR", "R grip"}, {"BTN_GAMEPAD", "A"}, {"BTN_EAST", "B"},
            {"BTN_NORTH", "X"}, {"BTN_WEST", "Y"}, {"BTN_THUMBL", "L stick"}, {"BTN_THUMBR", "R stick"}, {"BTN_START", "Menu"}, {"KEY_VOLUMEUP", "Volume up"}, {"KEY_VOLUMEDOWN", "Volume down"}};

    static String label(String combo) {
        String[] keys = combo.split("\\+");
        for (int i = 0; i < keys.length; i++) for (String[] n : NAMES) if (n[0].equals(keys[i])) { keys[i] = n[1]; break; }
        return String.join(" + ", keys);
    }
}
