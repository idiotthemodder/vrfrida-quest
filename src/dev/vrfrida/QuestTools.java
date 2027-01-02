package dev.vrfrida;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** Tools tab: controllers, fan, network, protection, root modules and apps. Needs root. Scripts are plain static strings so they can be tested over adb */
final class QuestTools {
    static final String BOOT = "/data/adb/service.d/vrfrida-";   // Magisk, KernelSU and APatch all run service.d

    /** runs `on` now and after every boot, until off() */
    static String keep(String id, String on) {
        String f = BOOT + id + ".sh";
        return on + "\nmkdir -p /data/adb/service.d && printf '%s\\n' " + Root.q("#!/system/bin/sh\nwhile [ \"$(getprop sys.boot_completed)\" != 1 ]; do sleep 2; done\n" + on) + " > " + f + " && chmod 755 " + f + "\n";
    }
    /** root loaded by hand after boot never ran those scripts: the app does it when it opens. Skips a block that is already up, rebuilding it would open a gap */
    static final String RESUME = "for f in " + BOOT + "*.sh; do [ -e $f ] || continue; i=${f##*vrfrida-}; i=${i%.sh}; iptables -w -C OUTPUT -j vrf_$i 2>/dev/null && continue; sh $f > /dev/null 2>&1 && echo \"$i is on again\" || echo \"couldn't turn $i back on\"; done";
    static String off(String id, String undo) { return "rm -f " + BOOT + id + ".sh\n" + undo; }

    // everything outside the home network is refused; adb and PC streaming keep working
    static final String NET_ON = "for t in iptables ip6tables; do $t -w -N vrf_net 2>/dev/null; $t -w -F vrf_net; $t -w -A vrf_net -o lo -j RETURN; done\n"
            + "for n in 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 224.0.0.0/4 255.255.255.255; do iptables -w -A vrf_net -d $n -j RETURN; done\n"
            + "for n in fe80::/10 fc00::/7 ff00::/8; do ip6tables -w -A vrf_net -d $n -j RETURN; done\n"
            + "for t in iptables ip6tables; do $t -w -A vrf_net -j REJECT; $t -w -C OUTPUT -j vrf_net 2>/dev/null || $t -w -I OUTPUT -j vrf_net || exit 1; done";
    static final String NET_OFF = "for t in iptables ip6tables; do while $t -w -D OUTPUT -j vrf_net 2>/dev/null; do :; done; $t -w -F vrf_net 2>/dev/null; $t -w -X vrf_net 2>/dev/null; done\n! iptables -w -C OUTPUT -j vrf_net 2>/dev/null";

    // firewall only, by name in DNS lookups and in the TLS hello: a hosts file would need a mount over /system, which protections can see
    static final String META_OFF = "for t in iptables ip6tables; do while $t -w -D OUTPUT -j vrf_meta 2>/dev/null; do :; done; $t -w -F vrf_meta 2>/dev/null; $t -w -X vrf_meta 2>/dev/null; done\n! iptables -w -C OUTPUT -j vrf_meta 2>/dev/null";
    static final String META_ON = "for t in iptables ip6tables; do $t -w -N vrf_meta 2>/dev/null; $t -w -F vrf_meta\n"
            + "for d in '6 oculus 3 com' '9 oculuscdn 3 com' '4 meta 3 com' '8 facebook 3 com' '8 facebook 3 net' '5 fbcdn 3 net' '5 fbsbx 3 com'; do set -- $d\n"
            + "for p in udp tcp; do $t -w -A vrf_meta -p $p --dport 53 -m string --algo bm --icase --hex-string \"|0$1|$2|0$3|$4|00|\" -j REJECT || exit 1; done\n"
            + "$t -w -A vrf_meta -p tcp --dport 443 -m string --algo bm --string \"$2.$4\" -j REJECT || exit 1; done\n"
            // encrypted lookups would hide the names; Android falls back to normal ones unless a private DNS server was set by hand
            + "[ \"$(settings get global private_dns_mode)\" = hostname ] || $t -w -A vrf_meta -p tcp --dport 853 -j REJECT\n"
            + "$t -w -C OUTPUT -j vrf_meta 2>/dev/null || $t -w -I OUTPUT -j vrf_meta || exit 1; done";

