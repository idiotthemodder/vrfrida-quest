package dev.vrfrida;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a crash most likely was and which button helps, from CrashReader's report and the injector's log.
 * Text in, text out (no Android calls), so test/run.sh checks it against real crash reports on the PC.
 */
final class CrashCause {
    static final int NONE = 0, BRIDGE = 1, DELAY = 2, PLUGINS = 3, RULES = 4, VANILLA = 5;
    static final int EARLY_S = 15;        // a crash this soon after the menu loaded is most likely the loading screen

    final String title, why;
    final int fix;
    CrashCause(String title, String why, int fix) { this.title = title; this.why = why; this.fix = fix; }

    static String find(String re, String s) {
        Matcher m = Pattern.compile(re, Pattern.MULTILINE).matcher(s);
        return m.find() ? m.group(1) : "";
    }
    static boolean has(String re, String s) { return Pattern.compile(re, Pattern.MULTILINE).matcher(s).find(); }
    static int secs(String hms) {
        String[] t = hms.split(":");
        return Integer.parseInt(t[0]) * 3600 + Integer.parseInt(t[1]) * 60 + Integer.parseInt(t[2]);
    }

    /** report: CrashReader.read(), log: logs/<pkg>.log (start and end are enough) */
    static CrashCause of(String report, String log) {
        // the log is about the last launch only
        if (log.contains("[vrfrida] the game never started"))
            return new CrashCause("The game never opened", "vrfrida asked for it, but it didn't start within 2 minutes. Open it from the Library once: it may want an update or a permission first.", NONE);
        if (has("^Failed to .*timed out|^Unexpectedly timed out", log))
            return new CrashCause("The game was too busy to load the menu", "Frida gave up waiting for it, which happens while a game is still loading. A longer Menu Delay usually fixes it.", DELAY);
        if (has("^(Failed to (attach|spawn|inject)|Unable to (access|inject|find))", log))
            return new CrashCause("The menu couldn't get into the game", "Frida was refused: \"" + find("^((?:Failed|Unable) to .{0,120})", log) + "\". Usually SELinux rules that are gone after a reboot.", RULES);
        if (log.contains("[vrfrida] the game closed before the delay ran out"))
            return new CrashCause("The game closed before the menu loaded", "The menu wasn't in it yet, so it isn't the menu or a plugin. Check if it stays open without the menu.", VANILLA);
        if (has("raw array.*clobbered|couldn't determine the Unity version", log))
            return new CrashCause("The bridge doesn't fit this game version", "The menu read the game's memory in the wrong place. Building the bridge again usually fixes it.", BRIDGE);

        int a = report.indexOf("[tombstone]"), b = report.indexOf("\n[crash log]");
        String t = a < 0 ? "" : report.substring(a, b > a ? b : report.length());
        String ranPid = find("\\[vrfrida\\] game pid (\\d+)", log), diedPid = find("^\\s*pid: (\\d+)", t);
        if (diedPid.isEmpty() || !ranPid.isEmpty() && !ranPid.equals(diedPid))
            return new CrashCause("The last run left no crash report", "So it was closed by you, by the Quest (often when memory runs out) or by the game itself: some games quit when they notice mods."
                    + (diedPid.isEmpty() ? "" : " The crash below is from an older run."), NONE);

        String first = find("^\\s*#00 (.*)", t);
        boolean frida = t.contains("frida-agent") || t.contains("frida-gadget");
        if (has("WalkStack|FindOatMethodFor|VisitRoots", t))
            return new CrashCause("Android's memory cleanup crashed", "A known problem with bridges made by older versions. Build the bridge again.", BRIDGE);
        if (has("OutOfMemory|[Oo]ut of memory|[Ff]ailed to allocate|mmap failed", t))
            return new CrashCause("The game ran out of memory", "Close other apps, or turn on low-memory mode in the Performance plugin.", PLUGINS);
        String in = find("^\\[vrfrida\\] (\\d\\d:\\d\\d:\\d\\d) frida-inject -p", log), died = find("^\\s*time +\\S+ (\\d\\d:\\d\\d:\\d\\d)", t);
        if (!in.isEmpty() && !died.isEmpty()) {
            int after = Math.floorMod(secs(died) - secs(in), 86400);
            if (after < EARLY_S)
                return new CrashCause("The menu most likely loaded too early", "It crashed " + after + " s after the menu went in. A menu that starts on a loading screen crashes the game when the level loads. Give it a longer Menu Delay.", DELAY);
        }
        if (t.contains("Il2CppExceptionWrapper"))
            return new CrashCause("A game error nothing caught", "Something called a game function that failed" + (frida ? ", and Frida is in the crash, so most likely a mod." : ". Often a mod, sometimes the game itself.") + " Turn off what you used last.", PLUGINS);
        if (first.contains("frida-agent") || first.contains("frida-gadget"))
            return new CrashCause("It crashed inside Frida", "Frida runs the menu and the plugins, so one of them most likely did something it can't. Turn off what you used last.", PLUGINS);
        if (frida)
            return new CrashCause("A mod most likely crashed the game", "The crash is in the game's own code, but it was called from the menu or a plugin. Turn off what you used last.", PLUGINS);
        return new CrashCause("The game crashed on its own code", "Neither the menu nor a plugin shows up in the crash. Check if it also happens without the menu.", VANILLA);
    }
}
