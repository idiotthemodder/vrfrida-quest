package dev.vrfrida;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * No-root mode: puts Frida Gadget into the game's own APK (on the headset, no PC), the same patch as
 * nonroot/patch_apk.py, then installs it with the normal Android installer.
 *
 *   lib/arm64-v8a/libfrida-gadget.so           official Frida Gadget (shipped inside this app)
 *   lib/arm64-v8a/libfrida-gadget.config.so    runs libvrfrida-loader.js.so
 *   lib/arm64-v8a/libvrfrida-loader.js.so      waits for libil2cpp.so + the delay, then loads the newest agent it can read
 *   lib/arm64-v8a/libvrfrida-agent.js.so       bridge + plugins + menu, built at patch time (the fallback that always works)
 *   libmain.so                                 gets libfrida-gadget.so as a DT_NEEDED (ElfPatch), so Gadget starts with the game
 *
 * Every apk of the game (base + splits) is re-signed with the patch key bundled in this app. The first install has to
 * uninstall the store copy (different signature: Android deletes its local data). Patching again later installs as a
 * normal update (same key) and keeps the data.
 */
final class NoRoot {
    static final String ABI_DIR = "lib/arm64-v8a/";
    static final String GADGET = "libfrida-gadget.so";
    static final String LIBS_LOADER = "libvrfrida-libs.so";   // native/libs_loader.c, only in games patched with mod libs
    static final String LIBS_MARK = "VRFRIDA-LIBS:";
    static final String LIBMAIN = ABI_DIR + "libmain.so";
    static final String ACTION_RESULT = "dev.vrfrida.INSTALL_RESULT";
    static final int REQ_UNINSTALL = 4711;

    final Activity act;
    final Bridge.Log log;
    final Runnable done;                  // called on the ui thread when an install flow ends (either way)
    String pending;                       // package waiting for uninstall -> install
    File obbKept;
    BroadcastReceiver receiver;

    NoRoot(Activity act, Bridge.Log log, Runnable done) { this.act = act; this.log = log; this.done = done; }

    // ---------------------------------------------------------------- detection
    /** true if any apk of the game already carries Frida Gadget */
    static boolean isPatched(ApplicationInfo ai) {
        for (String apk : Bridge.apks(ai)) {
            try (ZipFile z = new ZipFile(apk)) { if (z.getEntry(ABI_DIR + GADGET) != null) return true; }
            catch (Exception ignored) {}
        }
        return false;
    }

