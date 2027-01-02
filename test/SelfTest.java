package dev.vrfrida;

import java.io.File;

/** the parts that need no headset: ./test/run.sh. Crash texts are cut from real reports */
final class SelfTest {
    static final String HEAD = "[tombstone]\n  file    /data/tombstones/tombstone_30\n  time    2026-12-23 01:28:12\n";
    static final String FRIDA = "      #00 pc 0000000000e62a70  /memfd:frida-agent-64.so (deleted)\n", UNITY = "      #00 pc 0000000001288e8c  /data/app/x/lib/arm64/libunity.so (BuildId: 81cb)\n";

    static String log(int pid, String at) { return "[vrfrida] 01:00:00 waiting for a.b\n[vrfrida] game pid " + pid + ", injecting in 21s\n[vrfrida] " + at + " frida-inject -p " + pid + " -R v8\n[imgui] loading\n"; }
    static String report(String signal, String trace) {
        return HEAD + "  pid: 30911, tid: 31677, name: UnityMain  >>> a.b <<<\n  " + signal + "\n\n  backtrace:\n" + trace + "\n[crash log]\n  no crash\n";
    }

    static void is(Object got, Object want, String what) {
        if (!String.valueOf(got).equals(String.valueOf(want))) throw new AssertionError(what + ": got " + got + ", want " + want);
    }
    static void cause(String report, String log, String title, int fix) {
        CrashCause c = CrashCause.of(report, log);
        is(c.title, title, "title"); is(c.fix, fix, title);
    }

    static void causes() {
        String late = log(30911, "01:05:00"), segv = "signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0";
        cause(report(segv, FRIDA), late, "It crashed inside Frida", CrashCause.PLUGINS);
        cause(report(segv, UNITY + FRIDA.replace("#00", "#04")), late, "A mod most likely crashed the game", CrashCause.PLUGINS);
        cause(report(segv, UNITY), late, "The game crashed on its own code", CrashCause.VANILLA);
        cause(report(segv, UNITY), log(30911, "01:28:05"), "The menu most likely loaded too early", CrashCause.DELAY);
        cause(report("signal 6 (SIGABRT)\n  Abort message: 'terminating due to uncaught exception of type Il2CppExceptionWrapper'", UNITY), late, "A game error nothing caught", CrashCause.PLUGINS);
        cause(report(segv, "      #00 pc 1  /apex/com.android.art/lib64/libart.so (art::StackVisitor::WalkStack<>(bool)+1)\n"), log(30911, "01:28:05"), "Android's memory cleanup crashed", CrashCause.BRIDGE);
        cause(report(segv, UNITY), log(4242, "01:28:05"), "The last run left no crash report", CrashCause.NONE);       // an older run's tombstone
        cause("[tombstone]\n  no tombstone for this game\n\n[crash log]\n", late, "The last run left no crash report", CrashCause.NONE);
        cause(HEAD, "[vrfrida] the game closed before the delay ran out\n", "The game closed before the menu loaded", CrashCause.VANILLA);
        cause(HEAD, "[vrfrida] the game never started\n", "The game never opened", CrashCause.NONE);
        cause(HEAD, "Failed to attach: unable to access process with pid 1 from the current user account\n", "The menu couldn't get into the game", CrashCause.RULES);
        cause("no root: nothing here", "", "The last run left no crash report", CrashCause.NONE);
        cause(report(segv, UNITY).replace("01:28:12", "00:00:04"), log(30911, "23:59:58"), "The menu most likely loaded too early", CrashCause.DELAY);   // over midnight
    }

    static String vr(int fps, String temp) {
        return "12-23 01:04:10.000  30911 31364 I VrApi   : FPS=" + fps + "/120,Prd=0ms,Tear=0,Stale2/5/10/max=0/0/0/0,CPU4/GPU=4/4,2361/492MHz,PLS=0,Temp=" + temp
                + "C/0.0C,TW=0.71ms,App=2.0ms,GD=0.00ms,CPU&GPU=0.00ms,LCnt=1(DR120,LM0),GPU%=0.40,CPU%=0.85(W0.95),CFL=10.60/15.64";
    }

    static void fps() throws Exception {
        FpsStats s = new FpsStats(1000);
        is(s.add("12-23 01:04:10.000 1 2 I Unity : FPS=60"), false, "not a VrApi line");
        for (int i = 0; i < 50; i++) is(s.add(vr(1, "40.0")), false, "paused");
        for (int i = 0; i < FpsStats.SKIP; i++) is(s.add(vr(5, "40.0")), false, "loading screen");
        for (int i = 0; i < 95; i++) s.add(vr(60, "44.0"));
        for (int i = 0; i < 5; i++) s.add(vr(20, "46.0"));
        is(s.row(), "1000 100 58.0 20 120 46 40", "row");
        File f = File.createTempFile("fps", ".txt");
        new FpsStats(5).save(f);
        is(f.length(), 0, "a run with nothing in it isn't kept");
        s.save(f); s.save(f);
        is(FpsStats.load(f).size(), 1, "the same run is one line");
        for (int r = 0; r < 12; r++) { FpsStats x = new FpsStats(2000 + r); for (int i = 0; i < 60; i++) x.add(vr(70 + r, "40.0")); x.save(f); }
        is(FpsStats.load(f).size(), FpsStats.KEEP, "only the last runs are kept");
        String top = FpsStats.text(FpsStats.load(f)).split("\n")[0];
        is(top.contains("81 FPS of 120 (+1)"), true, top);
        f.delete();
    }

