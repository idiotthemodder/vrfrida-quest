package dev.vrfrida;

import android.content.Context;
import android.util.Base64;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * System-wide mic soundboard (root): assets/sysmic.js runs inside audioserver and mixes a sound into the mic blocks
 * every recording app gets (Meta party chat, any game's voice chat). A detached root runner keeps frida-inject attached
 * with -i, reading commands from a fifo; it re-injects if audioserver restarts. Sounds are sent as base64 PCM lines
 * (audioserver can't read /sdcard itself).
 */
final class SysMic {
    static final String FIFO = "/data/local/tmp/vrfrida_sysmic.fifo";
    static final int CHUNK = 256 * 1024;   // raw bytes per command line
    final Context ctx;
    final Core core;

    SysMic(Context ctx, Core core) { this.ctx = ctx; this.core = core; }

    static File script() { return new File(Paths.ROOT, "sysmic.js"); }
    static File log() { return new File(Paths.LOGS, "sysmic.log"); }
    static File pidFile() { return new File(Paths.RUN, "sysmic.pid"); }
    static File cmdFile() { return new File(Paths.RUN, "sysmic.cmd"); }
    static File cache() { return new File(Paths.ROOT, ".sysmic_cache"); }

    /**
     * the runner is alive only if the pid file's process really is our sysmic.sh (pids get reused: a stale pid used to
     * look alive, so Play wrote into a fifo nobody read and hung the io thread forever) and it has a frida-inject child
     * (an app update moves libfrida-inject.so, so an old runner can be stuck retrying a path that's gone)
     */
    static String aliveSh() {
        return "p=$(cat " + Root.q(pidFile().getPath()) + " 2>/dev/null)\n" +
               "[ -n \"$p\" ] && tr '\\0' ' ' < /proc/$p/cmdline 2>/dev/null | grep -q sysmic.sh && [ -p " + FIFO + " ]";
    }

    boolean running() {
        for (int i = 0; i < 6; i++) {   // frida-inject is briefly absent while the runner re-injects (sleep 2)
            Root.Result r = Root.sh(aliveSh() + " || { echo dead; exit; }\n" +
                    "for c in $(pgrep -P $p); do tr '\\0' ' ' < /proc/$c/cmdline 2>/dev/null | grep -q frida-inject && { echo yes; exit; }; done\necho noinject");
            String o = r.out.trim();
            if (o.equals("yes")) return true;
            if (o.equals("dead")) return false;
            try { Thread.sleep(500); } catch (InterruptedException e) { return false; }
        }
        stop();                          // runner up but frida-inject keeps failing: start over with a fresh script
        return false;
    }

    /** start the runner (injects into audioserver); returns an error or null */
    String start() throws Exception {
        String js = Files.readAsset(ctx, "sysmic.js");
        if (running()) {
            // a runner from before an app update keeps the old hook loaded: swap it for this version's
            String cur = "";
            try { cur = new String(java.nio.file.Files.readAllBytes(script().toPath()), StandardCharsets.UTF_8); } catch (Exception ignored) { }
            if (cur.equals(js)) return null;
            stop();
        }
        Paths.RUN.mkdirs(); Paths.LOGS.mkdirs();
        Files.write(script(), js.getBytes(StandardCharsets.UTF_8));
        String inj = Root.q(core.injector());
        String sh =
                "LOG=" + Root.q(log().getPath()) + "\n" +
                "echo $$ > " + Root.q(pidFile().getPath()) + "\n" +
                "echo \"[runner] $(date '+%H:%M:%S') started\" > \"$LOG\"\n" +
                "rm -f " + FIFO + "; mkfifo -m 600 " + FIFO + "\n" +
                "exec 3<>" + FIFO + "\n" +       // read+write: the fifo never hits EOF between commands
                "while [ -p " + FIFO + " ]; do\n" +
                "  pid=$(pidof audioserver | cut -d' ' -f1)\n" +
                "  if [ -n \"$pid\" ]; then\n" +
                "    echo \"[runner] $(date '+%H:%M:%S') injecting into audioserver ($pid)\" >> \"$LOG\"\n" +
                "    " + inj + " -p $pid -s " + Root.q(script().getPath()) + " -R v8 -i <&3 >> \"$LOG\" 2>&1\n" +
                "    echo \"[runner] $(date '+%H:%M:%S') frida-inject exited ($?)\" >> \"$LOG\"\n" +
                "  fi\n" +
                "  sleep 2\n" +
                "done\n";
        File f = new File(Paths.RUN, "sysmic.sh");
        Files.write(f, sh.getBytes(StandardCharsets.UTF_8));
        Root.Result r = Root.sh("chmod 755 " + inj + " 2>/dev/null; setsid sh " + Root.q(f.getPath()) + " < /dev/null > /dev/null 2>&1 &");
        if (!r.out.isEmpty()) return r.out;
        for (int i = 0; i < 40; i++) {           // wait for "[sysmic] ready"
            Thread.sleep(250);
            String l = tail(4000);
            if (l.contains("[sysmic] ready")) return null;
            if (l.contains("frida-inject exited")) return "frida-inject couldn't attach to audioserver:\n" + l;
        }
        return "audioserver hook didn't start in 10 s:\n" + tail(2000);
    }

    /** unload: removing the fifo ends the loop, killing frida-inject takes the hook out of audioserver */
    void stop() {
        watching = false;
        Root.sh(aliveSh() + " && { pkill -P $p; kill $p; } 2>/dev/null\n" +
                "rm -f " + FIFO + " " + Root.q(pidFile().getPath()) + " " + Root.q(cmdFile().getPath()));
    }

    synchronized void send(String lines) throws Exception {   // one at a time: every send goes through the same cmd file
        if (!running()) { String e = start(); if (e != null) throw new Exception(e); }
        byte[] b = lines.getBytes(StandardCharsets.UTF_8);
        Files.write(cmdFile(), b);
        // never block forever: if the hook stops reading, give up, unload it, and the next Play starts a fresh one
        int secs = 15 + b.length / (512 * 1024);
        Root.Result r = Root.sh("timeout " + secs + " sh -c " + Root.q("cat " + Root.q(cmdFile().getPath()) + " > " + FIFO) + "; e=$?\n" +
                "rm -f " + Root.q(cmdFile().getPath()) + "\nexit $e");
        if (!r.ok()) {
            stop();
            throw new Exception((r.code == 124 ? "the audioserver hook stopped reading (timed out), unloaded it: press Play again"
                                               : "couldn't send to the audioserver hook: " + r.out) + "\n" + tail(800));
        }
    }

    /** both format tables (mic + speaker): the voice changer and feedback need them even before any Play */
    void sendFmt() throws Exception {
        send("{\"cmd\":\"fmt\",\"sizes\":" + formats() + ",\"outs\":" + outFormats() + "}\n");
    }

    /**
     * the mic's format is only in dumpsys while something records, so it can't be read up front: while the hook is
     * loaded, re-read it every 2 s and send it whenever it changes (a party / game / feedback starting to record)
     */
    volatile boolean watching;
    void watchFormats() {
        if (watching) return;
        watching = true;
        Thread t = new Thread(() -> {
            String last = "";
            try {
                while (watching) {
                    String in = formats(), out = outFormats();
                    String j = "{\"cmd\":\"fmt\",\"sizes\":" + in + ",\"outs\":" + out + "}\n";
                    if (!in.equals("{}") && !j.equals(last)) { send(j); last = j; }
                    Thread.sleep(2000);
                }
            } catch (Exception e) { android.util.Log.w("vrfrida", "sysmic formats: " + e); }
            watching = false;
        }, "sysmic-fmt");
        t.setDaemon(true);
        t.start();
    }

    void voice(String json) throws Exception { send("{\"cmd\":\"vc\"," + json + "}\n"); }

    void monitor(boolean on, float vol, boolean sounds) throws Exception {
        send("{\"cmd\":\"mon\",\"on\":" + on + ",\"vol\":" + vol + ",\"sounds\":" + sounds + "}\n");
    }

    // ---- per-app volume: package -> the names AudioMixer knows its tracks by ----
    static final class Track { String pkg; int tid, name; boolean active, fast; }

    /**
     * every playback track from dumpsys media.audio_flinger. A normal track is named by its Id in its thread's mixer;
     * a fast track ("F<n>") by its slot n in that output's FastMixer, so it's keyed by the FastMixer thread's tid too.
     * Client is a pid: ps turns it into the package.
     */
    static List<Track> tracks() {
        Root.Result r = Root.sh("dumpsys media.audio_flinger; echo ===PS===; ps -A -o PID,NAME");
        int cut = r.out.indexOf("===PS===");
        if (cut < 0) return new ArrayList<>();
        java.util.Map<Integer, String> pids = new java.util.HashMap<>();
        for (String l : r.out.substring(cut).split("\n")) {
            String[] t = l.trim().split("\\s+");
            if (t.length >= 2 && t[0].matches("\\d+")) pids.put(Integer.parseInt(t[0]), t[1].replaceAll(":.*$", ""));
        }
        List<Track> out = new ArrayList<>();
        String[] parts = r.out.substring(0, cut).split("\nOutput thread ");
        java.util.regex.Pattern row = java.util.regex.Pattern.compile("^\\s+(F(\\d+)|S)?\\s*(\\d+)\\s+(yes|no)\\s+(\\d+)\\s+\\d+\\s");
        for (int i = 1; i < parts.length; i++) {
            String t = parts[i];
            int end = t.indexOf("\nInput thread ");
            if (end > 0) t = t.substring(0, end);
            long fastTid = num(t, "FastMixer thread 0x[0-9a-fA-F]+ tid=(\\d+)");
            int h = t.indexOf("Type     Id Active Client");
            if (h < 0) continue;
            String[] lines = t.substring(h).split("\n");
            for (int j = 1; j < lines.length; j++) {
                java.util.regex.Matcher m = row.matcher(lines[j]);
                if (!m.find()) break;
                Track k = new Track();
                k.fast = m.group(2) != null;
                k.name = Integer.parseInt(k.fast ? m.group(2) : m.group(3));
                if (k.fast && (fastTid <= 0 || k.name == 0)) continue;   // slot 0 is the normal mixer's own output
                k.tid = k.fast ? (int) fastTid : 0;
                k.active = m.group(4).equals("yes");
                k.pkg = pids.getOrDefault(Integer.parseInt(m.group(5)), "pid " + m.group(5));
                out.add(k);
            }
        }
        return out;
    }

    volatile java.util.Map<String, Float> appVols = new java.util.HashMap<>();
    volatile Thread volLoop;
    String lastVols = "";

    /** keeps the hook's track table in step with the apps (tracks come and go) while any app volume isn't 100% */
    void setAppVols(java.util.Map<String, Float> m) {
        appVols = new java.util.HashMap<>(m);
        synchronized (this) {
            if (volLoop != null) { volLoop.interrupt(); return; }
            volLoop = new Thread(() -> {
                try {
                    while (true) {
                        java.util.Map<String, Float> v = appVols;
                        boolean any = false;
                        for (float x : v.values()) if (x != 1f) any = true;
                        StringBuilder sb = new StringBuilder("[");
                        if (any) for (Track k : tracks()) {
                            Float x = v.get(k.pkg);
                            if (x == null || x == 1f) continue;
                            sb.append(sb.length() > 1 ? "," : "").append('[').append(k.tid).append(',').append(k.name).append(',').append(x).append(']');
                        }
                        String json = sb.append(']').toString();
                        if (!json.equals(lastVols) && (any || running())) {
                            send("{\"cmd\":\"appvol\",\"list\":" + json + "}\n");
                            lastVols = json;
                        }
                        if (!any) break;
                        try { Thread.sleep(3000); } catch (InterruptedException e) { /* settings changed: go again now */ }
                    }
                } catch (Exception e) { android.util.Log.w("vrfrida", "app volume: " + e); }
                synchronized (SysMic.this) { volLoop = null; }
            }, "sysmic-appvol");
            volLoop.setDaemon(true);
            volLoop.start();
        }
    }

    void settings(float vol, boolean mute, boolean loop) throws Exception {
        send("{\"cmd\":\"set\",\"vol\":" + vol + ",\"mute\":" + mute + ",\"loop\":" + loop + "}\n");
    }

    /** convert (24 kHz mono 16-bit, honours the clip length) and send the sound, then play it. Returns its length in s */
    double play(File src, float vol, boolean mute, boolean loop) throws Exception {
        File wav = prepared(src);
        byte[] pcm = pcmOf(wav);
        StringBuilder sb = new StringBuilder(pcm.length * 4 / 3 + 256);
        sb.append("{\"cmd\":\"fmt\",\"sizes\":").append(formats()).append(",\"outs\":").append(outFormats()).append("}\n");
        sb.append("{\"cmd\":\"load\",\"rate\":").append(Sounds.RATE).append(",\"samples\":").append(pcm.length / 2).append("}\n");
        for (int o = 0; o < pcm.length; o += CHUNK) {
            int n = Math.min(CHUNK, pcm.length - o);
            sb.append("{\"cmd\":\"chunk\",\"b64\":\"").append(Base64.encodeToString(pcm, o, n, Base64.NO_WRAP)).append("\"}\n");
        }
        sb.append("{\"cmd\":\"set\",\"vol\":").append(vol).append(",\"mute\":").append(mute).append(",\"loop\":").append(loop).append("}\n");
        sb.append("{\"cmd\":\"play\"}\n");
        send(sb.toString());
        return pcm.length / 2.0 / Sounds.RATE;
    }

    /**
     * capture formats of audioflinger's input threads, as {"<HAL buffer bytes>":[frameSize, format, rate], "*": ...}.
     * "*" (any size) only when every input thread uses the same frame size / format / rate.
     */
    static String formats() { return formats("Input"); }

    /** the same for the output (speaker) threads, for feedback */
    static String outFormats() { return formats("Output"); }

    static String formats(String which) {
        Root.Result r = Root.sh("dumpsys media.audio_flinger");
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        java.util.Set<String> kinds = new java.util.HashSet<>();
        String[] parts = r.out.split("\n" + which + " thread ");
        for (int i = 1; i < parts.length; i++) {
            String t = parts[i];
            int end = t.indexOf(which.equals("Input") ? "\nOutput thread " : "\nInput thread ");
            if (end > 0) t = t.substring(0, end);
            int hist = t.indexOf("\nHistorical Thread Log");
            if (hist > 0) t = t.substring(0, hist);
            long fc = num(t, "HAL frame count: (\\d+)"), bs = num(t, "HAL buffer size: (\\d+)"), rate = num(t, "Sample rate: (\\d+)");
            java.util.regex.Matcher fm = java.util.regex.Pattern.compile("HAL format: 0x([0-9a-fA-F]+)").matcher(t);
            if (fc <= 0 || bs <= 0 || bs % fc != 0 || !fm.find()) continue;
            String v = "[" + (bs / fc) + "," + Long.parseLong(fm.group(1), 16) + "," + (rate > 0 ? rate : 48000) + "]";
            m.put(String.valueOf(bs), v);
            kinds.add(v);
        }
        StringBuilder sb = new StringBuilder("{");
        for (java.util.Map.Entry<String, String> e : m.entrySet()) sb.append(sb.length() > 1 ? "," : "").append('"').append(e.getKey()).append("\":").append(e.getValue());
        if (kinds.size() == 1) sb.append(sb.length() > 1 ? "," : "").append("\"*\":").append(kinds.iterator().next());
        return sb.append('}').toString();
    }

    static long num(String t, String re) {
        java.util.regex.Matcher x = java.util.regex.Pattern.compile(re).matcher(t);
        return x.find() ? Long.parseLong(x.group(1)) : -1;
    }

    void stopSound() throws Exception { if (running()) send("{\"cmd\":\"stop\"}\n"); }
    void status() throws Exception { if (running()) send("{\"cmd\":\"status\"}\n"); }

    static File prepared(File src) throws Exception {
        File dir = cache();
        dir.mkdirs();
        String name = src.getName().replaceAll("[^A-Za-z0-9._ -]", "_") + "." + Sounds.maxSec + ".wav";
        File dst = new File(dir, name);
        if (dst.isFile() && dst.lastModified() >= src.lastModified() && Sounds.isTargetWav(dst)) return dst;
        File[] old = dir.listFiles();
        if (old != null && old.length > 40) for (File f : old) f.delete();
        if (Sounds.isTargetWav(src) && (Sounds.maxSec == 0 || src.length() <= 44 + (long) Sounds.maxSec * Sounds.RATE * 2)) Sounds.copy(src, dst);
        else Sounds.convert(src, dst);
        return dst;
    }

    /** the data chunk of a wav */
    static byte[] pcmOf(File wav) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(wav, "r")) {
            long off = 12, len = r.length();
            byte[] h = new byte[8];
            while (off + 8 <= len) {
                r.seek(off); r.readFully(h);
                ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
                int id = b.getInt(0); long sz = b.getInt(4) & 0xffffffffL;
                if (id == 0x61746164) {   // "data"
                    int n = (int) Math.min(sz, len - off - 8) & ~1;
                    byte[] out = new byte[n];
                    r.readFully(out);
                    return out;
                }
                off += 8 + sz + (sz & 1);
            }
        }
        throw new Exception("no data in " + wav.getName());
    }

    /** last chars of the log, only the hook's own lines */
    static String tail(int max) {
        try {
            String t = new String(Files.read(log()), StandardCharsets.UTF_8);
            return t.length() > max ? t.substring(t.length() - max) : t;
        } catch (Exception e) { return ""; }
    }
}