    /** mod libs patched into this game (names from the loader inside its apk), null = no lib loader in it */
    static List<String> patchedLibs(ApplicationInfo ai) {
        for (String apk : Bridge.apks(ai)) {
            try (ZipFile z = new ZipFile(apk)) {
                ZipEntry e = z.getEntry(ABI_DIR + LIBS_LOADER);
                if (e == null) continue;
                String s;
                try (InputStream in = z.getInputStream(e)) { s = new String(Files.readAll(in), StandardCharsets.ISO_8859_1); }
                int at = s.indexOf(LIBS_MARK) + LIBS_MARK.length();
                List<String> out = new ArrayList<>();
                for (String n : s.substring(at, s.indexOf('\0', at)).split("\n")) if (!n.isEmpty() && !n.equals(GADGET)) out.add(n);
                return out;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** the lib loader with the names it should load written into it */
    static byte[] libsLoader(byte[] so, List<String> names) throws Exception {
        int at = new String(so, StandardCharsets.ISO_8859_1).indexOf(LIBS_MARK);
        byte[] n = (String.join("\n", names) + "\n").getBytes(StandardCharsets.ISO_8859_1);
        if (at < 0) throw new Exception("the lib loader in this app is broken, rebuild the apk");
        if (n.length > 8000) throw new Exception("too many libs");
        System.arraycopy(n, 0, so, at + LIBS_MARK.length(), n.length);
        return so;
    }

    static File libsLog(String pkg) { return new File("/storage/emulated/0/Android/obb/" + pkg + "/vrfrida-libs.log"); }

    static final String VERSION_LIB = ABI_DIR + "libvrfrida-version.so";

    /** this app's version code (written into every patch) */
    static long appVersion(Context c) {
        try { PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0); return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode; }
        catch (Exception e) { return 0; }
    }

    /** vrfrida version that patched this game: 0 = not patched, -1 = patched by an older version that wrote no marker */
    static long patchVersion(ApplicationInfo ai) {
        boolean gadget = false;
        for (String apk : Bridge.apks(ai)) {
            try (ZipFile z = new ZipFile(apk)) {
                ZipEntry v = z.getEntry(VERSION_LIB);
                if (v != null) try (InputStream in = z.getInputStream(v)) {
                    String t = new String(Files.readAll(in), StandardCharsets.UTF_8).replaceAll("[^0-9]", "");
                    if (!t.isEmpty()) return Long.parseLong(t);
                }
                if (z.getEntry(ABI_DIR + GADGET) != null) gadget = true;
            } catch (Exception ignored) {}
        }
        return gadget ? -1 : 0;
    }

    /** true if the installed copy is signed with our patch key (so a repatch installs as an update) */
    boolean signedByUs(String pkg) {
        try {
            byte[] ours = ApkPatch.cert(act).getEncoded();
            PackageInfo pi = act.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            if (pi.signingInfo == null) return false;
            for (Signature s : pi.signingInfo.getApkContentsSigners()) if (Arrays.equals(s.toByteArray(), ours)) return true;
        } catch (Exception ignored) {}
        return false;
    }

    static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); return true; } catch (Exception e) { return false; }
    }

    File outDir(String pkg) { return new File(act.getExternalFilesDir("patched"), pkg); }

    // ---------------------------------------------------------------- agent + loader
    static File gadgetAgentFile(String pkg) { return new File(Paths.AGENTS, pkg + ".gadget.js"); }

    /** bridge + this game's plugins (embedded, the game can't read /sdcard/vrfrida/plugins) + menu, as one script */
    String buildAgent(Core core, ApplicationInfo ai, Settings cfg) throws Exception {
        String pkg = ai.packageName;
        File bridge = Bridge.ensure(act, ai, false, log);
        boolean sd = Core.useSdcardMenu(act);
        String menu = sd ? new String(Files.read(Paths.MENU), StandardCharsets.UTF_8) : Files.readAsset(act, "menu.js");
        log.log("menu: " + (sd ? Paths.MENU.getPath() : "the copy bundled in the app"));
        List<File> plugins = Core.pluginsFor(pkg, log, cfg.disabledPlugins);
        StringBuilder sb = new StringBuilder(1 << 20);
        sb.append("// vrfrida gadget agent for ").append(pkg).append(" (no root)\n");
        sb.append("globalThis.__imguiEmbeddedPlugins = {");
        boolean first = true;
        for (File p : plugins) {
            if (!first) sb.append(',');
            first = false;
            Files.jsonQuote(p.getName(), sb);
            sb.append(':');
            Files.jsonQuote(new String(Files.read(p), StandardCharsets.UTF_8), sb);
        }
        sb.append("};\n");
        sb.append("Script.evaluate(\"/frida-il2cpp-bridge.js\", "); Files.jsonQuote(Bridge.source(bridge), sb); sb.append(");\n");
        sb.append("Script.evaluate(\"/UniversalMenu.js\", "); Files.jsonQuote(menu, sb); sb.append(");\n");
        log.log(plugins.size() + " plugin(s) embedded");
        String agent = sb.toString();
        try { Files.write(gadgetAgentFile(pkg), agent.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { log.log("couldn't write " + gadgetAgentFile(pkg) + ": " + e); }
        writeObbAgent(pkg, agent);
        return agent;
    }

    /** Android/obb/<pkg>/vrfrida_agent.js: vrfrida may write it (installer access), the game can always read it */
    /** the patched game's own log: loader + menu console output (games patched with this version or newer) */
    static File obbGameLog(String pkg) { return new File("/storage/emulated/0/Android/obb/" + pkg + "/vrfrida-game.log"); }

    static File obbAgentFile(String pkg) { return new File("/storage/emulated/0/Android/obb/" + pkg + "/vrfrida_agent.js"); }

    /** true if the patched game will pick it up next start. A copy we can't refresh is deleted so it can't shadow the apk's */
    boolean writeObbAgent(String pkg, String agent) {
        File f = obbAgentFile(pkg);
        try {
            File dir = f.getParentFile();
            boolean made = !dir.exists();
            dir.mkdirs();
            if (made) { dir.setReadable(true, false); dir.setExecutable(true, false); }
            Files.write(f, agent.getBytes(StandardCharsets.UTF_8));
            f.setReadable(true, false);
            return true;
        } catch (Exception e) {
            f.delete();
            return false;
        }
    }

    /**
     * Gadget runs this as soon as libmain.so loads, long before Unity sets up il2cpp.
     * Agent order: the PC kit's files/frida/menu.js (patch_apk.py --push-only), Android/obb/<pkg>/vrfrida_agent.js (Update mods, no root), /sdcard/vrfrida/agents/<pkg>.gadget.js
     * (only readable if the game has storage access), then the copy inside the apk.
     */
    static String loader(String pkg, int delay) {
        StringBuilder q = new StringBuilder();
        Files.jsonQuote(pkg, q);
        return "// vrfrida gadget loader\n" +
                "(function () {\n" +
                "  var PKG = " + q + ", DELAY = " + Math.max(0, delay) + ";\n" +
                // Frida cloaks its own module (findModuleByName(gadget) is always null), so take the folder from the game's
                // own libs: they sit in the same lib dir as libfrida-gadget.so and libvrfrida-agent.js.so
                // Gadget's console goes nowhere on Quest: the loader keeps its own log, plus everything the menu / bridge
                // print (console.* is wrapped), in the game's files folder and in its obb folder (vrfrida reads that one
                // without root, Info / Logcat tab). Written at most once a second
                "  var LOGS = ['/storage/emulated/0/Android/data/' + PKG + '/files/vrfrida-loader.log', '/storage/emulated/0/Android/obb/' + PKG + '/vrfrida-game.log'], lines = [], pending = false;\n" +
                "  function flush() { pending = false; var t = lines.join('\\n') + '\\n'; for (var i = 0; i < LOGS.length; i++) { try { File.writeAllText(LOGS[i], t); } catch (e) {} } }\n" +
                "  function push(m) { lines.push(new Date().toISOString().substr(11, 12) + '  ' + m); if (lines.length > 800) lines.shift(); if (!pending) { pending = true; setTimeout(flush, 1000); } }\n" +
                "  function log(m) { push('[loader] ' + m); }\n" +
                "  ['log', 'warn', 'error'].forEach(function (k) {\n" +
                "    var orig = console[k];\n" +
                "    console[k] = function () { var a = []; for (var i = 0; i < arguments.length; i++) a.push(String(arguments[i])); push((k === 'log' ? '' : k.toUpperCase() + ' ') + a.join(' ')); try { orig.apply(console, arguments); } catch (e) {} };\n" +
                "  });\n" +
                "  log('loader started (frida ' + Frida.version + ', ' + Script.runtime + ')');\n" +
                "  function libDir() {\n" +
                "    var m = Process.findModuleByName('libmain.so') || Process.findModuleByName('libil2cpp.so') || Process.findModuleByName('" + GADGET + "');\n" +
                "    return m ? m.path.replace(/\\/[^\\/]*$/, '') : '';\n" +
                "  }\n" +
                "  var paths = ['/storage/emulated/0/Android/data/' + PKG + '/files/frida/menu.js',\n" +
                "               '/storage/emulated/0/Android/obb/' + PKG + '/vrfrida_agent.js',\n" +
                "               '/storage/emulated/0/vrfrida/agents/' + PKG + '.gadget.js',\n" +
                "               null];\n" +
                "  function load() {\n" +
                "    paths[3] = libDir() + '/libvrfrida-agent.js.so';\n" +
                "    for (var i = 0; i < paths.length; i++) {\n" +
                "      var src = null;\n" +
                "      try { src = File.readAllText(paths[i]); } catch (e) { continue; }\n" +
                "      if (!src || src.length < 100) continue;\n" +
                "      log('loading ' + paths[i] + ' (' + src.length + ' chars)');\n" +
                "      try { Script.evaluate(paths[i], src); log('menu script started'); } catch (e) { log('ERROR in ' + paths[i] + ': ' + (e.stack || e)); }\n" +
                "      return;\n" +
                "    }\n" +
                "    log('no agent found in ' + paths.join(', '));\n" +
                "  }\n" +
                "  var waited = 0;\n" +
                "  (function poll() {\n" +
                "    if (!Process.findModuleByName('libil2cpp.so')) { waited += 250; if (waited % 10000 === 0) log('waiting for libil2cpp.so'); setTimeout(poll, 250); return; }\n" +
                "    log('libil2cpp.so loaded, menu in ' + DELAY + ' s');\n" +
                "    setTimeout(load, DELAY * 1000);\n" +
                "  })();\n" +
                "})();\n";
    }

    static byte[] gadgetConfig(boolean v8) {
        return ("{\n  \"interaction\": {\"type\": \"script\", \"path\": \"libvrfrida-loader.js.so\", \"on_change\": \"ignore\"},\n" +
                "  \"runtime\": \"" + (v8 ? "v8" : "qjs") + "\"\n}\n").getBytes(StandardCharsets.UTF_8);
    }

    /** rewrite /sdcard/vrfrida/agents/<pkg>.gadget.js without repatching (used only if the game can read /sdcard) */
    void updateAgent(Core core, ApplicationInfo ai, Settings cfg) throws Exception {
        if (!isPatched(ai))
            throw new Exception("the menu isn't patched into this game (Patch + install never finished, check the log above for why). Update mods only works on a patched game: press Patch + install first");
        buildAgent(core, ai, cfg);
        String pkg = ai.packageName;
        if (obbAgentFile(pkg).isFile())
            log.log("wrote " + obbAgentFile(pkg) + ": the game loads it next start (games patched before this version need one more Patch + install first)");
        else
            log.log("couldn't write into Android/obb (allow \"Install unknown apps\" for vrfrida, then fully close + reopen it). Wrote " + gadgetAgentFile(pkg) + ", which the game only reads if it has storage access; otherwise use Patch + install (keeps your game data)");
    }

    // ---------------------------------------------------------------- patch
    /** patches + signs every apk of the game into outDir(pkg). menu: Frida Gadget + the menu, libs: mod libs. returns the signed apks (base first) */
    List<File> patch(Core core, ApplicationInfo ai, Settings cfg, boolean menu, List<File> libs) throws Exception {
        String pkg = ai.packageName;
        if (Core.SYSTEM.matcher(pkg).find()) throw new Exception(pkg + " looks like a system / Meta package, refusing to patch it");
        File gadget = new File(act.getApplicationInfo().nativeLibraryDir, GADGET);
        if (!gadget.isFile()) throw new Exception("Frida Gadget is missing from this app (" + gadget + "), rebuild the apk");

        List<String> srcs = Bridge.apks(ai);
        String mainApk = null;
        boolean stored = false;
        long total = 0;
        for (String s : srcs) {
            total += new File(s).length();
            try (ZipFile z = new ZipFile(s)) {
                ZipEntry e = z.getEntry(LIBMAIN);
                if (e != null && mainApk == null) { mainApk = s; stored = e.getMethod() == ZipEntry.STORED; }
            }
        }
        if (mainApk == null) throw new Exception("no " + LIBMAIN + " in any apk of " + pkg + " (not a 64-bit Unity game?)");
        File out = outDir(pkg);
        deleteTree(out);
        out.mkdirs();
        long free = out.getUsableSpace();
        if (free < total * 2 + (200L << 20))
            throw new Exception(String.format("not enough free space: need about %.1f GB, have %.1f GB", (total * 2) / 1e9, free / 1e9));
        if (stored) log.log("warning: this game keeps its native libs uncompressed (extractNativeLibs=false). Gadget may not find its config; if the menu never shows, tell the vrfrida dev");

        Map<String, byte[]> add = new LinkedHashMap<>();   // null = taken out (left from an earlier patch)
        add.put(ABI_DIR + GADGET, menu ? Files.read(gadget) : null);
        add.put(ABI_DIR + "libfrida-gadget.config.so", menu ? gadgetConfig(cfg.v8) : null);
        add.put(ABI_DIR + "libvrfrida-loader.js.so", menu ? loader(pkg, cfg.delay).getBytes(StandardCharsets.UTF_8) : null);
        add.put(ABI_DIR + "libvrfrida-agent.js.so", menu ? buildAgent(core, ai, cfg).getBytes(StandardCharsets.UTF_8) : null);
        List<String> old = patchedLibs(ai), names = new ArrayList<>();
        if (old != null) for (String n : old) add.put(ABI_DIR + n, null);
        for (File l : libs) {
            String n = l.getName().startsWith("lib") ? l.getName() : "lib" + l.getName();   // Android only unpacks lib*.so
            if (add.get(ABI_DIR + n) != null) throw new Exception("two libs are called " + n + ", rename one");
            if (!add.containsKey(ABI_DIR + n)) for (String s : srcs) try (ZipFile z = new ZipFile(s)) {
                if (z.getEntry(ABI_DIR + n) != null) throw new Exception("the game has its own " + n + ", rename yours so it doesn't replace it");
            }
            add.put(ABI_DIR + n, Files.read(l));
            names.add(n);
        }
        if (!names.isEmpty()) log.log("adding " + String.join(", ", names));
        boolean withLibs = !names.isEmpty();
        if (menu) names.add(GADGET);
        add.put(ABI_DIR + LIBS_LOADER, withLibs ? libsLoader(Files.read(new File(act.getApplicationInfo().nativeLibraryDir, LIBS_LOADER)), names) : null);
        String first = withLibs ? LIBS_LOADER : GADGET;
        // which vrfrida made this patch: the games list says "repatch needed" once the app is newer
        add.put(VERSION_LIB, (appVersion(act) + "\n").getBytes(StandardCharsets.UTF_8));

        List<File> result = new ArrayList<>();
        int i = 0;
        for (String s : srcs) {
            File src = new File(s);
            String name = i++ == 0 ? "base.apk" : src.getName();
            File unsigned = new File(out, name + ".unsigned"), signed = new File(out, name);
            long t0 = System.currentTimeMillis();
            Map<String, ApkPatch.Edit> edits = ApkPatch.edits();
            boolean isMain = s.equals(mainApk);
            if (isMain) {
                edits.put(LIBMAIN, so -> {
                    byte[] p = ElfPatch.need(so, first, withLibs ? GADGET : LIBS_LOADER);
                    log.log(p == null ? "libmain.so already loads " + first : "libmain.so now loads " + first);
                    return p == null ? so : p;
                });
            }
            log.log(String.format("rewriting %s (%.0f MB)%s", src.getName(), src.length() / 1e6, isMain ? (menu ? " + Frida Gadget" : "") + (withLibs ? " + libs" : "") : ""));
            ApkPatch.rewrite(src, unsigned, edits, isMain ? add : new LinkedHashMap<>(), stored);
            log.log("signing " + name);
            ApkPatch.sign(act, unsigned, signed);
            unsigned.delete();
            log.log(String.format("  %s done in %.1fs", name, (System.currentTimeMillis() - t0) / 1000.0));
            result.add(signed);
        }
        return result;
    }

    static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.delete();
    }

    // ---------------------------------------------------------------- install (ui thread entry points)
    boolean canInstall() { return act.getPackageManager().canRequestPackageInstalls(); }

    void openInstallPermission() {
        act.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName())));
    }

    /** step 2 after patching. ui thread */
    void install(String pkg, List<File> apks, boolean needsUninstall) {
        if (!needsUninstall) { new Thread(() -> commit(pkg, apks)).start(); return; }
        File obb = new File(Environment.getExternalStorageDirectory(), "Android/obb/" + pkg);
        obbKept = null;
        android.content.SharedPreferences sp = act.getSharedPreferences("noroot", 0);
        if (obb.isDirectory()) {
            String[] inside = obb.list();
            if (inside != null && inside.length == 0) {
                // most Quest games have an empty OBB folder: nothing to lose, let the uninstall take it
                log.log("the game's OBB folder is empty, nothing to keep");
            } else {
                // same folder only: Android/obb is a different mount than /sdcard, a rename across them always fails
                File keep = new File(obb.getParentFile(), pkg + ".vrfrida-keep");
                if (obb.renameTo(keep)) obbKept = keep;
                if (obbKept == null) {
                    obbBlocked(pkg, apks, obb, inside != null, sp);
                    return;
                }
                log.log("moved the game's OBB aside to " + obbKept + " (it comes back after the install)");
            }
        }
        sp.edit().remove("obbRestart").apply();
        uninstallThenInstall(pkg, apks);
    }

    /**
     * couldn't move the OBB. Android hands Android/obb to an installer app only when its process starts, so right after
     * "Install unknown apps" is switched on the running app still can't touch it: restart once. If it still fails after
     * that, let the user decide (their OBB folder may well be empty, we just can't see it).
     */
    void obbBlocked(String pkg, List<File> apks, File obb, boolean canSee, android.content.SharedPreferences sp) {
        boolean restarted = sp.getBoolean("obbRestart", false);
        if (!restarted && !canSee) {
            log.log("can't reach " + obb + " yet: Android only gives vrfrida OBB access after it restarts (needed once after allowing \"Install unknown apps\")");
            new android.app.AlertDialog.Builder(act)
                    .setTitle("Restart vrfrida")
                    .setMessage("vrfrida has to restart once so Android lets it reach the game's OBB folder.\n\nAfter it reopens, select the game and press Patch + install again.\n\nIf it doesn't reopen by itself, open vrfrida again from your library.")
                    .setPositiveButton("Restart", (d, w) -> {
                        sp.edit().putBoolean("obbRestart", true).commit();
                        restartApp();
                    })
                    .setNegativeButton("Cancel", (d, w) -> done.run())
                    .setOnCancelListener(d -> done.run())
                    .show();
            return;
        }
        log.log("couldn't move the OBB folder (" + obb + ") aside" + (canSee ? "" : ", and vrfrida can't see inside it"));
        new android.app.AlertDialog.Builder(act)
                .setTitle("OBB folder")
                .setMessage("vrfrida can't move this game's OBB folder out of the way, so uninstalling the store copy deletes it.\n\n" +
                        "For most Quest games that folder is empty and nothing is lost. If the game does keep files there, the patched game may not start; then move " + obb + " somewhere safe with a file manager / SideQuest first.\n\nContinue anyway?")
                .setPositiveButton("Continue", (d, w) -> { sp.edit().remove("obbRestart").apply(); uninstallThenInstall(pkg, apks); })
                .setNegativeButton("Stop", (d, w) -> { log.log("stopped, nothing changed"); done.run(); })
                .setOnCancelListener(d -> done.run())
                .show();
    }

    void restartApp() {
        Intent launch = act.getPackageManager().getLaunchIntentForPackage(act.getPackageName());
        if (launch != null) act.startActivity(Intent.makeRestartActivityTask(launch.getComponent()));
        act.finishAffinity();
        Runtime.getRuntime().exit(0);
    }

    void uninstallThenInstall(String pkg, List<File> apks) {
        pending = pkg;
        pendingApks = apks;
        log.log("uninstalling the store copy of " + pkg + " (confirm in the system dialog)");
        Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
        i.putExtra(Intent.EXTRA_RETURN_RESULT, true);
        act.startActivityForResult(i, REQ_UNINSTALL);
    }
    List<File> pendingApks;

    /** MainActivity forwards onActivityResult here */
    boolean onActivityResult(int req) {
        if (req != REQ_UNINSTALL || pending == null) return false;
        String pkg = pending;
        pending = null;
        if (installed(act, pkg)) {
            log.log("the game is still installed (uninstall cancelled), nothing changed");
            restoreObb(pkg);
            done.run();
            return true;
        }
        List<File> apks = pendingApks;
        new Thread(() -> commit(pkg, apks)).start();
        return true;
    }

    /** the game wants RECORD_AUDIO but doesn't have it (true right after the uninstall + install) */
    boolean needsMicAgain(String pkg) {
        try {
            PackageInfo pi = act.getPackageManager().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS);
            if (pi.requestedPermissions == null) return false;
            for (String p : pi.requestedPermissions)
                if (android.Manifest.permission.RECORD_AUDIO.equals(p))
                    return act.getPackageManager().checkPermission(p, pkg) != PackageManager.PERMISSION_GRANTED;
        } catch (Exception ignored) {}
        return false;
    }

    void restoreObb(String pkg) {
        if (obbKept == null) return;
        File obb = new File(Environment.getExternalStorageDirectory(), "Android/obb/" + pkg);
        if (obb.exists()) log.log("an OBB folder already exists at " + obb + ", left the old one at " + obbKept);
        else if (obbKept.renameTo(obb)) log.log("put the game's OBB back");
        else log.log("couldn't move the OBB back: it is at " + obbKept + ", move it to " + obb + " by hand (SideQuest / a file manager)");
        obbKept = null;
    }

    /** background thread: one PackageInstaller session with every apk */
    void commit(String pkg, List<File> apks) {
        try {
            registerReceiver();
            PackageInstaller pi = act.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sp.setAppPackageName(pkg);
            int id = pi.createSession(sp);
            try (PackageInstaller.Session s = pi.openSession(id)) {
                for (File f : apks) {
                    log.log(String.format("handing %s to the installer (%.0f MB)", f.getName(), f.length() / 1e6));
                    try (InputStream in = new FileInputStream(f); OutputStream o = s.openWrite(f.getName(), 0, f.length())) {
                        byte[] b = new byte[1 << 20];
                        int n;
                        while ((n = in.read(b)) > 0) o.write(b, 0, n);
                        s.fsync(o);
                    }
                }
                Intent i = new Intent(ACTION_RESULT).setPackage(act.getPackageName()).putExtra("pkg", pkg);
                int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                s.commit(PendingIntent.getBroadcast(act, id, i, fl).getIntentSender());
            }
            log.log("installing...");
        } catch (Exception e) {
            log.log("install failed: " + e);
            act.runOnUiThread(() -> { restoreObb(pkg); done.run(); });
        }
    }

    void registerReceiver() {
        if (receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                String pkg = i.getStringExtra("pkg");
                if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); act.startActivity(confirm); }
                    log.log("confirm the install in the system dialog");
                    return;
                }
                if (st == PackageInstaller.STATUS_SUCCESS) {
                    if (!new File(act.getExternalFilesDir("patched"), pkg).isDirectory()) log.log("installed " + pkg);   // an apk opened with vrfrida
                    else log.log("installed the patched " + pkg + ". Start it from your library: the menu loads after the game boots + the delay (hold Y)");
                    // a fresh install (store copy uninstalled first) starts with no runtime permissions: voice chat needs the mic back
                    if (needsMicAgain(pkg))
                        log.log("the reinstall reset the game's permissions: allow the Microphone when the game asks, or voice chat stays silent (Quest Settings > Privacy & Safety > App permissions > Microphone)");
                    for (File f : new File[]{new File(act.getExternalFilesDir("patched"), pkg)}) deleteTree(f);
                } else {
                    String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    log.log("install failed (" + st + "): " + msg + (installed(act, pkg) || !new File(act.getExternalFilesDir("patched"), pkg).isDirectory() ? "" : ". The patched apks are kept in " + new File(act.getExternalFilesDir("patched"), pkg)));
                }
                restoreObb(pkg);
                done.run();
            }
        };
        IntentFilter f = new IntentFilter(ACTION_RESULT);
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else act.registerReceiver(receiver, f);
    }

    void close() {
        if (receiver != null) { try { act.unregisterReceiver(receiver); } catch (Exception ignored) {} receiver = null; }
    }
}