    /** a library with n scrambled exports e0, e1... : which one does each api name get? */
    static java.util.Map<String, String> symbols(int n) throws Exception {
        java.util.List<String[]> ex = new java.util.ArrayList<>();
        ex.add(new String[]{ExportNames.START, "1"});
        for (int i = 0; i < n; i++) ex.add(new String[]{"e" + i, "" + (i + 2)});
        ex.add(new String[]{ExportNames.END, "" + (n + 2)});
        return Bridge.symbolMap(ex, m -> {});
    }

    static void symbolMap() throws Exception {
        String last = "il2cpp_unity_set_android_network_up_state_func";
        is(symbols(241).get("il2cpp_gchandle_new"), "e115", "up to 6000.3");
        is(symbols(241).get(last), "e240", "up to 6000.3");
        is(symbols(242).get("il2cpp_gc_free_fixed"), "e114", "6000.5");
        is(symbols(242).get("il2cpp_gchandle_new"), "e116", "6000.5");
        is(symbols(242).get("il2cpp_object_get_class"), "e162", "6000.5");
        is(symbols(242).get(last), "e241", "6000.5");
        is(symbols(243).get("il2cpp_assembly_get_object"), "e27", "6000.6");
        is(symbols(243).get("il2cpp_gchandle_new"), "e117", "6000.6");
        is(symbols(243).get(last), "e242", "6000.6");
    }

    /** the API under random prefixes: found by the ending when it sits outside the markers, left alone when it's between them */
    static void suffixMap() {
        String bridge = "r(\"il2cpp_alloc\", r(\"il2cpp_class_get_name\", r(\"il2cpp_type_get_name\", r(\"il2cpp_runtime_invoke\"";
        java.util.List<String[]> ex = new java.util.ArrayList<>();
        ex.add(new String[]{"_ZSt9bad_alloc", "16"});                  // libc++, not the API
        ex.add(new String[]{"aB3dEf_alloc", "900000"});
        ex.add(new String[]{"il2cpp_class_get_name", "900004"});       // some keep their name
        ex.add(new String[]{"Qq_type_get_name", "900008"});
        ex.add(new String[]{"zZp_runtime_invoke", "900012"});
        java.util.Map<String, Long> m = Bridge.suffixMap(ex, bridge);
        is(m.get("il2cpp_alloc"), 900000L, "by ending");
        is(m.get("il2cpp_class_get_name"), 900004L, "by name");
        is(m.get("il2cpp_type_get_name"), 900008L, "not mixed up with class_get_name");
        is(m.size(), 4, "all of them");
        is(Bridge.suffixMap(ex.subList(0, 3), bridge) == null, true, "too few names fit");
        ex.add(new String[]{ExportNames.START, "1000"}); ex.add(new String[]{ExportNames.END, "9000000"});
        StringBuilder b = new StringBuilder(bridge);
        for (int i = 0; i < 20; i++) { ex.add(new String[]{"x" + i + "_f" + i, "" + (900016 + i * 4)}); b.append("\"il2cpp_f").append(i).append('"'); }
        is(Bridge.suffixMap(ex, b.toString()) == null, true, "between the markers: symbolMap's job");
    }

    /** presses as getevent -lt prints them on a Quest 3, the first ones are a real half squeezed grip */
    static void binds() {
        ButtonBinds b = new ButtonBinds(c -> {});
        String got = "";
        for (String l : new String[]{"add device 1: /dev/input/event5", "2041.650896 BTN_TL DOWN", "2041.661005 BTN_TL UP", "2041.681137 BTN_TL DOWN", "2041.711196 BTN_TL UP", "2041.721230 BTN_TL DOWN",
                "2042.0 BTN_NORTH DOWN", "2042.1 BTN_NORTH UP", "2042.22 BTN_NORTH DOWN", "2042.3 BTN_NORTH UP", "2042.4 BTN_TL UP", "2043.0 BTN_NORTH DOWN",
                "remove device 1: /dev/input/event5", "2050.0 BTN_EAST DOWN"}) {
            String[] w = l.split(" ");
            String c = b.feed(w.length == 3 ? "[    " + w[0] + "] /dev/input/event5: EV_KEY       " + w[1] + "               " + w[2] + "               " : l);
            if (c != null) got += c + " ";
        }
        is(got, "BTN_TL BTN_NORTH+BTN_TL BTN_NORTH+BTN_TL BTN_NORTH BTN_EAST ", "one combo per press");
        is(b.feed("[    2051.0] /dev/input/event5: EV_ABS       ABS_X                00007fff"), null, "sticks");
        is(ButtonBinds.label("BTN_NORTH+BTN_TL"), "X + L grip", "label");
    }

    static void wallpaperSeed() {
        is(M3.seedOf(new int[]{0xFF808080, 0xFF050000, 0xFFFFFFFF}), 0, "gray and dark pixels give no color");
        is(Integer.toHexString(M3.seedOf(new int[]{0xFF000080, 0xFF000080, 0xFF800000, 0xFF909090})), "ff0000ff", "the most common hue wins, at full brightness");
        is(Integer.toHexString(M3.seedOf(new int[]{0xFFFF0010})), "ffff0010", "a hue just below red");
    }

    public static void main(String[] a) throws Exception {
        wallpaperSeed();
        symbolMap();
        suffixMap();
        causes();
        fps();
        binds();
        StoreTest.run();
        SoundPacksTest.run();
        System.out.println("all ok");
    }
}