    // with the service stopped, Meta's apps queue their events in memory forever (2.5 GB after 12 h) unless this property tells them to drop them
    static final String TELE_DROP = "setprop persist.telemetry.drop_all_client_events ";
    static final String TELE = "for s in telemetry crashtelemetry wifitelemetry crashuploader oculus-hardware-telemetry-1-0; do [ -n \"$(getprop init.svc.$s)\" ] && ";
    static final String TELE_ON = TELE_DROP + "true\n" + TELE + "stop $s; done\npm disable-user --user 0 com.oculus.bugreportuploader 2>&1", TELE_OFF = TELE_DROP + "false\n" + TELE + "start $s; done\npm enable com.oculus.bugreportuploader 2>&1";

    // pwm, not the thermal cooling device: the kernel resets that one within a second
    static final String FAN = "c=; for h in /sys/class/hwmon/hwmon*; do [ \"$(cat $h/name)\" = pwmfan ] && [ -w $h/pwm ] && c=$h/pwm; done\n";
    static java.io.File fanPid() { return new java.io.File(Paths.RUN, "fan.pid"); }
    /** keeps the fan at `pct` % or faster. Only ever speeds it up: the system still decides when it needs more */
    static String fan(int pct) {
        String stop = Core.stopSh(fanPid(), true) + "\n";
        if (pct == 0) return stop + "echo the system controls the fan again";
        String loop = FAN + "echo $$ > " + Root.q(fanPid().getPath()) + "\nw=" + pct * 255 / 100 + "\nwhile true; do [ $(cat $c) -lt $w ] && echo $w > $c; sleep 1; : fan=" + pct + "; done";
        return stop + "sleep 1\nsetsid sh -c " + Root.q(loop) + " < /dev/null > /dev/null 2>&1 &\necho \"fan stays at " + pct + "% or faster until you pick Auto or reboot\"";
    }

    /** what a bad flash would brick. The kernel refuses writes until it's switched back or the headset reboots */
    static String readOnly(boolean on) {
        return "n=0; for p in abl aop boot devcfg dtbo hyp imagefv init_boot keymaster recovery tz uefi vbmeta vbmeta_system vendor_boot xbl xbl_config; do for s in _a _b; do\n"
                + "f=/dev/block/by-name/$p$s; [ -e $f ] || continue; blockdev --set" + (on ? "ro" : "rw") + " $f && n=$((n + 1)); done; done\necho \"$n partitions " + (on ? "locked" : "unlocked") + "\"; [ $n -gt 0 ]";
    }

    static void askModule(MainActivity a, String zip) {
        a.confirm("Install " + zip.substring(zip.lastIndexOf('/') + 1) + "?", "Modules run as root at every boot. A bad one can stop the headset from starting, so only install ones you trust.", "Install",
                () -> { a.goTab(MainActivity.TAB_TOOLS); a.tool("install module", installModule(zip)); });
    }
    static String installModule(String zip) {
        return "f=" + Root.q(zip) + "\nif [ -x /data/adb/ksud ]; then /data/adb/ksud module install \"$f\"; elif [ -x /data/adb/apd ]; then /data/adb/apd module install \"$f\"; else magisk --install-module \"$f\"; fi 2>&1";
    }
    static String installApk(String apk) {
        return "t=/data/local/tmp/vrf_inst.apk; cp " + Root.q(apk) + " $t && chmod 644 $t || exit 1\npm install -r $t 2>&1; r=$?; rm -f $t; exit $r";
    }

    /** x.<name>=<state> lines for loadTools */
    static String state() {
        return "iptables -w -C OUTPUT -j vrf_net 2>/dev/null && echo x.net=1\niptables -w -C OUTPUT -j vrf_meta 2>/dev/null && echo x.meta=1\n[ -e " + BOOT + "tele.sh ] && echo x.tele=1\n"
                + FAN + "[ -n \"$c\" ] && { " + Root.aliveTest(fanPid()) + " && echo \"x.fan=$(tr '\\0' ' ' < /proc/$p/cmdline | grep -o ': fan=[0-9]*' | cut -d= -f2)\" || echo x.fan=0; }\n"
                + "for b in /dev/block/by-name/boot_a /dev/block/by-name/boot; do [ -e $b ] && echo \"x.ro=$(blockdev --getro $b)\"; done\n"
                + "svc usb getFunctions 2>&1 | grep -q mtp && echo x.mtp=1\ncommand -v rstest > /dev/null && echo x.pair=1\n"
                + "l() { ls /sdcard/Download/*.$1 " + Root.q(Paths.ROOT.getPath()) + "/*.$1 2>/dev/null | tr '\\n' '|'; }\nfor e in zip apk; do echo \"x.$e=$(l $e)\"; done\n"
                + "for m in /data/adb/modules/*/module.prop; do [ -r $m ] || continue; d=${m%/module.prop}; s=on; [ -e $d/disable ] && s=off; [ -e $d/remove ] && s=remove\n"
                + "echo \"mod.${d##*/}=$s|$(sed -n 's/^name=//p' $m | head -1) $(sed -n 's/^version=//p' $m | head -1)\"; done\n";
    }

