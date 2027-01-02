package dev.vrfrida;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FPS of one run. The Quest's VR runtime writes a VrApi line with FPS, heat and GPU load into the game's log every second.
 * One line of numbers per run is kept in logs/<pkg>-fps.txt, the last KEEP runs. No Android calls (test/run.sh).
 */
final class FpsStats {
    static final Pattern LINE = Pattern.compile("\\bFPS=(\\d+)/(\\d+),.*\\bTemp=([\\d.]+)C.*\\bGPU%=([\\d.]+)");
    static final int SKIP = 15, MIN = 30, KEEP = 8;   // seconds: the first ones are the loading screen, shorter runs say nothing

    final long start;
    final int[] secs = new int[256];      // how many seconds ran at each FPS
    int seen, n, target;
    double temp, gpu;
    FpsStats(long start) { this.start = start; }

    static boolean is(String line) { return line.contains("VrApi") && line.contains("FPS="); }

    /** true if the line counted */
    boolean add(String line) {
        Matcher m = LINE.matcher(line);
        if (!m.find()) return false;
        int fps = Math.min(255, Integer.parseInt(m.group(1)));
        if (fps <= 1) return false;       // paused, or the headset is off your head: the runtime repeats the last frame
        if (++seen <= SKIP) return false;
        secs[fps]++; n++;
        target = Math.max(target, Integer.parseInt(m.group(2)));
        temp = Math.max(temp, Double.parseDouble(m.group(3)));
        gpu += Double.parseDouble(m.group(4));
        return true;
    }

    double avg() { double s = 0; for (int i = 0; i < secs.length; i++) s += (double) i * secs[i]; return s / n; }
    /** the slowest 5% of the seconds are at this FPS or lower */
    int low() { int c = 0; for (int i = 0; i < secs.length; i++) if ((c += secs[i]) * 20 >= n) return i; return 0; }

    static File file(String pkg) { return new File(Paths.LOGS, pkg + "-fps.txt"); }

    /** start seconds avg low target temp gpu */
    String row() { return String.format(Locale.US, "%d %d %.1f %d %d %.0f %.0f", start, n, avg(), low(), target, temp, 100 * gpu / n); }

    static List<double[]> load(File f) {
        List<double[]> out = new ArrayList<>();
        if (f.isFile()) for (String l : Files.head(f, 50).split("\n")) try {
            String[] p = l.trim().split(" ");
            double[] r = new double[7];
            for (int i = 0; i < 7; i++) r[i] = Double.parseDouble(p[i]);
            out.add(r);
        } catch (RuntimeException ignored) {}   // half-written line
        return out;
    }

    /** called again and again during a run: the app can be killed any time, so there is no "run ended" to wait for */
    void save(File f) throws Exception {
        if (n < MIN) return;
        List<String> rows = new ArrayList<>();
        if (f.isFile()) for (String l : Files.head(f, 50).split("\n")) if (!l.isEmpty() && !l.startsWith(start + " ")) rows.add(l);
        rows.add(row());
        while (rows.size() > KEEP) rows.remove(0);
        Files.write(f, (String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** newest first, each with the change from the run before it */
    static String text(List<double[]> runs) {
        StringBuilder s = new StringBuilder();
        SimpleDateFormat d = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        for (int i = runs.size() - 1; i >= 0; i--) {
            double[] r = runs.get(i);
            s.append(d.format(new Date((long) r[0]))).append("   ").append(Math.max(1, Math.round(r[1] / 60))).append(" min   ")
                    .append(Math.round(r[2])).append(" FPS of ").append(Math.round(r[4]));
            long by = i > 0 ? Math.round(r[2]) - Math.round(runs.get(i - 1)[2]) : 0;
            if (by != 0) s.append(by > 0 ? " (+" : " (").append(by).append(')');
            s.append("   worst ").append(Math.round(r[3])).append("   ").append(Math.round(r[5])).append("°C   GPU ").append(Math.round(r[6])).append("%\n");
        }
        return s.toString().trim();
    }
}
