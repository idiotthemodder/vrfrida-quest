package dev.vrfrida;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sound packs: sounds.json in the plugin store repo. A pack installs into store/sounds/<id>/ (vrfrida.py --sync never
 * touches it) as "<pack> - <sound>.mp3", so every soundboard shows which pack a sound is from.
 * Uploads wait in the chat_server Worker until they're approved (store/tools/store.py).
 */
final class SoundPacks {
    static final int MAX_SOUNDS = 20, MAX_SEC = 30;     // the Worker has the same limits
    static final long MAX_FILE = 2 * 1024 * 1024;
    static final Pattern NAME_RE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._()'&!+-]{0,47}$");
    static final Pattern PATH_RE = Pattern.compile("^sounds/[a-z0-9-]{1,40}/[0-9]{1,3}\\.mp3$");

    static final class Pack {
        String id, name, author, desc;
        final List<Store.FileRef> sounds = new ArrayList<>();
        long size() { long s = 0; for (Store.FileRef f : sounds) s += f.size; return s; }
        File dir() { return new File(Paths.PACKS, id); }
    }

    final Store store;
    volatile List<Pack> index;            // null = not loaded yet
    volatile long indexAt;
    volatile String error = "";
    volatile String ref = "main";         // commit the index came from

    SoundPacks(Store store) { this.store = store; }

    String raw(String path) { return "https://raw.githubusercontent.com/" + Store.repo(store.ctx) + "/" + ref + "/" + path; }

    /** installed pack folders */
    static List<File> dirs() {
        File[] ds = Paths.PACKS.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        if (ds == null) return new ArrayList<>();
        Arrays.sort(ds);
        return Arrays.asList(ds);
    }

    static List<Pack> parse(String json) throws Exception {
        List<Pack> out = new ArrayList<>();
        JSONArray a = new JSONObject(json).getJSONArray("packs");
        for (int i = 0; i < a.length(); i++) {
            JSONObject e = a.getJSONObject(i);
            Pack p = new Pack();
            p.id = e.getString("id"); p.name = e.optString("name", p.id); p.author = e.optString("author"); p.desc = e.optString("desc");
            JSONArray fs = e.getJSONArray("sounds");
            boolean ok = Store.ID_RE.matcher(p.id).matches() && fs.length() > 0;
            for (int k = 0; k < fs.length(); k++) {
                JSONObject f = fs.getJSONObject(k);
                Store.FileRef r = new Store.FileRef();
                r.name = f.getString("name"); r.path = f.getString("path"); r.sha256 = f.getString("sha256"); r.size = f.optLong("size");
                if (!NAME_RE.matcher(r.name).matches() || !PATH_RE.matcher(r.path).matches() || r.size > MAX_FILE) ok = false;
                p.sounds.add(r);
            }
            if (ok) out.add(p);
        }
        return out;
    }

    /** background thread */
    void refresh() {
        try {
            ref = store.latestCommit();
            index = parse(new String(Store.get(raw("sounds.json"), 2 * 1024 * 1024), "UTF-8"));
            error = "";
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
            store.log.log("sound packs: couldn't load the list: " + error);
        }
        indexAt = System.currentTimeMillis();
    }

    /** background thread: one sound, sha256-checked */
    byte[] fetch(Store.FileRef f) throws Exception {
        byte[] d = Store.get(raw(f.path), MAX_FILE);
        if (!Store.sha256(d).equals(f.sha256)) throw new Exception(f.name + " doesn't match the list, press Refresh list and try again");
        return d;
    }

    /** background thread: all of it or nothing */
    void download(Pack p, java.util.function.Consumer<Float> progress) throws Exception {
        Map<String, byte[]> got = new LinkedHashMap<>();
        for (Store.FileRef f : p.sounds) {
            got.put(f.name, fetch(f));
            progress.accept(got.size() / (float) p.sounds.size());
        }
        install(p, got);
    }

    static void install(Pack p, Map<String, byte[]> sounds) throws Exception {
        File part = new File(Paths.PACKS, "." + p.id);
        Core.deleteTree(part);
        String prefix = p.name.replaceAll("[/\\\\:*?\"<>|]", "_").replaceAll("^\\.+", "") + " - ";
        for (Map.Entry<String, byte[]> e : sounds.entrySet()) Files.write(new File(part, prefix + e.getKey() + ".mp3"), e.getValue());
        remove(p);
        if (!part.renameTo(p.dir())) throw new Exception("couldn't write " + p.dir());
    }

    static void remove(Pack p) { Core.deleteTree(p.dir()); }

    // ---------------------------------------------------------------- upload
    /** the file's name as a sound name the store takes, different from the ones in `used` */
    static String soundName(String file, Set<String> used) {
        String s = file.replaceAll("\\.[^.]+$", "").replaceAll("[^A-Za-z0-9 ._()'&!+-]+", "_").replaceAll("^[^A-Za-z0-9]+", "");
        if (s.isEmpty()) s = "sound";
        s = s.substring(0, Math.min(44, s.length())).trim();
        String n = s;
        for (int i = 2; !used.add(n.toLowerCase(Locale.US)); i++) n = s + " " + i;
        return n;
    }

    /** one dropped connection must not cost the whole pack. Names are unique in a pack, so "already there" on a later try means the lost one did arrive */
    static void retry(java.util.concurrent.Callable<?> post, long waitMs) throws Exception {
        for (int i = 1; ; i++) {
            try { post.call(); return; }
            catch (IOException e) { if (i == 5) throw e; Thread.sleep(i * waitMs); }
            catch (Exception e) { if (i > 1 && String.valueOf(e.getMessage()).matches("two sounds are named .*|this pack is complete")) return; throw e; }
        }
    }

    /** background thread: converts every sound first, so a broken file stops it before anything is uploaded */
    static void upload(String name, String desc, String author, List<File> files, File tmp, java.util.function.Consumer<Float> progress) throws Exception {
        Core.deleteTree(tmp);
        tmp.mkdirs();
        try {
            for (int i = 0; i < files.size(); i++) {
                try { Sounds.convert(files.get(i), new File(tmp, i + ".wav"), MAX_SEC); }
                catch (Exception e) { throw new Exception("couldn't convert " + files.get(i).getName() + ": " + e.getMessage()); }
            }
            String id = Store.post("/v1/sounds/new", new JSONObject().put("name", name).put("desc", desc).put("author", author).put("n", files.size())).getString("id");
            Set<String> used = new HashSet<>();
            for (int i = 0; i < files.size(); i++) {
                JSONObject b = new JSONObject().put("id", id).put("name", soundName(files.get(i).getName(), used))
                        .put("data", Base64.encodeToString(Files.read(new File(tmp, i + ".wav")), Base64.NO_WRAP));
                retry(() -> Store.post("/v1/sounds/add", b), 1000);
                progress.accept((i + 1) / (float) files.size());
            }
        } finally { Core.deleteTree(tmp); }
    }
}