    // ---- the tab ----
    final MainActivity a;
    static String zip = "", apk = "", app = "";   // what the pickers are on
    QuestTools(MainActivity a) { this.a = a; }

    boolean is(String k) { return "1".equals(a.props.get("x." + k)); }
    void note(LinearLayout d, String s) {
        TextView t = a.text(s, 13, a.m3("onSurfaceVariant"));
        t.setPadding(a.dp(4), 0, 0, a.dp(4));
        d.addView(t);
    }
    void toggle(LinearLayout d, String label, boolean on, String warn, String onSh, String offSh) {
        d.addView(a.row(label, a.combo(new String[]{"Off", "On"}, on ? 1 : 0, i -> {
            if (i == 0) a.tool(label + " off", offSh);
            else a.confirm(label + "?", warn, "Turn on", () -> a.tool(label + " on", onSh));
        })));
    }
    void add(LinearLayout to, String label, Runnable r) { to.addView(a.button(label, false, v -> r.run(), false), a.lpm(0, -2, 1, 3)); }
    interface Pick { void set(String s); }
    /** a dropdown of the files `ext` found in Download and /sdcard/vrfrida; false if there are none */
    boolean files(LinearLayout d, String label, String ext, String cur, Pick p) {
        String all = a.props.getOrDefault("x." + ext, "");
        if (all.isEmpty()) { note(d, label + ": put a ." + ext + " in Download, then press Refresh info."); return false; }
        String[] f = all.split("\\|"), n = new String[f.length];
        int at = 0;
        for (int i = 0; i < f.length; i++) { n[i] = f[i].substring(f[i].lastIndexOf('/') + 1); if (f[i].equals(cur)) at = i; }
        p.set(f[at]);
        d.addView(a.row(label, a.combo(n, at, i -> { p.set(f[i]); a.refreshTab(MainActivity.TAB_TOOLS); })));
        return true;
    }

