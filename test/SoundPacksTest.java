package dev.vrfrida;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** sound packs: what the list may contain, where a pack lands, that soundboards see it. run.sh points Paths at a temp folder */
final class SoundPacksTest {
    static String json(String id, String name, String path) {
        return "{\"packs\":[{\"id\":\"" + id + "\",\"name\":\"Memes: 1/2\",\"author\":\"me\",\"desc\":\"\",\"sounds\":[{\"name\":\"" + name + "\",\"path\":\"" + path + "\",\"sha256\":\"x\",\"size\":5}]}]}";
    }

    static void run() throws Exception {
        if (Paths.ROOT.getPath().startsWith("/sdcard")) throw new AssertionError("run this with test/run.sh");
        List<SoundPacks.Pack> l = SoundPacks.parse(json("memes", "Vine Boom", "sounds/memes/1.mp3"));
        SelfTest.is(l.size(), 1, "a good pack");
        for (String[] bad : new String[][]{{"../x", "a", "sounds/x/1.mp3"}, {"memes", "../../a", "sounds/memes/1.mp3"}, {"memes", "a", "sounds/../1.mp3"}, {"memes", "a", "official/x/y.js"}})
            SelfTest.is(SoundPacks.parse(json(bad[0], bad[1], bad[2])).size(), 0, "refused: " + String.join(" ", bad));

        SoundPacks.Pack p = l.get(0);
        SoundPacks.install(p, Map.of("Vine Boom", "one".getBytes(), "Old", "x".getBytes()));
        SoundPacks.install(p, Map.of("Vine Boom", "two".getBytes()));
        List<File> s = Sounds.sources("a.b");
        SelfTest.is(s.size() + " " + s.get(0).getName() + " " + new String(Files.read(s.get(0))), "1 Memes_ 1_2 - Vine Boom.mp3 two", "every game's soundboard gets it, getting it again replaces it");
        SelfTest.is(MainActivity.soundCount(), 1, "the app lists it");
        SoundPacks.remove(p);
        SelfTest.is(Sounds.sources("a.b").size() + " " + p.dir().exists(), "0 false", "removed");

        SelfTest.is(tries("drop", "drop", "ok"), "3 sent", "a dropped connection is tried again");
        SelfTest.is(tries("drop", "two sounds are named x"), "2 sent", "the lost try did arrive");
        SelfTest.is(tries("two sounds are named x"), "1 two sounds are named x", "a real refusal isn't tried again");
        SelfTest.is(tries("drop", "drop", "drop", "drop", "drop", "ok"), "5 drop", "gives up after 5");

        Set<String> used = new HashSet<>();
        String[] files = {"Boom.mp3", "boom.wav", "日本語.ogg", "𝙐 - test [abc].mp3", "y".repeat(90) + ".mp3", "y".repeat(80) + ".mp3"}, want = {"Boom", "boom 2", "sound", "test _abc_", "y".repeat(44), "y".repeat(44) + " 2"};
        for (int i = 0; i < files.length; i++) {
            String n = SoundPacks.soundName(files[i], used);
            SelfTest.is(n, want[i], files[i]);
            SelfTest.is(SoundPacks.NAME_RE.matcher(n).matches(), true, n);
        }
    }

    static String tries(String... answers) {
        int[] n = {0};
        try {
            SoundPacks.retry(() -> {
                String a = answers[n[0]++];
                if (a.equals("drop")) throw new java.io.IOException(a);
                if (!a.equals("ok")) throw new Exception(a);
                return null;
            }, 0);
            return n[0] + " sent";
        } catch (Exception e) { return n[0] + " " + e.getMessage(); }
    }
}
