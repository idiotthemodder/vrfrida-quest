package dev.vrfrida;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.locks.ReentrantLock;

/** runs shell commands as root through su (-mm = global mount namespace, so /sdcard/Android/data works) */
final class Root {
    static final class Result {
        final int code; final String out;
        Result(int code, String out) { this.code = code; this.out = out; }
        boolean ok() { return code == 0; }
    }

    // one long-lived "su -mm" reused by every call: starting su each time cost ~100ms (launch polls pidof every 500ms)
    static final ReentrantLock lock = new ReentrantLock();
    static Process shell;
    static BufferedReader shellOut;
    static OutputStream shellIn;
    static long seq;

    /** each script runs in its own sh (fed as a quoted heredoc), so exit / cd / variables never leak between calls */
    static Result sh(String script) {
        // busy (a long Tools-tab command, a mic job on another thread): a one-off su instead of waiting behind it
        if (!lock.tryLock()) return oneShot(script);
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (shell == null || !shell.isAlive()) open();
                    String id = "__vrfrida_" + (++seq) + "_" + System.nanoTime();
                    shellIn.write(("sh <<'" + id + "'\n" + script + "\n" + id + "\nr=$?; echo; echo " + id + " $r\n").getBytes(StandardCharsets.UTF_8));
                    shellIn.flush();
                    StringBuilder out = new StringBuilder();
                    String line;
                    while ((line = shellOut.readLine()) != null) {
                        if (line.startsWith(id)) {
                            int code;
                            try { code = Integer.parseInt(line.substring(id.length()).trim()); } catch (NumberFormatException e) { code = -1; }
                            return new Result(code, out.toString().trim());
                        }
                        out.append(line).append('\n');
                    }
                    close();   // su ended mid-script (killed / revoked): retry once on a fresh one
                } catch (Exception e) { close(); }
            }
            return oneShot(script);
        } finally { lock.unlock(); }
    }

    static void open() throws Exception {
        close();
        shell = new ProcessBuilder("su", "-mm").redirectErrorStream(true).start();
        shellIn = shell.getOutputStream();
        shellOut = new BufferedReader(new InputStreamReader(shell.getInputStream(), StandardCharsets.UTF_8));
    }

    static void close() {
        if (shell != null) shell.destroy();
        shell = null; shellIn = null; shellOut = null;
    }

    /** pipes the script into a fresh "su -mm" on stdin, so quoting inside it never fights with -c */
    static Result oneShot(String script) {
        try {
            Process p = new ProcessBuilder("su", "-mm").redirectErrorStream(true).start();
            try (OutputStream in = p.getOutputStream()) {
                in.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream out = p.getInputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = out.read(b)) > 0) buf.write(b, 0, n);
            }
            return new Result(p.waitFor(), buf.toString("UTF-8").trim());
        } catch (Exception e) {
            return new Result(-1, "su failed: " + e);
        }
    }

    /** single-quote a string for sh */
    static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** "pid in this file is alive" as a shell test; $p holds the pid afterwards */
    static String aliveTest(java.io.File pidFile) {
        return "p=$(cat " + q(pidFile.getPath()) + " 2>/dev/null); [ -n \"$p\" ] && kill -0 $p 2>/dev/null";
    }

    static boolean alive(java.io.File pidFile) { return sh(aliveTest(pidFile) + " && echo yes").out.trim().equals("yes"); }

    /**
     * lets frida-inject work with SELinux enforcing: it can't add its own rules on newer Horizon OS (reading the policy fails),
     * so ksud / magiskpolicy adds them. They're in kernel memory only, gone after a reboot. "" = fine, else what went wrong
     */
    static String allowFrida() {
        return sh(
            "d=$(id -Z | cut -d: -f3); [ -n \"$d\" ] || { echo \"no SELinux context for root\"; exit; }\n" +
            "for k in /data/adb/ksud /data/adb/ksu/bin/ksud; do [ -x $k ] && break; k=; done\n" +
            "if [ -n \"$k\" ]; then add() { $k sepolicy patch \"$1\"; }\n" +
            "elif command -v magiskpolicy >/dev/null; then add() { magiskpolicy --live \"$1\"; }\n" +
            "else echo \"no ksud or magiskpolicy\"; exit; fi\n" +
            "for r in 'domain tmpfs file { open read write getattr execute map }' 'domain domain process execmem'" +
            " \"domain $d unix_stream_socket { connectto read write getattr getopt }\" \"domain $d fd use\"; do\n" +
            "  o=$(add \"allow $r\" 2>&1) || echo \"$r: $o\"\n" +
            "done").out;
    }

    static boolean available() {
        Result r = sh("id -u");
        return r.ok() && r.out.trim().endsWith("0");
    }
}