    void build(LinearLayout d) {
        if (is("pair")) {
            d.addView(a.section("Controllers"));
            note(d, "To pair, press the button here, then hold Meta + B (right) or Menu + Y (left) until the light blinks fast.");
            for (String[] c : new String[][]{{"Left", "left"}, {"Right", "right"}}) {
                LinearLayout h = a.hbox();
                add(h, "Pair", () -> a.tool("pair " + c[1] + " controller", "timeout 40 rstest scanAndPair " + c[1] + " 30000 2>&1", false));
                add(h, "Unpair", () -> a.confirm("Unpair the " + c[1] + " controller?", "It stops working until you pair it again. Keep the other one or hand tracking around.", "Unpair", () -> a.tool("unpair " + c[1] + " controller", "rstest unpair " + c[1] + " 2>&1", false)));
                d.addView(a.row(c[0], h));
            }
            d.addView(a.row("Not responding", a.button("Reconnect both", false, v -> a.tool("reconnect controllers", "timeout 20 rstest verifyAllConnectable 15000 2>&1", false), false)));
        }

        d.addView(a.section("Network and privacy"));
        note(d, "These come back at boot if your root starts by itself. If you load root by hand, they come back when you open vrfrida, so nothing is blocked before that.");
        toggle(d, "Internet kill switch", is("net"), "Blocks everything outside your home network, so no online games, store or updates. Wi-Fi ADB and streaming from a PC at home still work.", keep("net", NET_ON), off("net", NET_OFF));
        toggle(d, "Block Meta servers", is("meta"), "Store, friends, account and online checks stop working, and many games won't start online. Connections already open can last a bit longer. The kill switch is the sure way.", keep("meta", META_ON), off("meta", META_OFF));
        toggle(d, "Stop telemetry", is("tele"), "Stops the Quest's usage and crash report services.", keep("tele", TELE_ON), off("tele", TELE_OFF));
        d.addView(a.row("USB file transfer", a.combo(new String[]{"Ask", "Always allow"}, is("mtp") ? 1 : 0, i -> a.tool("usb file transfer", "svc usb setScreenUnlockedFunctions " + (i == 1 ? "mtp" : "") + " 2>&1"))));

        d.addView(a.section("System"));
        String f = a.props.get("x.fan");
        if (f != null) {
            int[] p = {0, 50, 75, 100};
            d.addView(a.row("Fan speed", a.combo(new String[]{"Auto", "At least 50%", "At least 75%", "Max"}, Math.max(0, java.util.Arrays.asList("0", "50", "75", "100").indexOf(f)), i -> a.tool("fan", fan(p[i])))));
        }
        if (a.props.containsKey("x.ro")) toggle(d, "Lock boot partitions", is("ro"), "Stops anything, root apps too, from writing to the partitions that can brick the headset. Turn it off before you update root or the system. Resets on reboot.", readOnly(true), readOnly(false));
        d.addView(a.row("Dogfood hub", a.button("Open", false, v -> a.tool("dogfood hub", "o=$(am start -n com.oculus.vrshell/com.oculus.panelapp.dogfood.DogfoodMainActivity 2>&1); echo \"$o\"; case \"$o\" in *Error*|*Exception*) exit 1;; esac", false), false)));

        d.addView(a.section("Root modules"));
        note(d, "Changes apply the next time root loads its modules, usually a reboot.");
        for (java.util.Map.Entry<String, String> e : new TreeMap<>(a.props).entrySet()) {
            if (!e.getKey().startsWith("mod.")) continue;
            String id = e.getKey().substring(4), dir = Root.q("/data/adb/modules/" + id);
            String[] v = e.getValue().split("\\|", 2);
            int at = v[0].equals("on") ? 0 : v[0].equals("off") ? 1 : 2;
            d.addView(a.row(v[1], a.combo(new String[]{"On", "Off", "Remove"}, at, i -> a.tool(id, "cd " + dir + " && rm -f disable remove" + (i == 1 ? " && touch disable" : i == 2 ? " && touch remove" : "") + " && echo applies next time modules load"))));
        }
        if (files(d, "Install module", "zip", zip, s -> zip = s))
            d.addView(a.button("Install this module", false, v -> askModule(a, zip), false));

        d.addView(a.section("Apps"));
        if (files(d, "Install APK", "apk", apk, s -> apk = s)) d.addView(a.button("Install this APK", false, v -> a.tool("install apk", installApk(apk)), false));
        PackageManager pm = a.getPackageManager();
        List<ApplicationInfo> l = new ArrayList<>();
        for (ApplicationInfo x : pm.getInstalledApplications(0)) if ((x.flags & ApplicationInfo.FLAG_SYSTEM) == 0 && !x.packageName.equals(a.getPackageName())) l.add(x);
        if (l.isEmpty()) return;
        java.util.Map<String, String> names = new java.util.HashMap<>();
        for (ApplicationInfo x : l) names.put(x.packageName, x.loadLabel(pm).toString());
        l.sort((x, y) -> names.get(x.packageName).compareToIgnoreCase(names.get(y.packageName)));
        String[] n = new String[l.size()];
        int at = 0;
        for (int i = 0; i < n.length; i++) { n[i] = names.get(l.get(i).packageName) + (l.get(i).enabled ? "" : " (disabled)"); if (l.get(i).packageName.equals(app)) at = i; }
        ApplicationInfo cur = l.get(at);
        String pkg = cur.packageName;
        d.addView(a.row("App", a.combo(n, at, i -> { app = l.get(i).packageName; a.refreshTab(MainActivity.TAB_TOOLS); })));
        note(d, pkg);
        LinearLayout h = a.hbox();
        add(h, "Open", () -> a.openPkg(pkg));
        add(h, cur.enabled ? "Disable" : "Enable", () -> a.tool((cur.enabled ? "disable " : "enable ") + pkg, "pm " + (cur.enabled ? "disable-user --user 0 " : "enable ") + pkg + " 2>&1"));
        h.addView(a.dangerButton("Uninstall", v -> a.confirm("Uninstall " + names.get(pkg) + "?", "Deletes the app and its saves.", "Uninstall", () -> a.tool("uninstall " + pkg, "pm uninstall " + pkg + " 2>&1"))), a.lpm(0, -2, 1, 3));
        d.addView(h);
    }
}
