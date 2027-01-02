package dev.vrfrida;

import android.content.pm.ApplicationInfo;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * On-headset port of makebridge.py + il2cpp-toolkit (il2cpp-scan / il2cpp-patch).
 * Same fingerprint and meta.json format as the PC script, so bridges built on either side are reused by the other.
 */
final class Bridge {
    static final String[] LIB_NAMES = {"lib/arm64-v8a/libil2cpp.so", "lib/armeabi-v7a/libil2cpp.so"};
    static final String BRIDGE_NAME = "frida-il2cpp-bridge-patched.js";

    interface Log { void log(String s); }

    static final class Lib {
        final String apk; final String member; final long crc; final long size;
        Lib(String apk, String member, long crc, long size) { this.apk = apk; this.member = member; this.crc = crc; this.size = size; }
        String fingerprint() { return String.format("%s:%08x:%d", member, crc, size); }
    }

    static List<String> apks(ApplicationInfo ai) {
        List<String> out = new ArrayList<>();
        out.add(ai.sourceDir);
        if (ai.splitSourceDirs != null) for (String s : ai.splitSourceDirs) out.add(s);
        return out;
    }

    /** libil2cpp.so in base.apk or a split, straight from the zip index. null = not an il2cpp game */
    static Lib findLib(ApplicationInfo ai) {
        for (String apk : apks(ai)) {
            try (ZipFile z = new ZipFile(apk)) {
                for (String n : LIB_NAMES) {
                    ZipEntry e = z.getEntry(n);
                    if (e != null) return new Lib(apk, n, e.getCrc(), e.getSize());
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    static File dir(String pkg) { return new File(Paths.BRIDGES, pkg); }
    static File file(String pkg) { return new File(dir(pkg), BRIDGE_NAME); }

    static boolean bridgeOk(File f) {
        try {
            if (!f.isFile() || f.length() < 20000) return false;
            return new String(Files.read(f), StandardCharsets.UTF_8).toLowerCase().contains("il2cpp");
        } catch (Exception e) {
            return false;
        }
    }

    static JSONObject meta(String pkg) {
        try {
            return new JSONObject(new String(Files.read(new File(dir(pkg), "meta.json")), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    static String savedFingerprint(String pkg) {
        JSONObject m = meta(pkg);
        return m == null ? "" : m.optString("fingerprint", "");
    }

    static String sha256(byte[] b) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte x : d) sb.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * The bridge .js on disk is byte-for-byte the one meta.json was written for (recorded length + sha256).
     * This is the real "is this bridge trustworthy" test: a fingerprint match alone can lie after a torn
     * `--sync` push, a half-written file, or an sdcardfs rename that left the old bridge behind. A bridge whose
     * bytes don't match its meta (or meta with no hash, i.e. an old build) is treated as not-fresh so ensure()
     * rebuilds it for the game that's actually installed, instead of injecting a mismatched bridge.
     */
    static boolean verified(String pkg, File f) {
        try {
            JSONObject m = meta(pkg);
            if (m == null) return false;
            String sha = m.optString("bridge_sha256", "");
            long len = m.optLong("bridge_len", -1);
            if (sha.isEmpty() || len < 0) return false;          // pre-hash meta: rebuild once to record the hash
            if (!f.isFile() || f.length() != len) return false;
            return sha.equals(sha256(Files.read(f)));
        } catch (Exception e) {
            return false;
        }
    }

    static final Map<String, String[]> stateCache = new HashMap<>();

    /**
     * same as state(ai), but with the lib fingerprint from the games scan cache and the answer kept until the bridge or
     * meta.json changes on disk (state() opens the apk and reads the whole bridge file every time)
     */
    static synchronized String stateCached(ApplicationInfo ai, String fp) {
        if (fp == null || fp.isEmpty()) return state(ai);
        File f = file(ai.packageName), meta = new File(dir(ai.packageName), "meta.json");
        String key = fp + "|" + f.lastModified() + "|" + f.length() + "|" + meta.lastModified();
        String[] c = stateCache.get(ai.packageName);
        if (c != null && c[0].equals(key)) return c[1];
        String st;
        if (!f.isFile()) st = "missing";
        else {
            String saved = savedFingerprint(ai.packageName);
            st = saved.isEmpty() ? "unknown" : saved.equals(fp) && verified(ai.packageName, f) ? "fresh" : "stale";
        }
        stateCache.put(ai.packageName, new String[]{key, st});
        return st;
    }

    /** fresh | stale | unknown | missing | not il2cpp */
    static String state(ApplicationInfo ai) {
        Lib lib = findLib(ai);
        if (lib == null) return "not il2cpp";
        File f = file(ai.packageName);
        if (!f.isFile()) return "missing";
        String saved = savedFingerprint(ai.packageName);
        if (saved.isEmpty()) return "unknown";
        return saved.equals(lib.fingerprint()) && verified(ai.packageName, f) ? "fresh" : "stale";
    }

    /** returns the bridge file, building it when the game's libil2cpp.so changed */
    static File ensure(android.content.Context ctx, ApplicationInfo ai, boolean force, Log log) throws Exception {
        String pkg = ai.packageName;
        Lib lib = findLib(ai);
        if (lib == null) throw new Exception("no libil2cpp.so in any apk of " + pkg + " (not an il2cpp game)");
        File out = file(pkg);
        String fp = lib.fingerprint();
        String saved = savedFingerprint(pkg);
        if (!force && saved.equals(fp) && verified(pkg, out)) {
            upgradeFaults(pkg, out, log);
            log.log("bridge is up to date (" + fp + ")");
            return out;
        }
        if (force) log.log("forced bridge rebuild");
        else if (!saved.isEmpty()) log.log("libil2cpp.so changed since the last build, rebuilding the bridge");
        else log.log("no bridge for " + pkg + " yet, building it on the headset");

        long t0 = System.currentTimeMillis();
        File so = new File(ctx.getCacheDir(), "libil2cpp.so");
        try {
            log.log(String.format("extracting %s from %s (%.1f MB)", lib.member, new File(lib.apk).getName(), lib.size / 1e6));
            extract(lib, so);
            List<String[]> exports = exports(so);          // {name, address}
            log.log(exports.size() + " exports");
            String template = Files.readAsset(ctx, "frida-il2cpp-bridge.js");
            String patched;
            boolean plain = false, api = false;
            for (String[] x : exports) {
                if (x[0].equals("il2cpp_init")) plain = true;
                if (x[0].equals("il2cpp_class_from_name")) api = true;
            }
            Map<String, Long> layout = plain && !api ? layoutMap(so, exports, Files.readAsset(ctx, "il2cpp_layouts.txt")) : null;
            if (layout != null) {
                log.log("the il2cpp names are stripped, mapped " + layout.size() + " functions by their position after il2cpp_init");
                patched = template + exportMap(layout);
            } else if (plain && !api) {
                throw new Exception("this game strips its il2cpp names and no known layout fits it (new Unity version?), keeping the old bridge");
            } else if (plain) {
                log.log("this game exports the real il2cpp_* names, using the plain bridge");
                patched = template;
            } else if ((layout = suffixMap(exports, template)) != null) {
                log.log("the il2cpp names are scrambled and not between the marker symbols, mapped " + layout.size() + " by their ending");
                patched = template + exportMap(layout);
            } else {
                Map<String, String> map = symbolMap(exports, log);
                if (map.isEmpty()) throw new Exception("couldn't map any il2cpp exports (no exports between the marker symbols)");
                patched = patch(template, map, log);
            }

            dir(pkg).mkdirs();
            byte[] bridgeBytes = patched.getBytes(StandardCharsets.UTF_8);
            File tmp = new File(out.getPath() + ".tmp");
            Files.write(tmp, bridgeBytes);
            if (!bridgeOk(tmp)) { tmp.delete(); throw new Exception("the new bridge looks wrong, keeping the old one"); }
            // File.renameTo on /sdcard (sdcardfs / FUSE) can return true without actually replacing the
            // destination. That left the old bridge .js in place while meta.json below still got written, so the
            // app reported the bridge "fresh" for the new fingerprint but kept injecting the previous build
            // (e.g. a stripped-symbol 1.60 bridge into 1.67, which silently corrupts il2cpp array writes).
            // Write the destination directly and confirm it really changed before trusting it.
            Files.write(out, bridgeBytes);
            tmp.delete();
            if (!bridgeOk(out) || out.length() != bridgeBytes.length) throw new Exception("couldn't replace " + out);
            JSONObject meta = new JSONObject();
            meta.put("fingerprint", fp);
            meta.put("apk", new File(lib.apk).getName());
            meta.put("member", lib.member);
            meta.put("crc32", String.format("%08x", lib.crc));
            meta.put("size", lib.size);
            meta.put("built", System.currentTimeMillis() / 1000);
            meta.put("built_on", "headset");
            meta.put("bridge_sha256", sha256(bridgeBytes));
            meta.put("bridge_len", bridgeBytes.length);
            Files.write(new File(dir(pkg), "meta.json"), meta.toString(2).getBytes(StandardCharsets.UTF_8));
        } finally {
            so.delete();
        }
        log.log(String.format("bridge built in %.1fs", (System.currentTimeMillis() - t0) / 1000.0));
        return out;
    }

    // Same edit as questapp/patch_bridge_faults.py (v2, marker __il2cppNF2): calls into GAME CODE propagate faults
    // instead of Frida stealing them. A stolen ART fault (Android raises SIGSEGV on purpose for its own null / stack
    // checks, and Unity calls into Java on the main thread) corrupts the main thread's managed stack and the next GC
    // crashes in art::StackVisitor::WalkStack. The il2cpp runtime API keeps stealing, so a null pointer there stays a
    // JS error (v1 propagated everything and il2cpp_object_get_class(NULL) killed the game). Bridges stay "fresh"
    // across app updates, so patch them in place once; v1 bridges get upgraded.
    static final String FAULTS_MARK = "__il2cppNF2";
    static final String FAULTS_HEADER = "\"use strict\";\n"
        + "// Mods patch v2 (questapp/patch_bridge_faults.py, __il2cppNF2): calls into game code propagate faults to Android\n"
        + "// instead of Frida stealing them; a stolen ART fault corrupts the Unity main thread's managed stack and crashes the\n"
        + "// next GC. The il2cpp runtime API keeps stealing so null pointers stay JS errors.\n"
        + "// globalThis.__il2cppStealFaults = true before the bridge loads restores Frida's default everywhere.\n"
        + "var __il2cppNF = globalThis.__il2cppStealFaults ? {} : { exceptions: \"propagate\" };\n"
        + "var __il2cppNFX = function (n) { return /runtime_invoke|runtime_object_init|runtime_class_init/.test(n) ? __il2cppNF : {}; };\n"
        + "globalThis.__il2cppNF = __il2cppNF;\n";
    static final String V1_START = "\"use strict\";\n// Mods patch (questapp/patch_bridge_faults.py)";
    static final String V1_END = "globalThis.__il2cppNF = __il2cppNF;\n";
    static final String EXPORTS_RAW = "new NativeFunction(handle ?? NULL, retType, argTypes);";
    static final String EXPORTS_V1 = "new NativeFunction(handle ?? NULL, retType, argTypes, __il2cppNF);";
    static final String EXPORTS_V2 = "new NativeFunction(handle ?? NULL, retType, argTypes, __il2cppNFX(exportName));";
    static final String[][] FAULTS_SITES = {
        {"new NativeFunction(handle, \"pointer\", []);", "new NativeFunction(handle, \"pointer\", [], __il2cppNF);"},
        {"new NativeFunction(this.virtualAddress, this.returnType.fridaAlias, this.fridaSignature);",
         "new NativeFunction(this.virtualAddress, this.returnType.fridaAlias, this.fridaSignature, __il2cppNF);"},
    };
    static int count(String s, String sub) { int n = 0, i = 0; while ((i = s.indexOf(sub, i)) >= 0) { n++; i += sub.length(); } return n; }
    static void upgradeFaults(String pkg, File out, Log log) {
        try {
            String s = new String(Files.read(out), StandardCharsets.UTF_8);
            if (s.contains(FAULTS_MARK)) return;
            String strict = "\"use strict\";\n";
            if (s.startsWith(V1_START)) { int e = s.indexOf(V1_END); if (e < 0) return; s = strict + s.substring(e + V1_END.length()); }
            if (!s.startsWith(strict)) { log.log("bridge fault patch: unexpected layout, left as is"); return; }
            s = FAULTS_HEADER + s.substring(strict.length());
            if (s.contains(EXPORTS_V1)) s = s.replace(EXPORTS_V1, EXPORTS_V2);
            else if (count(s, EXPORTS_RAW) == 1) s = s.replace(EXPORTS_RAW, EXPORTS_V2);
            else { log.log("bridge fault patch: exports call site missing, left as is"); return; }
            for (String[] r : FAULTS_SITES) {
                if (s.contains(r[1])) continue;
                if (count(s, r[0]) != 1) { log.log("bridge fault patch: a call site is missing, left as is"); return; }
                s = s.replace(r[0], r[1]);
            }
            String rt = "new NativeFunction(p, \"pointer\", [\"pointer\", \"pointer\", \"pointer\", \"pointer\"]) : undefined;";
            String rt2 = "new NativeFunction(p, \"pointer\", [\"pointer\", \"pointer\", \"pointer\", \"pointer\"], __il2cppNF) : undefined;";
            if (!s.contains(rt2)) s = s.replace(rt, rt2);
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            JSONObject m = meta(pkg);
            if (m == null) return;
            Files.write(out, b);
            if (out.length() != b.length) { log.log("bridge fault patch: couldn't write " + out); return; }
            m.put("bridge_sha256", sha256(b));
            m.put("bridge_len", b.length);
            m.put("faults_patch", 2);
            Files.write(new File(dir(pkg), "meta.json"), m.toString(2).getBytes(StandardCharsets.UTF_8));
            log.log("bridge: game-code calls now propagate faults (fixes random GC crashes)");
        } catch (Exception e) {
            log.log("bridge fault patch failed: " + e);
        }
    }

    // Unity 6 (e.g. Brick Tag 2) hides its version from the bridge: every lookup scanned all of libil2cpp.so and failed,
    // 4 to 10 s frozen each time. Read it from libunity.so instead. Added when the agent is written, so bridges built
    // before this get it too. Lazy: libunity.so may not be loaded yet. Not found = the bridge's own lookup runs.
    // readCString(16) keeps going past the NUL, so the regex must not end in $.
    static final String UNITY6 = "\n;(function () {\n"
        + "    let v, done = false;\n"
        + "    Object.defineProperty(Il2Cpp.$config, \"unityVersion\", { configurable: true, enumerable: true, set(x) { v = x; }, get() {\n"
        + "        const m = v === undefined && !done ? Process.findModuleByName(\"libunity.so\") : null;\n"
        + "        if (m) {\n"
        + "            done = true;\n"
        + "            for (const r of m.enumerateRanges(\"r--\")) {\n"
        + "                try {\n"
        + "                    v = Memory.scanSync(r.base, r.size, \"36 30 30 30 2e\")\n"
        + "                        .map(h => /^6\\d{3}\\.\\d{1,2}\\.\\d{1,2}[abcfp]\\d+/.exec(h.address.readCString(16))?.[0]).find(s => s);\n"
        + "                } catch (e) { }\n"
        + "                if (v !== undefined) { console.log(\"[vrfrida] unity version \" + v); break; }\n"
        + "            }\n"
        + "        }\n"
        + "        return v;\n"
        + "    } });\n"
        + "})();\n";

    /** the bridge as it goes into an agent */
    static String source(File bridge) throws Exception { return new String(Files.read(bridge), StandardCharsets.UTF_8) + UNITY6; }

    static void extract(Lib lib, File dst) throws Exception {
        try (ZipFile z = new ZipFile(lib.apk); InputStream in = z.getInputStream(z.getEntry(lib.member));
             FileOutputStream out = new FileOutputStream(dst)) {
            CRC32 crc = new CRC32();
            byte[] b = new byte[1 << 20];
            int n;
            while ((n = in.read(b)) > 0) { crc.update(b, 0, n); out.write(b, 0, n); }
            if (crc.getValue() != lib.crc) throw new Exception("crc32 of the extracted libil2cpp.so doesn't match the apk");
        }
    }

    /** il2cpp-toolkit _parse_elf: GLOBAL/WEAK symbols with a value and a name, from .dynsym and .symtab in section order */
    static List<String[]> exports(File so) throws Exception {
        List<String[]> out = new ArrayList<>();
        try (RandomAccessFile raf = new RandomAccessFile(so, "r"); FileChannel ch = raf.getChannel()) {
            MappedByteBuffer m = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
            m.order(ByteOrder.LITTLE_ENDIAN);
            if (m.getInt(0) != 0x464c457f) throw new Exception("libil2cpp.so isn't an ELF file");
            if (m.get(4) != 2) throw new Exception("32-bit libil2cpp.so isn't supported (Quest games are arm64)");
            long shoff = m.getLong(0x28);
            int shentsize = m.getShort(0x3A) & 0xffff, shnum = m.getShort(0x3C) & 0xffff, shstrndx = m.getShort(0x3E) & 0xffff;
            long shstrOff = shnum == 0 ? 0 : m.getLong((int) (shoff + (long) shstrndx * shentsize + 0x18));
            boolean dynsym = false;
            for (int i = 0; i < shnum; i++) {
                int h = (int) (shoff + (long) i * shentsize);
                String sname = cstr(m, shstrOff + (m.getInt(h) & 0xffffffffL));
                if (!sname.equals(".dynsym") && !sname.equals(".symtab")) continue;
                if (sname.equals(".dynsym")) dynsym = true;
                long off = m.getLong(h + 0x18), size = m.getLong(h + 0x20), ent = m.getLong(h + 0x38);
                int link = m.getInt(h + 0x28);
                long strOff = m.getLong((int) (shoff + (long) link * shentsize + 0x18));
                if (ent == 0) ent = 24;
                symbols(m, off, size, ent, strOff, out);
            }
            if (!dynsym) {      // section table stripped (Big Scary): find the symbols the way the linker does
                long dyn = segment(m, 2);                                  // PT_DYNAMIC
                Map<Long, Long> tags = new HashMap<>();
                for (long o = dyn; dyn >= 0 && m.getLong((int) o) != 0; o += 16) tags.putIfAbsent(m.getLong((int) o), m.getLong((int) o + 8));
                Long hash = tags.get(4L), str = tags.get(5L), sym = tags.get(6L);
                // shortcut: the symbol count comes from DT_HASH, add DT_GNU_HASH when a game has only that one
                if (hash != null && str != null && sym != null)
                    symbols(m, offset(m, sym), m.getInt((int) offset(m, hash) + 4) * 24L, 24, offset(m, str), out);
            }
        }
        return out;
    }

    private static void symbols(ByteBuffer m, long off, long size, long ent, long strOff, List<String[]> out) {
        for (long s = off; s + ent <= off + size; s += ent) {
            int bind = (m.get((int) s + 4) & 0xff) >> 4;
            long value = m.getLong((int) s + 8);
            long nameIdx = m.getInt((int) s) & 0xffffffffL;
            if ((bind == 1 || bind == 2) && value > 0 && nameIdx != 0) {
                String name = cstr(m, strOff + nameIdx);
                if (!name.isEmpty()) out.add(new String[]{name, Long.toString(value)});
            }
        }
    }

    /** file offset of the first segment of this type, -1 = none */
    private static long segment(ByteBuffer m, int type) {
        for (int i = 0, p = (int) m.getLong(0x20); i < (m.getShort(0x38) & 0xffff); i++, p += 56)
            if (m.getInt(p) == type) return m.getLong(p + 8);
        return -1;
    }

    /** address -> file offset */
    private static long offset(ByteBuffer m, long addr) throws Exception {
        for (int i = 0, p = (int) m.getLong(0x20); i < (m.getShort(0x38) & 0xffff); i++, p += 56) {
            long va = m.getLong(p + 16);
            if (m.getInt(p) == 1 && addr >= va && addr < va + m.getLong(p + 32)) return addr - va + m.getLong(p + 8);
        }
        throw new Exception("address 0x" + Long.toHexString(addr) + " isn't in the file");
    }

    /**
     * name -> address of the il2cpp API when a library kept il2cpp_init but stripped the other names. The same Unity version
     * compiles the API to the same layout (il2cpp_layouts.txt, from a game that kept the names). A layout only counts when every
     * name that is left and every function start + size (unwind table) agree. null = none fits.
     * keep in sync with map_by_layout in makebridge.py
     */
    static Map<String, Long> layoutMap(File so, List<String[]> exports, String layouts) throws Exception {
        Map<String, Long> byName = new HashMap<>();
        for (String[] e : exports) byName.put(e[0], Long.parseLong(e[1]));
        Long base = byName.get("il2cpp_init");
        if (base == null) return null;
        try (RandomAccessFile raf = new RandomAccessFile(so, "r"); FileChannel ch = raf.getChannel()) {
            MappedByteBuffer m = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
            m.order(ByteOrder.LITTLE_ENDIAN);
            int hdr = (int) segment(m, 0x6474e550);                        // PT_GNU_EH_FRAME: sorted (function, unwind entry) pairs
            if (hdr < 0 || m.getInt(hdr) != 0x3b031b01) return null;
            long va = 0;
            for (int i = 0, p = (int) m.getLong(0x20); i < (m.getShort(0x38) & 0xffff); i++, p += 56)
                if (m.getInt(p) == 0x6474e550) va = m.getLong(p + 16);
            Map<Long, Long> entry = new HashMap<>();
            for (int i = 0, n = m.getInt(hdr + 8), p = hdr + 12; i < n; i++, p += 8) {
                long fn = va + m.getInt(p);
                if (fn >= base && fn < base + 0x10000) entry.put(fn, va + m.getInt(p + 4));
            }
            for (String block : layouts.split("(?m)^#")) {
                Map<String, Long> map = new LinkedHashMap<>();
                boolean fits = true;
                for (String line : block.split("\n")) {
                    if (!line.startsWith("il2cpp_")) continue;
                    String[] w = line.trim().split(" ");
                    long addr = base + Long.parseLong(w[1]);
                    Long left = byName.get(w[0]), fde = entry.get(addr);
                    if (left != null && left != addr || fde == null || m.getInt((int) offset(m, fde) + 12) != Integer.parseInt(w[2])) { fits = false; break; }
                    map.put(w[0], addr);
                }
                if (fits && !map.isEmpty()) return map;
            }
        }
        return null;
    }

    /**
     * name -> address when the API sits under random prefixes (OsEywB_string_new_len) outside the marker symbols symbolMap uses
     * (Fearing Gorilla, OG Cloudy). null = symbolMap's range has them, or too few names fit.
     * keep in sync with map_scrambled_exports in makebridge.py
     */
    static Map<String, Long> suffixMap(List<String[]> exports, String bridge) {
        java.util.Set<String> want = new java.util.TreeSet<>();
        Matcher q = Pattern.compile("\"(il2cpp_\\w+)\"").matcher(bridge);
        while (q.find()) want.add(q.group(1));
        want.add("il2cpp_runtime_invoke");             // UniversalMenu looks this one up itself
        Map<String, Long> byName = new HashMap<>();
        List<Object[]> hits = new ArrayList<>();       // {address, api name}
        for (String[] e : exports) {
            long addr = Long.parseLong(e[1]);
            byName.put(e[0], addr);
            String api = want.contains(e[0]) ? e[0] : null;
            for (int i = 1; api == null && i <= 8 && i < e[0].length(); i++)       // shortest prefix = longest ending
                if (e[0].charAt(i) == '_' && !e[0].startsWith("_Z") && want.contains("il2cpp" + e[0].substring(i))) api = "il2cpp" + e[0].substring(i);
            if (api != null) hits.add(new Object[]{addr, api});
        }
        hits.sort((a, b) -> Long.compare((Long) a[0], (Long) b[0]));
        int best = 0, end = 0;                         // the API is one tight run of addresses: take the longest
        for (int i = 0, from = 0; i < hits.size(); i++) {
            if (i > 0 && (Long) hits.get(i)[0] - (Long) hits.get(i - 1)[0] > 0x1000) from = i;
            if (i + 1 - from > end - best) { best = from; end = i + 1; }
        }
        long s = byName.getOrDefault(ExportNames.START, 0L), e = byName.getOrDefault(ExportNames.END, 0L);
        Map<String, Long> map = new LinkedHashMap<>();
        int between = 0;
        for (Object[] h : hits.subList(best, end)) {
            long addr = (Long) h[0];
            if (s < addr && addr < e) between++;
            map.putIfAbsent((String) h[1], addr);
        }
        for (String n : want) if (byName.containsKey(n)) map.put(n, byName.get(n));
        return between < 20 && map.size() >= want.size() * 0.8 ? map : null;
    }

    /** the bridge's own hook for functions it can't find by name (same block makebridge.py writes) */
    static String exportMap(Map<String, Long> map) {
        StringBuilder sb = new StringBuilder("\nIl2Cpp.$config.exports = {\n");
        for (Map.Entry<String, Long> e : map.entrySet())
            sb.append("    \"").append(e.getKey()).append("\": () => Il2Cpp.module.base.add(0x").append(Long.toHexString(e.getValue())).append("),\n");
        return sb.append("};\n").toString();
    }

    private static String cstr(ByteBuffer m, long at) {
        int p = (int) at, e = p;
        while (m.get(e) != 0) e++;
        byte[] b = new byte[e - p];
        for (int i = 0; i < b.length; i++) b[i] = m.get(p + i);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** filter_between + build_symbol_map */
    static Map<String, String> symbolMap(List<String[]> exports, Log log) throws Exception {
        Map<String, Long> byName = new HashMap<>();
        for (String[] e : exports) byName.put(e[0], Long.parseLong(e[1]));
        Long s = byName.get(ExportNames.START), e = byName.get(ExportNames.END);
        if (s == null) throw new Exception("start symbol not found: " + ExportNames.START);
        if (e == null) throw new Exception("end symbol not found: " + ExportNames.END);
        List<String[]> filtered = new ArrayList<>();
        for (String[] x : exports) {
            long a = Long.parseLong(x[1]);
            if (s < a && a < e) filtered.add(x);
        }
        filtered.sort((a, b) -> Long.compare(Long.parseLong(a[1]), Long.parseLong(b[1])));   // List.sort is stable, like python sorted
        log.log(filtered.size() + " exports between " + ExportNames.START + " and " + ExportNames.END);
        Map<String, String> map = new LinkedHashMap<>();
        int missing = 0;
        // functions newer Unity versions added mid-list (keep in sync with NEWER_API in makebridge.py)
        List<String> names = new ArrayList<>(java.util.Arrays.asList(ExportNames.NAMES));
        int extra = filtered.size() - names.size();
        if (extra == 1 || extra == 2) names.add(names.indexOf("il2cpp_gchandle_new"), "il2cpp_gc_is_heap_ptr");             // 6000.5
        if (extra == 2) names.add(names.indexOf("il2cpp_class_enum_basetype"), "il2cpp_assembly_get_object");   // 6000.6
        for (int i = 0; i < names.size(); i++) {
            if (i < filtered.size()) map.put(names.get(i), filtered.get(i)[0]);
            else missing++;
        }
        if (missing > 0) log.log("warning: no export for " + missing + " il2cpp api names");
        return map;
    }

    /** il2cpp-patch: r("il2cpp_x"  ->  r("<obfuscated>" */
    static String patch(String bridge, Map<String, String> map, Log log) {
        Matcher m = Pattern.compile("r\\(\"([^\"]+)\"").matcher(bridge);
        StringBuffer sb = new StringBuffer(bridge.length() + 4096);
        int replaced = 0;
        java.util.Set<String> missing = new java.util.HashSet<>();
        while (m.find()) {
            String to = map.get(m.group(1));
            if (to != null) { replaced++; m.appendReplacement(sb, Matcher.quoteReplacement("r(\"" + to + "\"")); }
            else { missing.add(m.group(1)); m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0))); }
        }
        m.appendTail(sb);
        log.log("patched " + replaced + " symbols, " + missing.size() + " left as is");
        return sb.toString();
    }
}
