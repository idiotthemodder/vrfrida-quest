package dev.vrfrida;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** going back to the version before an update. run.sh points Paths at a temp folder */
final class StoreTest {
    static Map<String, byte[]> files(String... kv) { Map<String, byte[]> m = new LinkedHashMap<>(); for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1].getBytes()); return m; }
    static String read(String n) throws Exception { File f = new File(Paths.STORE_PLUGINS, n); return f.isFile() ? new String(Files.read(f)) : "gone"; }
    static Store.Plugin at(String version) { Store.Plugin p = new Store.Plugin(); p.id = "p"; p.name = "P"; p.trusted = true; p.version = version; p.updated = "day " + version; return p; }

    static void run() throws Exception {
        if (Paths.ROOT.getPath().startsWith("/sdcard")) throw new AssertionError("run this with test/run.sh");
        Store s = new Store(null, m -> {});
        s.install(at("1"), files("a.js", "a1", "b.js", "b1"));
        SelfTest.is(s.installedOf("p").prev, "", "a first install has nothing to go back to");
        s.install(at("2"), files("a.js", "a2", "c.js", "c2"));
        s.install(at("2"), files("a.js", "a2", "c.js", "c2"));
        SelfTest.is(s.installedOf("p").prev, "1", "installing the same version again keeps the older one");
        SelfTest.is(read("b.js"), "gone", "a file the update dropped");

        s = new Store(null, m -> {});                      // the app was restarted
        s.rollback("p");
        SelfTest.is(read("a.js") + read("b.js") + read("c.js"), "a1b1gone", "files after going back");
        Store.Installed i = s.installedOf("p");
        SelfTest.is(i.version + i.updated + i.hold + i.prev, "1day 12", "version, date, held version, nothing older");
        try { s.rollback("p"); throw new AssertionError("went back twice"); } catch (Exception e) { SelfTest.is(e.getMessage(), "there's no older version kept", "second time"); }

        s = new Store(null, m -> {});
        s.index = List.of(at("2"));
        SelfTest.is(s.updates(true).size(), 0, "the version you went back from doesn't come back by itself");
        s.index = List.of(at("3"));
        SelfTest.is(s.updates(true).size(), 1, "a newer one does");
        s.install(at("3"), files("a.js", "a3"));
        SelfTest.is(s.installedOf("p").prev + s.installedOf("p").hold, "1", "updated again");
        s.remove("p");
        SelfTest.is(read("a.js") + Store.prevDir("p").exists(), "gonefalse", "removed with its old version");

        byte[] js = "// my mod\n// game: a.b\nlog(1);\n".getBytes();
        Store.Plugin f = Store.fromFile("My Mod (2).js", js);
        SelfTest.is(f.id + " " + f.files.get(0).name + " " + f.trusted, "file-my-mod-2 c-file-my-mod-2.js false", "a plugin from a file");
        SelfTest.is(Store.ID_RE.matcher(Store.fromFile("x".repeat(90) + ".js", js).id).matches() && Store.ID_RE.matcher(Store.fromFile("日本.js", js).id).matches(), true, "ids stay valid");
        s.install(f, files(f.files.get(0).name, "x"));
        SelfTest.is(s.notInIndex().size(), 1, "listed as not from the store");
        for (String bad : new String[]{"log(1)\n", "//\n".repeat(41) + "// game: a.b\n"})
            try { Store.fromFile("x.js", bad.getBytes()); throw new AssertionError("no game line"); } catch (Exception e) { SelfTest.is(e.getMessage().contains("game: <package>"), true, e.getMessage()); }
    }
}
