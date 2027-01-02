package dev.vrfrida;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** the app, drawn to look like UniversalMenu (same themes, backgrounds and widgets) */
public class MainActivity extends Activity {
    // pages (what `tab` holds); the nav shows GROUPS, a group with several pages gets sub tabs in the title bar
    static final String[] TABS = {"Library", "Plugins", "Store", "In-game menu", "App log", "Device info", "Logcat", "Sounds", "Tools", "This app", "Updates", "Voice changer", "Feedback", "Audio", "Sound packs"};
    static final int TAB_TOOLS = 8, TAB_CUSTOMIZE = 9, TAB_UPDATES = 10, TAB_VOICE = 11, TAB_FEEDBACK = 12, TAB_AUDIO = 13, TAB_PACKS = 14;
    static final String[] GROUPS = {"Games", "Store", "Look", "Logs", "Soundboard", "Tools", "Updates"};
    static final String[] GROUP_ICONS = {"games", "store", "palette", "article", "mic", "terminal", "sync"};
    static final int[][] GROUP_PAGES = {{0, 1}, {2}, {3, TAB_CUSTOMIZE}, {4, 6}, {7, TAB_PACKS, TAB_VOICE, TAB_FEEDBACK, TAB_AUDIO}, {TAB_TOOLS, 5}, {TAB_UPDATES}};
    final int[] groupLast = {0, 2, 3, 4, 7, TAB_TOOLS, TAB_UPDATES};   // the page each group opens on (the last one used)

    static int group(int page) {
        for (int g = 0; g < GROUP_PAGES.length; g++) for (int pg : GROUP_PAGES[g]) if (pg == page) return g;
        return 0;
    }

    static final class Game {
        ApplicationInfo ai; String label; Bitmap icon; String fp = ""; String bridge = "?"; boolean running, injected, fav, patched, outdated; long patchVer;
    }

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService bg = Executors.newSingleThreadExecutor();   // launch / inject / bridge jobs (one at a time)
    final ExecutorService io = Executors.newSingleThreadExecutor();   // quick reads: status, settings.json (never stuck behind a job)
    final List<Game> games = new ArrayList<>();
    final StringBuilder appLog = new StringBuilder();
    final List<View> actions = new ArrayList<>();
    Core core;
    NoRoot noRoot;
    Updater updater;
    Updater.Release update;               // newer release found by the last check, null = none
    Store store;
    volatile int storeWaiting;            // community plugin updates waiting for review
    volatile boolean storeLoading;
    int storeFilter = 0;                  // 0 = selected game, 1 = all games
    MenuLook look;
    MenuCfg appLook, gameCfg, globalCfg;  // appLook: app-only prefs (colors source, animation). globalCfg: the synced look
    String gameCfgFor = "", gameCfgState = "";
    dev.vrfrida.Settings cfg;
    Game sel;
    boolean busy, rootOk;
    int tab = 0, lookScope = 0;           // lookScope 0 = all games (synced), 1 = the selected game only
    String status = "starting...", uxpKey = "", search = "";
    final int[] scrollY = new int[TABS.length];
    ScrollView tabScroll;
    LinearLayout gameList;
    TextView statusView, logView, miniLog;
    Map<String, float[]> C;               // colors the widgets were built with

    final Runnable poll = new Runnable() {
        @Override public void run() { if (focused) refreshLogs(); snapIfAsked(); ui.postDelayed(this, 1000); }
    };
    // Quest keeps 2D panels resumed when you look away: skip the log refresh while the window doesn't have focus
    boolean focused = true, logBusy;
    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        focused = has;
        if (has) refreshLogs();
    }
    final Runnable saveGame = () -> flushSave();

    /** dev: `adb shell touch /sdcard/vrfrida/.snap` -> the app draws ONLY its own window into /sdcard/vrfrida/snap.png
     *  (a headset screenshot would include the passthrough camera; this can't) */
    void snapIfAsked() {
        File trig = new File(Paths.ROOT, ".snap");
        if (!trig.exists()) return;
        String want = "";
        try { want = new String(Files.read(trig), "UTF-8").trim(); } catch (Exception ignored) {}
        trig.delete();
        if (want.matches("[0-9]") && Integer.parseInt(want) != tab) { goTab(Integer.parseInt(want)); ui.postDelayed(() -> { try { Files.write(trig, new byte[0]); } catch (Exception ignored) {} }, 1500); return; }
        try {
            View v = getWindow().getDecorView();
            Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
            v.draw(new Canvas(b));
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new File(Paths.ROOT, "snap.png"))) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
        } catch (Throwable e) {
            log("snap failed: " + e);
            try { Files.write(new File(Paths.ROOT, "snap.err"), android.util.Log.getStackTraceString(e).getBytes("UTF-8")); } catch (Exception ignored) {}
        }
    }

    // ================================================================ lifecycle
    @Override protected void onCreate(Bundle b) {
        AppStyle.assets = getAssets();
        super.onCreate(b);
        core = new Core(this, this::log);
        sysMic = new SysMic(this, core);
        Core.loadMicGames(this);
        Sounds.maxSec = dev.vrfrida.Settings.prefs(this).getInt("soundMaxSec", 0);
        updater = new Updater(this, this::log);
        store = new Store(this, this::log);
        packs = new SoundPacks(store);
        noRoot = new NoRoot(this, this::log, () -> { setBusy(false); bg.execute(() -> { scanGames(); if (rootOk) core.syncLibWatcher(); }); });
        look = new MenuLook(this);
        appLook = MenuCfg.parse(look, dev.vrfrida.Settings.prefs(this).getString("applook", "{}"));
        globalCfg = MenuCfg.parse(look, dev.vrfrida.Settings.globalLook(this));
        st = new AppStyle(appLook.root);
        // people who already used vrfrida don't get the first launch setup
        SharedPreferences sp0 = dev.vrfrida.Settings.prefs(this);
        if (!sp0.contains("setupDone")) sp0.edit().putBoolean("setupDone", sp0.getBoolean("m3xIntro", false)).apply();
        boolean firstRun = !sp0.getBoolean("setupDone", false);
        String introBg = null, introPack = null;
        if (!dev.vrfrida.Settings.prefs(this).getBoolean("m3xIntro", false)) {
            introBg = st.bg(); introPack = st.sfxPack();
            st.put("appBg", "material"); st.put("sfxPack", "material");
            dev.vrfrida.Settings.prefs(this).edit().putBoolean("m3xIntro", true).apply();
            appLookChanged(false);
        }
        sfx = new UiSfx(this);
        android.content.res.Configuration c0 = getResources().getConfiguration();
        builtDpi = c0.densityDpi;
        AppStyle.fit = AppStyle.fitFor(c0.screenWidthDp, c0.screenHeightDp);
        uxpKey = uxpSignature();
        buildHost();
        rebuild();
        if (b == null && getIntent() != null) openFile(getIntent());
        if (firstRun) { configureSfx(true); showSetup(false); return; }   // setup runs startup() itself
        if (b == null && !st.boot().equals("off")) showBoot(true);
        else configureSfx(false);
        bg.execute(() -> { try { startup(); } finally { ui.post(this::bootReady); } });
        if (introBg != null && !(introBg.equals("material") && introPack.equals("material"))) {
            final String ob = introBg, op = introPack;
            ui.postDelayed(() -> snack("New: Material shapes background + Material sounds", "Undo", () -> {
                st.put("appBg", ob); st.put("sfxPack", op); styleChanged(true);
            }), 3500);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (setup != null) setup.resumed();      // back from a permission page or root app
        if (System.currentTimeMillis() - menuPending().lastModified() < MENU_UNDO_S * 1000L) askKeepMenu();
        if (pendingAuto != null) ui.postDelayed(() -> { if (pendingAuto != null) pendingAuto.run(); }, 2500);
        String k = uxpSignature();
        if (!k.equals(uxpKey)) { uxpKey = k; rebuild(); }       // UXpatcher colors changed while we were away
        // a launch may have taken in-game look edits into the synced look (Core.pullLook): don't save over them with a stale copy
        String gl = dev.vrfrida.Settings.globalLook(this);
        if (globalCfg != null && !gl.equals(globalCfg.root.toString())) { globalCfg = MenuCfg.parse(look, gl); if (!menuColorSig().equals(colorSig)) rebuild(); }
        ui.post(poll);
        // throttled: a Magisk toast / notification pauses + resumes us, and refreshing calls su again (which toasts again)
        long now = System.currentTimeMillis();
        // throttled with the status refresh: su on every resume can loop with Magisk's toast
        if (rootOk && now - lastResumeRefresh > 15000) { lastResumeRefresh = now; io.execute(this::refreshStatus); syncQuestPointer(); }
    }
    long lastResumeRefresh = System.currentTimeMillis();
    String shownSig = "";

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacks(poll);
        flushSave();
    }

    String uxpSignature() { return MenuLook.uxp(this, "bg_color") + "|" + MenuLook.uxp(this, "accent_color") + "|" + MenuLook.uxp(this, "text_color"); }

    void startup() {
        log("checking root (accept the Magisk prompt if one shows up)");
        rootOk = Root.available();
        if (!rootOk) { try { Thread.sleep(1500); } catch (InterruptedException ignored) {} rootOk = Root.available(); }
        log(rootOk ? "root ok" : "root check failed");
        if (rootOk) {
            String err = Root.allowFrida();
            log(err.isEmpty() ? "SELinux rules for frida-inject added, enforcing is fine" : "couldn't add SELinux rules, injecting may need Permissive (Device tab): " + err);
        }
        if (rootOk) { String err = Updater.lastRootInstallError(); if (err != null) log("the last update didn't install: " + err); }
        // the mic hook outlives the app: pick it up again, or the voice changer / feedback it still runs can't be turned off
        if (rootOk) io.execute(() -> { if (sysMic.running() || hasBinds()) { micStart(); ui.post(this::rebuild); } });
        ui.post(this::syncBinds);
        autoCheckUpdate();   // after the root check: with root a found update installs by itself
        if (!rootOk) {
            log("no root: no-root mode. Pick a game and use Patch + install (puts Frida Gadget into the game, no root needed)");
            ui.post(this::rebuild);
        }
        if (!Files.allowed(this)) {
            if (rootOk) Files.allowWithRoot(this);
            if (!Files.allowed(this)) {
                log(rootOk ? "couldn't grant all-files access with root, opening the settings page for it" : "allow all-files access for vrfrida (for /sdcard/vrfrida), then open the app again");
                ui.post(() -> Files.ask(this));
                return;
            }
        }
        core.seedIfEmpty();
        autoStoreUpdate();
        String news = Stats.whatsNew(this);
        if (!news.isEmpty()) ui.post(() -> whatsNewDialog(news));
        core.writeSpoofScript();        // appsafety spoof script on disk, ready for a launch
        look.bitmaps.clear();          // pattern pngs exist now
        if (rootOk && !new File(core.injector()).isFile()) log("frida-inject is missing from the app (" + core.injector() + "), rebuild the apk");
        if (rootOk) core.syncLibWatcher();
        if (rootOk) { String r = Root.sh(QuestTools.RESUME).out; if (!r.isEmpty()) log(r); }
        if (rootOk) ui.post(this::syncQuestPointer);
        scanGames();
        new Thread(this::updateNotes).start();   // asks GitHub: a slow network must not hold up the start
        ui.post(() -> { started = true; Intent i = openIntent; openIntent = null; if (i != null) openFile(i); });
    }

    // ---------------------------------------------------------------- anonymous usage ping (opt-in)
    static final String[] HEARD = {"A friend", "Discord", "Facebook", "YouTube", "TikTok", "Reddit", "GitHub", "Web search", "Somewhere else"};

    /** background thread. After an update: what changed, once. The stats popups wait for it, so only one shows at a time */
    void updateNotes() {
        SharedPreferences p = dev.vrfrida.Settings.prefs(this);
        long have = updater.installedVersion();
        if (p.getLong("notesSeenV", 0) != have) {
            java.util.List<Updater.Release> all = null;
            boolean fresh = false;
            try {
                android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                fresh = pi.firstInstallTime == pi.lastUpdateTime;
            } catch (Exception ignored) {}
            if (!fresh) all = updater.history(Updater.repo(this), 15);
            if (fresh || all != null) p.edit().putLong("notesSeenV", have).apply();   // offline: next time
            if (all != null) for (Updater.Release r : all) if (r.version == have && !r.notes.isEmpty()) {
                ui.post(() -> {
                    M3Dialog d = newsDialog("What's new in vrfrida " + r.tag, notesText(r.notes)).positive("OK", null);
                    d.setOnDismissListener(x -> maybeTelemetry());
                    d.show();
                });
                return;
            }
        }
        maybeTelemetry();
    }

    /** asks for consent once. After that the switch on the Updates page decides: off = no ping and no popups */
    void maybeTelemetry() {
        SharedPreferences p = dev.vrfrida.Settings.prefs(this);
        if (!p.contains("usageStats")) { ui.post(this::askTelemetry); return; }
        if (!Telemetry.enabled(this)) return;
        pingStats();
        if (!p.contains("heardFrom")) ui.post(this::askHeard);
    }

    void pingStats() { io.execute(() -> Telemetry.ping(this, rootOk, updater.installedVersion(), BuildInfo.BETA)); }

    void askTelemetry() {
        new M3Dialog()
                .title("Count anonymous users?")
                .message("vrfrida can send one anonymous ping so the dev can see how many people use it, on which headsets and versions.\n\n"
                        + "It sends: a random id (not tied to you or your device), the vrfrida version, your headset model and Android version, whether you have root, how many games you've injected, and where you heard about vrfrida if you answer that. No account, no names, not which games. Once a day.\n\n"
                        + "You can turn it off any time on the Updates page.")
                .positive("Send", (d, w) -> setTelemetry(true))
                .negative("No thanks", (d, w) -> setTelemetry(false))
                .show();
    }

    void setTelemetry(boolean on) {
        dev.vrfrida.Settings.prefs(this).edit().putInt("usageStats", on ? 1 : 0).apply();
        if (on) maybeTelemetry();
    }

    /** only with stats on, and only once, whatever they press */
    void askHeard() {
        dev.vrfrida.Settings.prefs(this).edit().putString("heardFrom", "").apply();
        String title = "Where did you hear about vrfrida?";
        new M3Dialog().title(title)
                .message("Want to say? Your answer goes into the anonymous stats you have turned on.")
                .positive("Sure", (d, w) -> {
                    LinearLayout list = vbox();
                    M3Dialog pick = new M3Dialog().title(title).view(list).negative("Never mind", null);
                    for (String h : HEARD) list.addView(button(h, false, v -> {
                        pick.dismiss();
                        dev.vrfrida.Settings.prefs(this).edit().putString("heardFrom", h).putLong("usageLast", 0).apply();   // 0: send it now, not tomorrow
                        pingStats();
                        snack("Thanks!", null, null);
                    }, false), lpm(-1, -2, 0, 3));
                    pick.show();
                })
                .negative("No thanks", null)
                .neutral("Turn stats off", (d, w) -> setTelemetry(false))
                .show();
    }

    // ---------------------------------------------------------------- open with vrfrida
    boolean started;          // startup() finished: root is known and the games are listed
    Intent openIntent;        // came in before that

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); openFile(i); }

    /** a file opened or shared from another app. Any app can send one, so nothing happens before a yes */
    void openFile(Intent i) {
        boolean send = Intent.ACTION_SEND.equals(i.getAction());
        if (!send && !Intent.ACTION_VIEW.equals(i.getAction()) || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        Uri u = send ? i.getParcelableExtra(Intent.EXTRA_STREAM) : i.getData();
        if (u == null || !"content".equals(u.getScheme())) return;     // a file:// path could point into vrfrida's own data
        if (!started) { openIntent = i; return; }
        io.execute(() -> {
            String n = displayName(u);
            if (n == null) n = u.getLastPathSegment() == null ? "" : u.getLastPathSegment();
            String name = n.replaceAll("[^\\p{L}\\p{N}._ ()-]+", "_").replaceFirst("^[.\\- ]+", ""), low = name.toLowerCase(Locale.US);
            try {
                if (low.endsWith(".js")) openPlugin(u, name);
                else if (low.endsWith(".apk")) openApk(copyIn(u, name));
                else if (low.endsWith(".zip")) openModule(copyIn(u, name));
                else if (Sounds.isAudio(name)) ui.post(() -> confirm("Add this sound?", name + " goes into the soundboard of every game.", "Add", () -> io.execute(() -> {
                    try { log("added sound " + core.importSound(u, name).getName()); pushSoundsNow(); snack("Added " + name, null, null); }
                    catch (Exception e) { openFailed(name, e.getMessage()); }
                    ui.post(this::rebuild);
                })));
                else throw new Exception("vrfrida opens plugins (.js), sounds, .apk and module .zip files");
            } catch (Exception e) { openFailed(name, e.getMessage()); }
        });
    }

    void openFailed(String name, String why) { log("couldn't open " + name + ": " + why); snack("Couldn't open " + name + ": " + why, "View log", () -> goTab(4)); }

    /** root can't read another app's content:// file, so it's copied first. Only the last one is kept */
    File copyIn(Uri u, String name) throws Exception {
        File dir = getExternalFilesDir("open"), f = new File(dir, name);
        Core.deleteTree(dir);
        dir.mkdirs();
        try (java.io.InputStream in = getContentResolver().openInputStream(u); java.io.OutputStream out = new java.io.FileOutputStream(f)) {
            if (in == null) throw new Exception("couldn't read the file");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        } catch (Exception e) { f.delete(); throw e; }
        return f;
    }

    void openPlugin(Uri u, String name) throws Exception {
        java.io.ByteArrayOutputStream code = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) throw new Exception("couldn't read the file");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) { code.write(b, 0, n); if (code.size() > Store.MAX_FILE) throw new Exception("over " + (Store.MAX_FILE >> 20) + " MB, too big for a plugin"); }
        }
        Store.Plugin p = Store.fromFile(name, code.toByteArray());
        Map<String, byte[]> files = new java.util.LinkedHashMap<>();
        files.put(p.files.get(0).name, code.toByteArray());
        String text = Store.jsText(files), old = store.installedText(p.id);
        if (text.equals(old)) { snack(name + " is already installed", null, null); return; }
        ui.post(() -> { goTab(2); untrustedDialog(p, files, text, old); });
    }

    void openApk(File f) throws Exception {
        android.content.pm.PackageManager pm = getPackageManager();
        android.content.pm.PackageInfo pi = pm.getPackageArchiveInfo(f.getPath(), 0);
        if (pi == null) throw new Exception("it isn't a working apk");
        pi.applicationInfo.sourceDir = pi.applicationInfo.publicSourceDir = f.getPath();   // or the label can't be read
        String have = installedVer(pi.packageName), label = pi.applicationInfo.loadLabel(pm).toString();
        ui.post(() -> confirm("Install " + label + "?", pi.packageName + "\n" + (have == null ? "version " + pi.versionName : "you have " + have + ", this is " + pi.versionName)
                + "\n\nOnly install apps from people you trust.", "Install", () -> {
            if (rootOk) { goTab(TAB_TOOLS); tool("install " + label, QuestTools.installApk(f.getPath())); }
            else if (!noRoot.canInstall()) { log("allow \"Install unknown apps\" for vrfrida, then open the apk again"); noRoot.openInstallPermission(); }
            else { goTab(4); bg.execute(() -> noRoot.commit(pi.packageName, List.of(f))); }
        }));
    }

    void openModule(File f) throws Exception {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) { if (z.getEntry("module.prop") == null) throw new Exception("it isn't a root module (no module.prop in it)"); }
        if (!rootOk) throw new Exception("installing a module needs root");
        ui.post(() -> QuestTools.askModule(this, f.getPath()));
    }

    /**
     * finds Unity il2cpp games. Whether an apk has libil2cpp.so (and its fingerprint) is cached per apk path + update time,
     * so only new / updated apps get their zip opened (it used to open every installed app's apk on every refresh)
     */
    void scanGames() {
        setStatus("looking for Unity il2cpp games...");
        PackageManager pm = getPackageManager();
        SharedPreferences sp = dev.vrfrida.Settings.prefs(this);
        SharedPreferences.Editor ed = sp.edit();
        Set<String> favs = dev.vrfrida.Settings.favorites(this);
        List<Game> found = new ArrayList<>();
        long appVer = NoRoot.appVersion(this);
        int px = dp(44);
        for (PackageInfo pi : pm.getInstalledPackages(0)) {
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null || (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 || ai.packageName.equals(getPackageName())) continue;
            if (Core.SYSTEM.matcher(ai.packageName).find()) continue;
            String want = ai.sourceDir + "|" + pi.lastUpdateTime + "|";
            String c = sp.getString("scan2:" + ai.packageName, null), fp;
            long patchVer;
            // cache: <apk>|<updated>|<bridge fingerprint>#pv<vrfrida version that patched it, 0 = not patched, -1 = older than v10>
            int at = c != null && c.startsWith(want) ? c.indexOf("#pv", want.length()) : -1;
            if (at >= 0) { fp = c.substring(want.length(), at); patchVer = Long.parseLong(c.substring(at + 3)); }
            else {
                Bridge.Lib lib = Bridge.findLib(ai);
                fp = lib == null ? "-" : lib.fingerprint();
                patchVer = lib == null ? 0 : NoRoot.patchVersion(ai);
                ed.putString("scan2:" + ai.packageName, want + fp + "#pv" + patchVer);
            }
            boolean patched = patchVer != 0;
            if (fp.equals("-") || pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
            Game g = new Game();
            g.ai = ai;
            g.fp = fp;
            g.patched = patched;
            g.outdated = patched && patchVer < appVer;
            g.patchVer = patchVer;
            g.label = String.valueOf(pm.getApplicationLabel(ai));
            g.icon = cachedIcon(pm, ai, px);
            g.fav = favs.contains(ai.packageName);
            found.add(g);
        }
        ed.apply();
        sortGames(found);
        ui.post(() -> {
            scanDone = true;
            String keep = sel != null ? sel.ai.packageName : null;
            synchronized (games) { games.clear(); games.addAll(found); }
            Game again = null;
            for (Game g : found) if (g.ai.packageName.equals(keep)) again = g;
            if (again != null) { sel = again; rebuild(); }
            else if (!games.isEmpty()) select(games.get(0));
            else rebuild();
        });
        refreshStatus();
    }

    static void sortGames(List<Game> l) {
        Collections.sort(l, (a, c) -> a.fav != c.fav ? (a.fav ? -1 : 1) : a.label.compareToIgnoreCase(c.label));
    }

    /** small bitmap once, instead of drawing the full-size adaptive icon drawable on every rebuild */
    /** app icon from cacheDir/icons (keyed by package, size and apk mtime), else drawn from the PackageManager and saved */
    Bitmap cachedIcon(PackageManager pm, ApplicationInfo ai, int px) {
        java.io.File dir = new java.io.File(getCacheDir(), "icons");
        long mt = new java.io.File(ai.sourceDir).lastModified();
        java.io.File f = new java.io.File(dir, ai.packageName + "-" + px + "-" + mt + ".png");
        if (f.isFile()) {
            Bitmap b = android.graphics.BitmapFactory.decodeFile(f.getPath());
            if (b != null) return b;
        }
        Bitmap b = iconBitmap(pm.getApplicationIcon(ai), px);
        if (b != null) {
            dir.mkdirs();
            java.io.File[] old = dir.listFiles((d, n) -> n.startsWith(ai.packageName + "-"));
            if (old != null) for (java.io.File o : old) o.delete();   // older versions of this game's icon
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); }
            catch (Exception e) { f.delete(); }
        }
        return b;
    }

    static Bitmap iconBitmap(Drawable d, int px) {
        try {
            Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            d.setBounds(0, 0, px, px);
            d.draw(c);
            return b;
        } catch (Exception e) { return null; }
    }

    void refreshStatus() {
        Core.Status st = rootOk ? Core.status() : new Core.Status();
        List<Game> snapshot;
        synchronized (games) { snapshot = new ArrayList<>(games); }
        for (Game g : snapshot) {
            g.running = st.running.contains(g.ai.packageName);
            g.injected = st.injected.contains(g.ai.packageName);
            g.bridge = Bridge.stateCached(g.ai, g.fp);
            if (rootOk) try {
                if (Stats.poll(this, g.ai.packageName, g.running, g.injected, true, this::log))
                    snack(g.label + " crashed", "What happened", () -> { select(g); goTab(6); readCrashes(); });
            } catch (Exception e) { log("launch stats: " + e.getMessage()); }
        }
        status = snapshot.size() + " games  ·  " + syncInfo();
        StringBuilder sig = new StringBuilder(status);
        for (Game g : snapshot) sig.append('|').append(g.ai.packageName).append(g.bridge).append(g.running).append(g.injected);
        String newSig = sig.toString();
        ui.post(() -> {
            if (newSig.equals(shownSig)) { updateStatusLine(); return; }     // nothing changed: don't rebuild (it eats taps)
            shownSig = newSig;
            if (tab == 0 && gameList != null) { fillGameList(); refreshDetailHeader(); updateStatusLine(); dropOtherTabs(); }
            else rebuild();
        });
    }

    /** when the PC last ran `vrfrida.py --sync` (it writes /sdcard/vrfrida/.sync.json), else the menu file's date */
    static String syncInfo() {
        SimpleDateFormat f = new SimpleDateFormat("MMM d HH:mm", Locale.US);
        File s = new File(Paths.ROOT, ".sync.json");
        if (s.isFile()) {
            try {
                JSONObject o = new JSONObject(new String(Files.read(s), java.nio.charset.StandardCharsets.UTF_8));
                long t = o.optLong("time", s.lastModified() / 1000) * 1000;
                String v = o.optString("menuVersion", "");
                return "PC sync " + f.format(new Date(t)) + (v.isEmpty() ? "" : " (menu " + v + ")") + "  ·  " + o.optInt("plugins", 0) + " plugins";
            } catch (Exception ignored) {}
        }
        return Paths.MENU.isFile() ? "menu from " + f.format(new Date(Paths.MENU.lastModified())) : "bundled menu (run vrfrida.py --sync on the PC)";
    }

    // ================================================================ selection + menu settings file
    void select(Game g) {
        flushSave();
        int[][] from = st.motion() && sel != g ? rowRects(g) : null;   // where the row's icon + name are, for the hand-off
        sel = g;
        cfg = dev.vrfrida.Settings.load(this, g.ai.packageName);
        gameCfg = null;
        gameCfgFor = g.ai.packageName;
        gameCfgState = "loading...";
        rebuild();
        if (from != null) heroFly(from);
        if (rootOk) loadGameCfg(g);
    }

    // ---- shared element: the picked row's icon + name fly into the detail header, the rest of the detail fades in ----
    View heroIcon; TextView heroTitle;

    int[][] rowRects(Game g) {
        View row = rowOf.get(g.ai.packageName);
        if (!(row instanceof ViewGroup) || !row.isAttachedToWindow()) return null;
        ViewGroup r = (ViewGroup) row;
        View icon = r.getChildAt(0), name = r.getChildAt(1) instanceof ViewGroup ? ((ViewGroup) r.getChildAt(1)).getChildAt(0) : null;
        if (icon == null || name == null) return null;
        int[] a = new int[2], b = new int[2];
        icon.getLocationOnScreen(a); name.getLocationOnScreen(b);
        return new int[][]{{a[0], a[1], icon.getWidth(), icon.getHeight()}, {b[0], b[1], name.getWidth(), name.getHeight(), Math.round(((TextView) name).getTextSize())}};
    }

    void heroFly(int[][] from) {
        View icon = heroIcon;
        TextView title = heroTitle;
        if (icon == null || title == null || !icon.isAttachedToWindow() || !(icon.getParent() instanceof View) || !(icon.getParent().getParent() instanceof ViewGroup)) return;
        ViewGroup detail = (ViewGroup) icon.getParent().getParent();
        icon.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                icon.getViewTreeObserver().removeOnPreDrawListener(this);
                android.view.animation.Interpolator in = spring();
                long dur = mt(520);
                int[] a = new int[2];
                icon.getLocationOnScreen(a);
                if (icon.getWidth() > 0) {
                    icon.setPivotX(0); icon.setPivotY(0);
                    float sc = from[0][2] / (float) icon.getWidth();
                    icon.setTranslationX(from[0][0] - a[0]); icon.setTranslationY(from[0][1] - a[1]); icon.setScaleX(sc); icon.setScaleY(sc);
                    icon.animate().translationX(0).translationY(0).scaleX(1).scaleY(1).setDuration(dur).setInterpolator(in).start();
                }
                title.getLocationOnScreen(a);
                float ts = from[1][4] / Math.max(1f, title.getTextSize());
                title.setPivotX(0); title.setPivotY(0);
                title.setTranslationX(from[1][0] - a[0]); title.setTranslationY(from[1][1] - a[1]); title.setScaleX(ts); title.setScaleY(ts);
                title.animate().translationX(0).translationY(0).scaleX(1).scaleY(1).setDuration(dur).setInterpolator(in).start();
                for (int i = 1; i < detail.getChildCount(); i++) {   // everything below the header fades + rises in, one after another
                    View c = detail.getChildAt(i);
                    c.setAlpha(0f); c.setTranslationY(dp(12));
                    c.animate().alpha(1f).translationY(0).setStartDelay(mt(120 + 40 * Math.min(i, 8))).setDuration(mt(320)).start();
                }
                return true;
            }
        });
    }

    void loadGameCfg(Game g) {
        io.execute(() -> {
            String text = Core.readSettings(g.ai.packageName);
            MenuCfg c = MenuCfg.parse(look, text);
            ui.post(() -> {
                if (sel != g) return;
                gameCfg = c;
                gameCfgState = text.trim().isEmpty() ? "no settings.json yet: showing the menu defaults (saved on first change)" : "loaded from the game";
                refreshTab(3);
            });
        });
    }

    void gameChanged(boolean restyle) {
        gameCfgState = "unsaved changes...";
        ui.removeCallbacks(saveGame);
        ui.postDelayed(saveGame, 800);
        if (restyle) rebuild();
    }

    /** write the selected game's settings.json now if there are pending changes */
    void flushSave() {
        ui.removeCallbacks(saveGame);
        if (gameCfg == null || sel == null || !gameCfgState.startsWith("unsaved")) return;
        String pkg = sel.ai.packageName, text = gameCfg.root.toString();
        Game g = sel;
        gameCfgState = "saving...";
        io.execute(() -> {
            boolean ok = Core.writeSettings(pkg, text);
            ui.post(() -> {
                if (sel == g) gameCfgState = ok ? "saved to the game" + (g.injected ? " (the running menu may overwrite it, unload first)" : "") : "couldn't save (no root?)";
                if (!ok) log("couldn't write " + Core.settingsPath(pkg));
                updateStatusLine();
            });
        });
    }

    void globalChanged(boolean restyle) {
        dev.vrfrida.Settings.saveGlobalLook(this, globalCfg.root.toString());
        if (restyle || !menuColorSig().equals(colorSig)) rebuild();   // the app follows the menu's colors
    }

    String colorSig = "";

    /** what the app's colors depend on in the synced menu look (theme + Material You seed / mode) */
    String menuColorSig() {
        if (!st.theme().equals("menu") && !st.mode().equals("menu")) return "";
        JSONObject m = globalCfg.menu(), m3 = m == null ? null : m.optJSONObject("m3");
        return globalCfg.str("theme") + "|" + (m3 == null ? "" : m3.optInt("mode") + "," + m3.optDouble("hue") + "," + m3.optDouble("chroma") + "," + m3.optString("pic"));
    }

    void appLookChanged(boolean restyle) {
        dev.vrfrida.Settings.prefs(this).edit().putString("applook", appLook.root.toString()).apply();
        if (restyle) rebuild();
    }

    /** copy the synced look into every game that follows it, right now (otherwise it happens on each launch) */
    void applyLookToAll() {
        if (!rootOk || busy) return;
        List<Game> snapshot;
        synchronized (games) { snapshot = new ArrayList<>(games); }
        String gj = globalCfg.root.toString();
        setBusy(true);
        log("── apply the synced look to every game");
        io.execute(() -> {
            int n = 0, skipped = 0, running = 0;
            for (Game g : snapshot) {
                if (!dev.vrfrida.Settings.load(this, g.ai.packageName).followGlobal) { skipped++; continue; }
                if (Core.applyLook(g.ai.packageName, gj)) { Core.lookSent(this, g.ai.packageName, gj); n++; if (g.injected) running++; }
            }
            log("synced look written to " + n + " game(s)" + (skipped > 0 ? ", " + skipped + " keep their own look" : "")
                    + (running > 0 ? ". " + running + " have the menu running and may overwrite it, unload or relaunch them" : ""));
            int fn = n;
            ui.post(() -> {
                setBusy(false);
                if (sel != null && tab == 3 && lookScope == 1) loadGameCfg(sel);
                if (fn == 0 && globalCfg.menu().length() == 0) log("nothing to apply yet: change something under All games first");
            });
        });
    }

    // ================================================================ which look is showing
    boolean animateBg() { return appLook.root.optBoolean("animate", true); }

    /** the settings the window background follows: the synced look, or the selected game's while editing that */
    MenuCfg shownCfg() {
        if (tab == 3 && lookScope == 1 && gameCfg != null) return gameCfg;
        return globalCfg;
    }

    String shownThemeId() { return shownCfg().str("theme"); }

    /** the menu's own colors (for the menu preview in the Menu Look tab only) */
    Map<String, float[]> menuColorsNow() {
        double speed = shownCfg().root.optDouble("rainbowSpeed", 0.05);
        return look.colors(shownThemeId(), this, (float) speed);
    }

    Map<String, Integer> S;               // Material 3 roles (M3.scheme): UXpatcher's colors, or Meta's

    /** app colors: Material 3, from UXpatcher when it's installed (or chosen), else Meta blue */
    Map<String, float[]> colorsNow() {
        S = st.scheme(this, look, globalCfg);
        colorSig = menuColorSig();
        return M3.legacy(S);
    }

    int m3(String role) { Integer c = S.get(role); return c == null ? 0xFFFF00FF : c; }

    int col(String key) { return MenuLook.argb(C.get(key)); }
    int col(String key, float alphaMul) { return MenuLook.argb(C.get(key), alphaMul); }

    // ================================================================ jobs
    interface Job { void run(Game g) throws Exception; }

    void job(String what, Job j) {
        if (!rootOk) { log(what + " needs root (Magisk). Without root: Launch works, the menu loads in games done with Patch + install"); return; }
        job(what, j, false);
    }

    /** keepBusy: the job hands off to the install flow, which clears busy itself when it ends */
    void job(String what, Job j, boolean keepBusy) {
        if (sel == null || busy) return;
        cfg.save(this, sel.ai.packageName);
        flushSave();
        Game g = sel;
        setBusy(true);
        sfx.play("start");
        log("── " + what + ": " + g.label);
        // the settings.json save runs on io; wait for it so the menu reads the new settings
        io.execute(() -> bg.execute(() -> {
            boolean ok = false;
            try { j.run(g); ok = true; }
            catch (Throwable e) { log("error: " + e); }
            finally {
                boolean fok = ok;
                if (!(ok && keepBusy)) ui.post(() -> setBusy(false));
                ui.post(() -> sfx.play(fok ? "success" : "error"));
                if (fok) snack(cap(what) + " done  ·  " + g.label, null, null);
                else snack(cap(what) + " failed  ·  " + g.label, "View log", () -> goTab(4));
                refreshStatus();
            }
        }));
    }

    static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    // ---------------------------------------------------------------- native libs
    static final int REQ_PICK_LIB = 4712;
    String libPickPkg;

    void pickLib() {
        if (sel == null) return;
        libPickPkg = sel.ai.packageName;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { startActivityForResult(i, REQ_PICK_LIB); }
        catch (Exception e) { log("no file picker on this headset: put the .so in " + Core.libsDir(libPickPkg) + " by hand"); }
    }

    /** null if the file's app doesn't say */
    String displayName(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return null;
    }

    void onLibPicked(int res, Intent data) {
        String pkg = libPickPkg;
        if (res != RESULT_OK || data == null || data.getData() == null || pkg == null) return;
        Uri uri = data.getData();
        io.execute(() -> {
            String name = displayName(uri);
            try {
                File f = core.importLib(pkg, uri, name);
                log("added " + f.getName() + " for " + pkg + ": " + (rootOk ? "it loads when the game starts" : "Patch + install puts it into the game"));
                if (rootOk) core.syncLibWatcher();
                if (rootOk && !core.pidOf(pkg).isEmpty()) log("the game is running now: restart it to load the new lib");
            } catch (Exception e) {
                log("couldn't add that lib: " + e.getMessage());
            }
            ui.post(this::rebuild);
        });
    }

    // ---------------------------------------------------------------- sounds (every game)
    static final int REQ_PICK_SOUNDS = 4713;

    /** vrfrida has all-files access, so it lists the headset's audio itself (Quest's system picker often shows nothing) */
    void pickSounds() {
        io.execute(() -> {
            List<File> found = onHeadset(Sounds::isAudio);
            ui.post(() -> showSoundList(found, Environment.getExternalStorageDirectory()));
        });
    }

    /** files on the headset whose name fits, newest first (io thread) */
    List<File> onHeadset(java.util.function.Predicate<String> want) {
        List<File> found = new ArrayList<>();
        File[] top = Files.allowed(this) ? Environment.getExternalStorageDirectory().listFiles() : null;
        if (top != null) for (File d : top) {
            String n = d.getName();
            // skip Android/ (other apps' data), our own folders and hidden ones
            if (n.startsWith(".") || n.equals("Android") || n.equals("vrfrida")) continue;
            if (d.isFile()) { if (want.test(n)) found.add(d); }
            else findFiles(d, 4, want, found);
        }
        found.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return found;
    }

    static void findFiles(File dir, int depth, java.util.function.Predicate<String> want, List<File> out) {
        if (depth < 0 || out.size() >= 500) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) findFiles(f, depth - 1, want, out);
            else if (want.test(f.getName())) out.add(f);
        }
    }

    void showSoundList(List<File> found, File sd) {
        M3Dialog b = new M3Dialog().title("Add sounds");
        if (found.isEmpty()) {
            b.message("No audio files found on the headset (mp3 / ogg / wav / m4a / flac...).\n\nPut some in the Download or Music folder (browser download, SideQuest, USB), or look with the system file picker.")
             .positive("System picker", (d, w) -> systemSoundPicker())
             .negative("Close", null).show();
            return;
        }
        String[] labels = new String[found.size()];
        String root = sd.getPath() + "/";
        for (int k = 0; k < labels.length; k++) {
            File f = found.get(k);
            labels[k] = f.getName() + "   (" + f.getParent().replace(root, "").replace(sd.getPath(), "") + ", " + Math.max(1, f.length() / 1024) + " KB)";
        }
        boolean[] on = new boolean[labels.length];
        b.multiChoice(labels, on, (d, k, v) -> on[k] = v)
         .positive("Add", (d, w) -> {
             List<File> pick = new ArrayList<>();
             for (int k = 0; k < on.length; k++) if (on[k]) pick.add(found.get(k));
             if (pick.isEmpty()) return;
             io.execute(() -> {
                 int added = 0;
                 for (File f : pick) {
                     try { File o = core.importSound(Uri.fromFile(f), f.getName()); log("added sound " + o.getName()); added++; }
                     catch (Exception e) { log("couldn't add " + f.getName() + ": " + e.getMessage()); }
                 }
                 if (added > 0) pushSoundsNow();
                 ui.post(this::rebuild);
             });
         })
         .neutral("System picker", (d, w) -> systemSoundPicker())
         .negative("Cancel", null).show();
    }

    /** fallback: the system picker, showing every file type (importSound checks the extension) */
    void systemSoundPicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, REQ_PICK_SOUNDS); }
        catch (Exception e) { log("no file picker on this headset: put the sounds in " + Paths.SOUNDS + " by hand"); }
    }

    void onSoundsPicked(int res, Intent data) {
        if (res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return;
        io.execute(() -> {
            int added = 0;
            for (Uri uri : uris) {
                String name = displayName(uri);
                try { File f = core.importSound(uri, name); log("added sound " + f.getName()); added++; }
                catch (Exception e) { log("couldn't add " + (name == null ? "that file" : name) + ": " + e.getMessage()); }
            }
            if (added > 0) pushSoundsNow();
            ui.post(this::rebuild);
        });
    }

    /** io thread */
    void pushSoundsNow() {
        if (!rootOk && !noRoot.canInstall()) {
            log("sounds are saved in " + Paths.SOUNDS + ". To put them in games without root, allow \"Install unknown apps\" for vrfrida (that lets it write Android/obb), reopen vrfrida, then press Push to all games");
            ui.post(noRoot::openInstallPermission);
            return;
        }
        List<String> pkgs = new ArrayList<>();
        synchronized (games) { for (Game g : games) pkgs.add(g.ai.packageName); }
        log("── pushing sounds to " + pkgs.size() + " game(s)");
        core.pushSoundsToAll(pkgs, rootOk);
    }

    // ---------------------------------------------------------------- wallpapers
    /** every picture on the headset as a grid, earlier wallpapers first. use (ui thread) gets "wallpapers/<file>" and its seed color, 0 = a gray picture */
    void pickWallpaper(java.util.function.BiConsumer<String, Integer> use) {
        io.execute(() -> {
            List<File> found = Wallpaper.files();
            found.addAll(onHeadset(Wallpaper::isImage));
            ui.post(() -> showPictures(found, f -> io.execute(() -> {
                try {
                    String rel = "wallpapers/" + Wallpaper.usable(f).getName();
                    Bitmap b = Wallpaper.load(rel);
                    if (b == null) throw new Exception("couldn't read the picture");
                    int seed = Wallpaper.seed(b);
                    ui.post(() -> use.accept(rel, seed));
                } catch (Exception e) {
                    log("couldn't use " + f.getName() + " as a wallpaper: " + e.getMessage());
                    ui.post(() -> sfx.play("error"));
                }
            })));
        });
    }

    void showPictures(List<File> found, java.util.function.Consumer<File> pick) {
        M3Dialog b = new M3Dialog().title("Choose a picture");
        if (found.isEmpty()) {
            b.message(Files.allowed(this) ? "No pictures found on the headset (png / jpg / webp).\n\nPut one in the Download or Pictures folder (browser download, SideQuest, USB), or take a screenshot."
                    : "vrfrida needs the \"All files access\" permission to look for pictures.").negative("Close", null).show();
            return;
        }
        ExecutorService thumbs = Executors.newFixedThreadPool(2);
        android.util.LruCache<File, Bitmap> made = new android.util.LruCache<>(80);
        android.widget.GridView grid = new android.widget.GridView(this);
        grid.setNumColumns(4);
        grid.setHorizontalSpacing(dp(8));
        grid.setVerticalSpacing(dp(8));
        grid.setSelector(new ColorDrawable(0));
        grid.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return found.size(); }
            @Override public Object getItem(int i) { return found.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View old, ViewGroup parent) {
                ImageView v = old != null ? (ImageView) old : new ImageView(MainActivity.this);
                File f = found.get(i);
                if (old == null) {
                    v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, dp(116)));
                    v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    v.setBackground(rr(m3("surfaceContainerHighest"), 14));
                    v.setForeground(ripple(rr(0, 14), m3("onSurface")));
                    v.setClipToOutline(true);
                }
                v.setTag(f);
                v.setContentDescription(f.getName());
                v.setOnClickListener(x -> { b.dismiss(); pick.accept(f); });
                Bitmap t = made.get(f);
                v.setImageBitmap(t);
                if (t == null && !thumbs.isShutdown()) thumbs.execute(() -> {
                    if (v.getTag() != f) return;      // scrolled away
                    try {
                        Bitmap n = android.media.ThumbnailUtils.createImageThumbnail(f, new android.util.Size(320, 320), null);
                        made.put(f, n);
                        ui.post(() -> { if (v.getTag() == f) v.setImageBitmap(n); });
                    } catch (Exception ignored) {}      // a broken picture stays an empty tile
                });
                return v;
            }
        });
        b.view(grid).negative("Cancel", null);
        b.size(dp(760), dp(720));
        b.setOnDismissListener(d -> thumbs.shutdownNow());
        b.show();
    }

    static String wallName(String rel) { return rel.isEmpty() ? "Choose picture" : rel.replaceFirst("^.*/", "").replaceFirst("\\.[^.]+$", ""); }

    // ---------------------------------------------------------------- sound manager (play / rename / delete)
    android.media.MediaPlayer preview;

    void stopPreview() {
        if (preview != null) { try { preview.stop(); } catch (Exception ignored) {} preview.release(); preview = null; }
    }

    void playPreview(File f) {
        stopPreview();
        try {
            preview = new android.media.MediaPlayer();
            preview.setDataSource(f.getPath());
            preview.setOnCompletionListener(mp -> stopPreview());
            preview.prepare();
            int max = Sounds.maxSec * 1000;
            preview.start();
            if (max > 0) { final android.media.MediaPlayer mine = preview; ui.postDelayed(() -> { if (preview == mine) stopPreview(); }, max); }
        } catch (Exception e) { log("can't play " + f.getName() + ": " + e.getMessage()); stopPreview(); }
    }

    /** your own sounds and the ones from sound packs */
    static List<File> soundFiles() {
        List<File> dirs = new ArrayList<>(SoundPacks.dirs());
        dirs.add(Paths.SOUNDS);
        return soundsIn(dirs);
    }

    static List<File> soundsIn(List<File> dirs) {
        List<File> out = new ArrayList<>();
        for (File d : dirs) {
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) if (f.isFile() && Sounds.isAudio(f.getName())) out.add(f);
        }
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    void soundManager() {
        final boolean[] changed = {false};
        LinearLayout list = vbox();
        list.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        M3Dialog dlg = new M3Dialog()
                .title("Sounds (" + soundCount() + ")")
                .view(sv)
                .positive("Done", null);
        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            list.removeAllViews();
            List<File> fs = soundFiles();
            if (fs.isEmpty()) list.addView(text("No sounds yet: use Add sounds.", 14, col("TextDisabled")));
            long total = 0;
            for (File f : fs) {
                total += f.length();
                LinearLayout r = new LinearLayout(this);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(0, dp(3), 0, dp(3));
                TextView n = text(f.getName() + "   " + Math.max(1, f.length() / 1024) + " KB", 14, col("Text"));
                n.setSingleLine(true);
                n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                r.addView(n, new LinearLayout.LayoutParams(0, -2, 1));
                r.addView(button("Play", false, v -> playPreview(f), false));
                r.addView(button("Rename", false, v -> renameSound(f, () -> { changed[0] = true; fill[0].run(); }), false));
                r.addView(dangerButton("Delete", v -> new M3Dialog()
                        .message("Delete " + f.getName() + "?\n\nIt's removed from every game on the next push. The original file you picked stays where it was.")
                        .positive("Delete", (x, w) -> { stopPreview(); if (f.delete()) { changed[0] = true; log("deleted sound " + f.getName()); } fill[0].run(); })
                        .negative("Cancel", null).show()));
                list.addView(r);
            }
            dlg.title("Sounds (" + fs.size() + ", " + DeviceInfo.mb(total) + ")");
        };
        fill[0].run();
        dlg.setOnDismissListener(x -> {
            stopPreview();
            if (changed[0]) { io.execute(this::pushSoundsNow); ui.post(this::rebuild); }
        });
        dlg.show();
        dlg.size(dp(900), dp(700));
    }

    static List<File> fontFiles() {
        List<File> out = new ArrayList<>();
        File[] fs = Paths.FONTS.listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && f.getName().toLowerCase().matches(".*\\.(ttf|otf)$")) out.add(f);
        Collections.sort(out);
        return out;
    }

    /** the shared font library: each name drawn in its own font, delete removes it from the library and (root) every game */
    void fontManager() {
        LinearLayout list = vbox();
        list.setPadding(dp(16), dp(8), dp(16), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        M3Dialog dlg = new M3Dialog().title("Fonts").view(sv).positive("Done", null);
        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            list.removeAllViews();
            List<File> fs = fontFiles();
            if (fs.isEmpty()) list.addView(text("No fonts yet. In the menu: Text & Spacing > Save Fonts From This Game or Download Font.", 14, col("TextDisabled")));
            long total = 0;
            for (File f : fs) {
                total += f.length();
                LinearLayout r = new LinearLayout(this);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(0, dp(4), 0, dp(4));
                LinearLayout names = vbox();
                TextView n = text(f.getName().replaceAll("\\.(ttf|otf|TTF|OTF)$", ""), 18, col("Text"));
                try { n.setTypeface(Typeface.createFromFile(f)); } catch (Exception e) { n.setText(n.getText() + "  (can't preview)"); }
                n.setSingleLine(true);
                n.setEllipsize(android.text.TextUtils.TruncateAt.END);
                names.addView(n);
                names.addView(text(Math.max(1, f.length() / 1024) + " KB", 12, col("TextDisabled")));
                r.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
                r.addView(dangerButton("Delete", v -> new M3Dialog()
                        .message("Delete " + f.getName() + "?\n\n" + (rootOk ? "It's removed from the library and from every game's menu fonts folder."
                                : "No root: only the library copy is removed. Games that already have it keep theirs (and the menu may share it back)."))
                        .positive("Delete", (x, w) -> io.execute(() -> {
                            if (rootOk) Root.sh("rm -f /data/media/0/Android/data/*/files/imgui_plugins/fonts/" + Root.q(f.getName()));
                            boolean ok = f.delete();
                            log((ok ? "deleted font " : "couldn't delete font ") + f.getName());
                            ui.post(fill[0]);
                        }))
                        .negative("Cancel", null).show()));
                list.addView(r);
            }
            dlg.title("Fonts (" + fs.size() + ", " + DeviceInfo.mb(total) + ")");
        };
        fill[0].run();
        dlg.setOnDismissListener(x -> ui.post(this::rebuild));
        dlg.show();
        dlg.size(dp(900), dp(700));
    }

    void whatsNewDialog(String news) { newsDialog("What's new in your plugins", news).positive("OK", null).show(); }

    M3Dialog newsDialog(String title, CharSequence news) {
        TextView t = text(news, 14, col("Text"));
        t.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        M3Dialog dlg = new M3Dialog().title(title).view(sv);
        dlg.size(dp(900), -2);
        return dlg;
    }

    void renameSound(File f, Runnable after) {
        String name = f.getName(), ext = name.substring(name.lastIndexOf('.'));
        EditText e = field("new name", name.substring(0, name.lastIndexOf('.')), 120);
        e.setSelectAllOnFocus(true);
        new M3Dialog().title("Rename").view(e)
                .positive("Rename", (d, w) -> {
                    String n = e.getText().toString().replaceAll("[/\\\\:*?\"<>|]", "_").trim();
                    if (n.isEmpty()) return;
                    File to = new File(f.getParentFile(), n + ext);
                    if (to.exists()) { log(to.getName() + " already exists"); return; }
                    stopPreview();
                    if (f.renameTo(to)) {
                        log("renamed " + name + " -> " + to.getName());
                        SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
                        String bind = pr.getString(BIND + f.getPath(), null);
                        if (bind != null) pr.edit().remove(BIND + f.getPath()).putString(BIND + to.getPath(), bind).apply();
                    } else log("couldn't rename " + name);
                    after.run();
                })
                .negative("Cancel", null).show();
    }

    static int soundCount() { return soundFiles().size(); }

    void removeLib(File f) {
        io.execute(() -> {
            log(f.delete() ? "removed " + f.getName() + " " + (rootOk ? "(a running game keeps it until it restarts)" : "(a patched game keeps it until you repatch)") : "couldn't remove " + f);
            if (rootOk) core.syncLibWatcher();
            ui.post(this::rebuild);
        });
    }

    View libsBox(String pkg) {
        LinearLayout d = vbox();
        d.addView(section("Native libs (.so)"));
        List<File> ls = Core.libs(pkg);
        for (File f : ls) {
            LinearLayout r = hbox();
            TextView t = text(f.getName() + "   " + (f.length() / 1024) + " KB", 14, col("Text"));
            r.addView(t, lpm(0, -2, 1, 3));
            r.addView(dangerButton("Remove", v -> removeLib(f)), lpm(-2, -2, 0, 3));
            d.addView(r);
        }
        LinearLayout r = hbox();
        r.addView(withIcon(button("Add .so", ls.isEmpty(), v -> pickLib(), true), "upload"), lpm(0, -2, 1, 3));
        d.addView(r);
        List<String> in = sel != null && sel.patched ? NoRoot.patchedLibs(sel.ai) : null;
        TextView h = text("arm64 mod libs (ByNameModding etc.). "
                + (in != null ? "Patched into this game: " + String.join(", ", in) + ". Repatch after changing the list. Log: " + NoRoot.libsLog(pkg)
                : rootOk ? "They load when the game starts, also from the Quest Library. After a reboot, open vrfrida once first. Or put them into the game with Patch + install. Log: " + Core.libsLog().getPath()
                : "Add one, then press " + (sel != null && sel.patched ? "Repatch + update" : "Patch + install") + " to put it into the game, with or without the menu."), 12, col("TextDisabled"));
        h.setPadding(0, dp(2), 0, 0);
        d.addView(h);
        return d;
    }

    void launchAndInject() {
        if (sel != null && cfg.logcatOnLaunch && canReadLogs()) startLogcat(sel);
        if (!rootOk) {
            job("launch (no root)", g -> {
                core.launch(g.ai.packageName, false);
                log(g.patched ? "launching " + g.label + ", it's patched so " + (NoRoot.isPatched(g.ai) ? "the menu loads by itself after " + cfg.delay + "s" : "your libs load by themselves")
                        : "launched " + g.label + " without the menu: no root, so use Patch + install below to get the menu in it");
            }, false);
            return;
        }
        if (reinjectGuard()) return;
        injectJob("launch + inject", false, cfg.delay);
    }

    void injectNow() {
        if (reinjectGuard()) return;
        job("inject now", g -> {
            if (core.pidOf(g.ai.packageName).isEmpty()) throw new Exception(g.label + " isn't running, use Launch + inject");
            File agent = core.prepare(g.ai, cfg, false);
            if (cfg.authSpoof) { core.startSpoof(true); log("auth spoof armed (appsafety)"); }
            core.startInjector(g.ai.packageName, agent, 0, cfg.v8);
            Stats.inject(this, g.ai.packageName);
            log("injecting now, switch back to the game");
        });
    }

    /** launch with root but no menu: for playing a game vanilla, or getting it to its own menu first */
    void launchNoMenu() {
        job("launch (no menu)", g -> { core.launch(g.ai.packageName, true); log("launched " + g.label + " without the menu"); });
    }

    /** the game already has the menu: a 2nd inject stacks a 2nd menu (killing frida-inject won't remove one), so restart it. true = a dialog is up, caller stops. */
    boolean reinjectGuard() {
        if (sel == null || !sel.injected) return false;
        confirm("Restart " + sel.label + "?",
                "The menu is already loaded. Injecting again stacks a second menu. This force-stops " + sel.label + " and launches it fresh with the menu.",
                "Restart + inject", () -> injectJob("restart + inject", true, cfg.delay));
        return true;
    }

    /** the shared root launch + inject: optionally force-stop the game first, then inject the menu `delay`s after it opens */
    void injectJob(String what, boolean killFirst, int delay) {
        job(what, g -> { try {
            if (killFirst) { launchStage(g, "Stopping game..."); String out = Root.sh(core.killScript(g.ai.packageName)).out.trim(); if (!out.isEmpty()) log(out); }
            launchStage(g, "Preparing bridge...");
            File agent = core.prepare(g.ai, cfg, false);
            if (cfg.authSpoof) { core.startSpoof(true); log("auth spoof armed (appsafety)"); }
            core.startInjector(g.ai.packageName, agent, delay, cfg.v8);
            Stats.inject(this, g.ai.packageName);
            log((killFirst ? "relaunching " : "launching ") + g.label + ", the menu loads " + delay + "s after it opens");
            launchStage(g, "Launching...");
            core.launch(g.ai.packageName, true);
            ui.post(() -> launchCountdown(g, ++launchToken, delay, System.currentTimeMillis()));
        } catch (Exception e) { launchStage(g, null); throw e; } });
    }

    // ---- Launch + inject feedback: the button shows what's happening (stage text, countdown, then a check) ----------
    TextView launchBtn;
    String launchLabel, launchText;       // the button's normal label; the stage being shown (null = normal)
    int launchToken;

    void launchStage(Game g, String text) {
        ui.post(() -> {
            if (text == null) launchToken++;
            launchText = text;
            if (launchBtn == null || sel != g) return;
            launchBtn.setText(text != null ? text : launchLabel);
            if (st.motion()) { launchBtn.setAlpha(0.55f); launchBtn.animate().alpha(1f).setDuration(mt(220)).start(); }
        });
    }

    /** after launch: "Menu in Ns", then "Loading menu..." until the game reports the menu (or 30 s), then a check */
    void launchCountdown(Game g, int token, int delay, long t0) {
        if (token != launchToken) return;
        long el = System.currentTimeMillis() - t0;
        int left = (int) Math.ceil(delay - el / 1000.0);
        if (g.injected) {
            launchStage(g, "\u2713 Menu loaded");
            if (launchBtn != null && sel == g && st.motion()) { launchBtn.setScaleX(0.9f); launchBtn.setScaleY(0.9f); launchBtn.animate().scaleX(1f).scaleY(1f).setDuration(mt(420)).setInterpolator(spring()).start(); }
            sfx.play("on");
            ui.postDelayed(() -> { if (token == launchToken) launchStage(g, null); }, 2200);
            return;
        }
        if (el > (delay + 30) * 1000L) { launchStage(g, null); return; }   // no word from the game: just go back
        launchStage(g, left > 0 ? "Menu in " + left + "s" : "Loading menu...");
        ui.postDelayed(() -> launchCountdown(g, token, delay, t0), 500);
    }

    /** no root: patch every apk of the game with Frida Gadget, then uninstall (first time) + install */
    void patchAndInstall() {
        if (sel == null || busy) return;
        if (!noRoot.canInstall()) {
            log("allow \"Install unknown apps\" for vrfrida, then press Patch + install again");
            noRoot.openInstallPermission();
            return;
        }
        Game target = sel;
        List<File> libs = Core.libs(target.ai.packageName);
        java.util.function.BiConsumer<Boolean, List<File>> go = (menu, ls) -> job("patch + install (no root)", g -> {
            String pkg = g.ai.packageName;
            boolean update = noRoot.signedByUs(pkg);
            List<File> apks = noRoot.patch(core, g.ai, cfg, menu, ls);
            log(update ? "installed copy is already ours: installing as an update (game data kept)" : "patched, now the store copy has to go");
            ui.post(() -> noRoot.install(pkg, apks, !update));
        }, true);
        boolean ours = noRoot.signedByUs(target.ai.packageName);
        if (ours && libs.isEmpty()) { go.accept(true, libs); return; }
        StringBuilder names = new StringBuilder();
        for (File f : libs) names.append("  ").append(f.getName()).append('\n');
        M3Dialog q = new M3Dialog()
                .title("Patch " + target.label + "?")
                .message((libs.isEmpty() ? "" : "Libs that go in:\n" + names + "\nLibs only leaves out the menu and Frida.\n\n") + (ours ? "Installs as an update, your game data stays." : "The patched game has a different signature, so after patching the store copy is uninstalled first.\n\n" +
                        "Android deletes the game's local data with it (offline progress, settings). Anything saved to your account online stays. " +
                        "The OBB folder is moved aside and put back.\n\nA store update later replaces the patched game: just patch again."))
                .positive(libs.isEmpty() ? "Patch" : "Menu + libs", (dl, w) -> go.accept(true, libs))
                .negative("Cancel", null);
        if (!libs.isEmpty()) q.neutral("Libs only", (dl, w) -> go.accept(false, libs));
        q.show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (noRoot != null) noRoot.onActivityResult(req);
        if (req == REQ_PICK_LIB) onLibPicked(res, data);
        if (req == REQ_PICK_SOUNDS) onSoundsPicked(res, data);
    }

    int builtDpi;

    final Runnable refit = this::rebuild;

    /** display scale or window size changed while open: every size was worked out from the old one */
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        float fit = AppStyle.fitFor(c.screenWidthDp, c.screenHeightDp);
        boolean dpi = c.densityDpi != builtDpi, resized = Math.abs(fit - AppStyle.fit) > 0.02f;
        if (dpi || resized) AppStyle.fit = fit;
        builtDpi = c.densityDpi;
        if (dpi) { styleChanged(true); return; }
        if (!resized || !st.fitWindow()) return;
        ui.removeCallbacks(refit);
        ui.postDelayed(refit, 150);      // dragging the corner sends a stream of these
    }

    @Override protected void onDestroy() {
        // the audioserver hook stays loaded on purpose (party chat keeps working with the app closed); Unload hook removes it
        if (noRoot != null) noRoot.close();
        logcat.stop();
        binds.stop();
        if (updater != null) updater.close();
        if (sfx != null) sfx.release();
        super.onDestroy();
    }

    /** at most every 6 hours, on its own thread so a slow network never holds up the games scan */
    void autoCheckUpdate() {
        SharedPreferences sp = dev.vrfrida.Settings.prefs(this);
        long now = System.currentTimeMillis();
        if (Updater.repo(this).isEmpty() || now - sp.getLong("updateCheckedAt", 0) < 6 * 3600_000L) return;
        sp.edit().putLong("updateCheckedAt", now).apply();
        new Thread(() -> { Updater.Release r = updater.check(true); if (r != null) ui.post(() -> { update = r; refreshTab(TAB_UPDATES);
            if (rootOk) autoInstall(r);
            else if (sp.getInt("updatePopupV", 0) != r.version) {   // the popup once per version, then only the snackbar
                sp.edit().putInt("updatePopupV", r.version).apply();
                newsDialog("vrfrida " + r.tag + " is out", notesText(r.notes)).positive("Update", (d, w) -> installUpdate()).negative("Later", null).show();
            }
            else snack((r.prerelease ? "Beta " : "Update ") + r.tag + " is out", "Update", this::installUpdate); }); }).start();
    }

    void checkUpdate() {
        dev.vrfrida.Settings.prefs(this).edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply();
        log("checking github.com/" + Updater.repo(this) + " for updates");
        new Thread(() -> { Updater.Release r = updater.check(false); ui.post(() -> { update = r; refreshTab(TAB_UPDATES); }); }).start();
    }

    boolean resumed;
    Runnable pendingAuto;

    /**
     * root: updates install by themselves (no Android prompt), 6 s after a snackbar that can stop it. Only while
     * vrfrida is in front and idle: reopening it after the install would pull you out of a game
     */
    void autoInstall(Updater.Release r) {
        if (!resumed || busy || setup != null) { pendingAuto = () -> autoInstall(r); return; }
        pendingAuto = null;
        boolean[] stop = {false};
        snack("Updating to " + r.tag + " in a few seconds (root, no prompt)", "Not now", () -> stop[0] = true);
        ui.postDelayed(() -> { if (!stop[0] && resumed && !busy && update == r) installUpdate(); }, 6000);
    }

    void installUpdate() {
        Updater.Release r = update;
        if (r == null || busy) return;
        setBusy(true);
        bg.execute(() -> {
            try { updater.update(r, rootOk); }
            catch (Exception e) { log("update failed: " + e.getMessage()); }
            finally { ui.post(() -> setBusy(false)); }
        });
    }

    java.util.List<Updater.Release> releases;   // release notes list, null = not loaded
    boolean releasesLoading;

    void loadReleases() {
        if (releasesLoading || Updater.repo(this).isEmpty()) return;
        releasesLoading = true;
        String repo = Updater.repo(this);
        new Thread(() -> {
            java.util.List<Updater.Release> l = updater.history(repo, 15);
            ui.post(() -> { releasesLoading = false; releases = l == null ? new java.util.ArrayList<>() : l; refreshTab(TAB_UPDATES); });
        }).start();
    }

    View updatesTab() {
        LinearLayout d = vbox();
        long have = updater.installedVersion();
        // status card: what you have, what's out, one big button
        LinearLayout card = vbox();
        card.setBackground(st.glass() ? glassFill(0, 14) : rr(update != null ? m3("primaryContainer") : m3("surfaceContainerHigh"), 28));
        card.setPadding(dp(24), dp(20), dp(24), dp(20));
        int ink = update != null && !st.glass() ? m3("onPrimaryContainer") : m3("onSurface");
        card.addView(type(update != null ? "Update available: " + update.tag : "You're on v" + updater.installedName(), "headlineSmall", ink));
        TextView sub = text(update != null ? "you have v" + updater.installedName() + (update.apkSize > 0 ? "  ·  " + (update.apkSize / 1048576) + " MB download" : "")
                : "checks by itself every 6 hours", 13, update != null && !st.glass() ? m3("onPrimaryContainer") : m3("onSurfaceVariant"));
        sub.setPadding(0, dp(2), 0, dp(14));
        card.addView(sub);
        LinearLayout r = hbox();
        if (update != null) r.addView(withIcon(button("Update to " + update.tag, true, v -> installUpdate(), true), "download"), lpm(-2, -2, 0, 3));
        r.addView(withIcon(button("Check now", update == null, v -> { checkUpdate(); releases = null; loadReleases(); }, false), "refresh"), lpm(-2, -2, 0, 3));
        card.addView(r);
        d.addView(card);

        d.addView(section("Release notes"));
        if (Updater.repo(this).isEmpty()) d.addView(text("set an update repo below to see release notes", 14, m3("onSurfaceVariant")));
        else if (releases == null) { d.addView(text("loading releases from github.com/" + Updater.repo(this) + " …", 14, m3("onSurfaceVariant")));
            d.addView(new Widgets.Shimmer(this, 3, false, m3("surfaceContainerHigh"), m3("surfaceContainerHighest"))); loadReleases(); }
        else if (releases.isEmpty()) d.addView(text("no releases found (or GitHub couldn't be reached, see App log)", 14, m3("onSurfaceVariant")));
        else for (Updater.Release rel : releases) {
            LinearLayout rc = vbox();
            rc.setBackground(rr(m3("surfaceContainerHigh"), 22));
            rc.setPadding(dp(20), dp(14), dp(20), dp(16));
            LinearLayout top = hbox();
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView tg = type(rel.tag, "titleLarge", m3("onSurface"));
            top.addView(tg);
            boolean isNew = rel.version > have && (!rel.prerelease || Updater.beta(this));
            String badge = rel.version == have ? "INSTALLED" : isNew ? "NEW" : null;
            if (badge != null) {
                LinearLayout.LayoutParams bp = lp(-2, -2, 0);
                bp.setMargins(dp(10), 0, 0, 0);
                top.addView(badge(badge, isNew ? "primaryContainer" : "secondaryContainer", isNew ? "onPrimaryContainer" : "onSecondaryContainer"), bp);
            }
            if (rel.prerelease) {
                LinearLayout.LayoutParams bp = lp(-2, -2, 0);
                bp.setMargins(dp(6), 0, 0, 0);
                top.addView(badge("BETA", "tertiaryContainer", "onTertiaryContainer"), bp);
            }
            top.addView(new View(this), lp(0, 1, 1));
            if (rel.published > 0) top.addView(text(new java.text.SimpleDateFormat("MMM d, yyyy", Locale.US).format(new java.util.Date(rel.published)), 13, m3("onSurfaceVariant")));
            rc.addView(top);
            TextView notes = text(rel.notes.isEmpty() ? "no notes" : notesText(rel.notes), 14, m3("onSurfaceVariant"));
            notes.setTextIsSelectable(true);
            notes.setLineSpacing(dp(2), 1f);
            notes.setPadding(0, dp(8), 0, 0);
            rc.addView(notes);
            LinearLayout.LayoutParams cp = lp(-1, -2, 0);
            cp.setMargins(0, dp(8), 0, 0);
            d.addView(rc, cp);
        }

        d.addView(section("Settings"));
        EditText repo = field("owner/repo on GitHub", Updater.repo(this), 100);
        repo.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { Updater.setRepo(MainActivity.this, s.toString()); releases = null; }
        });
        d.addView(row("Update repo", repo));
        d.addView(row("Beta updates", checkbox(Updater.beta(this),
                "also get pre-release builds (voice / mic tests). Turning it off keeps the beta you have until a newer stable release is out",
                on -> { Updater.setBeta(this, on); update = null; checkUpdate(); rebuild(); })));
        d.addView(row("Anonymous stats", checkbox(Telemetry.enabled(this),
                "one anonymous ping a day, so the dev can see how many people use vrfrida and on which headsets", this::setTelemetry)));
        return d;
    }

    /** GitHub markdown, readable as plain text: headings bold-ish, "- " bullets as dots, **bold** / `code` marks dropped */
    static CharSequence notesText(String md) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        for (String line : md.replace("\r", "").split("\n")) {
            String l = line.replaceAll("\\*\\*|`", "");
            int start = sb.length();
            if (l.startsWith("#")) {
                l = l.replaceFirst("^#+\\s*", "");
                sb.append(l);
                sb.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, sb.length(), 0);
            } else if (l.matches("^\\s*[-*] .*")) sb.append("  \u2022 ").append(l.replaceFirst("^\\s*[-*] ", ""));
            else sb.append(l);
            sb.append('\n');
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') sb.delete(sb.length() - 1, sb.length());
        return sb;
    }

    void setBusy(boolean b) {
        busy = b;
        if (!b) progressValue = Float.NaN;
        for (View x : actions) { x.setEnabled(!b); x.setAlpha(b ? 0.38f : 1f); }
        showProgress();
    }

    // ================================================================ log
    void log(String s) {
        android.util.Log.i("vrfrida", s);
        lastLine = s;
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s;
        synchronized (appLog) {
            appLog.append(line).append('\n');
            if (appLog.length() > 40000) appLog.delete(0, appLog.length() - 30000);
        }
        ui.post(this::refreshLogs);
    }

    String logText(int maxGameLog) {
        StringBuilder sb = new StringBuilder();
        synchronized (appLog) { sb.append(appLog); }
        if (sel != null) {
            File f = Paths.log(sel.ai.packageName);
            if (f.isFile()) sb.append("\n── injector / menu log ──\n").append(Files.tail(f, maxGameLog));
        }
        return sb.toString();
    }

    String logSig = "";

    /** only reads the log file when a log is on screen and the app log or the file changed */
    void refreshLogs() {
        if (logView == null && miniLog == null) return;
        File f = sel != null ? Paths.log(sel.ai.packageName) : null;
        int len;
        synchronized (appLog) { len = appLog.length(); }
        String sig = len + "|" + (f != null ? f.lastModified() + ":" + f.length() : "") + "|" + (logView != null) + (sel != null ? sel.ai.packageName : "");
        if (sig.equals(logSig) || logBusy) return;
        logSig = sig;
        logBusy = true;
        final boolean full = logView != null, mini = miniLog != null;
        // the file reads run on the worker; only setText comes back to the UI thread
        io.execute(() -> {
            String t = null, m = null;
            try {
                if (full) t = logText(16000);
                if (mini) {
                    String[] lines = logText(4000).split("\n");
                    StringBuilder sb = new StringBuilder();
                    for (int i = Math.max(0, lines.length - 9); i < lines.length; i++) sb.append(lines[i]).append(i < lines.length - 1 ? "\n" : "");
                    m = sb.toString();
                }
            } catch (Throwable e) { t = m = null; }
            final String ft = t, fm = m;
            ui.post(() -> {
                logBusy = false;
                if (ft != null && logView != null) {
                    boolean atEnd = tabScroll != null && tabScroll.getScrollY() + tabScroll.getHeight() >= logView.getHeight() - 60;
                    logView.setText(ft);
                    if (atEnd) tabScroll.post(() -> tabScroll.fullScroll(View.FOCUS_DOWN));
                }
                if (fm != null && miniLog != null) miniLog.setText(fm);
            });
        });
    }

    void setStatus(String s) { status = s; ui.post(this::updateStatusLine); }

    void updateStatusLine() {
        if (statusView == null) return;
        String extra = tab == 3 && lookScope == 1 && sel != null ? "  ·  " + gameCfgState : "";
        statusView.setText(status + extra);
    }

    // ================================================================ widgets in the menu's style
    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density * (st == null ? 1f : st.scale())); }

    float rounding() { return 12f; }      // M3 medium shape

    GradientDrawable rr(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp * (st == null ? 1f : st.corners())));
        return d;
    }

    GradientDrawable rrKey(String key) { return rr(col(key), 12); }

    /** Liquid Glass control fill: frosted white (or a lit gradient of `color` for primary), hairline edge, pill shape */
    GradientDrawable glassFill(int color, float radiusDp) {
        boolean lightUi = M3.luminance(m3("surface")) > 0.4;
        // lit from above: brighter top, so controls read as raised glass instead of flat frost
        GradientDrawable d = new Glass.Fill(color != 0 ? new int[]{M3.mix(color, 0xFFFFFFFF, 0.28), color}
                : lightUi ? new int[]{0x60FFFFFF, 0x10000000} : new int[]{0x30FFFFFF, 0x12FFFFFF}, lightUi && color == 0 ? 0x70000000 : 0xFFFFFFFF, Math.max(1, dp(1)));
        d.setCornerRadius(dp(radiusDp * 2));
        return d;
    }

    /** a big surface: tonal M3 card, or a Liquid Glass panel that blurs the animated background under it */
    void pane(View v, float radiusDp) {
        float r = dp(radiusDp * st.corners());
        if (st.glass()) {
            v.setBackground(new Glass.Pane(Glass.radii(r), m3("surfaceContainerHigh", 0.15f + 0.75f * Math.max(st.glassTint(), 0.5f * st.seeThrough())), getResources().getDisplayMetrics().density));
            Glass.register(v);
        } else {
            GradientDrawable d = new GradientDrawable();
            d.setColor(m3("surfaceContainer", (st.bg().equals("off") ? 1f : 0.9f) * (1 - 0.6f * st.seeThrough())));
            d.setCornerRadius(r);
            v.setBackground(d);
        }
        v.setClipToOutline(false);
    }

    /** spring tension for overshoot interpolators, from the Bounce slider */
    float springT() { return 0.4f + 2.6f * st.bounce(); }

    android.view.animation.Interpolator spring() { return st.bounce() < 0.02f ? new android.view.animation.DecelerateInterpolator(2f) : new android.view.animation.OvershootInterpolator(springT()); }

    /**
     * Rows that sit next to each other become one M3 list group: 2dp gaps, big outer corners on the first + last,
     * small inner ones (glass: frosted rows with hairlines). Runs once over a freshly built tab.
     */
    void groupRows(View v) {
        if (!(v instanceof ViewGroup) || v instanceof AdaptiveRow && "row".equals(v.getTag())) return;
        ViewGroup g = (ViewGroup) v;
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = g.getChildAt(i);
            if (!"row".equals(c.getTag())) { groupRows(c); continue; }
            boolean first = i == 0 || !"row".equals(g.getChildAt(i - 1).getTag()), last = i == n - 1 || !"row".equals(g.getChildAt(i + 1).getTag());
            float big = dp(22 * st.corners()), small = dp(5 * Math.min(1f, st.corners()));
            float t = first ? big : small, b = last ? big : small;
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadii(new float[]{t, t, t, t, b, b, b, b});
            if (st.glass()) { d.setColor(M3.luminance(m3("surface")) > 0.4 ? 0x0F000000 : 0x10FFFFFF); if (first) d.setStroke(Math.max(1, dp(1) / 2), 0x18FFFFFF); }
            else d.setColor(m3("surfaceContainerHigh"));
            c.setBackground(ripple(d, m3("onSurface")));
            ViewGroup.LayoutParams lp0 = c.getLayoutParams();
            if (lp0 instanceof ViewGroup.MarginLayoutParams) ((ViewGroup.MarginLayoutParams) lp0).topMargin = first ? dp(6) : dp(2);
        }
    }

    /** pressed / hover feedback like M3 state layers */
    Drawable ripple(Drawable content, int onColor) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        if (content instanceof GradientDrawable) mask.setCornerRadii(null);
        if (content instanceof GradientDrawable) { try { mask.setCornerRadius(((GradientDrawable) content).getCornerRadius()); } catch (Throwable ignored) {} }
        return new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf((onColor & 0x00FFFFFF) | 0x24000000), content, mask);
    }

    Typeface medium() { return st.typeface(true); }

    /** a Material icon from res/drawable/ic_<name>.xml, tinted */
    Drawable icon(String name, int color, int sizeDp) {
        int id = getResources().getIdentifier("ic_" + name, "drawable", getPackageName());
        if (id == 0) return null;
        Drawable d = getResources().getDrawable(id, getTheme()).mutate();
        d.setTint(color);
        d.setBounds(0, 0, dp(sizeDp), dp(sizeDp));
        return d;
    }

    ImageView iconView(String name, int color, int sizeDp) {
        ImageView v = new ImageView(this);
        v.setImageDrawable(icon(name, color, sizeDp));
        v.setScaleType(ImageView.ScaleType.CENTER);
        return v;
    }

    /** M3 button with a leading 18dp icon in the button's text color */
    <T extends TextView> T withIcon(T b, String name) {
        Drawable d = icon(name, b.getCurrentTextColor(), 18);
        b.setCompoundDrawablesRelative(d, null, null, null);
        b.setCompoundDrawablePadding(dp(8));
        b.setPadding(dp(16), b.getPaddingTop(), dp(20), b.getPaddingBottom());
        // keep icon + label together in the middle of wide (weighted / stacked) buttons, like M3
        b.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> {
            int content = dp(18) + dp(8) + (int) Math.ceil(b.getPaint().measureText(b.getText().toString()));
            int pad = Math.max(dp(16), (r - l - content) / 2);
            if (b.getPaddingLeft() != pad) b.post(() -> b.setPadding(pad, b.getPaddingTop(), Math.max(dp(8), r - l - content - pad), b.getPaddingBottom()));
        });
        return b;
    }

    TextView text(CharSequence s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp * st.scale());
        t.setTextColor(color);
        t.setTypeface(st.typeface(false));
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    LinearLayout.LayoutParams lp(int w, int h, float weight) { return new LinearLayout.LayoutParams(w, h, weight); }

    LinearLayout.LayoutParams lpGap(int w, int h, float weight, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(l, t, r, b);
        return p;
    }

    LinearLayout.LayoutParams lpm(int w, int h, float weight, int mdp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h, weight);
        p.setMargins(dp(mdp), dp(mdp), dp(mdp), dp(mdp));
        return p;
    }

    /** a horizontal row of buttons that stacks them (full width) when they don't fit side by side */
    LinearLayout hbox() { return new AdaptiveRow(0); }

    /**
     * Horizontal LinearLayout that turns vertical when it gets narrow: minWidthPx > 0 = below that width,
     * 0 = when its children's natural widths don't fit (only if they are all buttons; other rows never switch).
     * Vertical mode gives every child the full width; switching back restores their layout params.
     */
    final class AdaptiveRow extends LinearLayout {
        final int minWidthPx;
        final Map<View, LinearLayout.LayoutParams> orig = new java.util.HashMap<>();
        boolean vertical;
        AdaptiveRow(int minWidthPx) { super(MainActivity.this); this.minWidthPx = minWidthPx; setOrientation(HORIZONTAL); setGravity(Gravity.CENTER_VERTICAL); }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws) - getPaddingLeft() - getPaddingRight();
            boolean want = false;
            if (MeasureSpec.getMode(ws) != MeasureSpec.UNSPECIFIED && getChildCount() > 1) {
                if (minWidthPx > 0) want = w < minWidthPx;
                else {
                    int sum = 0;
                    boolean allButtons = true;
                    for (int i = 0; i < getChildCount(); i++) {
                        View c = getChildAt(i);
                        if (c.getVisibility() == GONE) continue;
                        if (!"btn".equals(c.getTag())) { allButtons = false; break; }
                        c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                        LinearLayout.LayoutParams lp = orig.containsKey(c) ? orig.get(c) : (LinearLayout.LayoutParams) c.getLayoutParams();
                        sum += c.getMeasuredWidth() + (lp == null ? 0 : lp.leftMargin + lp.rightMargin);
                    }
                    want = allButtons && sum > w;
                }
            }
            if (want != vertical) apply(want);
            super.onMeasure(ws, hs);
        }

        void apply(boolean v) {
            vertical = v;
            setOrientation(v ? VERTICAL : HORIZONTAL);
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                if (v) {
                    LinearLayout.LayoutParams o = (LinearLayout.LayoutParams) c.getLayoutParams();
                    if (o == null) o = new LinearLayout.LayoutParams(-2, -2);
                    orig.put(c, o);
                    LinearLayout.LayoutParams n = new LinearLayout.LayoutParams(-1, -2, 0);
                    n.setMargins(o.leftMargin, Math.max(o.topMargin, dp(2)), o.rightMargin, Math.max(o.bottomMargin, dp(2)));
                    c.setLayoutParams(n);
                } else if (orig.containsKey(c)) c.setLayoutParams(orig.get(c));
            }
            if (!v) orig.clear();
        }
    }
    LinearLayout vbox() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }

    /** M3 button: primary = filled (primary / onPrimary), otherwise tonal (secondaryContainer / onSecondaryContainer). pill shaped */
    TextView button(String label, boolean primary, View.OnClickListener l, boolean action) {
        int bg = primary ? m3("primary") : m3("secondaryContainer"), fg = primary ? m3("onPrimary") : m3("onSecondaryContainer");
        if (st.glass() && !primary) fg = m3("onSurface");
        TextView b = type(label, "labelLarge", fg);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(44));
        b.setPadding(dp(20), dp(10), dp(20), dp(10));
        b.setBackground(ripple(st.glass() ? glassFill(primary ? bg : 0, 22) : rr(bg, 22), fg));
        b.setOnClickListener(v -> { if (l != null) l.onClick(v); if (!sfx.playedWithin(80)) sfx.play("click"); });   // a handler's own sound wins
        pressMotion(b);
        b.setClickable(true);
        b.setFocusable(true);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setTag("btn");
        if (action) { actions.add(b); if (busy) { b.setEnabled(false); b.setAlpha(0.38f); } }
        return b;
    }

    /** destructive action: filled error */
    TextView dangerButton(String label, View.OnClickListener l) {
        TextView b = button(label, false, l, true);
        b.setBackground(ripple(st.glass() ? glassFill(0, 22) : rr(m3("errorContainer"), 22), m3("onErrorContainer")));
        b.setTextColor(st.glass() ? m3("error") : m3("onErrorContainer"));
        pressMotion(b);
        b.setOnClickListener(v -> { sfx.play("delete"); if (l != null) l.onClick(v); });
        return b;
    }

    /** M3 outlined button */
    TextView outlinedButton(String label, View.OnClickListener l, boolean action) {
        TextView b = button(label, false, l, action);
        GradientDrawable g = st.glass() ? glassFill(0, 22) : rr(0, 22);
        if (!st.glass()) g.setStroke(dp(1), m3("outline"));
        b.setBackground(ripple(g, m3("primary")));
        pressMotion(b);
        b.setTextColor(m3("primary"));
        return b;
    }

    /** M3 section header: title-small in primary */
    View section(String title) {
        TextView t = type(title, "titleSmall", m3("primary"));
        t.setPadding(dp(4), dp(20), 0, dp(6));
        return t;
    }

    /** M3 list item: label on the left, control on the right, surfaceContainer card */
    LinearLayout row(String label, View control) {
        LinearLayout r = new AdaptiveRow(dp(520));
        r.setBackground(rr(m3("surfaceContainerHigh"), 12));
        r.setPadding(dp(20), Math.round(dp(6) * st.density()), dp(14), Math.round(dp(6) * st.density()));
        r.setMinimumHeight(Math.round(dp(60) * st.density()));
        r.setTag("row");
        TextView l = type(label, "bodyLarge", m3("onSurface"));
        r.addView(l, lp(0, -2, 0.40f));
        r.addView(control, lp(0, -2, 0.60f));
        LinearLayout.LayoutParams p = lp(-1, -2, 0);
        p.setMargins(0, dp(3), 0, 0);
        r.setLayoutParams(p);
        return r;
    }

    /** M3 switch like the menu's m3Switch (or a glass one), description after it; the whole row toggles it */
    View checkbox(boolean on, String desc, java.util.function.Consumer<Boolean> set) {
        LinearLayout box = hbox();
        box.setGravity(Gravity.CENTER_VERTICAL);
        Widgets.Switch sw = new Widgets.Switch(this, S, on, st.glass(), st.swIcons(), st.motion() ? st.bounce() : 0, st.motion() ? st.motionSpeed() : 4);
        box.addView(sw, new LinearLayout.LayoutParams(dp(st.glass() ? 58 : 52), dp(st.glass() ? 30 : 32)));
        if (desc != null) {
            TextView d = text(desc, 13, m3("onSurfaceVariant"));
            d.setPadding(dp(14), 0, 0, 0);
            box.addView(d, lp(0, -2, 1));
        }
        box.setBackground(ripple(rr(0, 16), m3("onSurface")));
        box.setOnClickListener(x -> { sw.set(!sw.on); sfx.play(sw.on ? "on" : "off"); set.accept(sw.on); });
        return box;
    }

    /** slider: FrameBg track, SliderFill, SliderGrab thumb, value on the right */
    View slider(double value, double min, double max, int decimals, java.util.function.Consumer<Double> set) { return slider(value, min, max, decimals, set, null); }

    View slider(double value, double min, double max, int decimals, java.util.function.Consumer<Double> set, Runnable onRelease) {
        LinearLayout box = hbox();
        box.setGravity(Gravity.CENTER_VERTICAL);
        double q = Math.pow(10, decimals);
        int steps = Math.max(1, (int) Math.round((max - min) * q));
        Widgets.Slider sb = new Widgets.Slider(this, S, (float) ((value - min) / (max - min)), st.glass(), st.motion() ? st.bounce() : 0, st.motion() ? st.motionSpeed() : 4);
        TextView val = text(fmt(value, decimals), 14, m3("onSurfaceVariant"));
        val.setGravity(Gravity.END);
        box.addView(sb, lp(0, dp(44), 1));
        box.addView(val, lp(dp(60), -2, 0));
        final double[] lastV = {value};
        sb.onChange = f -> {
            int step = (int) Math.round(f * steps);
            double v = Math.round((min + (max - min) * step / steps) * q) / q;
            if (v == lastV[0]) return;
            lastV[0] = v;
            val.setText(fmt(v, decimals));
            sfx.tick((double) step / steps);
            set.accept(v);
        };
        sb.onRelease = () -> { sb.setValue((float) ((lastV[0] - min) / (max - min))); sfx.play("click"); if (onRelease != null) ui.post(onRelease); };
        return box;
    }

    static String fmt(double v, int decimals) { return decimals == 0 ? String.valueOf(Math.round(v)) : String.format(Locale.US, "%." + decimals + "f", v); }

    /** combo: FrameBg box with the value, opens a PopupBg list */
    View combo(String[] labels, int index, java.util.function.Consumer<Integer> set) {
        TextView t = text((index >= 0 && index < labels.length ? labels[index] : "?") + "   ▾", 15, m3("onSurface"));
        t.setBackground(ripple(st.glass() ? glassFill(0, 12) : rr(m3("surfaceContainerHighest"), 12), m3("onSurface")));
        t.setPadding(dp(16), dp(10), dp(14), dp(10));
        t.setOnClickListener(anchor -> {
            sfx.play("open");
            final boolean[] chosen = {false};
            LinearLayout list = vbox();
            list.setPadding(dp(4), dp(4), dp(4), dp(4));
            ScrollView sv = new ScrollView(this);
            sv.addView(list);
            sv.setBackground(rr(m3("surfaceContainer"), 12));
            PopupWindow pw = new PopupWindow(new CursorFrame(sv), Math.max(anchor.getWidth(), dp(220)), Math.min(dp(44) * labels.length + dp(12), dp(420)), true);
            pw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            pw.setElevation(dp(8));
            for (int i = 0; i < labels.length; i++) {
                final int k = i;
                TextView o = text(labels[i], 15, i == index ? m3("onSecondaryContainer") : m3("onSurface"));
                o.setPadding(dp(16), dp(12), dp(16), dp(12));
                o.setBackground(ripple(rr(i == index ? m3("secondaryContainer") : 0, 8), m3("onSurface")));
                o.setOnClickListener(x -> { chosen[0] = true; sfx.play("select"); pw.dismiss(); set.accept(k); });
                list.addView(o, lp(-1, -2, 0));
            }
            if (st.motion()) pw.setAnimationStyle(android.R.style.Animation_Dialog);
            pw.setOnDismissListener(() -> { if (!chosen[0]) sfx.play("close"); });
            pw.showAsDropDown(anchor);
        });
        return t;
    }

    // ================================================================ build
    // tab bodies stay built between tab switches (goTab reuses them); rebuild() means "state changed", so it drops them all
    final View[] bodyCache = new View[TABS.length];
    final Object[][] bodyFields = new Object[TABS.length][];

    /** tabs whose builders read live data with no refresh hook (info, logcat, sounds queue, audio tracks) always rebuild */
    boolean cacheable(int t) { return t != 5 && t != 6 && t != 7 && t != TAB_AUDIO; }

    /** a tab's data changed: redraw it if it's on screen, else forget its kept body so the next visit builds it fresh */
    void refreshTab(int t) { if (tab == t) rebuild(); else { bodyCache[t] = null; bodyFields[t] = null; } }

    /** the screen updated in place: every other kept body may show the old state */
    void dropOtherTabs() { for (int i = 0; i < bodyCache.length; i++) if (i != tab) { bodyCache[i] = null; bodyFields[i] = null; } }

    void rebuild() {
        java.util.Arrays.fill(bodyCache, null);
        java.util.Arrays.fill(bodyFields, null);
        build(false);
    }

    @SuppressWarnings("unchecked")
    void build(boolean reuse) {
        if (tabScroll != null) scrollY[tab] = tabScroll.getScrollY();
        C = colorsNow();
        actions.clear();
        logView = null; miniLog = null; gameList = null; detailHeader = null; crashView = null;
        logSig = "";

        Glass.clear();
        applyHostStyle();
        String nav = st.nav();
        boolean side = nav.equals("left") || nav.equals("right");
        LinearLayout root = side ? hbox() : vbox();
        root.setGravity(Gravity.TOP);
        int gap = Math.round(dp(12) * st.density());
        root.setPadding(gap, gap, gap, gap);
        if (nav.equals("left")) root.addView(navRail(), lpGap(dp(st.navLabels() ? 92 : 76), -1, 0, 0, 0, gap, 0));
        if (nav.equals("top")) root.addView(navBar(), lpGap(-1, -2, 0, 0, 0, 0, gap));

        LinearLayout content = vbox();
        content.addView(titleBar());
        topProgress = new LinearProgress();
        content.addView(topProgress, lp(-1, dp(4), 0));
        showProgress();
        tabScroll = new ScrollView(this);
        tabScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> { AppBgView.hold(120); Glass.frame(); });   // the background waits, panes that moved sample their new spot
        tabScroll.setFillViewport(true);
        tabScroll.setVerticalScrollBarEnabled(true);
        int firstAction = actions.size();
        // the Store tab reloads its index after 10 min when built, so a stale one isn't reused
        boolean storeStale = tab == 2 && System.currentTimeMillis() - store.indexAt > 10 * 60_000L;
        View body = reuse && !storeStale ? bodyCache[tab] : null;
        if (body != null) {
            if (body.getParent() instanceof ViewGroup) ((ViewGroup) body.getParent()).removeView(body);
            Object[] f = bodyFields[tab];
            logView = (TextView) f[0]; miniLog = (TextView) f[1]; gameList = (LinearLayout) f[2]; detailHeader = (TextView) f[3]; crashView = (TextView) f[4];
            for (View x : (List<View>) f[5]) { x.setEnabled(!busy); x.setAlpha(busy ? 0.38f : 1f); actions.add(x); }
            Glass.registerTree(body);   // Glass.clear() above dropped its panels
            refreshDetailHeader();
        } else {
            body = tab == 0 ? gamesTab() : tab == 1 ? pluginsTab() : tab == 2 ? storeTab() : tab == 3 ? lookTab() : tab == 4 ? logTab() : tab == 5 ? infoTab() : tab == 6 ? logcatTab() : tab == 7 ? micTab() : tab == TAB_VOICE ? voiceTab() : tab == TAB_FEEDBACK ? feedbackTab() : tab == TAB_AUDIO ? audioTab() : tab == TAB_PACKS ? packsTab() : tab == TAB_TOOLS ? toolsTab() : tab == TAB_UPDATES ? updatesTab() : customizeTab();
            groupRows(body);
            if (cacheable(tab)) {
                bodyCache[tab] = body;
                bodyFields[tab] = new Object[]{logView, miniLog, gameList, detailHeader, crashView, new ArrayList<>(actions.subList(firstAction, actions.size()))};
            }
        }
        tabScroll.addView(body);
        tabScroll.setClipToPadding(false);
        tabScroll.setVerticalScrollBarEnabled(false);
        if (tab == 0) {
            // the Games tab draws its own two panes (list + detail), straight on the background
            tabScroll.setPadding(0, 0, 0, dp(8));
            content.addView(tabScroll, lp(-1, 0, 1));
        } else {
            FrameLayout paneBox = new FrameLayout(this);
            pane(paneBox, 28);
            paneBox.setClipToOutline(true);
            tabScroll.setPadding(dp(20), dp(16), dp(20), dp(20));
            paneBox.addView(tabScroll, new FrameLayout.LayoutParams(-1, -1));
            content.addView(paneBox, lp(-1, 0, 1));
        }
        root.addView(content, side ? lp(0, -1, 1) : lp(-1, 0, 1));
        if (nav.equals("right")) root.addView(navRail(), lpGap(dp(st.navLabels() ? 92 : 76), -1, 0, gap, 0, 0, 0));
        if (nav.equals("bottom")) root.addView(navBar(), lpGap(-1, -2, 0, 0, gap, 0, 0));
        slot.removeAllViews();
        slot.addView(root, new FrameLayout.LayoutParams(-1, -1));
        final int y = scrollY[tab];
        tabScroll.post(() -> tabScroll.scrollTo(0, y));
        if (animateNext) { animateNext = false; enterMotion(body); }
        refreshLogs();
        updateStatusLine();
        if (setup != null) setup.refresh();
    }

    Bitmap logo;

    /** M3 top app bar: title, status as supporting text, Refresh */
    View titleBar() {
        LinearLayout t = hbox();
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(8), dp(4), dp(4), dp(12));
        LinearLayout tt = vbox();
        TextView name = type(GROUPS[group(tab)], "headlineLarge", m3("onSurface"));
        tt.addView(name);
        statusView = type(status, "bodyMedium", m3("onSurfaceVariant"));
        statusView.setSingleLine(true);
        statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tt.addView(statusView);
        t.addView(tt, lp(0, -2, 1));
        int[] pages = GROUP_PAGES[group(tab)];
        if (pages.length > 1) {
            String[] names = new String[pages.length];
            int cur = 0;
            for (int i = 0; i < pages.length; i++) { names[i] = TABS[pages[i]]; if (pages[i] == tab) cur = i; }
            LinearLayout.LayoutParams sp = lp(-2, -2, 0);
            sp.setMargins(0, 0, dp(12), 0);
            t.addView(seg(names, cur, i -> goTab(pages[i])), sp);
        }
        loadingView = new Widgets.Loading(this, m3("onPrimaryContainer"), m3("primaryContainer"));
        t.addView(loadingView, lpGap(dp(44), dp(44), 0, 0, 0, dp(12), 0));
        // Refresh also picks up a new PC sync (logo, patterns, plugins) without restarting the app
        t.addView(withIcon(outlinedButton("Refresh", v -> {
            sfx.play("refresh");
            logo = null; look.bitmaps.clear();
            io.execute(this::scanGames);
            if (tab == 2) loadStore();
        }, false), "refresh"));
        return t;
    }

    /** M3 segmented button: a row of connected pills, the picked one filled with a check */
    View seg(String[] labels, int cur, java.util.function.IntConsumer pick) {
        LinearLayout row = hbox();
        float big = dp(20), small = dp(4);
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            boolean on = i == cur, first = i == 0, last = i == labels.length - 1;
            TextView b = text(labels[i], 14, on ? (st.glass() ? m3("onPrimary") : m3("onSecondaryContainer")) : m3("onSurface"));
            b.setTypeface(medium());
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(dp(16), dp(9), dp(16), dp(9));
            if (on) { b.setCompoundDrawablesRelative(icon("check", b.getCurrentTextColor(), 18), null, null, null); b.setCompoundDrawablePadding(dp(6)); }
            GradientDrawable d = new GradientDrawable();
            float l = first || on ? big : small, r = last || on ? big : small;
            d.setCornerRadii(new float[]{l, l, r, r, r, r, l, l});
            if (st.glass()) { d.setColor(on ? m3("primary") : (M3.luminance(m3("surface")) > 0.4 ? 0x14000000 : 0x1CFFFFFF)); }
            else { d.setColor(on ? m3("secondaryContainer") : 0); d.setStroke(Math.max(1, dp(1)), m3("outlineVariant")); }
            b.setBackground(ripple(d, m3("onSurface")));
            b.setOnClickListener(v -> { if (k != cur) pick.accept(k); });
            pressMotion(b);
            LinearLayout.LayoutParams p = lp(-2, -2, 0);
            p.setMargins(first ? 0 : dp(2), 0, 0, 0);
            row.addView(b, p);
        }
        return row;
    }

    /** M3 navigation rail: icon in a pill indicator, label under it */
    View navRail() {
        LinearLayout rail = vbox();
        rail.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean labels = st.navLabels();
        rail.setPadding(0, dp(6), 0, dp(14));
        rail.addView(logoMark(52), new LinearLayout.LayoutParams(dp(52), dp(52)));
        View sp = new View(this);
        rail.addView(sp, lp(1, dp(14), 0));
        rail.addView(launchFab(), new LinearLayout.LayoutParams(dp(56), dp(56)));
        View sp2 = new View(this);
        rail.addView(sp2, lp(1, dp(14), 0));
        for (int i = 0; i < GROUPS.length; i++) {
            final int k = groupLast[i];
            boolean on = i == group(tab);
            LinearLayout item = vbox();
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(0, dp(6), 0, dp(labels ? 10 : 6));
            FrameLayout pill = new FrameLayout(this);
            pill.setBackground(ripple(st.glass() ? (on ? glassFill(0, 16) : rr(0, 16)) : rr(on ? m3("secondaryContainer") : 0, 16), m3("onSurface")));
            ImageView ic = iconView(GROUP_ICONS[i], on ? (st.glass() ? m3("primary") : m3("onSecondaryContainer")) : m3("onSurfaceVariant"), 24);
            if (on && navAnim && st.motion()) { ic.setScaleX(0.6f); ic.setScaleY(0.6f); ic.animate().scaleX(1.12f).scaleY(1.12f).setDuration(mt(420)).setInterpolator(spring()).start(); }
            pill.addView(ic, new FrameLayout.LayoutParams(-1, -1));
            if (i == 1 && storeWaiting > 0) {
                TextView b = text(String.valueOf(storeWaiting), 10, m3("onError"));
                b.setGravity(Gravity.CENTER);
                b.setTypeface(medium());
                b.setBackground(rr(m3("error"), 8));
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP | Gravity.END);
                bp.setMargins(0, dp(1), dp(8), 0);
                pill.addView(b, bp);
            }
            item.addView(pill, new LinearLayout.LayoutParams(dp(56), dp(32)));
            if (on) navPill(pill);
            if (labels) {
                TextView lb = text(GROUPS[i], 12, on ? m3("onSurface") : m3("onSurfaceVariant"));
                lb.setGravity(Gravity.CENTER);
                if (on) lb.setTypeface(medium());
                lb.setPadding(0, dp(4), 0, 0);
                item.addView(lb, lp(-1, -2, 0));
            }
            item.setOnClickListener(x -> goTab(k));
            pill.setOnClickListener(x -> goTab(k));
            pill.setTooltipText(GROUPS[i]);
            rail.addView(item, lp(-1, -2, 0));
        }
        navAnim = false;
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(true);
        sv.addView(rail);
        return sv;
    }

    /** horizontal tab bar (Navigation: top / bottom): icon + label pills in a scrolling row */
    View navBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams lpLogo = new LinearLayout.LayoutParams(dp(40), dp(40));
        lpLogo.setMargins(dp(4), 0, dp(12), 0);
        bar.addView(logoMark(40), lpLogo);
        boolean labels = st.navLabels();
        for (int i = 0; i < GROUPS.length; i++) {
            final int k = groupLast[i];
            boolean on = i == group(tab);
            TextView b = text(labels ? GROUPS[i] : "", 14, on ? m3("onSecondaryContainer") : m3("onSurfaceVariant"));
            if (on) b.setTypeface(medium());
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setCompoundDrawablesRelative(icon(GROUP_ICONS[i], on ? m3("onSecondaryContainer") : m3("onSurfaceVariant"), 20), null, null, null);
            b.setCompoundDrawablePadding(labels ? dp(8) : 0);
            b.setPadding(dp(labels ? 14 : 12), dp(8), dp(labels ? 16 : 12), dp(8));
            b.setBackground(ripple(st.glass() ? (on ? glassFill(0, 18) : rr(0, 18)) : rr(on ? m3("secondaryContainer") : 0, 18), m3("onSurface")));
            b.setOnClickListener(x -> goTab(k));
            b.setTooltipText(GROUPS[i]);
            pressMotion(b);
            if (on) navPill(b);
            LinearLayout.LayoutParams p = lp(-2, -2, 0);
            p.setMargins(dp(2), 0, dp(2), 0);
            bar.addView(b, p);
            if (on) { final View fv = b; bar.post(() -> { View sv = (View) bar.getParent(); if (sv instanceof android.widget.HorizontalScrollView) ((android.widget.HorizontalScrollView) sv).smoothScrollTo(Math.max(0, fv.getLeft() - dp(80)), 0); }); }
        }
        navAnim = false;
        android.widget.HorizontalScrollView sv = new android.widget.HorizontalScrollView(this);
        sv.setHorizontalScrollBarEnabled(false);
        sv.addView(bar);
        FrameLayout box = new FrameLayout(this);
        pane(box, 28);
        box.addView(sv, new FrameLayout.LayoutParams(-1, -2));
        return box;
    }

    Widgets.Logo logoMark(int sizeDp) {
        Widgets.Logo l = new Widgets.Logo(this, m3("primaryContainer"), m3("onPrimaryContainer"), st.motion() && st.bgAnimate());
        l.speed = st.motionSpeed();
        l.setTooltipText("vrfrida");
        return l;
    }

    /** M3 FAB on the rail: Launch + inject the selected game (corners morph round under the pointer) */
    View launchFab() {
        FrameLayout f = new FrameLayout(this);
        boolean ok = sel != null;
        GradientDrawable d = st.glass() ? glassFill(ok ? m3("primary") : 0, 8) : rr(ok ? m3("primaryContainer") : m3("surfaceContainerHigh"), 16);
        int ink = st.glass() ? (ok ? m3("onPrimary") : m3("onSurface")) : ok ? m3("onPrimaryContainer") : m3("onSurfaceVariant");
        f.setBackground(ripple(d, ink));
        f.addView(iconView("play", ink, 26), new FrameLayout.LayoutParams(-1, -1));
        f.setTooltipText(ok ? (rootOk ? "Launch + inject " : "Launch ") + sel.label : "pick a game first");
        f.setClickable(true);
        f.setFocusable(true);
        f.setOnClickListener(v -> { if (sel != null) launchAndInject(); else goTab(0); });
        f.setElevation(dp(3));
        pressMotion(f);
        return f;
    }

    // ---------------------------------------------------------------- progress (M3 linear progress indicator)
    LinearProgress topProgress;
    volatile float progressValue = Float.NaN;   // NaN = none, < 0 = indeterminate, 0..1 = determinate

    /** show the top bar: <0 indeterminate, 0..1 done fraction, NaN = only while busy / loading */
    void progress(float p) { progressValue = p; ui.post(this::showProgress); }

    void showProgress() {
        if (topProgress == null) return;
        float p = progressValue;
        if (Float.isNaN(p) && (busy || storeLoading)) p = -1;
        topProgress.set(p);
        if (loadingView != null) {
            boolean on = !Float.isNaN(p);
            if (on != (loadingView.getVisibility() == View.VISIBLE)) {
                loadingView.setVisibility(on ? View.VISIBLE : View.GONE);
                if (on && st.motion()) { loadingView.setScaleX(0.3f); loadingView.setScaleY(0.3f); loadingView.animate().scaleX(1f).scaleY(1f).setDuration(mt(420)).setInterpolator(spring()).start(); }
            }
        }
    }
    Widgets.Loading loadingView;

    final class LinearProgress extends View {
        float value = Float.NaN;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final long t0 = Widgets.T0;
        LinearProgress() { super(MainActivity.this); }
        void set(float v) { value = v; setVisibility(Float.isNaN(v) ? View.INVISIBLE : View.VISIBLE); invalidate(); }
        @Override protected void onDraw(Canvas c) {
            if (Float.isNaN(value)) return;
            float w = getWidth(), h = getHeight(), r = h / 2, gap = dp(4);
            paint.setColor(m3("secondaryContainer"));
            if (value >= 0) {
                float x = Math.max(h, w * Math.min(1, value));
                paint.setColor(m3("primary"));
                c.drawRoundRect(0, 0, x, h, r, r, paint);
                paint.setColor(m3("secondaryContainer"));
                if (x + gap < w) c.drawRoundRect(x + gap, 0, w, h, r, r, paint);
            } else {
                // indeterminate: a bar that grows / slides across, track in the gaps
                float t = ((System.currentTimeMillis() - t0) % 1800) / 1800f;
                float a = w * (float) Math.max(0, Math.min(1, (t - 0.0) * 1.6 - 0.3)), b = w * (float) Math.min(1, t * 1.6);
                c.drawRoundRect(0, 0, w, h, r, r, paint);
                paint.setColor(m3("primary"));
                if (b - a > h) c.drawRoundRect(a, 0, b, h, r, r, paint);
                postInvalidateOnAnimation();
            }
        }
    }

    void goTab(int k) {
        if (tab == k) return;
        flushSave();
        if (tabScroll != null) scrollY[tab] = tabScroll.getScrollY();
        if (st.motion() && curNavPill != null && curNavPill.isAttachedToWindow()) { curNavPill.getLocationOnScreen(navPillFromLoc); pendingPillSlide = true; }
        motionDir = k > tab ? 1 : -1;
        tab = k;
        groupLast[group(k)] = k;
        sfx.tab(k);
        animateNext = true; navAnim = true;
        build(true);
    }

    // ---------------------------------------------------------------- Games tab
    View gamesTab() {
        LinearLayout split = new AdaptiveRow(dp(760));
        split.setGravity(Gravity.TOP);
        LinearLayout left = vbox();
        pane(left, 28);
        left.setPadding(dp(12), dp(12), dp(12), dp(12));
        EditText q = new EditText(this);
        q.setSingleLine(true);
        q.setHint("search games");
        q.setText(search);
        q.setTextSize(15 * st.scale());
        q.setTextColor(m3("onSurface"));
        q.setHintTextColor(m3("onSurfaceVariant"));
        q.setTypeface(st.typeface(false));
        q.setBackground(st.glass() ? glassFill(0, 14) : rr(m3("surfaceContainerHigh"), 28));
        q.setPadding(dp(20), dp(14), dp(20), dp(14));
        q.setCompoundDrawablesRelative(icon("search", m3("onSurfaceVariant"), 22), null, null, null);
        q.setCompoundDrawablePadding(dp(12));
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { search = s.toString(); applySearch(); }   // no rebuild: keeps the keyboard up
        });
        left.addView(q, lpm(-1, -2, 0, 2));
        gameList = vbox();
        left.addView(gameList);
        fillGameList();
        split.addView(left, lpm(0, -2, 0.9f, 0));
        View gap = new View(this);
        split.addView(gap, lp(Math.round(dp(12) * st.density()), Math.round(dp(12) * st.density()), 0));
        View det = gameDetail();
        pane(det, 28);
        det.setPadding(dp(24), dp(22), dp(24), dp(24));
        split.addView(det, lp(0, -2, 1.6f));
        return split;
    }

    TextView noMatch;
    boolean scanDone;                     // the first games scan finished (until then the list shows a skeleton)

    /** builds a row for every game once; the search box only shows / hides them (applySearch) */
    void fillGameList() {
        if (gameList == null) return;
        gameList.removeAllViews();
        rowOf.clear();
        noMatch = null;
        List<Game> snapshot;
        synchronized (games) { snapshot = new ArrayList<>(games); }
        if (snapshot.isEmpty()) {
            if (!scanDone) gameList.addView(new Widgets.Shimmer(this, 5, true, m3("surfaceContainerHigh"), m3("surfaceContainerHighest")));   // first scan still running
            else gameList.addView(text("no Unity il2cpp games found", 14, col("TextDisabled")));
            return;
        }
        for (Game g : snapshot) {
            View row = gameRow(g);
            rowOf.put(g.ai.packageName, row);
            gameList.addView(row);
        }
        applySearch();
    }

    void applySearch() {
        if (gameList == null) return;
        List<Game> snapshot;
        synchronized (games) { snapshot = new ArrayList<>(games); }
        if (snapshot.isEmpty()) return;
        String s = search.trim().toLowerCase(Locale.US);
        int shown = 0;
        for (Game g : snapshot) {
            View row = rowOf.get(g.ai.packageName);
            if (row == null) { fillGameList(); return; }   // the game list changed since the rows were built
            boolean on = s.isEmpty() || g.label.toLowerCase(Locale.US).contains(s) || g.ai.packageName.toLowerCase(Locale.US).contains(s);
            row.setVisibility(on ? View.VISIBLE : View.GONE);
            if (on) shown++;
        }
        if (shown == 0) {
            if (noMatch == null) { noMatch = text("", 14, col("TextDisabled")); gameList.addView(noMatch); }
            noMatch.setText("no game matches \"" + search + "\"");
            noMatch.setVisibility(View.VISIBLE);
        } else if (noMatch != null) noMatch.setVisibility(View.GONE);
    }

    View gameRow(Game g) {
        boolean s = g == sel;
        LinearLayout r = hbox();
        r.setGravity(Gravity.CENTER_VERTICAL);
        int onBg = s && !st.glass() ? m3("onSecondaryContainer") : m3("onSurface");
        // the picked game is a full pill (secondaryContainer, or frosted on glass); the rest sit straight on the pane
        GradientDrawable rb = s ? (st.glass() ? glassFill(0, 24) : rr(m3("secondaryContainer"), 40)) : rr(0, 16);
        r.setBackground(ripple(rb, onBg));
        r.setPadding(dp(12), Math.round(dp(8) * st.density()), dp(4), Math.round(dp(8) * st.density()));
        ImageView icon = new ImageView(this);
        if (g.icon != null) icon.setImageBitmap(g.icon);
        icon.setClipToOutline(true);
        GradientDrawable ib = rr(0xFF000000, s ? 30 : 12);
        icon.setBackground(ib);
        if (s && st.motion()) {   // icon morphs from rounded square to circle and tips over a little
            ib.setCornerRadius(dp(12 * st.corners()));
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(dp(12 * st.corners()), dp(22));
            va.setDuration(mt(520)); va.setInterpolator(spring());
            va.addUpdateListener(an -> { ib.setCornerRadius((float) an.getAnimatedValue()); icon.invalidateOutline(); });
            va.start();
            icon.animate().rotation(-6).setDuration(mt(520)).setInterpolator(spring()).start();
        } else if (s) icon.setRotation(-6);
        r.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout col = vbox();
        col.setPadding(dp(12), 0, 0, 0);
        TextView name = text(g.label, 15, onBg);
        name.setTypeface(medium());
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name);
        String st = g.injected ? "● menu loaded" : g.running ? "running" : g.outdated ? "repatch needed (patched by an older vrfrida)" : g.patched ? "patched (no root)" + (rootOk ? "" : "  ·  bridge " + g.bridge) : "bridge " + g.bridge;
        int sc = g.injected ? m3("success") : s ? M3.mix(onBg, m3("secondaryContainer"), 0.25) : g.outdated ? m3("warning") : g.running || g.bridge.equals("fresh") || g.patched ? m3("onSurfaceVariant") : m3("warning");
        col.addView(text(st, 12, sc));
        r.addView(col, lp(0, -2, 1));
        ImageView star = iconView(g.fav ? "star" : "star_border", g.fav ? m3("primary") : m3("onSurfaceVariant"), 22);
        star.setPadding(dp(10), dp(8), dp(10), dp(8));
        star.setBackground(ripple(rr(0, 20), m3("onSurface")));
        star.setOnClickListener(v -> {
            g.fav = !g.fav;
            dev.vrfrida.Settings.setFavorite(this, g.ai.packageName, g.fav);
            sfx.play(g.fav ? "on" : "off");
            synchronized (games) { sortGames(games); }
            reorderGames(g);
        });
        r.addView(star);
        r.setOnClickListener(v -> select(g));
        pressMotion(r);
        LinearLayout.LayoutParams p = lp(-1, -2, 0);
        p.setMargins(0, dp(1), 0, dp(1));
        r.setLayoutParams(p);
        return r;
    }

    final Map<String, View> rowOf = new java.util.HashMap<>();

    /**
     * refill the game list with the rows gliding from their old spots to the new ones (FLIP: remember the tops, refill,
     * start each row at its old offset, spring to 0). The (un)starred game lifts above the others while it travels
     */
    void reorderGames(Game hero) {
        if (gameList == null) return;
        Map<String, Integer> before = new java.util.HashMap<>();
        for (Map.Entry<String, View> e : rowOf.entrySet()) before.put(e.getKey(), e.getValue().getTop());
        fillGameList();
        if (!st.motion()) return;
        gameList.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                gameList.getViewTreeObserver().removeOnPreDrawListener(this);
                android.view.animation.Interpolator in = spring();
                for (Map.Entry<String, View> e : rowOf.entrySet()) {
                    Integer old = before.get(e.getKey());
                    View v = e.getValue();
                    if (old == null || old == v.getTop()) continue;
                    boolean isHero = e.getKey().equals(hero.ai.packageName);
                    v.setTranslationY(old - v.getTop());
                    long dur = mt(isHero ? 620 : 480);
                    if (isHero) {
                        v.setTranslationZ(dp(10));
                        v.setScaleX(1.04f); v.setScaleY(1.04f);
                        v.animate().translationY(0).scaleX(1f).scaleY(1f).translationZ(0).setDuration(dur).setInterpolator(in).start();
                    } else {
                        v.animate().translationY(0).setStartDelay(mt(40)).setDuration(dur).setInterpolator(in).start();
                    }
                }
                View h = rowOf.get(hero.ai.packageName);
                if (h instanceof ViewGroup) {   // the star pops and spins
                    View star = ((ViewGroup) h).getChildAt(((ViewGroup) h).getChildCount() - 1);
                    star.setScaleX(0.4f); star.setScaleY(0.4f); star.setRotation(hero.fav ? -144 : 144);
                    star.animate().scaleX(1f).scaleY(1f).rotation(0).setDuration(mt(560)).setInterpolator(in).start();
                }
                return true;
            }
        });
    }

    TextView detailHeader;

    void refreshDetailHeader() {
        if (detailHeader != null && sel != null) detailHeader.setText(detailLine(sel));
        refreshFps();
    }

    TextView fpsView;
    void refreshFps() {
        if (fpsView == null || sel == null || !canReadLogs()) return;
        String t = FpsStats.text(FpsStats.load(FpsStats.file(sel.ai.packageName)));
        fpsView.setText(t.isEmpty() ? "FPS: nothing yet. Turn on \"Start with Launch\" in the Logcat tab, then play for a minute." : "FPS of the last runs (worst = the slowest 5% of the time)\n" + t);
    }

    String detailLine(Game g) {
        return g.ai.packageName + "   ·   bridge " + g.bridge + (g.patched ? "   ·   patched" : "") + (g.injected ? "   ·   menu loaded" : g.running ? "   ·   running" : "");
    }

    View gameDetail() {
        LinearLayout d = vbox();
        if (sel == null) { d.addView(text("pick a game", 15, col("TextDisabled"))); return d; }
        LinearLayout hero = hbox();
        hero.setGravity(Gravity.CENTER_VERTICAL);
        Widgets.Cookie ck = new Widgets.Cookie(this, sel.icon, sel.label.isEmpty() ? "?" : sel.label.substring(0, 1).toUpperCase(Locale.US),
                m3("primaryContainer"), m3("onPrimaryContainer"), st.motion() && st.bgAnimate());
        ck.speed = st.motionSpeed();
        hero.addView(ck, new LinearLayout.LayoutParams(dp(84), dp(84)));
        heroIcon = ck;
        LinearLayout ht = vbox();
        ht.setPadding(dp(20), 0, 0, 0);
        TextView t = text(sel.label, 32, m3("onSurface"));
        t.setLetterSpacing(-0.015f);
        ht.addView(t);
        heroTitle = t;
        detailHeader = text(detailLine(sel), 13, m3("onSurfaceVariant"));
        ht.addView(detailHeader);
        hero.addView(ht, lp(0, -2, 1));
        d.addView(hero);

        LinearLayout r1 = hbox();
        r1.setPadding(0, dp(8), 0, 0);
        View launch = splitButton(rootOk ? "Launch + inject" : "Launch", "play", v -> launchAndInject(),
                rootOk ? new String[]{"Inject now (game already open)", "Launch (no menu)", "Unload menu"} : null, new String[]{"bolt", "play", "stop"},
                new Runnable[]{this::injectNow, this::launchNoMenu, () -> job("unload", g -> core.stopInjector(g.ai.packageName, true))});
        launchLabel = rootOk ? "Launch + inject" : "Launch";
        launchBtn = (TextView) ((ViewGroup) launch).getChildAt(0);
        if (launchText != null) launchBtn.setText(launchText);   // a launch still going on when the tab was rebuilt
        r1.addView(launch, lpm(0, -2, 1.6f, 3));
        if (rootOk) r1.addView(withIcon(dangerButton("Unload menu", v -> job("unload", g -> core.stopInjector(g.ai.packageName, true))), "stop"), lpm(0, -2, 1, 3));
        d.addView(r1);
        LinearLayout r2 = hbox();
        r2.addView(button("Plugins ›", false, v -> goTab(1), false), lpm(0, -2, 1, 3));
        r2.addView(button("Menu look ›", false, v -> { lookScope = cfg.followGlobal ? 0 : 1; goTab(3); }, false), lpm(0, -2, 1, 3));
        if (rootOk) r2.addView(withIcon(button("Rebuild bridge", false, v -> job("rebuild bridge", g -> Bridge.ensure(this, g.ai, true, this::log)), true), "build"), lpm(0, -2, 1, 3));
        d.addView(r2);

        if (!rootOk) {
            TextView w = text("No root: Launch just opens the game. For the menu use Patch + install below (then Launch loads it by itself).", 13, col("NotifWarn"));
            w.setPadding(0, dp(6), 0, 0);
            d.addView(w);
        }
        d.addView(section("No root (Frida Gadget)"));
        LinearLayout r3 = hbox();
        r3.addView(withIcon(button(sel.patched ? "Repatch + update" : "Patch + install", !rootOk, v -> patchAndInstall(), true), "build"), lpm(0, -2, 1.4f, 3));
        r3.addView(withIcon(button("Update mods", false, v -> job("update mods (no root)", g -> noRoot.updateAgent(core, g.ai, cfg), false), true), "sync"), lpm(0, -2, 1, 3));
        d.addView(r3);
        if (sel.outdated) {
            TextView w = text("Repatch needed: this game was patched by " + (sel.patchVer < 0 ? "an older vrfrida (from before patches were marked)" : "vrfrida v" + sel.patchVer)
                    + ", the app is v" + NoRoot.appVersion(this) + ". Its menu misses the newer fixes until you press Repatch + update (keeps game data).", 13, col("NotifWarn"));
            w.setPadding(0, dp(4), 0, dp(2));
            d.addView(w);
        }
        TextView nr = text(sel.patched
                ? "Patched: " + (NoRoot.isPatched(sel.ai) ? "the menu starts by itself" : "your libs start by themselves") + " in this game. Repatch after changing plugins / menu or after a store update (installs as an update, keeps game data)."
                : "Copies the game, adds Frida Gadget + the menu, re-signs it and installs it. The first time the store copy is uninstalled (Android deletes its local data; online saves stay). Uses Menu Delay and V8 from below.", 12, col("TextDisabled"));
        nr.setPadding(0, dp(2), 0, 0);
        d.addView(nr);
        String pkg = sel.ai.packageName;
        d.addView(libsBox(pkg));

        d.addView(section("Launch options"));
        d.addView(row("Menu Delay (s)", slider(cfg.delay, 0, 120, 0, v -> { cfg.delay = (int) Math.round(v); cfg.save(this, pkg); })));
        d.addView(row("Synced look", checkbox(cfg.followGlobal, "use the All games look from the Menu Look tab", v -> { cfg.followGlobal = v; cfg.save(this, pkg); })));
        if (rootOk) d.addView(row("Auth spoof", checkbox(cfg.authSpoof, "spoof root in appsafety so games authenticate (needed by most)", v -> { cfg.authSpoof = v; cfg.save(this, pkg); if (!v && rootOk) io.execute(() -> core.stopSpoof(true)); })));
        d.addView(row("V8 Runtime", checkbox(cfg.v8, "faster than quickjs for heavy hooks", v -> { cfg.v8 = v; cfg.save(this, pkg); })));
        d.addView(row("Push Sounds", checkbox(cfg.sounds, "soundboard clips, converted on the headset", v -> { cfg.sounds = v; cfg.save(this, pkg); })));
        d.addView(row("Push Patterns", checkbox(cfg.patterns, "menu background pictures", v -> { cfg.patterns = v; cfg.save(this, pkg); })));

        d.addView(section("Sounds (every game)"));
        LinearLayout rs = hbox();
        rs.addView(withIcon(button("Add sounds", true, v -> pickSounds(), true), "upload"), lpm(0, -2, 1, 3));
        rs.addView(withIcon(button("Manage", false, v -> soundManager(), false), "article"), lpm(0, -2, 1, 3));
        rs.addView(withIcon(button("Push to all games", false, v -> io.execute(this::pushSoundsNow), true), "sync"), lpm(0, -2, 1, 3));
        d.addView(rs);
        TextView sn = text(soundCount() + " sound(s) in " + Paths.SOUNDS + ". Pick mp3 / ogg / wav / m4a files from the headset: they're converted and copied into every game's soundboard (root or no root: without root it uses the game's Android/obb folder, so allow Install unknown apps).", 12, col("TextDisabled"));
        sn.setPadding(0, dp(2), 0, 0);
        d.addView(sn);
        d.addView(row("Clip length (s)", slider(Sounds.maxSec, 0, 60, 0, v -> {
            int n = (int) Math.round(v);
            if (n == Sounds.maxSec) return;
            Sounds.maxSec = n;
            dev.vrfrida.Settings.prefs(this).edit().putInt("soundMaxSec", n).apply();
        })));
        TextView cl = text("Keep only the first N seconds of every sound, 0 = whole file. Full songs take ~3 MB a minute per game; a soundboard rarely needs more than 15 s. Press Push to all games after changing it.", 12, col("TextDisabled"));
        cl.setPadding(0, dp(2), 0, 0);
        d.addView(cl);
        d.addView(row("Mic soundboard", checkbox(Core.micGames.contains(pkg), "play your sounds through your mic in this game (menu \u203a Plugins \u203a mic soundboard). Copies your sounds into it", v -> {
            Core.setMicGame(this, pkg, v);
            io.execute(this::pushSoundsNow);   // on: copies the sounds in, off: removes them
        })));
        d.addView(section("Fonts (every game)"));
        LinearLayout rf = hbox();
        rf.addView(withIcon(button("Font library", false, v -> fontManager(), false), "article"), lpm(0, -2, 1, 3));
        d.addView(rf);
        TextView fn = text(fontFiles().size() + " font(s) in " + Paths.FONTS + ". The menu fills it (Text & Spacing > Save Fonts From This Game / Download Font) and shares it with every game.", 12, col("TextDisabled"));
        fn.setPadding(0, dp(2), 0, 0);
        d.addView(fn);

        d.addView(section("Launch stats"));
        TextView ls = text(Stats.line(this, pkg), 13, col("Text"));
        d.addView(ls);
        TextView lsn = text("Crashes count a tombstone written while the menu was loaded (closing the game isn't one). A bridge counts as good once the menu stays loaded for a minute.", 12, col("TextDisabled"));
        lsn.setPadding(0, dp(2), 0, 0);
        d.addView(lsn);
        fpsView = text("", 13, col("Text"));
        fpsView.setPadding(0, dp(8), 0, 0);
        d.addView(fpsView);
        refreshFps();
        LinearLayout rl = hbox();
        rl.addView(button("Reset stats", false, v -> { Stats.reset(this, pkg); FpsStats.file(pkg).delete(); rebuild(); }, false), lpm(-2, -2, 0, 3));
        d.addView(rl);

        d.addView(section("Log"));
        miniLog = text("", 12, col("Text"));
        miniLog.setTypeface(Typeface.MONOSPACE);
        miniLog.setBackground(rr(m3("surfaceContainerLowest"), 12));
        miniLog.setPadding(dp(10), dp(8), dp(10), dp(8));
        miniLog.setOnClickListener(v -> goTab(4));
        LinearLayout.LayoutParams lp = lp(-1, -2, 0);
        lp.setMargins(0, dp(4), 0, 0);
        d.addView(miniLog, lp);
        return d;
    }

    // ---------------------------------------------------------------- Plugins tab
    /** the comment line under the game: / soundboard: lines, as a one-line description */
    static String pluginDesc(File f) {
        for (String l : Files.head(f, 12).split("\n")) {
            String s = l.trim();
            if (!s.startsWith("//") && !s.startsWith("*") && !s.startsWith("/*")) continue;
            s = s.replaceAll("^(/\\*+|\\*+|//+)\\s*", "").trim();
            if (s.isEmpty() || s.matches("(?i)^(games?|soundboard)\\s*[:=].*") || s.matches("^[╔╗╚╝═║\\s]*$")) continue;
            s = s.replaceAll("[║╔╗╚╝]", "").trim();
            if (s.length() > 110) s = s.substring(0, 107) + "...";
            return s;
        }
        return "";
    }

    View pluginsTab() {
        LinearLayout d = vbox();
        if (sel == null) { d.addView(text("pick a game in the Games tab first", 15, col("TextDisabled"))); return d; }
        String pkg = sel.ai.packageName;
        List<File> mine = Core.pluginsFor(pkg, null, null);
        Set<String> mineNames = new java.util.HashSet<>();
        for (File f : mine) mineNames.add(f.getName());
        int on = 0;
        for (File f : mine) if (!cfg.disabledPlugins.contains(f.getName())) on++;

        TextView t = text(sel.label, 20, m3("onSurface"));
        d.addView(t);
        LinearLayout head = hbox();
        head.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        head.addView(button("All on", false, v -> { cfg.disabledPlugins.clear(); cfg.save(this, pkg); rebuild(); }, false), lpm(-2, -2, 0, 3));
        head.addView(button("All off", false, v -> { for (File f : mine) cfg.disabledPlugins.add(f.getName()); cfg.save(this, pkg); rebuild(); }, false), lpm(-2, -2, 0, 3));
        d.addView(head);
        TextView h = text(on + " of " + mine.size() + " on for this game. Changes apply on the next Launch / Inject (plugins you turn off are removed from the game then)."
                + (sel.injected ? " The menu is running now: unload + inject again to apply." : ""), 13, col("TextDisabled"));
        h.setPadding(dp(4), dp(4), 0, 0);
        d.addView(h);

        d.addView(section("For " + sel.label));
        if (mine.isEmpty()) d.addView(text("no plugin has a \"// game: " + pkg + "\" line. The menu's built-in tabs still work.", 14, col("TextDisabled")));
        for (File f : mine) {
            String n = f.getName();
            boolean enabled = !cfg.disabledPlugins.contains(n);
            String desc = pluginDesc(f);
            d.addView(row(n.replaceAll("\\.js$", ""), checkbox(enabled, (desc.isEmpty() ? "" : desc + "   ") + "(" + Math.max(1, f.length() / 1024) + " KB)", v -> {
                if (v) cfg.disabledPlugins.remove(n); else cfg.disabledPlugins.add(n);
                cfg.save(this, pkg);
            })));
        }

        List<String> others = new ArrayList<>();
        for (File f : Core.allPlugins()) if (!mineNames.contains(f.getName())) {
            List<String> gs = Core.pluginGames(f);
            others.add(f.getName() + "   ·   " + (gs.isEmpty() ? "no game line" : "for " + String.join(", ", gs)));
        }
        Collections.sort(others);
        if (!others.isEmpty()) {
            d.addView(section("Other games (" + others.size() + ")"));
            TextView o = text(String.join("\n", others), 13, col("TextDisabled"));
            o.setPadding(dp(6), dp(6), 0, 0);
            d.addView(o);
        }
        TextView w = text("Plugin files live in " + Paths.PLUGINS + " (vrfrida.py --sync on the PC updates them) and " + Paths.STORE_PLUGINS + " (Store tab).", 12, col("TextDisabled"));
        w.setPadding(dp(4), dp(10), 0, 0);
        d.addView(w);
        return d;
    }

    // ---------------------------------------------------------------- Store tab
    /** official plugins update by themselves at most every 6 h; community updates only get counted (they need review) */
    void autoStoreUpdate() {
        SharedPreferences sp = dev.vrfrida.Settings.prefs(this);
        long now = System.currentTimeMillis();
        if (Store.repo(this).isEmpty() || now - sp.getLong("storeCheckedAt", 0) < 6 * 3600_000L) return;
        sp.edit().putLong("storeCheckedAt", now).apply();
        new Thread(() -> { int w = store.autoUpdate(); ui.post(() -> { storeWaiting = w; rebuild(); }); }).start();
    }

    void loadStore() {
        if (storeLoading) return;
        storeLoading = true;
        showProgress();
        new Thread(() -> {
            store.refresh();
            int w = store.updates(false).size();
            ui.post(() -> { storeLoading = false; storeWaiting = w; showProgress(); refreshTab(2); });
        }).start();
    }

    int sevColor(String sev) { return sev.equals("high") ? col("NotifError") : sev.equals("medium") ? col("NotifWarn") : col("TextDisabled"); }

    /** M3 label chip: container color + on-container text */
    TextView badge(String s, String container, String on) { return badge(s, container, on, null); }

    TextView badge(String s, String container, String on, String iconName) {
        TextView b = text(s, 11, m3(on));
        if (iconName != null) { b.setCompoundDrawablesRelative(icon(iconName, m3(on), 14), null, null, null); b.setCompoundDrawablePadding(dp(4)); b.setGravity(Gravity.CENTER_VERTICAL); }
        b.setTypeface(medium());
        b.setLetterSpacing(0.04f);
        b.setPadding(dp(8), dp(3), dp(8), dp(3));
        b.setBackground(rr(m3(container), 8));
        return b;
    }

    View storeTab() {
        LinearLayout d = vbox();
        LinearLayout head = hbox();
        head.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        head.addView(withIcon(button(storeLoading ? "Loading..." : "Refresh list", false, v -> loadStore(), false), "sync"), lpm(-2, -2, 0, 3));
        head.addView(withIcon(button("Upload a plugin", false, v -> uploadDialog(), false), "upload"), lpm(-2, -2, 0, 3));
        d.addView(head);

        List<Store.Plugin> idx = store.index;
        if (idx == null || System.currentTimeMillis() - store.indexAt > 10 * 60_000L) loadStore();
        if (idx == null) {
            TextView l = text(store.error.isEmpty() ? "Loading plugins from github.com/" + Store.repo(this) + "..." : "Couldn't load the store: " + store.error, 14, store.error.isEmpty() ? m3("onSurfaceVariant") : m3("error"));
            l.setPadding(dp(4), dp(16), 0, dp(10));
            d.addView(l);
            if (store.error.isEmpty()) d.addView(new Widgets.Shimmer(this, 4, false, m3("surfaceContainerHigh"), m3("surfaceContainerHighest")));
            return d;
        }
        String[] filters = {sel != null ? "For " + sel.label : "For the selected game", "All games"};
        if (sel == null) storeFilter = 1;
        d.addView(row("Show", combo(filters, storeFilter, k -> { storeFilter = k; rebuild(); })));
        TextView h = text(idx.size() + " plugins. OFFICIAL = made by idiotthemodder, updates by itself. COMMUNITY = uploaded by anyone, NOT checked: read the code before you install. Installed plugins load on the next Launch / Inject.", 13, col("TextDisabled"));
        h.setPadding(dp(4), dp(6), 0, 0);
        d.addView(h);

        List<Store.Plugin> ups = store.updates(null);
        if (!ups.isEmpty()) {
            d.addView(section("Updates (" + ups.size() + ")"));
            for (Store.Plugin p : ups) d.addView(pluginCard(p));
        }
        List<Store.Plugin> shown = new ArrayList<>();
        for (Store.Plugin p : idx) if (!ups.contains(p) && (storeFilter == 1 || sel == null || p.forGame(sel.ai.packageName))) shown.add(p);
        shown.sort((a, b) -> a.trusted != b.trusted ? (a.trusted ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
        d.addView(section(storeFilter == 0 && sel != null ? "For " + sel.label + " (" + shown.size() + ")" : "All plugins (" + shown.size() + ")"));
        if (shown.isEmpty()) d.addView(text(storeFilter == 0 ? "nothing for this game yet. Try \"All games\", or upload one." : "the store is empty", 14, col("TextDisabled")));
        for (Store.Plugin p : shown) d.addView(pluginCard(p));
        List<Store.Installed> other = store.notInIndex();
        if (!other.isEmpty()) d.addView(section("Installed, not in the store (" + other.size() + ")"));
        for (Store.Installed i : other) d.addView(row(i.name, withIcon(dangerButton("Remove", v -> storeJob("remove", () -> store.remove(i.id))), "delete")));
        return d;
    }

    LinearLayout storeCard() {
        LinearLayout c = vbox();
        c.setBackground(rr(m3("surfaceContainerLow"), 16));
        c.setPadding(dp(16), dp(14), dp(14), dp(12));
        LinearLayout.LayoutParams cp = lp(-1, -2, 0);
        cp.setMargins(0, dp(6), 0, 0);
        c.setLayoutParams(cp);
        return c;
    }

    View pluginCard(Store.Plugin p) {
        LinearLayout c = storeCard();
        Store.Installed inst = store.installedOf(p.id);
        boolean hasUpdate = inst != null && !inst.version.equals(p.version);

        LinearLayout top = hbox();
        TextView n = text(p.name, 17, m3("onSurface"));
        n.setTypeface(medium());
        top.addView(n);
        LinearLayout.LayoutParams bp = lp(-2, -2, 0);
        bp.setMargins(dp(8), 0, 0, 0);
        top.addView(p.trusted ? badge("OFFICIAL", "successContainer", "onSuccessContainer", "check") : badge("COMMUNITY · UNTRUSTED", "errorContainer", "onErrorContainer", "warning"), bp);
        if (inst != null) { LinearLayout.LayoutParams ip = lp(-2, -2, 0); ip.setMargins(dp(6), 0, 0, 0); top.addView(badge(hasUpdate ? "UPDATE" : "INSTALLED", "primaryContainer", "onPrimaryContainer"), ip); }
        c.addView(top);
        if (!p.desc.isEmpty()) { TextView ds = text(p.desc, 13, col("Text")); ds.setPadding(0, dp(3), 0, 0); c.addView(ds); }
        String meta = (p.games.isEmpty() ? "no game line" : "for " + String.join(", ", p.games)) + "  ·  by " + (p.author.isEmpty() ? "?" : p.author)
                + "  ·  " + p.files.size() + (p.files.size() == 1 ? " file" : " files") + ", " + Math.max(1, p.size() / 1024) + " KB  ·  " + p.updated;
        TextView m = text(meta, 12, col("TextDisabled"));
        m.setPadding(0, dp(2), 0, 0);
        c.addView(m);
        TextView sc = text("scan: " + p.high + " high · " + p.medium + " medium · " + p.low + " low", 12, p.high > 0 ? col("NotifError") : p.medium > 0 ? col("NotifWarn") : col("TextDisabled"));
        c.addView(sc);
        String[] tv = sel == null ? null : p.tested.get(sel.ai.packageName);
        if (tv != null) try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(sel.ai.packageName, 0);
            boolean newer = pi.getLongVersionCode() > Long.parseLong(tv[0]);
            c.addView(text(newer ? "last tested on " + sel.label + " " + tv[1] + ", you have " + pi.versionName + ": it may not work right" : "tested on " + sel.label + " " + tv[1], 12, newer ? col("NotifWarn") : col("TextDisabled")));
        } catch (Exception ignored) {}     // game gone, or a broken number in the index

        LinearLayout btns = hbox();
        btns.setPadding(0, dp(6), 0, 0);
        if (inst == null) btns.addView(withIcon(button("Install", true, v -> startInstall(p), true), "download"), lpm(0, -2, 1, 3));
        else if (hasUpdate) btns.addView(withIcon(button("Update", true, v -> startInstall(p), true), "download"), lpm(0, -2, 1, 3));
        if (inst != null && !inst.prev.isEmpty()) btns.addView(withIcon(button("Go back", false, v -> confirm("Go back to the older version?",
                p.name + (inst.prevUpdated.isEmpty() ? " from before the last update" : " from " + inst.prevUpdated) + " comes back. The version you have now won't install by itself again, only a newer one will.", "Go back",
                () -> storeJob("going back", () -> store.rollback(p.id))), false), "refresh"), lpm(0, -2, 1, 3));
        btns.addView(withIcon(button("View code", false, v -> fetchThen(p, files -> showCode(p.name, files)), false), "code"), lpm(0, -2, 1, 3));
        if (inst != null) btns.addView(withIcon(dangerButton("Remove", v -> storeJob("remove", () -> store.remove(p.id))), "delete"), lpm(0, -2, 1, 3));
        c.addView(btns);
        return c;
    }

    /** download (sha-checked) on the bg thread, then run `then` on the ui thread */
    void fetchThen(Store.Plugin p, java.util.function.Consumer<Map<String, byte[]>> then) {
        if (busy) return;
        setBusy(true);
        setStatus("downloading " + p.name + "...");
        progress(0f);
        store.onProgress = this::progress;
        bg.execute(() -> {
            try {
                Map<String, byte[]> files = store.download(p);
                store.onProgress = null;
                ui.post(() -> { setBusy(false); setStatus("ready"); then.accept(files); });
            } catch (Exception e) {
                store.onProgress = null;
                log("store: download of " + p.name + " failed: " + e.getMessage());
                ui.post(() -> { setBusy(false); setStatus("download failed"); });
            }
        });
    }

    interface StoreJob { void run() throws Exception; }
    void storeJob(String what, StoreJob j) {
        bg.execute(() -> {
            try { j.run(); } catch (Exception e) { log("store: " + what + " failed: " + e.getMessage()); }
            ui.post(() -> { storeWaiting = store.updates(false).size(); rebuild(); });
        });
    }

    void startInstall(Store.Plugin p) {
        fetchThen(p, files -> {
            if (p.trusted) { doInstall(p, files); return; }
            String code, old;
            try { code = Store.jsText(files); } catch (Exception e) { log("store: " + e.getMessage()); return; }
            old = store.installedText(p.id);
            untrustedDialog(p, files, code, old);
        });
    }

    void doInstall(Store.Plugin p, Map<String, byte[]> files) {
        setBusy(true);
        bg.execute(() -> {
            try { store.install(p, files); } catch (Exception e) { log("store: install of " + p.name + " failed: " + e.getMessage()); }
            ui.post(() -> { setBusy(false); storeWaiting = store.updates(false).size(); rebuild(); });
        });
    }

    /** a themed dialog: content on top, buttons at the bottom */
    android.app.Dialog themedDialog(View content, View buttons) {
        OverlayDialog dl = new OverlayDialog();
        LinearLayout box = vbox();
        if (st.glass()) pane(box, 28); else box.setBackground(rr(m3("surfaceContainerHigh"), 28));
        box.setPadding(dp(24), dp(22), dp(24), dp(18));
        ScrollView sv = new ScrollView(this);
        sv.addView(content);
        box.addView(sv, lp(-1, 0, 1));
        if (buttons != null) { buttons.setPadding(0, dp(10), 0, 0); box.addView(buttons, lp(-1, -2, 0)); }
        dl.setCard(box, (int) (getResources().getDisplayMetrics().widthPixels * 0.8f), (int) (getResources().getDisplayMetrics().heightPixels * 0.85f));
        return dl;
    }

    /** lines in `now` that aren't in `before` (multiset), and how many went away */
    static String[] lineDiff(String before, String now) {
        Map<String, Integer> have = new java.util.HashMap<>();
        for (String l : before.split("\n")) have.merge(l, 1, Integer::sum);
        StringBuilder added = new StringBuilder();
        int nAdd = 0;
        for (String l : now.split("\n")) {
            Integer k = have.get(l);
            if (k != null && k > 0) have.put(l, k - 1);
            else { nAdd++; if (nAdd <= 80) added.append("+ ").append(l.length() > 160 ? l.substring(0, 160) + "..." : l).append('\n'); }
        }
        int nDel = 0;
        for (int v : have.values()) nDel += v;
        if (nAdd > 80) added.append("... and ").append(nAdd - 80).append(" more added lines (View code shows everything)\n");
        return new String[]{String.valueOf(nAdd), String.valueOf(nDel), added.toString()};
    }

    void untrustedDialog(Store.Plugin p, Map<String, byte[]> files, String code, String old) {
        boolean isUpdate = !old.isEmpty();
        LinearLayout v = vbox();
        ImageView wi = iconView("warning", m3("error"), 40);
        v.addView(wi, lp(-1, dp(48), 0));
        TextView warn = text("Not trusted", 24, m3("error"));
        warn.setGravity(Gravity.CENTER);
        v.addView(warn, lp(-1, -2, 0));
        TextView msg = text((isUpdate ? "Update for \"" : "\"") + p.name + (p.id.startsWith(Store.FROM_FILE) ? "\" came from a file on your headset" : "\" was uploaded by " + (p.author.isEmpty() ? "someone" : "\"" + p.author + "\""))
                + ", not by idiotthemodder. Nobody has checked that it is safe.\n\n"
                + "A plugin runs inside the game with the game's full access: your account in that game, its saves, and the internet. "
                + "A bad plugin can steal your account or ruin your saves.\n\n"
                + "DO NOT INSTALL ANYTHING BEFORE YOU HAVE LOOKED AT THE CODE YOURSELF (View code), and read the scan below."
                + (isUpdate ? " The code changed since you installed it: read what's new, an update can add malware to a plugin that was fine." : ""), 14, col("Text"));
        msg.setPadding(0, dp(8), 0, dp(4));
        v.addView(msg);

        List<Scanner.Finding> now = Scanner.scan(this, code);
        if (isUpdate) {
            Set<String> before = new java.util.HashSet<>();
            for (Scanner.Finding f : Scanner.scan(this, old)) before.add(f.id);
            String[] df = lineDiff(old, code);
            v.addView(section("What changed: +" + df[0] + " / -" + df[1] + " lines"));
            List<String> fresh = new ArrayList<>();
            for (Scanner.Finding f : now) if (!before.contains(f.id)) fresh.add("[" + f.sev.toUpperCase(Locale.US) + "] " + f.label);
            if (!fresh.isEmpty()) {
                TextView nf = text("NEW in this version:\n" + String.join("\n", fresh), 14, col("NotifError"));
                nf.setTypeface(Typeface.DEFAULT_BOLD);
                nf.setPadding(0, dp(4), 0, dp(4));
                v.addView(nf);
            }
            TextView add = text(df[2].isEmpty() ? "(only removed lines)" : df[2], 11, col("Text"));
            add.setTypeface(Typeface.MONOSPACE);
            add.setBackground(rrKey("FrameBg"));
            add.setPadding(dp(8), dp(6), dp(8), dp(6));
            v.addView(add);
        }

        int[] cnt = Scanner.counts(now);
        v.addView(section("Safety scan: " + cnt[0] + " high · " + cnt[1] + " medium · " + cnt[2] + " low"));
        if (now.isEmpty()) v.addView(text("The scan found none of the patterns it knows. That does NOT mean it is safe: it only knows patterns, and clever or hidden code gets past it. Still read the code.", 13, col("NotifWarn")));
        for (Scanner.Finding f : now) {
            TextView l = text("[" + f.sev.toUpperCase(Locale.US) + "]  " + f.label + "  (" + f.count + "x)", 14, sevColor(f.sev));
            l.setTypeface(Typeface.DEFAULT_BOLD);
            l.setPadding(0, dp(6), 0, 0);
            v.addView(l);
            v.addView(text(f.why, 12, col("TextDisabled")));
            if (!f.hits.isEmpty()) {
                TextView hits = text(String.join("\n", f.hits), 11, col("Text"));
                hits.setTypeface(Typeface.MONOSPACE);
                hits.setPadding(dp(8), dp(2), 0, 0);
                v.addView(hits);
            }
        }
        TextView tip = text("Red flags: sending data to the internet (Discord webhooks, Telegram, paste sites, raw IPs), running shell commands, eval / new Function, reading tokens or other apps' folders, obfuscated code (_0x names, long \\x.. strings, big base64 blobs). If you don't understand the code, don't install it.", 12, col("TextDisabled"));
        tip.setPadding(0, dp(10), 0, dp(6));
        v.addView(tip);
        final boolean[] ok = {false};
        LinearLayout btns = vbox();
        TextView[] go = new TextView[1];
        btns.addView(checkbox(false, "I read the code myself and I accept the risk", b -> { ok[0] = b; go[0].setEnabled(b); go[0].setAlpha(b ? 1f : 0.45f); }));
        LinearLayout r = hbox();
        r.setPadding(0, dp(8), 0, 0);
        android.app.Dialog[] dl = new android.app.Dialog[1];
        r.addView(button("View code", false, x -> showCode(p.name, files), false), lpm(0, -2, 1, 3));
        r.addView(button("Cancel", false, x -> dl[0].dismiss(), false), lpm(0, -2, 1, 3));
        go[0] = dangerButton(isUpdate ? "Install update" : "Install anyway", x -> { if (!ok[0]) return; dl[0].dismiss(); doInstall(p, files); });
        actions.remove(go[0]);
        go[0].setEnabled(false); go[0].setAlpha(0.45f);
        r.addView(go[0], lpm(0, -2, 1, 3));
        btns.addView(r);
        dl[0] = themedDialog(v, btns);
        dl[0].show();
    }

    void showCode(String title, Map<String, byte[]> files) {
        String code;
        try { code = Store.jsText(files); } catch (Exception e) { code = e.toString(); }
        LinearLayout v = vbox();
        TextView t = text(title + "  ·  " + code.split("\n").length + " lines", 16, col("Text"));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        v.addView(t);
        int cap = 250_000;
        TextView c = text(code.length() > cap ? code.substring(0, cap) + "\n\n... cut at 250 KB here. The full file is " + code.length() / 1024 + " KB: read it on a PC before trusting it." : code, 11, col("Text"));
        c.setTypeface(Typeface.MONOSPACE);
        c.setTextIsSelectable(true);
        c.setBackground(rrKey("FrameBg"));
        c.setPadding(dp(8), dp(6), dp(8), dp(6));
        v.addView(c);
        android.app.Dialog[] dl = new android.app.Dialog[1];
        LinearLayout r = hbox();
        r.addView(button("Close", true, x -> dl[0].dismiss(), false), lpm(0, -2, 1, 3));
        dl[0] = themedDialog(v, r);
        dl[0].show();
    }

    /**
     * M3 filled text field look for any EditText: surfaceContainerHighest, rounded top, an indicator line at the
     * bottom (primary + thicker while focused), M3 text / hint / cursor / selection colors and the app font
     */
    void m3Field(EditText e) {
        e.setTextSize(16 * st.scale());
        e.setTypeface(st.typeface(false));
        e.setTextColor(m3("onSurface"));
        e.setHintTextColor(m3("onSurfaceVariant"));
        e.setHighlightColor(m3("primary", 0.35f));
        GradientDrawable caret = new GradientDrawable();
        caret.setColor(m3("primary"));
        caret.setSize(dp(2), -1);
        if (android.os.Build.VERSION.SDK_INT >= 29) e.setTextCursorDrawable(caret);
        e.setPadding(dp(16), dp(14), dp(16), dp(14));
        Runnable paint = () -> {
            boolean f = e.hasFocus();
            float r = dp(12);
            GradientDrawable box = new GradientDrawable();
            box.setColor(st.glass() ? (M3.luminance(m3("surface")) > 0.4 ? 0x18000000 : 0x22FFFFFF) : m3("surfaceContainerHighest"));
            box.setCornerRadii(new float[]{r, r, r, r, dp(4), dp(4), dp(4), dp(4)});
            GradientDrawable line = new GradientDrawable();
            line.setColor(f ? m3("primary") : m3("onSurfaceVariant"));
            android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(new Drawable[]{box, line});
            ld.setLayerHeight(1, f ? dp(2) : Math.max(1, dp(1)));
            ld.setLayerGravity(1, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL);
            e.setBackground(ld);
        };
        paint.run();
        e.setOnFocusChangeListener((v, has) -> paint.run());
    }

    EditText field(String hint, String value, int maxLen) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint(hint);
        e.setText(value);
        m3Field(e);
        e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxLen)});
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { if (b != c) sfx.play(c > b ? "key" : "tick", 0.7f, c > b ? 1f : 0.8f); }
            @Override public void afterTextChanged(Editable s) {}
        });
        return e;
    }

    void uploadDialog() {
        List<File> cands = new ArrayList<>();
        for (File dir : new File[]{Paths.PLUGINS, new File(Paths.ROOT, "upload"), new File("/sdcard/Download")}) {
            File[] fs = dir.listFiles((x, n) -> n.toLowerCase(Locale.US).endsWith(".js"));
            if (fs != null) { java.util.Arrays.sort(fs); for (File f : fs) if (f.length() <= 600 * 1024) cands.add(f); }
        }
        LinearLayout v = vbox();
        TextView t = text("Upload a plugin", 22, m3("onSurface"));
        v.addView(t);
        v.addView(text("It goes into a review queue. If it's approved it shows up in the store for everyone as COMMUNITY (untrusted), with your code public. "
                + "Only upload your own work (or with the author's permission). Max 600 KB, and it needs a \"// game: <package>\" line near the top.", 13, col("TextDisabled")));
        if (cands.isEmpty()) {
            v.addView(text("\nNo .js files found. Put your plugin in " + Paths.PLUGINS + ", " + new File(Paths.ROOT, "upload") + " or /sdcard/Download.", 14, col("NotifWarn")));
            android.app.Dialog[] dl = new android.app.Dialog[1];
            LinearLayout r = hbox();
            r.addView(button("Close", true, x -> dl[0].dismiss(), false), lpm(0, -2, 1, 3));
            dl[0] = themedDialog(v, r);
            dl[0].show();
            return;
        }
        String[] labels = new String[cands.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = cands.get(i).getParentFile().getName() + "/" + cands.get(i).getName();
        int[] pick = {0};
        TextView gameInfo = text("", 13, col("TextDisabled"));
        EditText name = field("name shown in the store", "", 40);
        EditText desc = field("what it does (one line)", "", 300);
        EditText author = field("your name", dev.vrfrida.Settings.prefs(this).getString("storeAuthor", ""), 32);
        List<String> mineCommunity = new ArrayList<>();
        mineCommunity.add("(a new plugin)");
        if (store.index != null) for (Store.Plugin p : store.index) if (!p.trusted) mineCommunity.add(p.id);
        int[] upd = {0};
        Runnable onPick = () -> {
            File f = cands.get(pick[0]);
            List<String> gs = Core.pluginGames(f);
            gameInfo.setText(gs.isEmpty() ? "this file has no // game: line, the server will refuse it" : "for " + String.join(", ", gs) + "  ·  " + Math.max(1, f.length() / 1024) + " KB");
            if (name.getText().length() == 0) name.setText(f.getName().replaceAll("\\.js$", "").replace('_', ' '));
            if (desc.getText().length() == 0) desc.setText(pluginDesc(f));
        };
        View[] fileCombo = new View[1];
        LinearLayout fileRow = hbox();
        java.util.function.Consumer<Integer>[] setPick = new java.util.function.Consumer[1];
        setPick[0] = k -> { pick[0] = k; name.setText(""); desc.setText(""); onPick.run(); fileRow.removeAllViews(); fileRow.addView(combo(labels, k, setPick[0]), lp(-1, -2, 1)); };
        fileRow.addView(combo(labels, 0, setPick[0]), lp(-1, -2, 1));
        onPick.run();
        v.addView(row("File", fileRow));
        gameInfo.setPadding(dp(4), dp(2), 0, 0);
        v.addView(gameInfo);
        v.addView(row("Name", name));
        v.addView(row("Description", desc));
        v.addView(row("Author", author));
        LinearLayout updRow = hbox();
        java.util.function.Consumer<Integer>[] setUpd = new java.util.function.Consumer[1];
        setUpd[0] = k -> { upd[0] = k; updRow.removeAllViews(); updRow.addView(combo(mineCommunity.toArray(new String[0]), k, setUpd[0]), lp(-1, -2, 1)); };
        updRow.addView(combo(mineCommunity.toArray(new String[0]), 0, setUpd[0]), lp(-1, -2, 1));
        v.addView(row("Update of", updRow));
        android.app.Dialog[] dl = new android.app.Dialog[1];
        LinearLayout r = hbox();
        r.addView(button("Cancel", false, x -> dl[0].dismiss(), false), lpm(0, -2, 1, 3));
        r.addView(button("Submit for review", true, x -> {
            File f = cands.get(pick[0]);
            List<String> gs = Core.pluginGames(f);
            String nm = name.getText().toString().trim(), ds = desc.getText().toString().trim().replaceAll("[\\r\\n]+", " "), au = author.getText().toString().trim();
            if (gs.isEmpty()) { gameInfo.setText("add a \"// game: <package>\" line to the top of the file first"); return; }
            if (nm.length() < 2 || au.isEmpty()) { gameInfo.setText("name and author are needed"); return; }
            dev.vrfrida.Settings.prefs(this).edit().putString("storeAuthor", au).apply();
            String updates = upd[0] == 0 ? "" : mineCommunity.get(upd[0]);
            dl[0].dismiss();
            setStatus("uploading " + f.getName() + "...");
            new Thread(() -> {
                try {
                    String id = Store.submit(nm, gs.get(0), ds, au, updates, new String(Files.read(f), "UTF-8"));
                    log("store: uploaded " + f.getName() + " for review, upload id " + id + ". It shows up in the store once it's approved");
                    ui.post(() -> setStatus("uploaded (id " + id + "), waiting for review"));
                } catch (Exception e) {
                    log("store: upload failed: " + e.getMessage());
                    ui.post(() -> setStatus("upload failed: " + e.getMessage()));
                }
            }).start();
        }, false), lpm(0, -2, 1, 3));
        dl[0] = themedDialog(v, r);
        dl[0].show();
    }

    // ---------------------------------------------------------------- Menu Look tab
    View lookTab() {
        LinearLayout d = vbox();
        LinearLayout head = hbox();
        if (!rootOk) lookScope = 0;
        String[] scopes = sel != null && rootOk ? new String[]{"All games (synced)", sel.label + " only"} : new String[]{"All games (synced)"};
        View sc = combo(scopes, Math.min(lookScope, scopes.length - 1), i -> { flushSave(); lookScope = i; rebuild(); });
        d.addView(row("Editing", sc));
        d.addView(menuPreview());

        if (lookScope == 0 || sel == null) {
            TextView h = text("One look for every game: games with \"Synced look\" on (the default) get these settings copied into their menu on every Launch / Inject. Only what you change here is copied; mods and plugin settings in each game are kept.", 13, col("TextDisabled"));
            h.setPadding(dp(4), dp(4), 0, dp(4));
            d.addView(h);
            LinearLayout r = hbox();
            if (rootOk) r.addView(button("Apply to all games now", true, v -> applyLookToAll(), true), lpm(0, -2, 1.3f, 3));
            if (sel != null && rootOk) r.addView(button("Copy from " + sel.label, false, v -> copyLookFromGame(), true), lpm(0, -2, 1, 3));
            r.addView(button("Reset", false, v -> {
                try { globalCfg.root.put("menu", new JSONObject()); } catch (Exception ignored) {}
                globalChanged(true);
                log("synced look reset (games keep what they have until you change something and apply)");
            }, false), lpm(0, -2, 0.6f, 3));
            d.addView(r);
            String last = "";
            for (MenuCfg.Field f : globalCfg.all) {
                if (f.top) continue;                          // autoSave / remember stay per game
                if (!f.section.equals(last)) { d.addView(section(f.section)); last = f.section; }
                d.addView(row(f.label, editor(globalCfg, f, this::globalChanged)));
            }
        } else {
            LinearLayout r = hbox();
            r.addView(button("Reload", false, v -> { gameCfg = null; gameCfgState = "loading..."; rebuild(); loadGameCfg(sel); }, false), lpm(0, -2, 1, 3));
            r.addView(button("Reset to defaults", false, v -> resetGameCfg(), false), lpm(0, -2, 1, 3));
            d.addView(r);
            d.addView(text(Core.settingsPath(sel.ai.packageName), 12, col("TextDisabled")));
            if (cfg.followGlobal) {
                TextView w = text("This game uses the synced look, so the All games settings replace these on the next launch. Turn off \"Synced look\" on the Games tab to keep a separate look.", 13, col("NotifWarn"));
                w.setPadding(0, dp(6), 0, 0);
                d.addView(w);
            }
            if (sel.injected) {
                TextView w = text("The menu is running in this game and saves its own settings, so it can overwrite these. Unload it first, or change them in the game.", 13, col("NotifWarn"));
                w.setPadding(0, dp(6), 0, 0);
                d.addView(w);
            }
            if (gameCfg == null) { d.addView(text(gameCfgState, 14, col("TextDisabled"))); }
            else {
                String last = "";
                for (MenuCfg.Field f : gameCfg.all) {
                    if (!f.section.equals(last)) { d.addView(section(f.section)); last = f.section; }
                    d.addView(row(f.label, editor(gameCfg, f, restyle -> gameChanged(restyle))));
                }
            }
        }

        d.addView(section("This app"));
        d.addView(row("App theme, layout, sounds, cursor", withIcon(button("Open Customize", false, v -> goTab(TAB_CUSTOMIZE), false), "tune")));
        return d;
    }

    /** live preview of the menu look being edited (the menu's own background + colors) */
    View menuPreview() {
        FrameLayout f = new FrameLayout(this);
        MenuBgView bgv = new MenuBgView(this, look, new MenuBgView.Source() {
            @Override public MenuCfg cfg() { return shownCfg(); }
            @Override public Map<String, float[]> colors() { return menuColorsNow(); }
            @Override public boolean animate() { return animateBg(); }
        });
        f.addView(bgv, new FrameLayout.LayoutParams(-1, -1));
        Map<String, float[]> mc = menuColorsNow();
        LinearLayout over = vbox();
        over.setPadding(dp(18), dp(14), dp(18), dp(14));
        TextView a = text("Menu preview", 18, MenuLook.argb(mc.get("Text")));
        a.setTypeface(medium());
        over.addView(a);
        over.addView(text("theme: " + shownThemeId() + "  ·  this is how the in-game menu looks", 13, MenuLook.argb(mc.get("TextDisabled"))));
        f.addView(new MenuMock(shownCfg(), mc), new FrameLayout.LayoutParams(-1, dp(150), Gravity.TOP));
        f.addView(over, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        f.setClipToOutline(true);
        f.setBackground(rr(m3("surfaceContainerLowest"), 16));
        LinearLayout.LayoutParams p = lp(-1, dp(220), 0);
        p.setMargins(0, dp(10), 0, dp(4));
        f.setLayoutParams(p);
        return f;
    }

    /** a mini in-game menu (tab bar, a toggle, a slider, a button) drawn with the menu's own widget style, rounding,
     *  text size and colors, so Menu Look changes show what you get in game */
    final class MenuMock extends View {
        final MenuCfg cfg;
        final Map<String, float[]> mc;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF r = new android.graphics.RectF();

        MenuMock(MenuCfg cfg, Map<String, float[]> mc) { super(MainActivity.this); this.cfg = cfg; this.mc = mc; }

        int c(String k) { float[] v = mc.get(k); return v == null ? 0xFFFF00FF : MenuLook.argb(MenuLook.a(v, 1)); }
        int c(String k, float a) { float[] v = mc.get(k); return v == null ? 0xFFFF00FF : MenuLook.argb(v, a); }

        void box(float l, float t, float rr, float b, float rad, int col) { r.set(l, t, rr, b); p.setStyle(Paint.Style.FILL); p.setColor(col); canvas.drawRoundRect(r, rad, rad, p); }
        /** Liquid Glass: lit edge + sheen on the upper half */
        void rim(float l, float t, float rr, float b, float rad, float d) {
            box(l, t, rr, (t + b) / 2, rad, 0x14FFFFFF);
            r.set(l, t, rr, b); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.2f * d); p.setColor(0x59FFFFFF); canvas.drawRoundRect(r, rad, rad, p);
        }
        void label(String s, float x, float y, int col, boolean center, float size) {
            p.setStyle(Paint.Style.FILL); p.setColor(col); p.setTextSize(size); p.setTextAlign(center ? Paint.Align.CENTER : Paint.Align.LEFT);
            canvas.drawText(s, x, y - (p.descent() + p.ascent()) / 2, p);
        }
        Canvas canvas;

        @Override protected void onDraw(Canvas cv) {
            canvas = cv;
            float d = getResources().getDisplayMetrics().density, W = getWidth(), pad = 16 * d;
            boolean m3 = cfg.num("m3.ui") >= 1, glass = cfg.num("m3.ui") == 2;
            float rad = (float) (cfg.num("rounding") * 2 * d * 0.45), ts = (float) (cfg.num("fontSize") * d * 0.8);
            p.setTypeface(medium());
            // tab bar
            String[] names = {"Player", "World", "Fun"};
            float tw = (W - pad * 2) / 3, ty = 12 * d, th = 26 * d;
            for (int i = 0; i < 3; i++) {
                float l = pad + i * tw + 2 * d, rr = pad + (i + 1) * tw - 2 * d;
                boolean on = i == 0;
                if (m3) { if (on) { box(l, ty, rr, ty + th, th / 2, c("TabActive", glass ? 0.6f : 1)); if (glass) rim(l, ty, rr, ty + th, th / 2, d); } }
                else box(l, ty, rr, ty + th, rad, c(on ? "TabActive" : "Tab"));
                label(names[i], (l + rr) / 2, ty + th / 2, c(on || !m3 ? "Text" : "TextDisabled"), true, ts);
            }
            // toggle row
            float y = ty + th + 22 * d;
            label("God Mode", pad, y, c("Text"), false, ts);
            if (m3) {
                float sw = 40 * d, sh = 24 * d, sx = W - pad - sw;
                box(sx, y - sh / 2, sx + sw, y + sh / 2, sh / 2, c("TabActive"));
                p.setColor(c("Text")); canvas.drawCircle(sx + sw - sh / 2, y, sh * 0.36f, p);
            } else {
                float s = 18 * d, sx = W - pad - s;
                box(sx, y - s / 2, sx + s, y + s / 2, rad * 0.6f, c("FrameBg"));
                box(sx + 4 * d, y - s / 2 + 4 * d, sx + s - 4 * d, y + s / 2 - 4 * d, rad * 0.4f, c("CheckMark"));
            }
            // slider row
            y += 28 * d;
            label("Speed", pad, y, c("Text"), false, ts);
            float sl = W * 0.42f, sr = W - pad, k = 0.62f, gx = sl + (sr - sl) * k;
            if (m3) {
                box(sl, y - 3 * d, gx - 6 * d, y + 3 * d, 3 * d, c("SliderFill"));
                box(gx + 6 * d, y - 3 * d, sr, y + 3 * d, 3 * d, c("FrameBg"));
                box(gx - 2 * d, y - 11 * d, gx + 2 * d, y + 11 * d, 2 * d, c("SliderGrab"));
            } else {
                box(sl, y - 9 * d, sr, y + 9 * d, rad, c("FrameBg"));
                box(sl, y - 9 * d, gx, y + 9 * d, rad, c("SliderFill"));
                box(gx - 5 * d, y - 9 * d, gx + 5 * d, y + 9 * d, rad, c("SliderGrab"));
            }
            // button
            y += 30 * d;
            float bw = 110 * d, bh = 26 * d;
            float br = m3 ? bh / 2 : rad;
            box(pad, y - bh / 2, pad + bw, y + bh / 2, br, c("Button", glass ? 0.6f : 1));
            if (glass) rim(pad, y - bh / 2, pad + bw, y + bh / 2, br, d);
            label("Teleport", pad + bw / 2, y, c("Text"), true, ts);
            canvas = null;
        }
    }

    /** take the selected game's current menu look as the synced look */
    void copyLookFromGame() {
        if (sel == null || !rootOk) return;
        Game g = sel;
        io.execute(() -> {
            MenuCfg c = MenuCfg.parse(look, Core.readSettings(g.ai.packageName));
            ui.post(() -> {
                try { globalCfg.root.put("menu", new JSONObject(c.menu().toString())); } catch (Exception ignored) {}
                globalChanged(true);
                log("synced look copied from " + g.label + " (" + c.menu().length() + " settings). Press Apply to all games now to push it");
            });
        });
    }

    void resetGameCfg() {
        if (gameCfg == null) return;
        try {
            gameCfg.root.put("menu", new JSONObject());
            gameCfg.root.remove("gun");
            gameCfg.root.put("autoSave", true);
            gameCfg.root.put("remember", true);
        } catch (Exception ignored) {}
        gameChanged(true);
        log("menu settings for " + sel.label + " reset to defaults (mods and plugin settings kept)");
    }

    /** the right control for a settings field; onChange(restyle) */
    View editor(MenuCfg c, MenuCfg.Field f, java.util.function.Consumer<Boolean> onChange) {
        switch (f.kind) {
            case BOOL:
                return checkbox(c.bool(f), f.desc, v -> { c.set(f, v); onChange.accept(f.key.equals("pattern")); });
            case INT: case FLOAT:
                return slider(c.num(f), f.min, f.max, f.kind == MenuCfg.Kind.INT ? 0 : f.decimals,
                        v -> { c.set(f, f.kind == MenuCfg.Kind.INT ? (Object) (int) Math.round(v) : (Object) v); onChange.accept(false); });
            case CHOICE:
                return combo(f.options, (int) c.num(f), i -> { c.set(f, i); onChange.accept(true); });
            case WRIST:
                return combo(f.options, c.bool(f) ? 0 : 1, i -> { c.set(f, i == 0); onChange.accept(true); });
            case THEME: {
                String[] names = new String[look.themes.size()];
                int idx = 0;
                String cur = look.theme(c.str(f)).id;
                for (int i = 0; i < names.length; i++) { names[i] = look.themes.get(i).name; if (look.themes.get(i).id.equals(cur)) idx = i; }
                return combo(names, idx, i -> { c.set(f, look.themes.get(i).id); onChange.accept(true); });
            }
            case WALL:
                return withIcon(button(wallName(c.str(f)), false, v -> pickWallpaper((w, seed) -> {
                    c.set(f, w);
                    c.set(c.field("pattern"), true);
                    c.set(c.field("bg"), AppStyle.index(look.bgNames, "Wallpaper"));
                    if (seed != 0 && c.bool("wallMatch")) {      // what the menu's own wallColors() leaves in settings.json
                        c.set(c.field("theme"), "m3picture");
                        try { c.obj(c.field("m3.ui")).put("pic", String.format("#%06x", seed & 0xFFFFFF)).put("picFile", w); } catch (Exception ignored) {}
                    }
                    onChange.accept(true);
                }), false), "palette");
            case PATFILE: {
                String[] files = MenuLook.patternFiles();
                if (files.length == 0) return text("no images in /sdcard/vrfrida/patterns", 13, col("TextDisabled"));
                String[] names = new String[files.length];
                for (int i = 0; i < files.length; i++) names[i] = files[i].replaceAll("(?i)\\.(png|jpe?g)$", "");
                int idx = Math.max(0, java.util.Arrays.asList(files).indexOf(c.str(f)));
                return combo(names, idx, i -> { c.set(f, files[i]); onChange.accept(true); });
            }
        }
        return new View(this);
    }

    // ---------------------------------------------------------------- Log tab
    // ---------------------------------------------------------------- Info tab (questfetch + debug report)
    // drawn like a terminal running fastfetch with the user's own config: planet logo, coloured keys, colour blocks
    View infoTab() {
        LinearLayout d = vbox();
        TextView qf = terminal(d, "questfetch", 13);
        // logo on a real character grid (Android's monospace font draws block characters wider than letters)
        LinearLayout fetchRow = new LinearLayout(this);
        fetchRow.setOrientation(LinearLayout.HORIZONTAL);
        LogoView logoView = new LogoView(DeviceInfo.LOGO, 13);
        logoView.setPadding(dp(8), dp(18), dp(28), 0);
        fetchRow.addView(logoView, new LinearLayout.LayoutParams(-2, -2));
        ViewGroup card = (ViewGroup) qf.getParent();
        card.removeView(qf);
        fetchRow.addView(qf, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(fetchRow);
        LinearLayout b = hbox();
        b.addView(withIcon(button("Copy info", true, v -> copyText("vrfrida info", infoText), false), "upload"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Send debug report", false, v -> sendReport(), true), "upload"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Refresh", false, v -> rebuild(), false), "refresh"), lpm(0, -2, 1, 3));
        LinearLayout.LayoutParams blp = lp(-1, -2, 0);
        blp.setMargins(0, dp(8), 0, 0);
        d.addView(b, blp);
        TextView rep = terminal(d, "questfetch --debug" + (sel != null ? " " + sel.ai.packageName : ""), 12);
        rep.setText(span("collecting...", DeviceInfo.DIM, false));
        TextView gl = terminal(d, "tail " + (sel != null ? "Android/obb/" + sel.ai.packageName + "/vrfrida-game.log" : "vrfrida-game.log"), 12);
        final Game g = sel;
        io.execute(() -> {
            int games, patched = 0;
            synchronized (this.games) { games = this.games.size(); for (Game x : this.games) if (x.patched) patched++; }
            long ver = updater.installedVersion();
            List<String[]> rows = DeviceInfo.fetch(this, rootOk, games, patched, Core.allPlugins().size(), soundCount(), ver);
            String report = DeviceInfo.report(this, rootOk, g != null ? g.ai : null, g != null ? g.fp : null, ver);
            String glog = g == null ? "select a game on the Games tab" : readTail(NoRoot.obbGameLog(g.ai.packageName), 12000,
                    "no game log yet. Patched games write one here once they were patched with this vrfrida version and started (it needs \"Install unknown apps\" for vrfrida to read it)");
            ui.post(() -> {
                qf.setText(fetchText(rows));
                rep.setText(colorReport(report));
                gl.setText(glog);
                StringBuilder plain = new StringBuilder("vrfrida@" + Build.MODEL + "\n");
                for (String[] r : rows) plain.append(r[0]).append(": ").append(r[1]).append('\n');
                infoText = plain + "\n" + report;
            });
        });
        return d;
    }
    String infoText = "";

    /** a terminal panel: dark card, "❯ command" prompt line, monospace output. returns the output view */
    TextView terminal(LinearLayout parent, String command, float sp) {
        LinearLayout card = vbox();
        card.setBackground(rr(DeviceInfo.BG, 14));
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        TextView prompt = text("", sp, DeviceInfo.TEXT);
        prompt.setTypeface(Typeface.MONOSPACE);
        android.text.SpannableStringBuilder p = new android.text.SpannableStringBuilder();
        p.append(span("vrfrida", DeviceInfo.C3, true)).append(span(" ~ ", DeviceInfo.DIM, false)).append(span("❯ ", DeviceInfo.C1, true)).append(command);
        prompt.setText(p);
        card.addView(prompt);
        TextView out = text("", sp, DeviceInfo.TEXT);
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextIsSelectable(true);
        out.setLineSpacing(0, 1.05f);
        out.setPadding(0, dp(6), 0, 0);
        card.addView(out);
        LinearLayout.LayoutParams lp = lp(-1, -2, 0);
        lp.setMargins(0, dp(12), 0, 0);
        parent.addView(card, lp);
        return out;
    }

    /** fastfetch layout: logo (padding top 1, left 1, right 3), then title, ----, "Key  value" rows, two rows of colour blocks */
    CharSequence fetchText(List<String[]> rows) {
        String title = "vrfrida@" + Build.MODEL.replace(' ', '_');
        List<CharSequence> right = new ArrayList<>();
        right.add("");
        android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder();
        t.append(span("vrfrida", DeviceInfo.TITLE, true)).append(span("@", DeviceInfo.TEXT, false)).append(span(Build.MODEL.replace(' ', '_'), DeviceInfo.TITLE, true));
        right.add(t);
        right.add(span(new String(new char[title.length()]).replace('\0', '-'), DeviceInfo.TEXT, false));
        for (String[] r : rows) {
            android.text.SpannableStringBuilder l = new android.text.SpannableStringBuilder();
            l.append(span(r[0], DeviceInfo.KEY, true)).append("  ").append(span(r[1], DeviceInfo.TEXT, false));
            right.add(l);
        }
        right.add("");
        for (int row = 0; row < 2; row++) {
            android.text.SpannableStringBuilder bl = new android.text.SpannableStringBuilder();
            for (int c : DeviceInfo.BLOCKS) bl.append(span("███", row == 0 ? c : MenuLook.argb(new float[]{((c >> 16) & 255) / 255f * 0.6f, ((c >> 8) & 255) / 255f * 0.6f, (c & 255) / 255f * 0.6f, 1f}), false));
            right.add(bl);
        }
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        for (int i = 0; i < right.size(); i++) { sb.append(right.get(i)); if (i < right.size() - 1) sb.append('\n'); }
        return sb;
    }

    /** fastfetch logo drawn cell by cell: block characters as exact rectangles, everything else centred in its cell */
    final class LogoView extends View {
        final String[] lines; final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float cw, ch;
        int cols;
        LogoView(String[] src, float sp) {
            super(MainActivity.this);
            lines = src;
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(sp * getResources().getDisplayMetrics().scaledDensity);
            cw = paint.measureText("M");
            ch = paint.getFontSpacing() * 1.05f;
            for (String l : src) cols = Math.max(cols, l.replaceAll("\\$[1-3]", "").length());
        }
        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension((int) Math.ceil(cols * cw) + getPaddingLeft() + getPaddingRight(), (int) Math.ceil(lines.length * ch) + getPaddingTop() + getPaddingBottom());
        }
        @Override protected void onDraw(Canvas c) {
            float x0 = getPaddingLeft(), y0 = getPaddingTop();
            Paint.FontMetrics fm = paint.getFontMetrics();
            for (int r = 0; r < lines.length; r++) {
                String l = lines[r];
                int color = DeviceInfo.C1, col = 0;
                for (int i = 0; i < l.length(); i++) {
                    char k = l.charAt(i);
                    if (k == '$' && i + 1 < l.length() && l.charAt(i + 1) >= '1' && l.charAt(i + 1) <= '3') {
                        int n = l.charAt(++i) - '0';
                        color = n == 1 ? DeviceInfo.C1 : n == 2 ? DeviceInfo.C2 : DeviceInfo.C3;
                        continue;
                    }
                    float x = x0 + col * cw, y = y0 + r * ch;
                    col++;
                    if (k == ' ') continue;
                    paint.setColor(color);
                    switch (k) {
                        case '█': c.drawRect(x, y, x + cw + 0.5f, y + ch + 0.5f, paint); break;
                        case '▀': c.drawRect(x, y, x + cw + 0.5f, y + ch / 2, paint); break;
                        case '▄': c.drawRect(x, y + ch / 2, x + cw + 0.5f, y + ch + 0.5f, paint); break;
                        case '░': case '▒': case '▓':
                            paint.setAlpha(k == '░' ? 70 : k == '▒' ? 130 : 200);
                            c.drawRect(x, y, x + cw + 0.5f, y + ch + 0.5f, paint);
                            break;
                        default:
                            String g = String.valueOf(k);
                            c.drawText(g, x + (cw - paint.measureText(g)) / 2, y + (ch - fm.bottom - fm.top) / 2, paint);
                    }
                }
            }
        }
    }

    CharSequence logoLine(String src, int width) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        int color = DeviceInfo.C1, vis = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$([1-3])").matcher(src);
        int at = 0;
        while (true) {
            boolean f = m.find();
            String chunk = src.substring(at, f ? m.start() : src.length());
            if (!chunk.isEmpty()) { sb.append(span(chunk, color, false)); vis += chunk.length(); }
            if (!f) break;
            int k = m.group(1).charAt(0) - '0';
            color = k == 1 ? DeviceInfo.C1 : k == 2 ? DeviceInfo.C2 : DeviceInfo.C3;
            at = m.end();
        }
        for (; vis < width; vis++) sb.append(' ');
        return sb;
    }

    /** debug report: [section] headers in the title colour, keys in the key colour, NO / NOT in red */
    CharSequence colorReport(String rep) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        for (String line : rep.split("\n", -1)) {
            if (line.startsWith("[")) sb.append(span(line, DeviceInfo.TITLE, true));
            else if (line.startsWith("  ") && line.length() > 17) {
                sb.append(span(line.substring(0, 17), DeviceInfo.KEY, false));
                String v = line.substring(17);
                sb.append(v.startsWith("NO") || v.startsWith("NOT") || v.contains("NOT granted") ? span(v, 0xFFFFB4AB, true) : span(v, DeviceInfo.TEXT, false));
            } else sb.append(span(line, DeviceInfo.TEXT, false));
            sb.append('\n');
        }
        return sb;
    }

    CharSequence span(String s, int color, boolean bold) {
        android.text.SpannableString sp = new android.text.SpannableString(s);
        sp.setSpan(new android.text.style.ForegroundColorSpan(color), 0, s.length(), 0);
        if (bold) sp.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, s.length(), 0);
        return sp;
    }

    void copyText(String label, String s) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, s));
        sfx.play("copy");
        log("copied " + label + " to the clipboard (" + s.length() + " chars)");
    }

    static String readTail(File f, int max, String missing) {
        if (!f.isFile()) return missing;
        try {
            byte[] b = Files.read(f);
            String t = new String(b, "UTF-8");
            return t.length() > max ? "…\n" + t.substring(t.length() - max) : t;
        } catch (Exception e) { return "can't read " + f + ": " + e.getMessage(); }
    }

    // ---------------------------------------------------------------- debug report upload
    void sendReport() {
        Game g = sel;
        new M3Dialog()
                .title("Send debug report?")
                .message("Uploads one text file to the vrfrida server and gives you a 6-letter code to post (Discord etc).\n\n"
                        + "It has: the Info tab (headset model, Android build, storage, permissions, your installed games count)"
                        + (g != null ? ", and for " + g.label + ": its version, patch state, crash report, game log and the recorded logcat" : "")
                        + ".\nGame logs can contain your in-game name or ids.\n\nOnly the vrfrida dev can open it with the code. It's deleted after 7 days.")
                .positive("Send", (d, w) -> job("send debug report", x -> {
                    String code = uploadReport(g);
                    log("debug report sent: code " + code + " (valid 7 days)");
                    ui.post(() -> showReportCode(code));
                }, false))
                .negative("Cancel", null).show();
    }

    /** background thread */
    String uploadReport(Game g) throws Exception {
        if (Store.uploadUrl().isEmpty()) throw new Exception("no server set in this build");
        long ver = updater.installedVersion();
        int games, patched = 0;
        synchronized (this.games) { games = this.games.size(); for (Game x : this.games) if (x.patched) patched++; }
        StringBuilder t = new StringBuilder();
        t.append("vrfrida@").append(Build.MODEL).append('\n');
        for (String[] r : DeviceInfo.fetch(this, rootOk, games, patched, Core.allPlugins().size(), soundCount(), ver)) t.append(r[0]).append(": ").append(r[1]).append('\n');
        t.append('\n').append(DeviceInfo.report(this, rootOk, g != null ? g.ai : null, g != null ? g.fp : null, ver));
        if (g != null) {
            String pkg = g.ai.packageName;
            t.append("\n==== crashes ====\n").append(CrashReader.read(pkg, g.ai.uid, rootOk, canReadLogs()));
            t.append("\n==== game log ====\n").append(readTail(NoRoot.obbGameLog(pkg), 120000, "none"));
            t.append("\n\n==== logcat (last recording) ====\n").append(readTail(GameLogcat.fileFor(pkg), 300000, "none recorded (Logcat tab)"));
        }
        synchronized (appLog) { t.append("\n\n==== vrfrida log ====\n").append(appLog.length() > 60000 ? appLog.substring(appLog.length() - 60000) : appLog); }
        String text = t.length() > 590000 ? t.substring(0, 590000) + "\n[cut]" : t.toString();
        JSONObject b = new JSONObject();
        b.put("text", text);
        byte[] body = b.toString().getBytes("UTF-8");
        java.net.HttpURLConnection c = Updater.open(Store.uploadUrl() + "/v1/report/submit");
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setFixedLengthStreamingMode(body.length);
        try (java.io.OutputStream o = c.getOutputStream()) { o.write(body); }
        int st = c.getResponseCode();
        java.io.InputStream in = st < 400 ? c.getInputStream() : c.getErrorStream();
        String resp = in == null ? "" : new String(Files.readAll(in), "UTF-8");
        JSONObject r;
        try { r = new JSONObject(resp); } catch (Exception e) { throw new Exception("server answered " + st + (st == 404 ? " (the server doesn't have debug reports yet)" : "")); }
        if (!r.optBoolean("ok")) throw new Exception(r.optString("err", "server answered " + st));
        return r.getString("code");
    }

    void showReportCode(String code) {
        TextView big = text(code, 44, m3("primary"));
        big.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        big.setGravity(Gravity.CENTER);
        big.setLetterSpacing(0.2f);
        big.setTextIsSelectable(true);
        big.setPadding(dp(16), dp(20), dp(16), dp(8));
        new M3Dialog()
                .title("Debug report sent")
                .view(big)
                .message("Post this code to the vrfrida dev. It works for 7 days.")
                .positive("Copy code", (d, w) -> copyText("report code", code))
                .negative("Close", null).show();
    }

    // ---------------------------------------------------------------- Logcat tab
    final GameLogcat logcat = new GameLogcat();
    TextView logcatView, logcatHead;

    boolean canReadLogs() { return rootOk || checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED; }

    void startLogcat(Game g) {
        logcat.start(g.ai.packageName, g.ai.uid, rootOk, cfg.logcatWarn, () -> ui.post(this::refreshLogcat));
        log("logcat: recording " + g.label + " -> " + GameLogcat.fileFor(g.ai.packageName));
        ui.post(this::refreshLogcat);
    }

    void refreshLogcat() {
        if (logcatView == null || tab != 6) return;
        boolean atEnd = tabScroll != null && tabScroll.getScrollY() + tabScroll.getHeight() >= logcatView.getHeight() - 60;
        logcatView.setText(logcat.pkg == null ? "" : logcat.text(30000));
        if (logcatHead != null) logcatHead.setText(logcat.pkg == null ? "not recording"
                : (logcat.running ? "recording " : "stopped: ") + logcat.pkg + "  ·  " + logcat.total + " lines  ·  saved to " + GameLogcat.fileFor(logcat.pkg));
        if (atEnd && tabScroll != null) tabScroll.post(() -> tabScroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------------------------------------------------------------- Mic tab (system-wide mic soundboard, root)
    SysMic sysMic;
    volatile boolean sysMicOn;
    TextView sysMicStatus, sysMicLog;

    /** shared top of every Soundboard page: what the hook is doing + load / unload / status. null = no root (page says why) */
    LinearLayout micPage(String title, String help) {
        LinearLayout d = vbox();
        d.addView(text(title, 20, m3("onSurface")));
        TextView h = text(help, 13, m3("onSurfaceVariant"));
        h.setPadding(0, dp(4), 0, dp(4));
        d.addView(h);
        if (!rootOk) {
            TextView w = text("This needs root (it hooks the headset's audio service). Without root use the in-game one: menu \u203a Plugins \u203a mic soundboard.", 14, col("NotifWarn"));
            w.setPadding(0, dp(8), 0, 0);
            d.addView(w);
            return d;
        }
        sysMicStatus = text(sysMicOn ? "hook loaded in audioserver" : "hook not loaded (turning anything on loads it)", 13, sysMicOn ? col("NotifSuccess") : m3("onSurfaceVariant"));
        d.addView(sysMicStatus);
        LinearLayout b = hbox();
        b.addView(withIcon(button("Stop all", true, v -> micStopAll(), false), "stop"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button(sysMicOn ? "Unload hook" : "Load hook", false, v -> io.execute(() -> {
            if (sysMicOn) { sysMic.stop(); sysMicOn = false; log("mic: audioserver hook unloaded"); }
            else micStart();
            ui.post(this::rebuild);
        }), true), sysMicOn ? "clear" : "bolt"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Status", false, v -> io.execute(() -> { try { sysMic.status(); Thread.sleep(400); } catch (Exception e) { log("mic: " + e.getMessage()); } ui.post(this::refreshMicLog); }), false), "refresh"), lpm(0, -2, 1, 3));
        d.addView(b);
        return d;
    }

    final List<File> micQueue = new ArrayList<>();
    int micQueueGen;   // bumps on Stop all / Clear: cancels the pending "play the next one"

    void micStopAll() {
        micQueueGen++;
        synchronized (micQueue) { micQueue.clear(); }
        stopPreview();
        io.execute(() -> { try { sysMic.stopSound(); } catch (Exception e) { log("mic: " + e.getMessage()); } });
        rebuild();
    }

    /** plays the queue's first sound, then the next one when it ends (the length comes back from SysMic.play) */
    void micQueueNext(int gen) {
        if (gen != micQueueGen) return;
        File f;
        synchronized (micQueue) { if (micQueue.isEmpty()) return; f = micQueue.remove(0); }
        io.execute(() -> {
            double sec = micPlay(f);
            ui.post(this::rebuild);
            if (sec > 0) ui.postDelayed(() -> micQueueNext(gen), Math.round(sec * 1000) + 250);
        });
    }

    // ---- buttons that play a sound in any app: pref "bind:<sound file>" = the combo, "bind:" alone = Stop all ----
    static final String BIND = "bind:";
    final ButtonBinds binds = new ButtonBinds(combo -> ui.post(() -> bindPressed(combo)));
    java.util.function.Consumer<String> bindPick;   // set while the Bind dialog is open

    void bindPressed(String combo) {
        if (bindPick != null) { bindPick.accept(combo); return; }
        if (resumed) return;   // vrfrida is on screen: clicking around in it stays quiet
        for (Map.Entry<String, ?> e : dev.vrfrida.Settings.prefs(this).getAll().entrySet()) {
            if (!e.getKey().startsWith(BIND) || !combo.equals(e.getValue())) continue;
            File f = new File(e.getKey().substring(BIND.length()));
            if (e.getKey().equals(BIND)) micStopAll();
            else if (f.isFile()) io.execute(() -> micPlay(f));
        }
    }

    boolean hasBinds() {
        for (String k : dev.vrfrida.Settings.prefs(this).getAll().keySet()) if (k.startsWith(BIND)) return true;
        return false;
    }

    void syncBinds() { if (rootOk && !isDestroyed() && (bindPick != null || hasBinds())) binds.start(); else binds.stop(); }

    TextView bindButton(String file, String what) {
        String combo = dev.vrfrida.Settings.prefs(this).getString(BIND + file, "");
        return button(combo.isEmpty() ? "Bind" : ButtonBinds.label(combo), false, v -> bindDialog(BIND + file, what, combo), false);
    }

    void bindDialog(String key, String what, String now) {
        String[] got = {""};
        TextView t = text(now.isEmpty() ? "waiting for a button..." : "now: " + ButtonBinds.label(now), 18, m3("primary"));
        M3Dialog dlg = new M3Dialog().title("Button for " + what)
                .message("Hold the buttons together (like grip + X), let go, then press Save. It works in every app while vrfrida stays open in the background, "
                        + "and does nothing while vrfrida is on screen. The game gets the press too, and a trigger alone can't be used.")
                .view(t)
                .positive("Save", (d, w) -> { if (!got[0].isEmpty()) setBind(key, got[0]); })
                .negative("Cancel", null);
        if (!now.isEmpty()) dlg.neutral("Remove", (d, w) -> setBind(key, ""));
        dlg.setCancelable(false);   // B is also "back"
        bindPick = c -> {
            // letting go of grip + X can press grip again for a moment: a part of the combo doesn't replace it
            if (c.matches("BTN_T[LR]2") || java.util.Arrays.asList(got[0].split("\\+")).containsAll(java.util.Arrays.asList(c.split("\\+")))) return;
            got[0] = c;
            t.setText(ButtonBinds.label(c));
        };
        dlg.setOnDismissListener(x -> { bindPick = null; syncBinds(); });
        dlg.show();
        syncBinds();
    }

    /** one combo does one thing: it moves here from whatever had it */
    void setBind(String key, String combo) {
        SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        SharedPreferences.Editor ed = pr.edit();
        for (Map.Entry<String, ?> e : pr.getAll().entrySet()) if (e.getKey().startsWith(BIND) && combo.equals(e.getValue())) ed.remove(e.getKey());
        if (combo.isEmpty()) ed.remove(key); else ed.putString(key, combo);
        ed.apply();
        // loaded now, so the first press in a game isn't the one that waits for it
        io.execute(() -> { if (!sysMicOn && !combo.isEmpty()) micStart(); ui.post(this::rebuild); });
    }

    View micTab() {
        LinearLayout d = micPage("Soundboard", "Plays your sounds through your microphone everywhere: Meta party chat, every game's voice chat, recorders. "
                + "vrfrida hooks the headset's audio service, so every app that records the mic gets the sound as your voice. "
                + "Bind puts a sound on a controller button, so you can play it in a game without opening vrfrida. "
                + "(The in-game one is still in the menu \u203a Plugins \u203a mic soundboard.)");
        if (!rootOk) return d;
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        d.addView(row("Volume", slider(pr.getFloat("micVol", 1f), 0, 10, 2, v -> { pr.edit().putFloat("micVol", v.floatValue()).apply(); micSettings(); })));
        d.addView(row("Mute real voice", checkbox(pr.getBoolean("micMute", false), "only the sound goes out while it plays", v -> { pr.edit().putBoolean("micMute", v).apply(); micSettings(); })));
        d.addView(row("Loop", checkbox(pr.getBoolean("micLoop", false), "repeat until Stop all (the queue waits on a looping sound)", v -> { pr.edit().putBoolean("micLoop", v).apply(); micSettings(); })));
        d.addView(row("Hear it myself", checkbox(pr.getBoolean("micHear", true), "also play it on the headset (apps never play your mic back to you)", v -> pr.edit().putBoolean("micHear", v).apply())));
        d.addView(row("Stop all button", bindButton("", "Stop all")));

        List<File> sounds = soundFiles();
        List<File> q;
        synchronized (micQueue) { q = new ArrayList<>(micQueue); }
        d.addView(section("Queue (" + q.size() + ")"));
        LinearLayout qb = hbox();
        qb.addView(withIcon(button("Play queue", true, v -> micQueueNext(++micQueueGen), false), "play"), lpm(0, -2, 1, 3));
        qb.addView(withIcon(button("Shuffle all in", false, v -> { List<File> all = new ArrayList<>(sounds); Collections.shuffle(all); synchronized (micQueue) { micQueue.addAll(all); } rebuild(); }, false), "sync"), lpm(0, -2, 1, 3));
        qb.addView(withIcon(button("Random sound", false, v -> { if (!sounds.isEmpty()) { File f = sounds.get(new java.util.Random().nextInt(sounds.size())); io.execute(() -> micPlay(f)); } }, false), "star"), lpm(0, -2, 1, 3));
        qb.addView(withIcon(button("Clear", false, v -> { micQueueGen++; synchronized (micQueue) { micQueue.clear(); } rebuild(); }, false), "delete"), lpm(0, -2, 1, 3));
        d.addView(qb);
        if (q.isEmpty()) d.addView(text("Empty: press Queue on sounds below, then Play queue. They play one after another.", 13, col("TextDisabled")));
        for (int i = 0; i < q.size(); i++) d.addView(text((i + 1) + ". " + q.get(i).getName().replaceAll("\\.[^.]+$", ""), 13, m3("onSurfaceVariant")));

        d.addView(section("Sounds (" + sounds.size() + ")"));
        LinearLayout ab = hbox();
        ab.addView(withIcon(button("Add sounds", false, v -> pickSounds(), true), "upload"), lpm(0, -2, 1, 3));
        ab.addView(withIcon(button("Manage", false, v -> soundManager(), false), "article"), lpm(0, -2, 1, 3));
        d.addView(ab);
        if (sounds.isEmpty()) d.addView(text("No sounds yet: Add sounds above.", 13, col("TextDisabled")));
        for (File f : sounds) {
            LinearLayout r = hbox();
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(2), 0, dp(2));
            TextView n = text(f.getName().replaceAll("\\.[^.]+$", ""), 14, m3("onSurface"));
            r.addView(n, lpm(0, -2, 1, 3));
            r.addView(withIcon(button("Play", false, v -> io.execute(() -> micPlay(f)), false), "play"), lpm(-2, -2, 0, 3));
            r.addView(button("Queue", false, v -> { synchronized (micQueue) { micQueue.add(f); } rebuild(); }, false), lpm(-2, -2, 0, 3));
            r.addView(bindButton(f.getPath(), n.getText().toString()), lpm(-2, -2, 0, 3));
            r.addView(button("Rename", false, v -> renameSound(f, this::rebuild), false), lpm(-2, -2, 0, 3));
            d.addView(r);
        }
        d.addView(section("Hook log"));
        sysMicLog = terminal(d, "cat " + SysMic.log().getPath(), 11);
        refreshMicLog();
        return d;
    }

    // ---- sound packs: made by users, shared through the store repo (no root needed) ----
    SoundPacks packs;
    boolean packsLoading;

    void loadPacks() {
        if (packsLoading) return;
        packsLoading = true;
        new Thread(() -> { packs.refresh(); ui.post(() -> { packsLoading = false; refreshTab(TAB_PACKS); }); }).start();
    }

    View packsTab() {
        LinearLayout d = vbox();
        LinearLayout head = hbox();
        head.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        head.addView(withIcon(button(packsLoading ? "Loading..." : "Refresh list", false, v -> loadPacks(), false), "sync"), lpm(-2, -2, 0, 3));
        head.addView(withIcon(button("Upload a pack", false, v -> packUploadDialog(), false), "upload"), lpm(-2, -2, 0, 3));
        d.addView(head);
        List<SoundPacks.Pack> idx = packs.index;
        if (System.currentTimeMillis() - packs.indexAt > 10 * 60_000L) loadPacks();
        if (idx == null) {
            boolean ok = packs.error.isEmpty() || packsLoading;
            d.addView(text(ok ? "Loading sound packs..." : "Couldn't load the sound packs: " + packs.error, 14, ok ? m3("onSurfaceVariant") : m3("error")));
            return d;
        }
        d.addView(text(idx.isEmpty() ? "No packs yet. Upload the first one!" : idx.size() + " packs made by users. A pack's sounds show up in every soundboard as \"pack - sound\".", 13, col("TextDisabled")));
        for (SoundPacks.Pack p : idx) d.addView(packCard(p));
        return d;
    }

    View packCard(SoundPacks.Pack p) {
        LinearLayout c = storeCard();
        boolean have = p.dir().isDirectory();
        LinearLayout top = hbox();
        TextView n = text(p.name, 17, m3("onSurface"));
        n.setTypeface(medium());
        top.addView(n);
        if (have) { LinearLayout.LayoutParams ip = lp(-2, -2, 0); ip.setMargins(dp(8), 0, 0, 0); top.addView(badge("INSTALLED", "primaryContainer", "onPrimaryContainer"), ip); }
        c.addView(top);
        if (!p.desc.isEmpty()) c.addView(text(p.desc, 13, col("Text")));
        c.addView(text("by " + p.author + "  \u00b7  " + p.sounds.size() + (p.sounds.size() == 1 ? " sound" : " sounds") + ", " + Math.max(1, p.size() / 1024) + " KB", 12, col("TextDisabled")));
        LinearLayout b = hbox();
        b.setPadding(0, dp(6), 0, 0);
        b.addView(withIcon(button("Listen", false, v -> packSounds(p), false), "play"), lpm(0, -2, 1, 3));
        if (have) b.addView(withIcon(dangerButton("Remove", v -> packJob(p, "removed", () -> SoundPacks.remove(p))), "delete"), lpm(0, -2, 1, 3));
        else b.addView(withIcon(button("Get", true, v -> packJob(p, "added", () -> packs.download(p, this::progress)), true), "download"), lpm(0, -2, 1, 3));
        c.addView(b);
        return c;
    }

    /** get / remove, then the games' soundboards are brought up to date */
    void packJob(SoundPacks.Pack p, String done, StoreJob j) {
        if (busy) return;
        setBusy(true);
        bg.execute(() -> {
            try {
                j.run();
                snack(p.name + " " + done, null, null);
                io.execute(this::pushSoundsNow);
            } catch (Exception e) { log("sound packs: " + p.name + ": " + e.getMessage()); snack("That didn't work: " + e.getMessage(), null, null); }
            ui.post(() -> { setBusy(false); rebuild(); });
        });
    }

    /** a pack's sounds, playable before you get it */
    void packSounds(SoundPacks.Pack p) {
        LinearLayout list = vbox();
        for (Store.FileRef f : p.sounds) list.addView(row(f.name, withIcon(button("Play", false, v -> {
            stopPreview();
            io.execute(() -> {
                try {
                    File t = new File(getCacheDir(), "pack_preview.mp3");
                    Files.write(t, packs.fetch(f));
                    ui.post(() -> playPreview(t));
                } catch (Exception e) { snack("Can't play it: " + e.getMessage(), null, null); }
            });
        }, false), "play")));
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        M3Dialog dlg = new M3Dialog().title(p.name).view(sv).positive("Done", null);
        dlg.setOnDismissListener(x -> stopPreview());
        dlg.show();
    }

    void packUploadDialog() {
        List<File> mine = soundsIn(Collections.singletonList(Paths.SOUNDS));
        Set<File> on = new java.util.LinkedHashSet<>();
        LinearLayout v = vbox();
        v.addView(text("Upload a sound pack", 22, m3("onSurface")));
        v.addView(text("Up to " + SoundPacks.MAX_SOUNDS + " of your sounds, the first " + SoundPacks.MAX_SEC + " seconds of each. It shows up for everyone soon after, nobody checks it first. Only upload sounds you're allowed to share.", 13, col("TextDisabled")));
        EditText name = field("name of the pack", "", 40);
        EditText desc = field("what's in it (one line)", "", 200);
        EditText author = field("your name", dev.vrfrida.Settings.prefs(this).getString("storeAuthor", ""), 32);
        v.addView(row("Name", name));
        v.addView(row("Description", desc));
        v.addView(row("Author", author));
        TextView info = text(mine.isEmpty() ? "You have no sounds yet: add some on the Sounds page first." : "Pick the sounds:", 14, col("NotifWarn"));
        v.addView(info);
        for (File f : mine) v.addView(checkbox(false, f.getName(), b -> { if (b) on.add(f); else on.remove(f); info.setText(on.size() + " of " + SoundPacks.MAX_SOUNDS + " sounds"); }));
        android.app.Dialog[] dl = new android.app.Dialog[1];
        LinearLayout r = hbox();
        r.addView(button("Cancel", false, x -> dl[0].dismiss(), false), lpm(0, -2, 1, 3));
        r.addView(button("Upload", true, x -> {
            String nm = name.getText().toString().trim(), ds = desc.getText().toString().trim(), au = author.getText().toString().trim();
            if (nm.length() < 2 || au.isEmpty()) { info.setText("name and author are needed"); return; }
            if (on.isEmpty() || on.size() > SoundPacks.MAX_SOUNDS) { info.setText("pick 1 to " + SoundPacks.MAX_SOUNDS + " sounds (" + on.size() + " picked)"); return; }
            if (busy) { info.setText("vrfrida is busy, try again in a moment"); return; }
            dev.vrfrida.Settings.prefs(this).edit().putString("storeAuthor", au).apply();
            dl[0].dismiss();
            setBusy(true);
            setStatus("uploading " + nm + "...");
            List<File> files = new ArrayList<>(on);
            bg.execute(() -> {
                String said;
                try {
                    SoundPacks.upload(nm, ds, au, files, new File(getCacheDir(), "pack_upload"), this::progress);
                    said = nm + " is uploaded and shows up for everyone soon";
                } catch (Exception e) { said = "Upload failed: " + e.getMessage(); }
                log("sound packs: " + said);
                snack(said, null, null);
                setStatus("ready");
                ui.post(() -> setBusy(false));
            });
        }, false), lpm(0, -2, 1, 3));
        dl[0] = themedDialog(v, r);
        dl[0].show();
    }

    // ---- voice changer: realistic = pitch and formants moved separately (see sysmic.js Voice) ----
    // key, label, min, max, decimals, default
    static final Object[][] VC_SLIDERS = {
            {"pitch", "Pitch (semitones)", -12.0, 12.0, 1, 0.0},
            {"formant", "Voice size (formants)", 0.6, 1.6, 2, 1.0},
            {"shake", "Wobble", 0.0, 100.0, 0, 0.0},
            {"radio", "Radio", 0.0, 1.0, 2, 0.0},
            {"drive", "Distortion", 0.0, 1.0, 2, 0.0},
            {"crush", "Bitcrush", 0.0, 1.0, 2, 0.0},
            {"ring", "Robot buzz", 0.0, 1.0, 2, 0.0},
            {"whisper", "Whisper", 0.0, 1.0, 2, 0.0},
            {"echo", "Echo", 0.0, 1.0, 2, 0.0},
            {"reverb", "Reverb", 0.0, 1.0, 2, 0.0},
    };
    // name, then key/value pairs (everything not named goes back to its default)
    static final Object[][] VC_PRESETS = {
            {"Deeper voice", "pitch", -4.0, "formant", 0.9}, {"Very deep", "pitch", -8.0, "formant", 0.8},
            {"Woman", "pitch", 6.0, "formant", 1.17}, {"Man", "pitch", -6.0, "formant", 0.86},
            {"Kid", "pitch", 8.0, "formant", 1.27}, {"Old person", "pitch", -2.0, "formant", 0.95, "shake", 35.0},
            {"Giant", "pitch", -11.0, "formant", 0.72, "reverb", 0.25}, {"Demon", "pitch", -12.0, "formant", 0.75, "drive", 0.25, "reverb", 0.2},
            {"Chipmunk", "pitch", 10.0, "formant", 1.5}, {"Robot", "mono", true, "monoHz", 110.0, "ring", 0.45, "crush", 0.15},
            {"Radio", "radio", 0.85, "drive", 0.15}, {"Phone call", "radio", 0.55},
            {"Megaphone", "radio", 1.0, "drive", 0.45}, {"Whisper", "whisper", 1.0},
            {"Cave", "reverb", 0.6, "echo", 0.2}, {"Announcer", "echo", 0.35, "reverb", 0.3},
    };

    void vcSend() {
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        StringBuilder j = new StringBuilder("\"on\":" + pr.getBoolean("vc_on", false) + ",\"mono\":" + pr.getBoolean("vc_mono", false)
                + ",\"monoHz\":" + pr.getFloat("vc_monoHz", 120f) + ",\"gain\":" + pr.getFloat("vc_gain", 1f) + ",\"gate\":" + pr.getFloat("vc_gate", 0f)
                + ",\"muteMic\":" + pr.getBoolean("vc_muteMic", false));
        for (Object[] sl : VC_SLIDERS) j.append(",\"").append(sl[0]).append("\":").append(pr.getFloat("vc_" + sl[0], ((Double) sl[5]).floatValue()));
        boolean needed = pr.getBoolean("vc_on", false) || pr.getBoolean("vc_muteMic", false) || pr.getFloat("vc_gain", 1f) != 1f || pr.getFloat("vc_gate", 0f) > 0;
        io.execute(() -> {
            if (!sysMicOn && (!needed || !micStart())) return;
            try { sysMic.voice(j.toString()); } catch (Exception e) { log("mic: " + e.getMessage()); }
            ui.post(this::refreshMicLog);
        });
    }

    View voiceTab() {
        LinearLayout d = micPage("Voice changer", "Changes your voice for every app that records the mic. Pitch and voice size move separately, "
                + "that's what makes it sound like a different person instead of a sped up tape: deeper voices want both down, higher ones both up. "
                + "Adds ~40 ms of delay while on. Turn on Feedback to hear yourself.");
        if (!rootOk) return d;
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        d.addView(row("Voice changer", checkbox(pr.getBoolean("vc_on", false), "on for every app", v -> { pr.edit().putBoolean("vc_on", v).apply(); vcSend(); })));
        d.addView(section("Presets"));
        LinearLayout line = null;
        for (int i = 0; i < VC_PRESETS.length; i++) {
            if (i % 4 == 0) { line = hbox(); d.addView(line); }
            Object[] p = VC_PRESETS[i];
            line.addView(button((String) p[0], false, v -> {
                android.content.SharedPreferences.Editor e = pr.edit();
                for (Object[] sl : VC_SLIDERS) e.putFloat("vc_" + sl[0], ((Double) sl[5]).floatValue());
                e.putBoolean("vc_mono", false).putFloat("vc_monoHz", 120f);
                for (int k = 1; k + 1 < p.length; k += 2) {
                    if (p[k + 1] instanceof Boolean) e.putBoolean("vc_" + p[k], (Boolean) p[k + 1]);
                    else e.putFloat("vc_" + p[k], ((Double) p[k + 1]).floatValue());
                }
                e.putBoolean("vc_on", true).putString("vc_preset", (String) p[0]).apply();
                vcSend();
                rebuild();
            }, false), lpm(0, -2, 1, 3));
        }
        String cur = pr.getString("vc_preset", "");
        d.addView(section("Tweak" + (cur.isEmpty() ? "" : " (started from " + cur + ")")));
        for (Object[] sl : VC_SLIDERS) {
            String key = "vc_" + sl[0];
            d.addView(row((String) sl[1], slider(pr.getFloat(key, ((Double) sl[5]).floatValue()), (Double) sl[2], (Double) sl[3], (Integer) sl[4],
                    v -> pr.edit().putFloat(key, v.floatValue()).apply(), this::vcSend)));
        }
        d.addView(row("Monotone", checkbox(pr.getBoolean("vc_mono", false), "one fixed pitch, robot style", v -> { pr.edit().putBoolean("vc_mono", v).apply(); vcSend(); })));
        d.addView(row("Monotone pitch (Hz)", slider(pr.getFloat("vc_monoHz", 120f), 60, 300, 0, v -> pr.edit().putFloat("vc_monoHz", v.floatValue()).apply(), this::vcSend)));
        d.addView(withIcon(button("Reset", false, v -> {
            android.content.SharedPreferences.Editor e = pr.edit();
            for (Object[] sl : VC_SLIDERS) e.remove("vc_" + sl[0]);
            e.remove("vc_mono").remove("vc_monoHz").remove("vc_preset").apply();
            vcSend();
            rebuild();
        }, false), "refresh"));
        d.addView(section("Mic"));
        d.addView(row("Mic volume", slider(pr.getFloat("vc_gain", 1f), 0, 4, 2, v -> pr.edit().putFloat("vc_gain", v.floatValue()).apply(), this::vcSend)));
        d.addView(row("Noise gate", slider(pr.getFloat("vc_gate", 0f), 0, 0.1, 3, v -> pr.edit().putFloat("vc_gate", v.floatValue()).apply(), this::vcSend)));
        d.addView(row("Mute my voice", checkbox(pr.getBoolean("vc_muteMic", false), "only soundboard sounds go out", v -> { pr.edit().putBoolean("vc_muteMic", v).apply(); vcSend(); })));
        return d;
    }

    // feedback needs a mic stream: the hook only sees the mic while some app records it, so while feedback is on
    // vrfrida records too (and throws it away)
    android.media.AudioRecord monRec;

    synchronized void monRecord(boolean on) {
        if (!on) { if (monRec != null) { try { monRec.stop(); } catch (Exception ignored) { } monRec.release(); monRec = null; } return; }
        if (monRec != null) return;
        try {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                Root.sh("pm grant " + getPackageName() + " android.permission.RECORD_AUDIO");
            int min = android.media.AudioRecord.getMinBufferSize(48000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
            android.media.AudioRecord r = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, 48000,
                    android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 9600) * 2);
            r.startRecording();
            monRec = r;
            Thread t = new Thread(() -> {
                byte[] buf = new byte[3840];
                while (monRec == r && r.read(buf, 0, buf.length) >= 0) { }
            }, "feedback-mic");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) { log("feedback: couldn't open the mic: " + e); }
    }

    void monSend() {
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        boolean on = pr.getBoolean("mon_on", false);
        io.execute(() -> {
            monRecord(on);
            if (!sysMicOn && (!on || !micStart())) return;
            try { sysMic.monitor(on, pr.getFloat("mon_vol", 0.7f), pr.getBoolean("mon_sounds", false)); } catch (Exception e) { log("mic: " + e.getMessage()); }
            ui.post(this::refreshMicLog);
        });
    }

    View feedbackTab() {
        LinearLayout d = micPage("Feedback", "Hear your own mic (after the voice changer) on the headset, so you know what everyone else hears. "
                + "The Quest's speakers sit right by the mic: keep the volume low or it howls, it's best with headphones. "
                + "It only plays while some app records the mic (a party, a game's voice chat).");
        if (!rootOk) return d;
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        d.addView(row("Hear my mic", checkbox(pr.getBoolean("mon_on", false), "play my mic on the headset", v -> { pr.edit().putBoolean("mon_on", v).apply(); monSend(); })));
        d.addView(row("Volume", slider(pr.getFloat("mon_vol", 0.7f), 0, 2, 2, v -> pr.edit().putFloat("mon_vol", v.floatValue()).apply(), this::monSend)));
        d.addView(row("Include sounds", checkbox(pr.getBoolean("mon_sounds", false), "also hear soundboard sounds through it (turn off \"Hear it myself\" on Sounds then, or you hear them twice)",
                v -> { pr.edit().putBoolean("mon_sounds", v).apply(); monSend(); })));
        return d;
    }

    // ---- per-app volume ----
    volatile List<SysMic.Track> audioTracks;

    java.util.Map<String, Float> appVols() {
        java.util.Map<String, Float> m = new java.util.HashMap<>();
        for (String e : dev.vrfrida.Settings.prefs(this).getString("appVols", "").split(";")) {
            int i = e.lastIndexOf('=');
            if (i > 0) try { m.put(e.substring(0, i), Float.parseFloat(e.substring(i + 1))); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    void setAppVol(String pkg, float v) {
        java.util.Map<String, Float> m = appVols();
        if (v == 1f) m.remove(pkg); else m.put(pkg, v);
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, Float> e : m.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        dev.vrfrida.Settings.prefs(this).edit().putString("appVols", sb.toString()).apply();
        io.execute(() -> {
            if (!sysMicOn && (m.isEmpty() || !micStart())) return;
            sysMic.setAppVols(m);
        });
    }

    void loadTracks() { io.execute(() -> { audioTracks = SysMic.tracks(); ui.post(this::rebuild); }); }

    View audioTab() {
        LinearLayout d = micPage("Audio", "Volume per app (every app that's playing sound right now) and the headset's own volumes.");
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        d.addView(section("Headset volumes"));
        String[] names = {"Media", "Notifications", "System sounds", "Alarms", "Calls"};
        int[] streams = {android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.STREAM_SYSTEM,
                android.media.AudioManager.STREAM_ALARM, android.media.AudioManager.STREAM_VOICE_CALL};
        for (int i = 0; i < names.length; i++) {
            int stream = streams[i];
            d.addView(row(names[i], slider(am.getStreamVolume(stream), 0, am.getStreamMaxVolume(stream), 0, v -> {
                try { am.setStreamVolume(stream, v.intValue(), 0); } catch (SecurityException e) { log("volume: " + e.getMessage()); }
            })));
        }
        if (!rootOk) return d;
        d.addView(section("Apps"));
        d.addView(withIcon(button("Refresh", false, v -> loadTracks(), false), "refresh"));
        List<SysMic.Track> tr = audioTracks;
        if (tr == null) { loadTracks(); d.addView(text("reading what's playing\u2026", 13, col("TextDisabled"))); return d; }
        java.util.Map<String, Float> vols = appVols();
        java.util.Map<String, Boolean> pk = new java.util.TreeMap<>();
        for (SysMic.Track k : tr) pk.put(k.pkg, pk.getOrDefault(k.pkg, false) || k.active);
        for (String p : vols.keySet()) pk.putIfAbsent(p, false);   // set ones stay listed while they're quiet
        if (pk.isEmpty()) d.addView(text("No app has a sound track open right now.", 13, col("TextDisabled")));
        android.content.pm.PackageManager pm = getPackageManager();
        for (java.util.Map.Entry<String, Boolean> e : pk.entrySet()) {
            String p = e.getKey(), label = p;
            try { label = pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString(); } catch (Exception ignored) { }
            float v = vols.getOrDefault(p, 1f);
            final String pkg = p;
            final float[] cur = {v};
            LinearLayout c = hbox();
            c.setGravity(Gravity.CENTER_VERTICAL);
            c.addView(slider(v, 0, 2, 2, x -> cur[0] = x.floatValue(), () -> setAppVol(pkg, cur[0])), lp(0, -2, 1));
            c.addView(button(v == 0f ? "Unmute" : "Mute", false, x -> { setAppVol(pkg, v == 0f ? 1f : 0f); rebuild(); }, false));
            d.addView(row(label + (e.getValue() ? "  \u25cf" : ""), c));
        }
        TextView n = text("\u25cf = playing now. 1.00 is normal, 2.00 is double. Apps that play through MMAP / AAudio low-latency paths skip the mixer and can't be changed.", 12, col("TextDisabled"));
        n.setPadding(0, dp(6), 0, 0);
        d.addView(n);
        return d;
    }

    void refreshMicLog() {
        if (sysMicLog == null) return;
        StringBuilder sb = new StringBuilder();
        for (String l : SysMic.tail(6000).split("\n")) if (!l.trim().isEmpty()) sb.append(l).append('\n');
        sysMicLog.setText(sb.length() == 0 ? "(nothing yet)" : sb.toString().trim());
    }

    boolean micStart() {
        try {
            String err = sysMic.start();
            if (err != null) { log("mic: " + err); return false; }
            sysMicOn = true;
            log("mic: audioserver hook loaded");
            // a fresh hook knows nothing: send formats + every setting that's on
            android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
            sysMic.sendFmt();
            sysMic.watchFormats();
            sysMic.settings(pr.getFloat("micVol", 1f), pr.getBoolean("micMute", false), pr.getBoolean("micLoop", false));
            ui.post(() -> { vcSend(); monSend(); });
            java.util.Map<String, Float> av = appVols();
            if (!av.isEmpty()) sysMic.setAppVols(av);
            ui.post(this::refreshMicLog);
            return true;
        } catch (Exception e) { log("mic: couldn't start: " + e); return false; }
    }

    void micSettings() {
        if (!sysMicOn) return;
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        io.execute(() -> { try { sysMic.settings(pr.getFloat("micVol", 1f), pr.getBoolean("micMute", false), pr.getBoolean("micLoop", false)); } catch (Exception e) { log("mic: " + e.getMessage()); } });
    }

    /** returns the sound's length in s (0 = didn't play) */
    double micPlay(File f) {
        android.content.SharedPreferences pr = dev.vrfrida.Settings.prefs(this);
        if (!sysMicOn && !micStart()) return 0;
        ui.post(this::rebuild);
        double sec = 0;
        try {
            sec = sysMic.play(f, pr.getFloat("micVol", 1f), pr.getBoolean("micMute", false), pr.getBoolean("micLoop", false));
            if (pr.getBoolean("micHear", true)) ui.post(() -> playPreview(f));
            Thread.sleep(300);
        } catch (Exception e) { log("mic: " + e.getMessage()); }
        ui.post(this::refreshMicLog);
        return sec;
    }

    View logcatTab() {
        LinearLayout d = vbox();
        String pkg = sel != null ? sel.ai.packageName : null;
        TextView t = text(sel != null ? sel.label : "select a game on the Games tab", 20, m3("onSurface"));
        d.addView(t);
        if (!canReadLogs()) {
            TextView w = text("No root: Android only shows vrfrida its own log lines. To see the game's, run this once from a PC (SideQuest / adb):\n"
                    + "  adb shell pm grant dev.vrfrida android.permission.READ_LOGS\nthen fully close and reopen vrfrida. The Game log below works without it.", 13, col("NotifWarn"));
            w.setTypeface(Typeface.MONOSPACE);
            w.setTextIsSelectable(true);
            w.setPadding(0, dp(6), 0, dp(6));
            d.addView(w);
        }
        LinearLayout b = hbox();
        b.addView(withIcon(button(logcat.running ? "Restart" : "Start", true, v -> { if (sel != null) startLogcat(sel); rebuild(); }, false), "play"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Stop", false, v -> { logcat.stop(); rebuild(); }, false), "stop"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Copy", false, v -> copyText("logcat", logcat.text(200000)), false), "upload"), lpm(0, -2, 1, 3));
        b.addView(withIcon(button("Launch game", false, v -> launchAndInject(), true), "play"), lpm(0, -2, 1, 3));
        d.addView(b);
        if (pkg != null) {
            d.addView(row("Start with Launch", checkbox(cfg.logcatOnLaunch, "record this game's logcat every time you press Launch", v -> { cfg.logcatOnLaunch = v; cfg.save(this, pkg); })));
            d.addView(row("Warnings + errors only", checkbox(cfg.logcatWarn, "hide info / debug lines (applies on the next Start)", v -> { cfg.logcatWarn = v; cfg.save(this, pkg); })));
        }
        d.addView(section("Logcat"));
        logcatHead = text("", 12, m3("onSurfaceVariant"));
        d.addView(logcatHead);
        logcatView = text("", 11, col("Text"));
        logcatView.setTypeface(Typeface.MONOSPACE);
        logcatView.setTextIsSelectable(true);
        logcatView.setBackground(rrKey("FrameBg"));
        logcatView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = lp(-1, -2, 0);
        lp.setMargins(0, dp(6), 0, 0);
        d.addView(logcatView, lp);
        if (pkg != null) {
            d.addView(section("Game log (patched game: loader + menu messages, no root needed)"));
            TextView gl = text(readTail(NoRoot.obbGameLog(pkg), 12000, "none yet (patch with this vrfrida version, then start the game)"), 11, col("Text"));
            gl.setTypeface(Typeface.MONOSPACE);
            gl.setTextIsSelectable(true);
            gl.setBackground(rrKey("FrameBg"));
            gl.setPadding(dp(10), dp(8), dp(10), dp(8));
            d.addView(gl, lp(-1, -2, 0));
        }
        if (pkg != null) {
            LinearLayout cb = hbox();
            cb.addView(withIcon(button("Read crashes", true, v -> readCrashes(), false), "warning"), lpm(0, -2, 1, 3));
            cb.addView(withIcon(button("Copy", false, v -> copyText("crash report", crashText), false), "upload"), lpm(0, -2, 1, 3));
            LinearLayout.LayoutParams clp = lp(-1, -2, 0);
            clp.setMargins(0, dp(14), 0, 0);
            d.addView(cb, clp);
            crashBox = vbox();
            d.addView(crashBox);
            fillCause();
            crashView = terminal(d, "crashes " + pkg, 11);
            crashView.setText(crashText.isEmpty() || !pkg.equals(crashPkg) ? "press Read crashes" : crashText);
        }
        ui.post(this::refreshLogcat);
        return d;
    }

    TextView crashView;
    String crashText = "", crashPkg = "";
    CrashCause crashCause;     // of crashText
    String crashNew = "";      // plugins that changed since the game last ran fine
    LinearLayout crashBox;

    /** what happened, in words, and the button that helps */
    void fillCause() {
        if (crashBox == null) return;
        crashBox.removeAllViews();
        if (crashCause == null || sel == null || !sel.ai.packageName.equals(crashPkg)) return;
        crashBox.addView(section("What happened"));
        crashBox.addView(text(crashCause.title, 18, m3("onSurface")));
        TextView w = text(crashCause.why + (crashCause.fix == CrashCause.PLUGINS && !crashNew.isEmpty() ? "\nChanged since it last ran fine: " + crashNew : ""), 14, m3("onSurfaceVariant"));
        w.setPadding(0, dp(2), 0, dp(4));
        crashBox.addView(w);
        View b = null;
        switch (crashCause.fix) {
            case CrashCause.BRIDGE: b = button("Rebuild bridge", true, v -> job("rebuild bridge", g -> Bridge.ensure(this, g.ai, true, this::log)), true); break;
            case CrashCause.DELAY: if (cfg.delay < 120) b = button("Menu Delay +10 s", true, v -> {
                cfg.delay = Math.min(120, cfg.delay + 10); cfg.save(this, sel.ai.packageName); dropOtherTabs(); snack("Menu Delay is " + cfg.delay + " s now", null, null);
            }, false); break;
            case CrashCause.PLUGINS: b = button("Plugins \u203a", true, v -> goTab(1), false); break;
            case CrashCause.RULES: b = button("Add the rules again", true, v -> io.execute(() -> {
                String err = Root.allowFrida();
                log(err.isEmpty() ? "SELinux rules for frida-inject added" : "couldn't add SELinux rules: " + err);
                snack(err.isEmpty() ? "Rules added, launch again" : "Couldn't add the rules", null, null);
            }), false); break;
            case CrashCause.VANILLA: b = button("Launch (no menu)", true, v -> launchNoMenu(), true); break;
        }
        if (b == null) return;
        LinearLayout r = hbox();
        r.addView(b, lpm(-2, -2, 0, 3));
        crashBox.addView(r);
    }

    void readCrashes() {
        if (sel == null) return;
        Game g = sel;
        if (crashView != null) crashView.setText("reading...");
        io.execute(() -> {
            String t = CrashReader.read(g.ai.packageName, g.ai.uid, rootOk, canReadLogs());
            File lf = Paths.log(g.ai.packageName);
            // without root there's no tombstone to go by
            CrashCause cause = rootOk ? CrashCause.of(t, lf.isFile() ? Files.head(lf, 80) + "\n" + readTail(lf, 20000, "") : "") : null;
            long fine = Stats.sp(this).getLong("st_goodAt_" + g.ai.packageName, 0);
            List<String> ch = new ArrayList<>();
            if (fine > 0) for (File f : Core.pluginsFor(g.ai.packageName, null, dev.vrfrida.Settings.load(this, g.ai.packageName).disabledPlugins)) if (f.lastModified() > fine) ch.add(f.getName());
            ui.post(() -> { crashText = t; crashPkg = g.ai.packageName; crashCause = cause; crashNew = String.join(", ", ch); fillCause(); if (crashView != null) crashView.setText(colorReport(t)); });
        });
    }

    View logTab() {
        LinearLayout d = vbox();
        LinearLayout head = hbox();
        TextView t = text(sel != null ? sel.label : "", 20, m3("onSurface"));
        head.addView(t, lp(0, -2, 1));
        head.addView(button("Clear", false, v -> { synchronized (appLog) { appLog.setLength(0); } logSig = ""; refreshLogs(); }, false));
        d.addView(head);
        logView = text("", 12, col("Text"));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setBackground(rrKey("FrameBg"));
        logView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = lp(-1, -2, 0);
        lp.setMargins(0, dp(6), 0, 0);
        d.addView(logView, lp);
        return d;
    }

    // ================================================================ app style: host window, background, cursor, boot
    AppStyle st;
    UiSfx sfx;
    FrameLayout host, slot;
    AppBgView appBg;
    MenuBgView appMenuBg;
    CursorView cursor;
    BootView boot;
    volatile String lastLine = "";
    boolean animateNext, navAnim;
    int motionDir = 1;

    // AV2: one selection pill that slides between nav items. goTab records the old pill's screen spot; the new rail/bar
    // springs the new selected pill in from there (the pill itself moves, so it scrolls correctly and carries no state).
    View curNavPill;
    final int[] navPillFromLoc = new int[2];
    boolean pendingPillSlide;

    /** the selected nav pill: remember it, and if goTab asked for a slide, spring it in from the old selection's spot */
    void navPill(View pill) {
        curNavPill = pill;
        if (!st.motion() || !pendingPillSlide) return;
        pendingPillSlide = false;
        final int fromX = navPillFromLoc[0], fromY = navPillFromLoc[1];
        pill.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            public boolean onPreDraw() {
                pill.getViewTreeObserver().removeOnPreDrawListener(this);
                int[] now = new int[2];
                pill.getLocationOnScreen(now);
                float dx = fromX - now[0], dy = fromY - now[1];
                if (Math.hypot(dx, dy) > 1 && Math.hypot(dx, dy) < 2600) {
                    pill.setTranslationX(dx);
                    pill.setTranslationY(dy);
                    pill.animate().translationX(0).translationY(0).setDuration(mt(520)).setInterpolator(spring()).start();
                }
                return true;
            }
        });
    }
    final ExecutorService toolsExec = Executors.newSingleThreadExecutor();   // Tools tab shell commands

    int m3(String role, float alpha) { return (m3(role) & 0x00FFFFFF) | (Math.round(Math.max(0, Math.min(1, alpha)) * 255) << 24); }

    /** motion duration scaled by the Motion speed setting */
    long mt(long ms) { return Math.max(1, Math.round(ms / st.motionSpeed())); }

    /** the window: animated background, the tab UI (rebuilt), cursor on top. Built once, rebuild() only swaps the slot */
    void buildHost() {
        host = new FrameLayout(this);
        appBg = new AppBgView(this);
        host.addView(appBg, new FrameLayout.LayoutParams(-1, -1));
        appMenuBg = new MenuBgView(this, look, new MenuBgView.Source() {
            @Override public MenuCfg cfg() { return globalCfg; }
            @Override public Map<String, float[]> colors() { return look.colors(globalCfg.str("theme"), MainActivity.this, (float) globalCfg.root.optDouble("rainbowSpeed", 0.05)); }
            @Override public boolean animate() { return st.bgAnimate(); }
        });
        host.addView(appMenuBg, new FrameLayout.LayoutParams(-1, -1));
        slot = new FrameLayout(this);
        host.addView(slot, new FrameLayout.LayoutParams(-1, -1));
        cursor = new CursorView(this);
        host.addView(cursor, new FrameLayout.LayoutParams(-1, -1));
        setContentView(host);
    }

    /** push the current style into the long-lived views (no rebuild needed for these) */
    void applyHostStyle() {
        if (host == null || S == null) return;
        String bgk = st.bg();
        Glass.on = st.glass();
        appBg.over = bgk.equals("menu") ? appMenuBg : null;
        appBg.wall = bgk.equals("wallpaper") ? Wallpaper.load(st.wall()) : null;
        Glass.blur = st.glassBlur();
        Glass.refraction = st.glassRefraction(); Glass.depth = st.glassDepth(); Glass.dispersion = st.glassDispersion();
        Glass.lightAngle = st.glassLightAngle(); Glass.lightI = st.glassLight();
        Glass.frame();
        if (!Glass.on) Glass.backdrop = null;
        AppBgView.frameMs = st.bgRate().equals("still") ? 0 : st.bgRate().equals("half") ? 66 : 33;
        appBg.set(bgk, st.bgStrength(), st.bgSpeed(), st.bgAnimate(), m3("surface", 1 - st.seeThrough()), m3("primary"), m3("secondary"), m3("tertiary"), m3("onSurface"), m3("primaryContainer"), st.bgFollow());
        appMenuBg.setVisibility(bgk.equals("menu") ? View.VISIBLE : View.GONE);
        appMenuBg.setAlpha(st.bgStrength() * (1 - st.seeThrough()));
        styleCursor(cursor);
        boolean clear = st.seeThrough() > 0;
        if (clear != windowClear && android.os.Build.VERSION.SDK_INT >= 30) {   // only while it's used: a clear window costs the compositor blending
            windowClear = clear;
            getWindow().setBackgroundDrawable(new ColorDrawable(clear ? Color.TRANSPARENT : Color.BLACK));
            setTranslucent(clear);
        }
    }
    boolean windowClear;

    void styleCursor(CursorView c) { c.style(st.cursor(), st.cursorSize(), st.cursorColor(), st.cursorTrail(), m3("primary"), m3("tertiary")); }

    /** hide / show the Quest's own cursor over this app (root: agent in vrshell, see Core.shellCursor) */
    void syncQuestPointer() {
        if (!rootOk) return;
        boolean want = st.hidePointer() && !st.cursor().equals("off");
        io.execute(() -> {
            String tok = "";
            if (want) for (int i = 0; i < 10 && (tok = Core.ownPanelToken(getPackageName())).isEmpty(); i++) {
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
            if (want && tok.isEmpty()) { log("Quest pointer: couldn't find this app's panel, the Quest cursor stays"); return; }
            core.shellCursor(tok);
        });
    }

    void configureSfx(boolean bootSound) {
        boolean on = st.sfx();
        String pack = st.sfxPack();
        float vol = st.sfxVol();
        boolean hov = st.sfxHover();
        io.execute(() -> { sfx.configure(on, pack, vol, hov); if (bootSound) sfx.playWhenReady("boot"); });
    }

    void showBoot(boolean withSound) {
        if (boot != null) return;
        if (S == null) colorsNow();
        boot = new BootView(this, st.boot().equals("off") ? "material" : st.boot(), S,
                () -> lastLine.isEmpty() ? status : lastLine, () -> { boot = null; sfx.play("whoosh"); enterMotion(tabScroll != null ? tabScroll.getChildAt(0) : null); });
        boot.font = st.emphasized();
        host.addView(boot, new FrameLayout.LayoutParams(-1, -1));
        configureSfx(withSound);
    }

    Setup setup;

    /** first launch setup (Setup.java), under the cursor and over everything else */
    void showSetup(boolean again) {
        if (setup != null) return;
        setup = new Setup(this, again);
        host.addView(setup, host.indexOfChild(cursor), new FrameLayout.LayoutParams(-1, -1));
        setupCovers(true);
    }

    /** nothing behind the setup screen shows, so it doesn't draw either */
    void setupCovers(boolean on) { slot.setVisibility(on ? View.INVISIBLE : View.VISIBLE); appBg.setVisibility(on ? View.INVISIBLE : View.VISIBLE); }

    void setupGone() {
        if (setup == null) return;
        host.removeView(setup);
        setup = null;
        if (pendingAuto != null) pendingAuto.run();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() { if (setup == null || !setup.back()) super.onBackPressed(); }

    void bootReady() { if (boot != null) boot.ready(); }

    /**
     * press / hover motion with a spring: Material squishes (shrinks + corners tighten, like the menu's m3Button),
     * Liquid Glass swells. Letting go springs back past 1 by the Bounce amount.
     */
    void pressMotion(View v) {
        if (!st.motion()) return;
        boolean glass = st.glass();
        android.animation.StateListAnimator sla = new android.animation.StateListAnimator();
        sla.addState(new int[]{android.R.attr.state_pressed}, scaleTo(v, glass ? 1.06f : 0.94f, 110, new android.view.animation.DecelerateInterpolator()));
        sla.addState(new int[]{android.R.attr.state_hovered}, scaleTo(v, 1.035f, 320, spring()));
        sla.addState(new int[0], scaleTo(v, 1f, 420, spring()));
        v.setStateListAnimator(sla);
        if (glass) return;
        Drawable bgd = v.getBackground();
        if (bgd instanceof android.graphics.drawable.RippleDrawable) bgd = ((android.graphics.drawable.RippleDrawable) bgd).getDrawable(0);
        if (!(bgd instanceof GradientDrawable)) return;
        GradientDrawable g = (GradientDrawable) bgd;
        float base = g.getCornerRadius();
        if (base <= 0) return;
        final android.animation.ValueAnimator[] cur = {null};
        v.setOnTouchListener((x, e) -> {
            int act = e.getActionMasked();
            if (act != MotionEvent.ACTION_DOWN && act != MotionEvent.ACTION_UP && act != MotionEvent.ACTION_CANCEL) return false;
            if (cur[0] != null) cur[0].cancel();
            boolean down = act == MotionEvent.ACTION_DOWN;
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(g.getCornerRadius(), down ? base * 0.45f : base);
            va.setDuration(mt(down ? 120 : 460));
            va.setInterpolator(down ? new android.view.animation.DecelerateInterpolator() : spring());
            va.addUpdateListener(an -> g.setCornerRadius(Math.max(0, (float) an.getAnimatedValue())));
            va.start();
            cur[0] = va;
            return false;
        });
    }

    android.animation.Animator scaleTo(View v, float s, long ms) { return scaleTo(v, s, ms, new android.view.animation.DecelerateInterpolator()); }

    android.animation.Animator scaleTo(View v, float s, long ms, android.animation.TimeInterpolator in) {
        android.animation.ObjectAnimator a = android.animation.ObjectAnimator.ofPropertyValuesHolder(v,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, s), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, s));
        a.setDuration(mt(ms));
        a.setInterpolator(in);
        return a;
    }

    /** a tab's content comes in: children spring up + fade in one after another */
    void enterMotion(View body) {
        if (body == null || !st.motion() || boot != null) return;
        android.view.animation.Interpolator in = spring();
        if (body instanceof ViewGroup && ((ViewGroup) body).getChildCount() > 0) {
            ViewGroup g = (ViewGroup) body;
            int n = Math.min(g.getChildCount(), 18);
            for (int i = 0; i < n; i++) {
                View c = g.getChildAt(i);
                c.setAlpha(0f);
                c.setTranslationY(dp(22) * motionDir);
                c.setScaleX(0.97f); c.setScaleY(0.97f);
                c.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f).setStartDelay(mt(i * 32L)).setDuration(mt(520)).setInterpolator(in).start();
            }
        } else {
            body.setAlpha(0f);
            body.setTranslationY(dp(18));
            body.animate().alpha(1f).translationY(0).setDuration(mt(480)).setInterpolator(in).start();
        }
    }

    // ---------------------------------------------------------------- window input hooks: cursor, ui sounds
    final int[] hostLoc = new int[2];
    View hoverView;
    float downX, downY;
    boolean downMoved;

    /** deepest visible, enabled, clickable view under (x, y) in v's coordinates */
    static View clickableAt(View v, float x, float y) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                float cx = x + g.getScrollX() - c.getLeft() - c.getTranslationX(), cy = y + g.getScrollY() - c.getTop() - c.getTranslationY();
                if (cx >= 0 && cy >= 0 && cx < c.getWidth() && cy < c.getHeight()) {
                    View r = clickableAt(c, cx, cy);
                    if (r != null) return r;
                }
            }
        }
        return v.isClickable() && v.isEnabled() ? v : null;
    }

    View clickableAtWindow(float wx, float wy) {
        if (host == null) return null;
        host.getLocationInWindow(hostLoc);
        View top = boot != null ? boot : setup != null ? setup : slot;
        return clickableAt(top, wx - hostLoc[0] - top.getLeft(), wy - hostLoc[1] - top.getTop());
    }

    final int[] magLoc = new int[2];

    void pointerAt(float wx, float wy, boolean pressed) {
        if (host == null) return;
        host.getLocationInWindow(hostLoc);
        float x = wx - hostLoc[0], y = wy - hostLoc[1];
        View v = clickableAtWindow(wx, wy);
        if (v != hoverView) { if (v != null && !pressed) sfx.play("hover"); hoverView = v; }
        cursor.move(x, y, v != null);
        // magnetic pull toward the centre of a small hovered control (big rows / cards would drag the cursor around)
        if (v != null && v.getWidth() < dp(220) && v.getHeight() < dp(80)) {
            v.getLocationInWindow(magLoc);
            cursor.magnet(magLoc[0] - hostLoc[0] + v.getWidth() / 2f, magLoc[1] - hostLoc[1] + v.getHeight() / 2f);
        } else cursor.magnet(-1, -1);
        appBg.px = x; appBg.py = y;
        Glass.lightAt(wx, wy);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        try {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_HOVER_MOVE || a == MotionEvent.ACTION_HOVER_ENTER) { pointerAt(e.getX(), e.getY(), false); }
            else if (a == MotionEvent.ACTION_HOVER_EXIT) { cursor.exit(); hoverView = null; appBg.px = -1; }
        } catch (Throwable ignored) {}
        return super.dispatchGenericMotionEvent(e);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        try {
            if (a == MotionEvent.ACTION_DOWN) {
                downX = e.getX(); downY = e.getY(); downMoved = false;
                pointerAt(e.getX(), e.getY(), true);
                host.getLocationInWindow(hostLoc);
                cursor.press(e.getX() - hostLoc[0], e.getY() - hostLoc[1]);
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (Math.hypot(e.getX() - downX, e.getY() - downY) > dp(10)) downMoved = true;
                pointerAt(e.getX(), e.getY(), true);
            }
        } catch (Throwable ignored) {}
        boolean r = super.dispatchTouchEvent(e);
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            cursor.release();
            if (a == MotionEvent.ACTION_UP && !downMoved && clickableAtWindow(e.getX(), e.getY()) != null)
                ui.post(() -> { if (!sfx.playedWithin(80)) sfx.play("click"); });   // after performClick, so a widget's own sound wins
        }
        return r;
    }

    // ================================================================ Customize tab
    void styleChanged(boolean rebuild) {
        appLookChanged(false);
        syncQuestPointer();
        configureSfx(false);
        if (rebuild) rebuild(); else applyHostStyle();
    }

    View sChoice(String label, String key, String[] vals, String[] labels, String cur) {
        return row(label, combo(labels, AppStyle.index(vals, cur), i -> { st.put(key, vals[i]); styleChanged(true); }));   // the rebuild also shows the new pick
    }

    View sBool(String label, String key, boolean cur, String desc, boolean rebuild) {
        return row(label, checkbox(cur, desc, v -> { st.put(key, v); if (rebuild) ui.postDelayed(() -> styleChanged(true), mt(200)); else styleChanged(false); }));
    }

    /** rebuildOnRelease: the value changes layout, so the ui is rebuilt when the slider is let go (not mid-drag) */
    View sSlider(String label, String key, double cur, double min, double max, int dec, boolean rebuildOnRelease) {
        return row(label, slider(cur, min, max, dec, v -> { st.put(key, v); if (!rebuildOnRelease) styleChanged(false); else appLookChanged(false); },
                rebuildOnRelease ? () -> styleChanged(true) : null));
    }

    View themeSwatches() {
        LinearLayout all = vbox();
        String cur = st.theme();
        int perRow = 6;
        LinearLayout r = null;
        for (int i = 0; i < AppStyle.THEMES.length; i++) {
            if (i % perRow == 0) { r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL); all.addView(r, lp(-1, -2, 0)); }
            final String id = AppStyle.THEMES[i];
            boolean on = id.equals(cur);
            LinearLayout chip = vbox();
            chip.setGravity(Gravity.CENTER_HORIZONTAL);
            chip.setPadding(dp(6), dp(10), dp(6), dp(8));
            int[] sw = st.swatch(this, look, globalCfg, id);
            // Android-wallpaper-style swatch: primary top half, secondaryContainer + tertiary quarters, on the surface
            View dot = new View(this) {
                final Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas c) {
                    float w = getWidth(), h = getHeight(), rad = Math.min(w, h) / 2 - dp(3), cx = w / 2, cy = h / 2;
                    pp.setColor(sw[3]); c.drawCircle(cx, cy, rad, pp);
                    float r2 = rad * 0.78f;
                    pp.setColor(sw[0]); c.drawArc(cx - r2, cy - r2, cx + r2, cy + r2, 180, 180, true, pp);
                    pp.setColor(sw[1]); c.drawArc(cx - r2, cy - r2, cx + r2, cy + r2, 90, 90, true, pp);
                    pp.setColor(sw[2]); c.drawArc(cx - r2, cy - r2, cx + r2, cy + r2, 0, 90, true, pp);
                    if (id.equals("menu")) { pp.setColor(sw[3]); c.drawCircle(cx, cy, rad * 0.3f, pp); pp.setColor(sw[0]); c.drawCircle(cx, cy, rad * 0.16f, pp); }
                    if (on) { pp.setStyle(Paint.Style.STROKE); pp.setStrokeWidth(dp(2.5f)); pp.setColor(m3("primary")); c.drawCircle(cx, cy, rad + dp(1.5f), pp); pp.setStyle(Paint.Style.FILL); }
                }
            };
            chip.addView(dot, new LinearLayout.LayoutParams(dp(40), dp(40)));
            TextView lb = text(AppStyle.THEME_LABELS[i], 12, on ? m3("onSurface") : m3("onSurfaceVariant"));
            lb.setGravity(Gravity.CENTER);
            lb.setSingleLine(true);
            lb.setPadding(0, dp(4), 0, 0);
            chip.addView(lb, lp(-1, -2, 0));
            chip.setBackground(ripple(rr(on ? m3("secondaryContainer") : 0, 14), m3("onSurface")));
            chip.setOnClickListener(v -> { st.put("appTheme", id); sfx.play("on"); styleChanged(true); });
            pressMotion(chip);
            r.addView(chip, lpm(0, -2, 1, 3));
        }
        if (r != null) for (int k = AppStyle.THEMES.length % perRow; k > 0 && k < perRow; k++) r.addView(new View(this), lpm(0, 1, 1, 3));
        return all;
    }

    View customizeTab() {
        LinearLayout d = vbox();
        TextView intro = text("How this app looks, moves and sounds. Saved right away, only on this headset (the in-game menu has its own look on the Menu Look tab).", 13, m3("onSurfaceVariant"));
        intro.setPadding(dp(4), dp(4), 0, dp(4));
        d.addView(intro);

        d.addView(section("Style"));
        d.addView(sChoice("Design", "design", AppStyle.DESIGNS, AppStyle.DESIGN_LABELS, st.design()));
        if (st.glass()) {
            d.addView(sSlider("Frost", "glassBlur", st.glassBlur(), 0, 1, 2, false));
            d.addView(sSlider("Refraction", "glassRefraction", st.glassRefraction(), 0, 1, 2, false));
            d.addView(sSlider("Depth", "glassDepth", st.glassDepth(), 0, 1, 2, false));
            d.addView(sSlider("Dispersion", "glassDispersion", st.glassDispersion(), 0, 1, 2, false));
            d.addView(sSlider("Light angle", "glassLightAngle", st.glassLightAngle(), 0, 360, 0, false));
            d.addView(sSlider("Light intensity", "glassLight", st.glassLight(), 0, 1, 2, false));
            d.addView(sSlider("Glass tint", "glassTint", st.glassTint(), 0, 1, 2, true));
        }

        d.addView(section("Colors"));
        TextView ci = text("Follow menu uses the in-game menu's theme (Menu Look tab), so both always match. Pick a color to pin this app to it.", 13, m3("onSurfaceVariant"));
        ci.setPadding(dp(4), 0, 0, dp(4));
        d.addView(ci);
        d.addView(themeSwatches());
        if (st.theme().equals("materialyou")) {
            d.addView(sSlider("Hue", "hue", st.hue(), 0, 359, 0, true));
            d.addView(sSlider("Colorfulness", "chroma", st.chroma(), 0, 110, 0, true));
        }
        d.addView(sChoice("Mode", "mode", AppStyle.MODES, AppStyle.MODE_LABELS, st.mode()));

        d.addView(section("Layout"));
        d.addView(sChoice("Navigation", "nav", AppStyle.NAV, AppStyle.NAV_LABELS, st.nav()));
        d.addView(sBool("Tab labels", "navLabels", st.navLabels(), "names under the tab icons", true));
        d.addView(sSlider("UI size", "uiScale", st.uiScale(), 0.7, 1.5, 2, true));
        d.addView(sBool("Scale with window", "fitWindow", st.fitWindow(), "a bigger window makes everything in it bigger, instead of showing more", true));
        d.addView(sSlider("Corner roundness", "corners", st.corners(), 0, 2.5, 2, true));
        d.addView(sSlider("Spacing", "density", st.density(), 0.6, 1.6, 2, true));
        d.addView(sBool("Switch icons", "swIcons", st.swIcons(), "check / cross inside the switch thumb", true));
        d.addView(sChoice("Font", "font", AppStyle.FONTS, AppStyle.FONT_LABELS, st.font()));

        d.addView(section("Background"));
        d.addView(sChoice("App background", "appBg", AppStyle.BGS, AppStyle.BG_LABELS, st.bg()));
        if (st.bg().equals("wallpaper")) d.addView(row("Picture", withIcon(button(wallName(st.wall()), false, v -> pickWallpaper((w, seed) -> {
            st.put("wall", w);
            if (seed != 0) { st.put("wallSeed", seed); st.put("appTheme", "wallpaper"); }
            styleChanged(true);
        }), false), "palette")));
        if (android.os.Build.VERSION.SDK_INT >= 30) d.addView(sSlider("See-through", "seeThrough", st.seeThrough(), 0, 1, 2, true));
        d.addView(sSlider("Strength", "bgStrength", st.bgStrength(), 0, 1, 2, false));
        d.addView(sSlider("Speed", "bgSpeed", st.bgSpeed(), 0.1, 3, 2, false));
        d.addView(sBool("Animate", "animate", st.bgAnimate(), "off = still picture (less GPU)", false));
        d.addView(sChoice("Frame rate", "bgRate", AppStyle.BG_RATES, AppStyle.BG_RATE_LABELS, st.bgRate()));
        d.addView(sBool("Follow pointer", "bgFollow", st.bgFollow(), "the background leans toward the cursor", false));

        d.addView(section("Motion"));
        d.addView(sBool("Animations", "motion", st.motion(), "tab transitions, button press / hover, popups", true));
        d.addView(sSlider("Animation speed", "motionSpeed", st.motionSpeed(), 0.3, 3, 2, false));
        d.addView(sSlider("Bounce", "bounce", st.bounce(), 0, 1, 2, true));

        d.addView(section("Sounds"));
        d.addView(sBool("UI sounds", "sfx", st.sfx(), "clicks, tab switches, toggles, job done / failed", false));
        d.addView(sChoice("Sound pack", "sfxPack", AppStyle.PACKS, AppStyle.PACK_LABELS, st.sfxPack()));
        d.addView(sSlider("Volume", "sfxVol", st.sfxVol(), 0, 1, 2, false));
        d.addView(sBool("Hover ticks", "sfxHover", st.sfxHover(), "soft tick when the pointer moves onto a button", false));
        LinearLayout test = null;
        for (int i = 0; i < UiSfx.NAMES.length; i++) {
            if (i % 5 == 0) { test = new LinearLayout(this); test.setOrientation(LinearLayout.HORIZONTAL); d.addView(test, lp(-1, -2, 0)); }
            String n = UiSfx.NAMES[i];
            TextView b = outlinedButton(n, v -> ui.postDelayed(() -> { if (n.equals("tab")) sfx.tab((int) (System.currentTimeMillis() / 700 % 10)); else sfx.play(n); }, 90), false);
            test.addView(b, lpm(0, -2, 1, 3));
        }

        d.addView(section("Cursor"));
        d.addView(sChoice("Cursor", "cursor", AppStyle.CURSORS, AppStyle.CURSOR_LABELS, st.cursor()));
        d.addView(sSlider("Cursor size", "cursorSize", st.cursorSize(), 8, 48, 0, false));
        d.addView(sChoice("Cursor color", "cursorColor", AppStyle.CURSOR_COLORS, AppStyle.CURSOR_COLOR_LABELS, st.cursorColor()));
        d.addView(sBool("Trail", "cursorTrail", st.cursorTrail(), "fading dots behind the cursor", false));

        d.addView(sBool("Hide Quest pointer" + (rootOk ? "" : " (needs root)"), "hidePointer", st.hidePointer(), "hides the Quest's own dot over this app only (a small agent in the system shell), so just your cursor shows", false));

        d.addView(section("Boot screen"));
        d.addView(sChoice("Boot animation", "boot", AppStyle.BOOTS, AppStyle.BOOT_LABELS, st.boot()));
        d.addView(row("Preview", withIcon(button("Play boot screen", false, v -> { showBoot(true); ui.postDelayed(this::bootReady, 400); }, false), "play")));

        d.addView(row("Setup", withIcon(button("Run setup again", false, v -> showSetup(true), false), "refresh")));

        d.addView(section("Share / reset"));
        LinearLayout sr = hbox();
        sr.addView(withIcon(button("Copy style code", true, v -> copyText("vrfrida style", "vrstyle:" + android.util.Base64.encodeToString(appLook.root.toString().getBytes(), android.util.Base64.NO_WRAP)), false), "upload"), lpm(0, -2, 1, 3));
        sr.addView(withIcon(button("Paste style code", false, v -> pasteStyle(), false), "download"), lpm(0, -2, 1, 3));
        sr.addView(dangerButton("Reset all", v -> {
            JSONObject o = appLook.root;
            for (String k : new String[]{"appTheme", "mode", "hue", "chroma", "design", "seeThrough", "glassBlur", "glassTint", "glassRefraction", "glassDepth", "glassDispersion", "glassLightAngle", "glassLight", "bounce", "density", "swIcons", "bgFollow", "nav", "navLabels", "uiScale", "fitWindow", "corners", "font", "appBg", "wall", "wallSeed", "bgStrength", "bgSpeed", "animate", "bgRate",
                    "motion", "motionSpeed", "sfx", "sfxVol", "sfxPack", "sfxHover", "cursor", "cursorSize", "cursorColor", "cursorTrail", "hidePointer", "boot"}) o.remove(k);
            log("app style reset to defaults");
            styleChanged(true);
        }), lpm(0, -2, 0.8f, 3));
        d.addView(sr);
        return d;
    }

    void pasteStyle() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence t = cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0 ? cm.getPrimaryClip().getItemAt(0).coerceToText(this) : null;
            String s = t == null ? "" : t.toString().trim();
            if (!s.startsWith("vrstyle:")) { log("clipboard has no style code (it starts with vrstyle:)"); sfx.play("error"); return; }
            JSONObject in = new JSONObject(new String(android.util.Base64.decode(s.substring(8), android.util.Base64.DEFAULT), "UTF-8"));
            java.util.Iterator<String> it = in.keys();
            int n = 0;
            while (it.hasNext()) { String k = it.next(); if (k.equals("menu")) continue; appLook.root.put(k, in.get(k)); n++; }
            log("style pasted (" + n + " settings)");
            sfx.play("success");
            styleChanged(true);
        } catch (Exception e) { log("couldn't read that style code: " + e.getMessage()); sfx.play("error"); }
    }

    // ================================================================ Tools tab
    Map<String, String> props;            // getprop values the Tools tab shows, null = not loaded yet
    String toolOut = "", toolCmd = "";
    String adbInfo = "", selinux = "?", storageInfo = "", batteryInfo = "", backupInfo = "";
    boolean updatesBlocked;

    // Meta's capture settings: the built-in recorder / casting read them when a recording starts
    static final String[][] CAPTURE = {
            {"debug.oculus.capture.width", "Recording size", "Default|1024x1024|1280x720|1920x1080|1600x1600|2560x1440"},
            {"debug.oculus.capture.fps", "Recording FPS", "Default|24|30|60"},
            {"debug.oculus.capture.bitrate", "Recording bitrate (bit/s)", "Default|5000000|10000000|20000000|40000000"},
            {"debug.oculus.fullRateCapture", "Full-rate capture", "Default|0|1"},
    };

    static final String[][] PERF = {
            {"debug.oculus.refreshRate", "Refresh rate", "Default|72|80|90|120"},
            {"debug.oculus.cpuLevel", "CPU level", "Default|0|1|2|3|4|5"},
            {"debug.oculus.gpuLevel", "GPU level", "Default|0|1|2|3|4|5"},
            {"debug.oculus.textureWidth", "Render resolution (per eye)", "Default|1024|1440|1680|1832|2016|2208|2448|2752|3072"},
            {"debug.oculus.foveation.level", "Fixed foveation", "Default|0|1|2|3|4"},
    };

    // FreeXR's safe-root-things: {preference, label, options, values, "restart" = the shell only reads it when it starts}. Which ones
    // exist depends on the Horizon OS version, so the rows come from what oculuspreferences can read on this headset
    static final String[][] TWEAKS = {
            {"debug_navigator_state", "Home menu", "Dock|Navigator", "0|1", "restart"},
            {"navigator_enabled", "Home menu", "Dock|Navigator", "false|true", "restart"},   // goes through BOOT_CONFIG, see homeMenu
            {"navigator_background_disabled", "Navigator background fog", "On|Off", "false|true", "restart"},
            {"panel_scaling", "Resize panels", "On|Off", "true|false", "restart"},
            {"debug_infinite_spatial_panels_enabled", "Unlimited floating panels", "On|Off", "true|false", "restart"},
            {"ocui_hulk_ui_enabled", "Hulk UI colors", "On|Off", "true|false", "restart"},
            {"shell_immersive_transitions_enabled", "App transition", "Immersive|Void", "true|false", "restart"},
            {"shell_teleport_anywhere", "Teleport anywhere at home", "On|Off", "true|false", ""},
            {"passthrough_on_demand_enabled", "Double tap for passthrough", "On|Off", "true|false", ""},
            {"vrshell_skip_launchcheck_requires_controllers_enabled", "Open VR apps without controllers", "On|Off", "true|false", ""},
            {"debug_disable_hand_mesh", "Hand model (home and menus, not games)", "Shown|Hidden", "false|true", ""},
            {"debug_disable_hand_outline", "Hand outline (home and menus, not games)", "Shown|Hidden", "false|true", ""},
    };
    // {package, component (older OS name after |), label, option while enabled, option while disabled}
    static final String[][] PARTS = {
            {"com.oculus.vrshell", "com.oculus.panelapp.controlbar.ControlBarActivity|com.oculus.panelapp.controlbar.ControlBarPanelService", "Bar under apps", "Shown", "Hidden"},
            {"com.oculus.systemux", "com.oculus.panelapp.bugreporter.BugReporterActivity", "Report button shortcut", "Report menu", "Library"},
    };
    static final String LED = "/sys/class/leds/", SHELL_RESTART = "am force-stop com.oculus.vrshell";
    static File ledPid() { return new File(Paths.RUN, "led.pid"); }

    // vrshell overwrites navigator_enabled on every start, so the pref alone does nothing. It merges this file over its own config
    // after that, which is how Singularity switches the home menu too
    static final String BOOT_CONFIG = "/sdcard/boot_config.json";

    /** script that switches the home menu; everything else in the file stays (it can hold the app that opens at boot) */
    static String homeMenu(String config, boolean navigator) throws org.json.JSONException {
        JSONObject c = new JSONObject(config.isEmpty() ? "{}" : config);
        JSONObject sys = c.optJSONObject("systemConfiguration");
        if (sys == null) c.put("systemConfiguration", sys = new JSONObject());
        sys.put("navigatorEnabled", navigator);
        return "printf '%s\\n' " + Root.q(c.toString(4)) + " > " + BOOT_CONFIG + " || exit 1\n"
                + setPref("debug_enable_boot_configuration_overrides", "true") + "\n" + setPref("navigator_enabled", "" + navigator) + "\n"
                + "pm " + (navigator ? "enable" : "disable") + " --user 0 com.oculus.systemux/com.oculus.common.navigatoritempinningservice.NavigatorItemPinningService 2>&1\n"
                + "oculuspreferences --getc debug_enable_boot_configuration_overrides | grep -q ': true\\]' || exit 1\n";
    }

    static String setPref(String key, String v) { return "oculuspreferences --setc " + key + " " + v + " 2>&1"; }

    /** with Meta's EVO display on, the dock spins when it's grabbed (Singularity 1.0.10 turns it off too). -1 = Meta's default */
    static String evo(boolean navigator) { return setPref("display_evo_override", navigator ? "-1" : "0") + "\n"; }

    static final int MENU_UNDO_S = 120;
    static File menuPending() { return new File(Paths.RUN, "menu.pending"); }
    M3Dialog keepDlg;

    /** the shell restart can close this app's window, dialog included: onResume asks again while the undo timer runs */
    void askKeepMenu() {
        if (keepDlg != null) keepDlg.dismiss();
        keepDlg = new M3Dialog().title("Keep this home menu?").message("Without Keep it switches back about " + MENU_UNDO_S / 60 + " minutes after the change. If this window closes, open vrfrida again to get back here.")
                // deleted without root first: right after a cold start the root check isn't done yet
                .positive("Keep", (dl, w) -> { if (menuPending().delete()) log("home menu kept"); else tool("keep home menu", "rm " + Root.q(menuPending().getPath()) + " && echo kept || { echo 'too late, it already switched back'; exit 1; }"); })
                .negative("Let it switch back", null);
        keepDlg.show();
    }

    View tweakRow(String[] t) {
        String[] vals = t[3].split("\\|"), opts = t[2].split("\\|");
        String cur = props.get("pref." + t[0]);
        int idx = java.util.Arrays.asList(vals).indexOf(cur);
        if (idx < 0) { opts = (t[2] + "|Now: " + cur).split("\\|"); idx = 2; }
        String[] names = opts;
        return row(t[1], combo(opts, idx, i -> {
            if (i >= vals.length) return;
            // the tool exits 0 even when it refuses, so read the value back
            String set, back;
            if (t[0].equals("navigator_enabled")) {
                try { set = homeMenu(props.getOrDefault("bootconfig", ""), i == 1); back = homeMenu(props.getOrDefault("bootconfig", ""), "true".equals(cur)); }
                catch (org.json.JSONException e) { log(BOOT_CONFIG + " isn't valid JSON, fix or delete it first: " + e.getMessage()); sfx.play("error"); return; }
            } else { back = setPref(t[0], cur); set = setPref(t[0], vals[i]) + "\noculuspreferences --getc " + t[0] + " | grep -q ': " + vals[i] + "\\]' || exit 1\n"; }
            String what = t[1] + " -> " + names[i];
            if (t[4].isEmpty()) { tool(what, set); return; }
            boolean menu = t[1].startsWith("Home menu");
            confirm(what + "?", "Restarts the Quest shell, so the menus go away for a few seconds. If games get sent back to home afterwards, reboot the headset."
                    + (menu ? "\n\nIt switches back by itself after " + MENU_UNDO_S / 60 + " minutes unless you press Keep. If vrfrida closes, open it again to see Keep." : ""), "Switch", () -> {
                if (!menu) { tool(what, set + SHELL_RESTART); return; }
                // a broken home menu could leave no way back into this app, so a detached script undoes it
                String keep = Root.q(menuPending().getPath()), id = "" + System.currentTimeMillis();   // id: an older switch's timer must not undo this one
                String undo = "sleep " + MENU_UNDO_S + "; [ \"$(cat " + keep + " 2>/dev/null)\" = " + id + " ] || exit; rm -f " + keep + "\n(" + evo(vals[1].equals(cur)) + back + ")\n" + SHELL_RESTART;
                tool(what, evo(i == 1) + set + "echo " + id + " > " + keep + "\nsetsid sh -c " + Root.q(undo) + " < /dev/null > /dev/null 2>&1 &\n" + SHELL_RESTART);
                askKeepMenu();
            });
        }));
    }

    void tweaksSection(LinearLayout d) {
        d.addView(section("Quest tweaks"));
        TextView th = text("From FreeXR's safe-root-things. They stay after a reboot, except the LED.", 13, m3("onSurfaceVariant"));
        th.setPadding(dp(4), 0, 0, dp(4));
        d.addView(th);
        List<String> missing = new ArrayList<>();
        boolean oldMenu = props.containsKey("pref.debug_navigator_state");
        for (String[] t : TWEAKS) {
            if (t[0].equals("navigator_enabled") && oldMenu) continue;
            if (props.containsKey("pref." + t[0])) d.addView(tweakRow(t));
            else if (!t[0].equals("debug_navigator_state") || !props.containsKey("pref.navigator_enabled")) missing.add(t[1]);
        }
        for (String[] p : PARTS) {
            String c = props.get("part." + p[0]);
            if (c == null) { missing.add(p[2]); continue; }
            boolean off = c.endsWith(" off");
            String comp = p[0] + "/" + c.split(" ")[0];
            d.addView(row(p[2], combo(new String[]{p[3], p[4]}, off ? 1 : 0, i -> confirm(p[2] + " -> " + p[3 + i] + "?",
                    "Restarts " + (p[0].endsWith("vrshell") ? "the Quest shell" : "the Quest system UI") + ", so the menus go away for a few seconds. If games get sent back to home afterwards, reboot the headset.", "Switch",
                    // not disable-user: Android only takes that for whole packages. pm exits 0 even when refused, so check what it says
                    () -> tool(p[2] + " -> " + p[3 + i], "o=$(pm " + (i == 0 ? "enable" : "disable") + " --user 0 " + comp + " 2>&1); echo \"$o\"; echo \"$o\" | grep -q 'new state: "
                            + (i == 0 ? "enabled" : "disabled") + "'")))));
        }
        if ("1".equals(props.get("led"))) {
            LinearLayout led = hbox();
            String rgb = "echo $$ > " + Root.q(ledPid().getPath()) + "\nrgb() { echo $1 > " + LED + "red/brightness; echo $2 > " + LED + "green/brightness; echo $3 > " + LED + "blue/brightness; }\n";
            led.addView(button("Battery", false, v -> led("battery", rgb + "while true; do b=$(cat /sys/class/power_supply/battery/capacity)\n"
                    + "if [ $b -ge 50 ]; then rgb $(( (100 - b) * 255 / 50 )) 255 0; else rgb 255 $(( b * 255 / 50 )) 0; fi; sleep 10; done"), false), lpm(0, -2, 1, 3));
            led.addView(button("Rainbow", false, v -> led("rainbow", rgb + "while true; do i=0; while [ $i -le 250 ]; do rgb $((255 - i)) $i 0; i=$((i + 10)); sleep 0.05; done\n"
                    + "i=0; while [ $i -le 250 ]; do rgb 0 $((255 - i)) $i; i=$((i + 10)); sleep 0.05; done\ni=0; while [ $i -le 250 ]; do rgb $i 0 $((255 - i)); i=$((i + 10)); sleep 0.05; done; done"), false), lpm(0, -2, 1, 3));
            led.addView(button("Off", false, v -> led("off", null), false), lpm(0, -2, 1, 3));
            d.addView(row("Headset LED", led));
        }
        d.addView(row("Controllers", button("Controller info", false, v -> tool("controller info", "timeout 5 rstest info 2>&1 | grep 'model:'", false), false)));
        if (!missing.isEmpty() && props.containsKey("led")) {
            TextView no = text("Not on this Horizon OS version: " + String.join(", ", missing) + ".", 13, m3("onSurfaceVariant"));
            no.setPadding(dp(4), dp(4), 0, dp(4));
            d.addView(no);
        }
    }

    static final String PSY = "/sys/class/power_supply/";
    static File chargePid() { return new File(Paths.RUN, "charge.pid"); }
    static String chargePower(int off) { return "for f in " + PSY + "usb/input_suspend " + PSY + "wireless/input_suspend; do [ -w $f ] && echo " + off + " > $f; done\n"; }

    /** cuts charger power at `limit` % and gives it back 3 % lower. Off / reboot = normal charging */
    static String chargeScript(int limit) {
        String stop = Core.stopSh(chargePid(), true) + "\n" + chargePower(0);
        if (limit == 0) return stop + "echo charging normally";
        String loop = "echo $$ > " + Root.q(chargePid().getPath()) + "\ntrap " + Root.q(chargePower(0) + "exit") + " TERM INT\nhold=0\n"
                + "while true; do c=$(cat " + PSY + "battery/capacity)\n[ \"$c\" -ge " + limit + " ] && hold=1; [ \"$c\" -le " + (limit - 3) + " ] && hold=0\n"
                + "if [ $hold = 1 ]; then " + chargePower(1) + "else " + chargePower(0) + "fi\nsleep 15; : limit=" + limit + "; done";
        return stop + "setsid sh -c " + Root.q(loop) + " < /dev/null > /dev/null 2>&1 &\necho \"stops charging at " + limit + "% until you turn it off or reboot\"";
    }

    // Quest 3 lists two gauges that disagree: the one with "soh" (state of health) is the chip on the battery itself, so it wins
    static final String HEALTH = "b=" + PSY + "battery; for s in " + PSY + "*/soh; do [ -r $s ] && b=${s%/soh}; done\n"
            + "h=$(cat $b/soh 2>/dev/null); f=$(cat $b/charge_full 2>/dev/null); d=$(cat $b/charge_full_design 2>/dev/null); c=$(cat $b/cycle_count 2>/dev/null)\n"
            + "o=; [ \"${f:-0}\" -gt 0 ] && [ \"${d:-0}\" -gt 0 ] && { [ \"${h:-0}\" -gt 0 ] || h=$((f * 100 / d)); o=\", holds $((f / 1000)) of $((d / 1000)) mAh\"; }\n"
            + "[ \"${c:-0}\" -gt 0 ] && o=\"$o, $c charge cycles\"\n[ \"${h:-0}\" -gt 0 ] && echo \"bathealth=$h%$o\"\n";

    static final String[] INFO_ROWS = {"Headset", "Software", "Screen", "Memory", "Storage wear", "Controllers", "Wi-Fi", "Heat", "Starts"};
    // prints info.<row>=<text>; a row the headset has nothing for stays away. No serial numbers or network names: people post screenshots
    static final String INFO = "i() { [ -n \"$2\" ] && echo \"info.$1=$2\"; }\n"
            + "i \"Headset\" \"$(getprop ro.product.model), $(getprop ro.soc.model) chip, Android $(getprop ro.build.version.release)\"\n"
            + "v=$(dumpsys package com.oculus.vrshell 2>/dev/null | grep -m1 versionName= | sed 's/.*=//')\n"
            + "i \"Software\" \"${v:+Quest shell $v, }security patch $(getprop ro.build.version.security_patch), kernel $(uname -r | cut -d- -f1)\"\n"
            + "i \"Screen\" \"$(dumpsys SurfaceFlinger 2>/dev/null | awk '/refresh-rate/ {r = int($3)} END {if (r) print r \" Hz now\"}')$(wm size 2>/dev/null | sed -n 's/^Physical size: /, /p')\"\n"
            + "i \"Memory\" \"$(awk '{m[$1] = $2} END {printf \"%.1f of %.1f GB used, %.1f GB moved to swap\", (m[\"MemTotal:\"] - m[\"MemAvailable:\"]) / 1048576, m[\"MemTotal:\"] / 1048576, (m[\"SwapTotal:\"] - m[\"SwapFree:\"]) / 1048576}' /proc/meminfo)\"\n"
            + "u=$(ls -d /sys/devices/platform/soc/*.ufshc 2>/dev/null | head -1); w=0\n"
            + "for f in $u/health_descriptor/life_time_estimation_[ab]; do n=$(cat $f 2>/dev/null); [ $((n)) -gt $w ] && w=$((n)); done\n"
            + "[ $w -ge 1 ] && [ $w -le 10 ] && i \"Storage wear\" \"$((w * 10 - 10))-$((w * 10))% used up$(sed 's/^/, /' $u/string_descriptors/manufacturer_name 2>/dev/null) flash\"\n"
            + "[ $w -eq 11 ] && i \"Storage wear\" \"past its rated life\"\n"
            + "i \"Controllers\" \"$(dumpsys OVRRemoteService 2>/dev/null | awk -F', *' '/Paired device:/ {t = b = f = \"\"; for (k = 1; k <= NF; k++) {if ($k ~ /^Type:/) {t = $k; sub(/Type: */, \"\", t)} if ($k ~ /^Battery:/) {b = $k; sub(/Battery: */, \"\", b)} if ($k ~ /^Firmware:/) {f = $k; sub(/Firmware: */, \"\", f)}} if (t != \"\" && !(t in s)) {s[t] = 1; o = o (o == \"\" ? \"\" : \", \") t \" \" b \" (firmware \" f \")\"}} END {print o}')\"\n"
            + "i \"Wi-Fi\" \"$(dumpsys wifi 2>/dev/null | awk '/mWifiInfo/ && /COMPLETED/ {match($0, /Wi-Fi standard: [^,]*/); s = substr($0, RSTART + 16, RLENGTH - 16); match($0, /RSSI: [^,]*/); r = substr($0, RSTART + 6, RLENGTH - 6); match($0, /Link speed: [^,]*/); l = substr($0, RSTART + 12, RLENGTH - 12); match($0, /Frequency: [0-9]*/); f = substr($0, RSTART + 11, RLENGTH - 11) + 0; sub(/Mbps/, \" Mbps\", l); if (!d++) print \"Wi-Fi \" s \", \" (f > 5900 ? \"6\" : f > 4000 ? \"5\" : \"2.4\") \" GHz, \" l \", signal \" r \" dBm\"}')\"\n"
            + "i \"Heat\" \"$(dumpsys thermalservice 2>/dev/null | awk -F'[=,]' '/^Thermal Status:/ {split($0, a, \": \"); split(\"not slowed down,a little warm,getting slowed down,slowed down a lot,very hot,about to shut down,shutting down\", n, \",\"); s = n[a[2] + 1]} /mName=(usb-conn|surf-virt-usr|soc-usr),/ {t[$6] = int($2)} END {if (s != \"\") {o = s; if (t[\"soc-usr\"]) o = o \", board \" t[\"soc-usr\"] \"°C\"; if (t[\"surf-virt-usr\"]) o = o \", outside \" t[\"surf-virt-usr\"] \"°C\"; if (t[\"usb-conn\"]) o = o \", charging port \" t[\"usb-conn\"] \"°C\"; print o}}')\"\n"
            + "r=$(getprop ro.boot.bootreason); c=$(settings get global boot_count 2>/dev/null)\n"
            + "i \"Starts\" \"${c:+$c so far, }last one after: $(echo \"${r:-unknown}\" | sed \"s/,/, /g\")\"\n";

    // hottest sensor of each kind; names differ a bit between Quest models, so anything missing is just left out
    static final String LIVE = "cd /sys/class/thermal; grep . thermal_zone*/type thermal_zone*/temp 2>/dev/null | awk -F'[/:]' '$2 == \"type\" {n[$1] = $3} "
            + "$2 == \"temp\" {k = n[$1] ~ /^cpu.*[0-9]$/ ? \"CPU\" : n[$1] ~ /^gpuss.*[0-9]$/ ? \"GPU\" : \"\"; if (k != \"\" && $3 + 0 > m[k]) m[k] = $3 + 0} "
            + "END {if (m[\"CPU\"]) print \"CPU \" int(m[\"CPU\"] / 1000) \"°C\"; if (m[\"GPU\"]) print \"GPU \" int(m[\"GPU\"] / 1000) \"°C\"}'\n"
            + "t=$(cat " + PSY + "battery/temp) && echo \"Battery $((t / 10))°C\"\n"
            + "b=" + PSY + "battery; w=$(( $(cat $b/voltage_now) / 1000 * ($(cat $b/current_now) / 1000) / 100000 )); w=${w#-}\n"      // tenths of a watt
            + "[ \"${w:-0}\" -gt 0 ] && echo \"$(cat $b/status) at $((w / 10)).$((w % 10)) W\"\n"
            + "g=/sys/class/kgsl/kgsl-3d0; [ -r $g/gpuclk ] && echo \"GPU load $(cat $g/gpu_busy_percentage) at $(( $(cat $g/gpuclk) / 1000000 )) MHz\"\n"
            + "echo \"CPU $(cat /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq | sort -n | tail -1 | sed 's/...$//') MHz\"\n"
            + "for f in /sys/class/hwmon/*/rpm; do [ -r $f ] && echo \"Fan $(cat $f) rpm\"; done\n"
            + "awk '/MemAvailable/ {print \"Free memory \" int($2 / 1024) \" MB\"}' /proc/meminfo";

    /** refreshes every 3 s, only while it's on screen */
    View liveStats() {
        TextView v = text("reading...", 13, m3("onSurfaceVariant"));
        v.setPadding(dp(4), 0, 0, dp(4));
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (!v.isAttachedToWindow() || toolsExec.isShutdown()) return;
            if (!v.isShown() || !hasWindowFocus()) { v.postDelayed(tick[0], 3000); return; }
            toolsExec.execute(() -> {
                String s = Root.sh(LIVE).out.replace("\n", ", ");
                ui.post(() -> { if (!s.isEmpty()) v.setText(s); v.postDelayed(tick[0], 3000); });
            });
        };
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View x) { x.removeCallbacks(tick[0]); x.post(tick[0]); }
            @Override public void onViewDetachedFromWindow(View x) { x.removeCallbacks(tick[0]); }
        });
        return v;
    }

    /** loop = a script that keeps writing the LED until it's stopped, null = just turn it off */
    void led(String what, String loop) {
        String s = Core.stopSh(ledPid(), true) + "\nfor c in red green blue; do echo 0 > " + LED + "$c/brightness; done\n";
        tool("LED " + what, s + (loop == null ? "echo off" : "setsid sh -c " + Root.q(loop) + " < /dev/null > /dev/null 2>&1 &\necho on until you press Off or reboot"), false);
    }

    static final String SP = "dev.shellplus", UXP = "com.lumi.uxpatcher", SP_DIR = "/data/local/tmp/shellplus",
            UXP_URL = "https://github.com/Lumince/Quest-UX-Patcher/releases/latest/download/UXPatcher.apk",
            DOCK = "com.lumi.dockeditor", DOCK_URL = "https://github.com/Lumince/DockEditor/releases/latest/download/Dock.Editor.apk";
    static final String INST = "inst() { cp \"$1\" /data/local/tmp/vrf_inst.apk && chmod 644 /data/local/tmp/vrf_inst.apk || return 1\n"
            + "o=$(pm install -r $2 /data/local/tmp/vrf_inst.apk 2>&1); r=$?; rm -f /data/local/tmp/vrf_inst.apk \"$1\"\n"
            + "case \"$o\" in *VERSION_DOWNGRADE*) echo 'a newer version is already installed, kept it'; return 0;; esac; echo \"$o\"; return $r; }\n";

    String installedVer(String pkg) {
        try { return getPackageManager().getPackageInfo(pkg, 0).versionName; } catch (PackageManager.NameNotFoundException e) { return null; }
    }

    void shellPlusSection(LinearLayout d) {
        d.addView(section("Shell+ (Quest shell mods)"));
        String sp = installedVer(SP), ux = installedVer(UXP);
        TextView t = text("Themes the Quest keyboard, dock and Library. UX Patcher (by Lumi) adds dock order, more pins and black backgrounds, and Shell+ runs it without Zygisk or Vector.\n"
                + "Shell+: " + (sp == null ? "not installed" : sp + ("1".equals(props.get("sp")) ? ", running" : ", not running: open it and allow root")) + "  \u00b7  UX Patcher: " + (ux == null ? "not installed" : ux)
                + (ux != null && "1".equals(props.get("vector")) ? "\nVector / LSPosed is on: turn UX Patcher off in there, or it loads twice." : ""), 13, m3("onSurfaceVariant"));
        t.setPadding(dp(4), 0, 0, dp(4));
        d.addView(t);
        LinearLayout in = hbox();
        in.addView(button("Install both", sp == null, v -> askShellPlus(true), false), lpm(0, -2, 1, 3));
        in.addView(button("Shell+ only", false, v -> askShellPlus(false), false), lpm(0, -2, 1, 3));
        d.addView(row(sp == null ? "Set up" : "Update / set up again", in));
        String de = installedVer(DOCK);
        LinearLayout dk = hbox();
        dk.addView(button(de == null ? "Install" : "Update", false, v -> askDockEditor(), false), lpm(0, -2, 1, 3));
        if (de != null) dk.addView(button("Open", false, v -> openPkg(DOCK), false), lpm(0, -2, 1, 3));
        d.addView(row("Dock Editor" + (de == null ? "" : " " + de), dk));
        if (sp == null) return;
        String off = props.getOrDefault("spoff", "");
        if (!off.isEmpty()) {
            TextView w = text("Shell+ stopped loading into " + off.replace(" ", ", ") + ": it crashed there 3 times in a row. If that started with a system or Shell+ update, update Shell+ first.", 13, col("NotifWarn"));
            w.setPadding(dp(4), dp(4), 0, 0);
            d.addView(w);
            d.addView(row("Switched off", button("Try again", false, v -> tool("Shell+ try again", "rm -f " + SP_DIR + "/off.*"), false)));
        }
        d.addView(row("Colors", button("Use vrfrida's colors", false, v -> matchShell(), false)));
        LinearLayout op = hbox();
        op.addView(button("Shell+", false, v -> openPkg(SP), false), lpm(0, -2, 1, 3));
        if (ux != null) op.addView(button("UX Patcher", false, v -> openPkg(UXP), false), lpm(0, -2, 1, 3));
        op.addView(dangerButton("Remove Shell+", v -> confirm("Remove Shell+?", "Uninstalls it and restarts the Quest shell, so the menus go away for a few seconds. UX Patcher stays installed.", "Remove",
                () -> tool("remove Shell+", "[ -f " + SP_DIR + "/watch.sh ] && sh " + SP_DIR + "/watch.sh stop\nrm -rf /data/adb/service.d/shellplus.sh " + SP_DIR
                        + "\npm uninstall " + SP + " || exit 1\nam force-stop com.oculus.systemux\n" + SHELL_RESTART))), lpm(0, -2, 1, 3));
        d.addView(row("Open", op));
    }

    void openPkg(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) startActivity(i); else log("can't open " + pkg);
    }

    void askShellPlus(boolean ux) {
        if (android.os.Build.VERSION.SDK_INT < 31) { log("Shell+ needs Android 12 or newer, this headset is too old"); sfx.play("error"); return; }
        confirm("Set up Shell+" + (ux ? " + UX Patcher" : "") + "?", "It changes the Quest's own shell. That's new and can crash it: if the menus act up, come back here and press Remove Shell+.\n\n"
                + "Shell+ opens when it's done and needs root. Magisk asks by itself. In KernelSU / SukiSU open the manager, allow Shell+ under Superuser, then open Shell+ again."
                + (ux ? "\n\nUX Patcher is downloaded from Lumi's GitHub." : ""), "Set up", () -> installShellPlus(ux));
    }

    void askDockEditor() {
        if (android.os.Build.VERSION.SDK_INT < 32) { log("Dock Editor needs Android 12L or newer, this headset is too old"); sfx.play("error"); return; }
        confirm("Install Dock Editor?", "Lets you pick which apps are pinned to the Quest dock. Doesn't need Shell+ or Vector.\n\n"
                + "Downloaded from Lumi's GitHub. It opens when it's done and needs root. In KernelSU / SukiSU open the manager, allow Dock Editor under Superuser, then open it again.", "Install", () -> {
            log("getting Dock Editor ready");
            toolsExec.execute(() -> {
                try {
                    File f = fetchApk(DOCK_URL, DOCK, "Dock Editor");
                    ui.post(() -> tool("install Dock Editor", INST + "inst " + Root.q(f.getPath()) + " || exit 1\nam start -n " + DOCK + "/.MainActivity"));
                } catch (Exception e) { log("Dock Editor install failed: " + e.getMessage()); ui.post(() -> sfx.play("error")); }
            });
        });
    }

    /** downloads an apk and makes sure it's the app we asked for */
    File fetchApk(String url, String pkg, String name) throws Exception {
        File f = new File(getExternalFilesDir("update"), pkg + ".apk");
        Updater.download(url, f, 0, this::log);
        android.content.pm.PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
        if (pi == null || !pkg.equals(pi.packageName)) { f.delete(); throw new Exception("the download isn't " + name); }
        return f;
    }

    void installShellPlus(boolean ux) {
        log("getting Shell+ ready");
        toolsExec.execute(() -> {
            StringBuilder s = new StringBuilder(INST + "bad=0\n");
            try {
                File dir = getExternalFilesDir("update"), a = new File(dir, "shellplus.apk");
                Files.copyAsset(this, "shellplus.apk", a);
                // shell processes read Shell+'s settings from its provider, which they can only see with --force-queryable
                s.append("echo Shell+:\ninst ").append(Root.q(a.getPath())).append(" --force-queryable || exit 1\n");
                if (ux) try {
                    File u = fetchApk(UXP_URL, UXP, "UX Patcher");
                    s.append("echo UX Patcher:\ninst ").append(Root.q(u.getPath())).append(" || bad=1\n");
                } catch (Exception e) { s.append("echo ").append(Root.q("UX Patcher: " + e.getMessage() + ". Shell+ still works, try again later")).append("\nbad=1\n"); }
            } catch (Exception e) { log("Shell+ setup failed: " + e); ui.post(() -> sfx.play("error")); return; }
            s.append("am start -n " + SP + "/.SettingsActivity || exit 1\nexit $bad");
            ui.post(() -> tool("set up Shell+", s.toString()));
        });
    }

    /** Shell+ builds its colors from one seed, like the app does */
    void matchShell() {
        int bg = m3("surface");
        String[][] put = {{"follow_ux", "false"}, {"color_source", "seed"}, {"seed", String.format("#%08X", m3("primary"))},
                {"mode", Color.luminance(bg) > 0.5f ? "light" : st.mode().equals("amoled") ? "black" : "dark"}};
        io.execute(() -> {
            try {
                for (String[] p : put) {
                    Bundle b = new Bundle();
                    b.putString("value", p[1]);
                    getContentResolver().call(Uri.parse("content://dev.shellplus.provider"), "put", p[0], b);
                }
                snack("Shell+ uses vrfrida's colors now", null, null);
            } catch (SecurityException e) { snack("This Shell+ is too old for that, update it first", null, null); }
            catch (Exception e) { log("Shell+ colors: " + e); snack("Couldn't reach Shell+", null, null); }
        });
    }

    void loadTools() {
        toolsExec.execute(() -> {
            Map<String, String> m = new java.util.HashMap<>();
            StringBuilder q = new StringBuilder();
            for (String[][] arr : new String[][][]{PERF, CAPTURE}) for (String[] p : arr) q.append("echo \"").append(p[0]).append("=$(getprop ").append(p[0]).append(")\"\n");
            q.append("echo \"debug.oculus.capture.height=$(getprop debug.oculus.capture.height)\"\n");
            q.append("dumpsys battery | grep -E '^ *(level|temperature|status|AC powered|USB powered):' | sed 's/^ *//; s/: /=/'\n");
            q.append("echo \"updater=$(pm list packages -d 2>/dev/null | grep -c 'package:com.oculus.updater$')\"\n");
            q.append("echo \"uptime=$(uptime -p 2>/dev/null || uptime)\"\n");
            q.append("echo \"adbport=$(getprop service.adb.tcp.port)\"\n");
            q.append("echo \"ip=$(ip -4 -o addr show wlan0 2>/dev/null | awk '{print $4}' | cut -d/ -f1)\"\n");
            q.append("echo \"selinux=$(getenforce)\"\n");
            q.append(HEALTH).append(INFO).append(QuestTools.state());
            q.append("p=$(cat " + SP_DIR + "/watch.pid 2>/dev/null); [ -n \"$p\" ] && tr '\\0' ' ' < /proc/$p/cmdline 2>/dev/null | grep -q '" + SP_DIR + "/watch.sh run' && echo sp=1\n");
            q.append("echo \"spoff=$(ls " + SP_DIR + " 2>/dev/null | sed -n 's/^off\\.//p' | xargs)\"\n");
            q.append("for m in /data/adb/modules/*; do case \"$m\" in *[Vv]ector*|*[Ll][Ss][Pp]osed*) [ -e $m/disable ] || echo vector=1;; esac; done\n");
            q.append("oculuspreferences --getc");
            for (String[] t : TWEAKS) q.append(' ').append(t[0]);
            q.append(" debug_enable_boot_configuration_overrides");
            q.append(" 2>/dev/null | sed -n 's/^\\[\\([^ ]*\\) : \\(.*\\)\\] retrieved.*/pref.\\1=\\2/p'\n");
            for (String[] p : PARTS) q.append("x=$(dumpsys package ").append(p[0]).append("); for c in ").append(p[1].replace('|', ' ')).append("; do case \"$x\" in *\"/$c\"*) ")
                    .append("echo \"$x\" | sed -n '/disabledComponents:/,/enabledComponents:/p' | grep -q \"$c\" && s=off || s=on; echo \"part.").append(p[0]).append("=$c $s\"; break;; esac; done\n");
            q.append("[ -w ").append(PSY).append("usb/input_suspend ] && { ").append(Root.aliveTest(chargePid()))
                    .append(" && echo \"charge=$(tr '\\0' ' ' < /proc/$p/cmdline | grep -o ': limit=[0-9]*' | cut -d= -f2)\" || echo charge=0; }\n");
            q.append("[ -w ").append(LED).append("red/brightness ] && echo led=1 || echo led=0\n");
            Root.Result r = Root.sh(q.toString());
            for (String l : r.out.split("\n")) { int i = l.indexOf('='); if (i > 0) m.put(l.substring(0, i).trim(), l.substring(i + 1).trim()); }
            m.put("bootconfig", Root.sh("cat " + BOOT_CONFIG + " 2>/dev/null").out.trim());
            // the pref always says true on newer OS versions; what the file says is what the shell really used
            if (m.containsKey("pref.navigator_enabled") && "true".equals(m.get("pref.debug_enable_boot_configuration_overrides"))) try {
                JSONObject sys = new JSONObject(m.get("bootconfig")).optJSONObject("systemConfiguration");
                if (sys != null && sys.has("navigatorEnabled")) m.put("pref.navigator_enabled", "" + sys.getBoolean("navigatorEnabled"));
            } catch (org.json.JSONException ignored) { }   // no file: the pref is right
            String port = m.getOrDefault("adbport", ""), ip = m.getOrDefault("ip", "");
            String ai = port.isEmpty() || port.equals("-1") || port.equals("0") ? "off" : "on, " + (ip.isEmpty() ? "no wifi ip" : ip) + ":" + port;
            Root.Result du = Root.sh("cd " + Root.q(Paths.ROOT.getPath()) + " && du -sh .sound_cache logs agents bridges plugins sounds captures backups apks 2>/dev/null"
                    + "\ndf -h /sdcard | tail -1 | awk '{print \"free: \" $4 \" of \" $2}'");
            String lvl = m.getOrDefault("level", "?"), st = m.getOrDefault("status", "");
            String tmp = m.getOrDefault("temperature", "");
            try { tmp = String.format(Locale.US, "%.1f°C", Integer.parseInt(tmp) / 10f); } catch (Exception e) { tmp = "?"; }
            boolean chg = st.equals("2") || "true".equals(m.get("AC powered")) || "true".equals(m.get("USB powered"));
            String bi = lvl + "%" + (chg ? " charging" : "") + ", " + tmp + ", " + m.getOrDefault("uptime", "");
            String bk = "";
            if (sel != null) bk = Root.sh("ls -1 " + Root.q(new File(Paths.ROOT, "backups/" + sel.ai.packageName).getPath()) + " 2>/dev/null | tail -1").out.trim();
            String fbk = bk;
            ui.post(() -> {
                props = m; adbInfo = ai; selinux = m.getOrDefault("selinux", "?");
                storageInfo = du.out.replace("\t", "  "); batteryInfo = bi; backupInfo = fbk;
                updatesBlocked = !m.getOrDefault("updater", "0").equals("0");
                refreshTab(TAB_TOOLS);
            });
        });
    }

    void tool(String what, String script) { tool(what, script, true); }

    /** run a root script from the Tools tab, show its output, reload the values */
    void tool(String what, String script, boolean reload) {
        if (!rootOk) { log(what + " needs root"); sfx.play("error"); return; }
        log("── tools: " + what);
        progress(-1);
        toolsExec.execute(() -> {
            Root.Result r = Root.sh(script);
            String out = r.out.isEmpty() ? "(no output, exit " + r.code + ")" : r.out;
            if (out.length() > 20000) out = out.substring(out.length() - 20000);
            String fo = out;
            ui.post(() -> {
                progress(Float.NaN);
                toolOut = "$ " + what + "\n" + fo;
                sfx.play(r.ok() ? "success" : "error");
                log(what + (r.ok() ? ": done" : ": failed (exit " + r.code + ")"));
                if (reload) loadTools(); else refreshTab(TAB_TOOLS);
            });
        });
    }

    void confirm(String title, String msg, String ok, Runnable go) {
        new M3Dialog().title(title).message(msg)
                .positive(ok, (dl, w) -> go.run()).negative("Cancel", null).show();
    }

    // ================================================================ M3 type scale
    /** role -> {size sp, weight (0 regular, 1 medium, 2 emphasized), letter spacing em} */
    static final Map<String, float[]> TYPE = new java.util.HashMap<>();
    static {
        Object[][] t = {{"headlineLarge", 32, 2, -0.01f}, {"headlineMedium", 28, 2, 0}, {"headlineSmall", 24, 0, 0}, {"titleLarge", 22, 0, 0},
                {"titleMedium", 16, 1, 0.01f}, {"titleSmall", 14, 1, 0.007f}, {"bodyLarge", 16, 0, 0.03f}, {"bodyMedium", 14, 0, 0.018f},
                {"bodySmall", 12, 0, 0.03f}, {"labelLarge", 14, 1, 0.007f}, {"labelMedium", 12, 1, 0.04f}};
        for (Object[] r : t) TYPE.put((String) r[0], new float[]{((Number) r[1]).floatValue(), ((Number) r[2]).floatValue(), ((Number) r[3]).floatValue()});
    }

    TextView type(CharSequence s, String role, int color) {
        float[] r = TYPE.get(role);
        TextView t = text(s, r[0], color);
        if (r[1] == 1) t.setTypeface(medium()); else if (r[1] == 2) t.setTypeface(st.emphasized());
        t.setLetterSpacing(r[2]);
        return t;
    }

    // ================================================================ popups with their own cursor
    /**
     * dialogs and popups are separate windows: the main window's cursor can't draw there and gets no hover events.
     * This wraps a popup's content with its own CursorView and feeds it from the popup's events
     */
    final class CursorFrame extends FrameLayout {
        final CursorView cur = new CursorView(MainActivity.this);
        final View content;
        View hov;

        CursorFrame(View content) { this(content, new FrameLayout.LayoutParams(-1, -1)); }
        CursorFrame(View content, FrameLayout.LayoutParams lp) {
            super(MainActivity.this);
            this.content = content;
            addView(content, lp);
            addView(cur, new FrameLayout.LayoutParams(-1, -1));
            styleCursor(cur);
        }

        void at(float x, float y, boolean pressed) {
            View v = clickableAt(content, x - content.getLeft() - content.getTranslationX(), y - content.getTop() - content.getTranslationY());
            if (v != hov) { if (v != null && !pressed) sfx.play("hover"); hov = v; }
            cur.move(x, y, v != null);
            int[] l = new int[2];
            getLocationInWindow(l);
            Glass.lightAt(x + l[0], y + l[1]);
        }

        @Override public boolean dispatchHoverEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_HOVER_EXIT) { cur.exit(); hov = null; } else at(e.getX(), e.getY(), false);
            return super.dispatchHoverEvent(e);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) { at(e.getX(), e.getY(), true); cur.press(e.getX(), e.getY()); }
            else if (a == MotionEvent.ACTION_MOVE) at(e.getX(), e.getY(), true);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) cur.release();
            return super.dispatchTouchEvent(e);
        }
    }

    /** a dialog whose window covers the whole app (so the cursor works around the card too), card centered, tap outside cancels */
    class OverlayDialog extends android.app.Dialog {
        View cardView;
        CursorFrame frame;

        OverlayDialog() { super(MainActivity.this); requestWindowFeature(android.view.Window.FEATURE_NO_TITLE); }

        void setCard(View c, int w, int h) {
            cardView = c;
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
            p.setMargins(dp(24), dp(24), dp(24), dp(24));
            frame = new CursorFrame(c, p);
            setContentView(frame);
            android.view.Window win = getWindow();
            if (win != null) { win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); win.setLayout(-1, -1); win.setDimAmount(st.motion() ? 0f : 0.5f); }
        }

        @Override public void show() { super.show(); if (cardView != null) openMotion(cardView); }

        /** M3 motion: the scrim fades in, and the card grows out of the control that opened it (the hovered one) */
        void openMotion(View card) {
            if (!st.motion() || frame == null) return;
            ColorDrawable scrim = new ColorDrawable(0);
            frame.setBackground(scrim);
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(0, 128);
            va.setDuration(mt(260));
            va.addUpdateListener(a -> scrim.setColor(((int) a.getAnimatedValue()) << 24));
            va.start();
            View from = hoverView != null && hoverView.isAttachedToWindow() ? hoverView : null;
            card.setAlpha(0f);
            card.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    card.getViewTreeObserver().removeOnPreDrawListener(this);
                    float dx = 0, dy = dp(24), sc = 0.88f;
                    if (from != null) {   // container transform: start over the opener, at its size
                        int[] a = new int[2], b = new int[2];
                        from.getLocationOnScreen(a); card.getLocationOnScreen(b);
                        dx = a[0] + from.getWidth() / 2f - (b[0] + card.getWidth() / 2f);
                        dy = a[1] + from.getHeight() / 2f - (b[1] + card.getHeight() / 2f);
                        sc = Math.max(0.15f, Math.min(0.9f, (float) from.getWidth() / Math.max(1, card.getWidth())));
                    }
                    card.setTranslationX(dx); card.setTranslationY(dy); card.setScaleX(sc); card.setScaleY(sc);
                    card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0).translationY(0).setDuration(mt(460)).setInterpolator(spring()).start();
                    return true;
                }
            });
        }

        void size(int w, int h) {
            ViewGroup.LayoutParams p = cardView.getLayoutParams();
            p.width = w; p.height = h;
            cardView.setLayoutParams(p);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN && cardView != null) {
                int[] l = new int[2];
                cardView.getLocationInWindow(l);
                if (e.getX() < l[0] || e.getY() < l[1] || e.getX() > l[0] + cardView.getWidth() || e.getY() > l[1] + cardView.getHeight()) { cancel(); return true; }
            }
            return super.onTouchEvent(e);
        }
    }

    // ================================================================ M3 dialog
    /**
     * replaces AlertDialog (Horizon draws it grey and square): surfaceContainerHigh card, 28dp corners, headline, body,
     * content, buttons on the right (confirm filled, Delete in error colors, the rest text buttons). Chains like AlertDialog.Builder
     */
    final class M3Dialog extends OverlayDialog {
        final LinearLayout card = vbox(), headBox = vbox(), msgBox = vbox(), contentBox = vbox(), buttons = new LinearLayout(MainActivity.this);
        View pos, neg, neu;

        M3Dialog() {
            if (st.glass()) pane(card, 28); else card.setBackground(rr(m3("surfaceContainerHigh"), 28));
            card.setPadding(dp(24), dp(24), dp(24), dp(18));
            card.setElevation(dp(6));
            card.addView(headBox);
            card.addView(msgBox);
            card.addView(contentBox, lp(-1, -2, 1));
            buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            card.addView(buttons, lpGap(-1, -2, 0, 0, dp(20), 0, 0));
            setCard(card, dp(640), -2);
        }

        M3Dialog title(CharSequence t) {
            headBox.removeAllViews();
            TextView h = type(t, "headlineSmall", m3("onSurface"));
            h.setPadding(0, 0, 0, dp(16));
            headBox.addView(h);
            return this;
        }
        M3Dialog message(CharSequence t) {
            msgBox.removeAllViews();
            TextView m = type(t, "bodyMedium", m3("onSurfaceVariant"));
            m.setLineSpacing(dp(2), 1f);
            m.setTextIsSelectable(true);
            m.setPadding(0, 0, 0, dp(8));
            msgBox.addView(m);
            return this;
        }
        M3Dialog view(View v) { contentBox.removeAllViews(); contentBox.addView(v, lp(-1, -2, 1)); return this; }

        /** checkbox list (AlertDialog.setMultiChoiceItems) */
        M3Dialog multiChoice(String[] labels, boolean[] on, android.content.DialogInterface.OnMultiChoiceClickListener l) {
            LinearLayout list = vbox();
            for (int i = 0; i < labels.length; i++) {
                final int k = i;
                list.addView(checkbox(on[k], labels[k], v -> { on[k] = v; l.onClick(this, k, v); }), lpGap(-1, -2, 0, 0, dp(2), 0, dp(2)));
            }
            ScrollView sv = new ScrollView(MainActivity.this);
            sv.addView(list);
            LinearLayout.LayoutParams p = lp(-1, -2, 1);
            contentBox.removeAllViews();
            contentBox.addView(sv, p);
            size(dp(760), Math.min(dp(720), dp(200) + labels.length * dp(52)));
            return this;
        }

        TextView dlgButton(String label, android.content.DialogInterface.OnClickListener l, int which, boolean confirm) {
            View.OnClickListener go = v -> { if (l != null) l.onClick(this, which); dismiss(); };
            if (confirm && (label.equals("Delete") || label.equals("Remove"))) return dangerButton(label, go);
            if (confirm) return button(label, true, go, false);
            TextView b = button(label, false, go, false);
            b.setBackground(ripple(rr(0, 22), m3("primary")));
            b.setTextColor(m3("primary"));
            return b;
        }
        M3Dialog positive(String label, android.content.DialogInterface.OnClickListener l) { pos = dlgButton(label, l, BUTTON_POSITIVE, true); return this; }
        M3Dialog negative(String label, android.content.DialogInterface.OnClickListener l) { neg = dlgButton(label, l, BUTTON_NEGATIVE, false); return this; }
        M3Dialog neutral(String label, android.content.DialogInterface.OnClickListener l) { neu = dlgButton(label, l, BUTTON_NEUTRAL, false); return this; }

        @Override public void show() {
            buttons.removeAllViews();
            if (neu != null) { buttons.addView(neu); buttons.addView(new View(MainActivity.this), lp(0, 1, 1)); }
            if (neg != null) buttons.addView(neg, lpGap(-2, -2, 0, dp(8), 0, 0, 0));
            if (pos != null) buttons.addView(pos, lpGap(-2, -2, 0, dp(8), 0, 0, 0));
            super.show();   // OverlayDialog.show runs the open motion
            sfx.play("open");
        }
    }

    // ================================================================ M3 snackbar
    View snackView;

    /** M3 snackbar at the bottom (inverse colors), optional action; ui thread or not */
    void snack(String msg, String action, Runnable act) {
        ui.post(() -> {
            if (host == null) return;
            if (snackView != null) host.removeView(snackView);
            LinearLayout b = new LinearLayout(this);
            b.setGravity(Gravity.CENTER_VERTICAL);
            b.setBackground(rr(m3("inverseSurface"), 14));
            b.setElevation(dp(8));
            b.setPadding(dp(20), dp(8), dp(8), dp(8));
            b.setMinimumWidth(dp(360));
            b.setMinimumHeight(dp(56));
            TextView t = type(msg, "bodyMedium", m3("inverseOnSurface"));
            t.setMaxWidth(dp(620));
            b.addView(t, lpGap(0, -2, 1, 0, 0, dp(12), 0));
            if (action != null) {
                TextView a = type(action, "labelLarge", m3("inversePrimary"));
                a.setPadding(dp(14), dp(10), dp(14), dp(10));
                a.setBackground(ripple(rr(0, 20), m3("inversePrimary")));
                a.setOnClickListener(v -> { hideSnack(b); if (act != null) act.run(); });
                b.addView(a);
            }
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            p.bottomMargin = dp(28);
            host.addView(b, cursor != null ? host.indexOfChild(cursor) : host.getChildCount(), p);
            snackView = b;
            b.setAlpha(0f); b.setTranslationY(dp(40)); b.setScaleX(0.92f);
            b.animate().alpha(1f).translationY(0).scaleX(1f).setDuration(mt(380)).setInterpolator(spring()).start();
            sfx.play(action != null ? "notify" : "select");
            ui.postDelayed(() -> hideSnack(b), action != null ? 7000 : 4000);
        });
    }

    void hideSnack(View b) {
        if (b.getParent() == null) return;
        b.animate().alpha(0f).translationY(dp(30)).setDuration(mt(220)).withEndAction(() -> { if (host != null) host.removeView(b); if (snackView == b) snackView = null; }).start();
    }

    // ================================================================ M3 Expressive split button + menu
    /** filled split button: the main action, and a chevron that opens an M3 menu of related actions */
    View splitButton(String label, String iconName, View.OnClickListener main, String[] items, String[] icons, Runnable[] acts) {
        LinearLayout g = new LinearLayout(this);
        g.setGravity(Gravity.CENTER_VERTICAL);
        float big = dp(22), small = dp(5);
        TextView m = withIcon(button(label, true, main, true), iconName);
        if (!st.glass()) m.setBackground(ripple(corners(m3("primary"), big, small), m3("onPrimary")));
        g.addView(m, lp(0, -2, 1));
        if (items != null && items.length > 0) {
            TextView more = button("", true, null, true);
            more.setCompoundDrawablesRelative(icon("expand", m3("onPrimary"), 22), null, null, null);
            more.setPadding(dp(14), dp(10), dp(14), dp(10));
            if (!st.glass()) more.setBackground(ripple(corners(m3("primary"), small, big), m3("onPrimary")));
            more.setOnClickListener(v -> { sfx.play("open"); popupMenu(v, items, icons, acts); v.animate().rotation(180).setDuration(mt(300)).setInterpolator(spring()).start(); });
            g.addView(more, lpGap(-2, -2, 0, dp(2), 0, 0, 0));
        }
        return g;
    }

    /** a pill with different left / right corner radii */
    GradientDrawable corners(int color, float left, float right) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadii(new float[]{left, left, right, right, right, right, left, left});
        return d;
    }

    /** M3 menu under the anchor: surfaceContainer, 16dp corners, icon + label rows */
    void popupMenu(View anchor, String[] items, String[] icons, Runnable[] acts) {
        LinearLayout list = vbox();
        list.setBackground(rr(m3("surfaceContainer"), 16));
        list.setElevation(dp(6));
        list.setPadding(dp(4), dp(8), dp(4), dp(8));
        // explicit height: the CursorFrame's match_parent cursor overlay makes WRAP_CONTENT measure to ~screen height
        int popH = dp(items.length * 52 + 16);   // row minHeight 52 + list padding 8+8
        android.widget.PopupWindow pw = new android.widget.PopupWindow(new CursorFrame(list), dp(260), popH, true);
        for (int i = 0; i < items.length; i++) {
            final int k = i;
            TextView t = type(items[i], "labelLarge", m3("onSurface"));
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setMinHeight(dp(52));
            t.setPadding(dp(14), 0, dp(14), 0);
            if (icons != null && icons[i] != null) { t.setCompoundDrawablesRelative(icon(icons[i], m3("onSurfaceVariant"), 22), null, null, null); t.setCompoundDrawablePadding(dp(14)); }
            t.setBackground(ripple(rr(0, 12), m3("onSurface")));
            t.setOnClickListener(v -> { pw.dismiss(); sfx.play("select"); acts[k].run(); });
            list.addView(t, lp(-1, -2, 0));
        }
        pw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pw.setElevation(dp(6));
        pw.setOnDismissListener(() -> anchor.animate().rotation(0).setDuration(mt(300)).setInterpolator(spring()).start());
        pw.showAsDropDown(anchor, -dp(260) + anchor.getWidth(), dp(6));
        if (st.motion()) { list.setAlpha(0f); list.setScaleY(0.8f); list.setPivotY(0); list.animate().alpha(1f).scaleY(1f).setDuration(mt(320)).setInterpolator(spring()).start(); }
    }

    /** a getprop combo row; "WxH" options set the matching width + height props */
    View propRow(String[] p) {
        String[] opts = p[2].split("\\|");
        String cur = props.getOrDefault(p[0], "");
        if (p[0].endsWith(".width") && p[2].contains("x") && !cur.isEmpty()) cur += "x" + props.getOrDefault(p[0].replace(".width", ".height"), "");
        int idx = 0;
        for (int i = 1; i < opts.length; i++) if (opts[i].equals(cur)) idx = i;
        String[] labels = opts.clone();
        if (idx == 0 && !cur.isEmpty()) labels[0] = "Custom (" + cur + ")";
        return row(p[1], combo(labels, idx, i -> {
            String hp = p[0].replace(".width", ".height");
            String cmd;
            if (opts[i].contains("x")) { String[] wh = opts[i].split("x"); cmd = "setprop " + p[0] + " " + wh[0] + "\nsetprop " + hp + " " + wh[1]; }
            else {
                String v = i == 0 ? "\"\"" : opts[i];
                cmd = "setprop " + p[0] + " " + v;
                if (p[0].equals("debug.oculus.textureWidth") || (i == 0 && p[2].contains("x"))) cmd += "\nsetprop " + hp + " " + v;
            }
            tool(p[1] + " -> " + opts[i], cmd);
        }));
    }

    View toolsTab() {
        LinearLayout d = vbox();
        if (!rootOk) {
            TextView w = text("The tools need root (Magisk). Without root there is nothing here to run.", 14, col("NotifWarn"));
            w.setPadding(dp(4), dp(8), 0, dp(8));
            d.addView(w);
            return d;
        }
        if (props == null) { loadTools(); props = new java.util.HashMap<>(); }

        d.addView(section("Live stats"));
        d.addView(liveStats());
        d.addView(section("Headset info"));
        for (String k : INFO_ROWS) {
            String v = props.get("info." + k);
            if (v != null) d.addView(row(k, text(v, 13, m3("onSurfaceVariant"))));
        }
        d.addView(button("Refresh info", false, v -> loadTools(), false));
        d.addView(section("Performance"));
        TextView ph = text("System properties the VR runtime reads when an app starts: relaunch the game after changing them. They reset on reboot.", 13, m3("onSurfaceVariant"));
        ph.setPadding(dp(4), 0, 0, dp(4));
        d.addView(ph);
        for (String[] p : PERF) d.addView(propRow(p));
        LinearLayout pr = hbox();
        pr.addView(button("Reset all to default", false, v -> {
            StringBuilder s = new StringBuilder();
            for (String[] p : PERF) s.append("setprop ").append(p[0]).append(" \"\"\n");
            s.append("setprop debug.oculus.textureHeight \"\"\n");
            tool("reset performance props", s.toString());
        }, false), lpm(0, -2, 1, 3));
        pr.addView(button("Reload values", false, v -> loadTools(), false), lpm(0, -2, 1, 3));
        d.addView(pr);

        d.addView(section("Recording"));
        TextView rh = text("Quality of the headset's own video recording and casting. Applies to the next recording, resets on reboot.", 13, m3("onSurfaceVariant"));
        rh.setPadding(dp(4), 0, 0, dp(4));
        d.addView(rh);
        for (String[] p : CAPTURE) d.addView(propRow(p));

        tweaksSection(d);

        shellPlusSection(d);

        new QuestTools(this).build(d);

        d.addView(section("Device"));
        if (!batteryInfo.isEmpty()) d.addView(row("Battery", text(batteryInfo, 13, m3("onSurfaceVariant"))));
        String bh = props.get("bathealth");
        if (bh != null) d.addView(row("Battery health", text(bh, 13, m3("onSurfaceVariant"))));
        String lim = props.get("charge");
        if (lim != null) {
            int[] lims = {0, 70, 80, 90};
            int at = Math.max(0, java.util.Arrays.asList("0", "70", "80", "90").indexOf(lim));
            d.addView(row("Charge limit", combo(new String[]{"Off", "70%", "80%", "90%"}, at, i -> tool("charge limit " + lims[i], chargeScript(lims[i])))));
        }
        LinearLayout adb = hbox();
        adb.addView(button("Enable :5555", true, v -> tool("wifi adb on", "setprop service.adb.tcp.port 5555\nstop adbd\nstart adbd"), false), lpm(0, -2, 1, 3));
        adb.addView(button("Disable", false, v -> tool("wifi adb off", "setprop service.adb.tcp.port -1\nstop adbd\nstart adbd"), false), lpm(0, -2, 1, 3));
        d.addView(row("Wi-Fi ADB (" + adbInfo + ")", adb));
        LinearLayout prox = hbox();
        prox.addView(button("Stay awake", false, v -> tool("proximity sensor off", "am broadcast -a com.oculus.vrpowermanager.prox_close"), false), lpm(0, -2, 1, 3));
        prox.addView(button("Normal", false, v -> tool("proximity sensor on", "am broadcast -a com.oculus.vrpowermanager.automation_disable"), false), lpm(0, -2, 1, 3));
        d.addView(row("Proximity sensor", prox));
        LinearLayout se = hbox();
        se.addView(button("Permissive", false, v -> tool("selinux permissive", "setenforce 0\ngetenforce"), false), lpm(0, -2, 1, 3));
        se.addView(button("Enforcing", false, v -> tool("selinux enforcing", "setenforce 1\ngetenforce"), false), lpm(0, -2, 1, 3));
        d.addView(row("SELinux (" + selinux + ")", se));
        d.addView(row("Screenshot", withIcon(button("Take screenshot", false, v -> {
            String f = new File(Paths.ROOT, "captures/shot_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png").getPath();
            tool("screenshot", "mkdir -p " + Root.q(new File(f).getParent()) + "\nscreencap -p " + Root.q(f) + " && ls -la " + Root.q(f), false);
        }, false), "download")));
        LinearLayout stay = hbox();
        stay.addView(button("On", false, v -> tool("stay on while charging", "svc power stayon true\necho screen stays on while plugged in"), false), lpm(0, -2, 1, 3));
        stay.addView(button("Off", false, v -> tool("stay on off", "svc power stayon false\necho normal sleep"), false), lpm(0, -2, 1, 3));
        d.addView(row("Stay on while charging", stay));
        LinearLayout upd = hbox();
        upd.addView(button("Block", !updatesBlocked, v -> confirm("Block system updates?",
                "Disables com.oculus.updater so the headset stays on this OS (keeps root working). Allow again before you want an update.",
                "Block", () -> tool("block updates", "stop update_engine\npm disable com.oculus.updater 2>&1")), false), lpm(0, -2, 1, 3));
        upd.addView(button("Allow", false, v -> tool("allow updates", "start update_engine\npm enable com.oculus.updater 2>&1"), false), lpm(0, -2, 1, 3));
        d.addView(row("System updates (" + (updatesBlocked ? "blocked" : "allowed") + ")", upd));
        d.addView(row("Background apps", button("Kill background apps", false, v -> tool("kill background apps",
                "before=$(grep MemAvailable /proc/meminfo)\nam kill-all\nsleep 1\necho \"$before\"\necho \"after: $(grep MemAvailable /proc/meminfo)\""), false)));
        LinearLayout rb = hbox();
        for (String[] r : new String[][]{{"Reboot", ""}, {"Recovery", "recovery"}, {"Bootloader", "bootloader"}})
            rb.addView(dangerButton(r[0], v -> confirm(r[0] + "?", "The headset restarts" + (r[1].isEmpty() ? "." : " into " + r[1] + ". Hold power to get out if it sticks."), r[0],
                    () -> tool("reboot " + r[1], "svc power reboot " + r[1] + " 2>/dev/null || reboot " + r[1], false))), lpm(0, -2, 1, 3));
        d.addView(row("Restart", rb));
        LinearLayout sr = hbox();
        sr.addView(dangerButton("Quest menus", v -> confirm("Restart the Quest menus?", "Restarts the shell and system UI, for when the dock or a panel is stuck.", "Restart",
                () -> tool("restart quest menus", "am force-stop com.oculus.systemux\n" + SHELL_RESTART))), lpm(0, -2, 1, 3));
        sr.addView(dangerButton("Soft reboot", v -> confirm("Soft reboot?", "Restarts Android without a full reboot and closes everything. Try it when games keep getting sent back to home. Root normally stays.", "Restart",
                () -> tool("soft reboot", "setprop ctl.restart zygote", false))), lpm(0, -2, 1, 3));
        d.addView(row("Restart only", sr));

        if (sel != null) {
            String pkg = sel.ai.packageName;
            d.addView(section("Selected game: " + sel.label));
            LinearLayout gr = hbox();
            gr.addView(dangerButton("Force stop", v -> tool("force stop " + pkg, core.killScript(pkg))), lpm(0, -2, 1, 3));
            gr.addView(button("Clear cache", false, v -> tool("clear cache " + pkg, "rm -rf /data/data/" + pkg + "/cache/* /data/data/" + pkg + "/code_cache/* /sdcard/Android/data/" + pkg + "/cache/* 2>&1; echo cleared"), false), lpm(0, -2, 1, 3));
            gr.addView(button("Process info", false, v -> tool("process info " + pkg,
                    "p=$(pidof " + Root.q(pkg) + ")\nif [ -z \"$p\" ]; then echo 'not running'; exit 0; fi\necho \"pid $p\"\n"
                            + "grep -E 'VmRSS|VmHWM|Threads' /proc/$p/status\necho \"uptime $(ps -o etime= -p $p)\"\n"
                            + "echo \"libs: $(grep -c '\\.so' /proc/$p/maps) so mappings\"\ngrep -q frida /proc/$p/maps && echo 'frida: loaded' || echo 'frida: not loaded'", false), false), lpm(0, -2, 1, 3));
            d.addView(gr);
            String bdir = new File(Paths.ROOT, "backups/" + pkg).getPath(), files = "/sdcard/Android/data/" + pkg;
            LinearLayout sv = hbox();
            // shortcut: backs up app data + Android/data/<pkg>/files only (not the obb), enough for offline saves / PlayerPrefs
            sv.addView(button("Back up saves", true, v -> tool("back up " + pkg,
                    "b=" + Root.q(bdir) + "/$(date +%Y%m%d_%H%M%S)\nmkdir -p \"$b\" || exit 1\n"
                            + "tar -czf \"$b/data.tar.gz\" -C /data/data/" + pkg + " --exclude=./cache --exclude=./code_cache --exclude=./lib . || exit 1\n"
                            + "[ -d " + files + "/files ] && tar -czf \"$b/files.tar.gz\" -C " + files + " files\n"
                            + "du -sh \"$b\"/*"), false), lpm(0, -2, 1, 3));
            sv.addView(button("Restore latest", false, v -> {
                if (backupInfo.isEmpty()) { log("no backup of " + pkg + " yet"); sfx.play("error"); return; }
                confirm("Restore " + backupInfo + "?", "Closes " + sel.label + " and replaces its local save data with that backup.", "Restore", () -> tool("restore " + pkg,
                        "b=" + Root.q(bdir + "/" + backupInfo) + "\nd=/data/data/" + pkg + "\nu=$(stat -c %u $d) || exit 1\n"
                                + "am force-stop " + Root.q(pkg) + "\ntar -xzf \"$b/data.tar.gz\" -C $d || exit 1\n"
                                + "chown -R $u:$u $d\nrestorecon -RF $d 2>/dev/null\n"
                                + "[ -f \"$b/files.tar.gz\" ] && mkdir -p " + files + " && tar -xzf \"$b/files.tar.gz\" -C " + files + "\necho restored"));
            }, false), lpm(0, -2, 1, 3));
            d.addView(row("Saves" + (backupInfo.isEmpty() ? "" : " (last " + backupInfo + ")"), sv));
            LinearLayout g2 = hbox();
            g2.addView(outlinedButton("Data size", v -> tool("data size " + pkg,
                    "du -sh /data/data/" + pkg + " " + files + " /sdcard/Android/obb/" + pkg + " $(dirname $(pm path " + Root.q(pkg) + " | head -1 | cut -d: -f2)) 2>/dev/null", false), false), lpm(0, -2, 1, 3));
            g2.addView(outlinedButton("Export APK", v -> tool("export apk " + pkg,
                    "o=" + Root.q(new File(Paths.ROOT, "apks/" + pkg).getPath()) + "\nmkdir -p $o\nfor a in $(pm path " + Root.q(pkg) + " | cut -d: -f2); do cp \"$a\" $o/ || exit 1; done\nls -la $o", false), false), lpm(0, -2, 1, 3));
            g2.addView(outlinedButton("Grant permissions", v -> tool("grant permissions " + pkg,
                    "for p in $(dumpsys package " + Root.q(pkg) + " | sed -n '/requested permissions:/,/install permissions:/p' | grep -o 'android\\.permission\\.[A-Z_]*' | sort -u); do\n"
                            + "pm grant " + Root.q(pkg) + " $p 2>/dev/null && echo \"granted $p\"\ndone; true", false), false), lpm(0, -2, 1, 3));
            d.addView(g2);
        }

        d.addView(section("Storage (/sdcard/vrfrida)"));
        if (!storageInfo.isEmpty()) {
            TextView si = text(storageInfo, 13, m3("onSurfaceVariant"));
            si.setTypeface(Typeface.MONOSPACE);
            si.setPadding(dp(12), dp(4), 0, dp(4));
            d.addView(si);
        }
        LinearLayout sc = hbox();
        sc.addView(button("Clear sound cache", false, v -> tool("clear sound cache", "rm -rf " + Root.q(Paths.SOUND_CACHE.getPath()) + "/*; echo cleared (sounds convert again on the next push)"), false), lpm(0, -2, 1, 3));
        sc.addView(button("Clear logs", false, v -> tool("clear logs", "rm -f " + Root.q(Paths.LOGS.getPath()) + "/*.log; echo cleared"), false), lpm(0, -2, 1, 3));
        d.addView(sc);
        LinearLayout sc2 = hbox();
        sc2.addView(button("Clear captures", false, v -> confirm("Delete all screenshots?", "Removes everything in /sdcard/vrfrida/captures.", "Delete",
                () -> tool("clear captures", "rm -rf " + Root.q(new File(Paths.ROOT, "captures").getPath()) + "/*; echo cleared")), false), lpm(0, -2, 1, 3));
        sc2.addView(button("Trim app caches", false, v -> tool("trim app caches",
                "a=$(df /data | tail -1 | awk '{print $4}')\npm trim-caches 999G\nb=$(df /data | tail -1 | awk '{print $4}')\necho \"freed $(( (b - a) / 1024 )) MB\""), false), lpm(0, -2, 1, 3));
        d.addView(sc2);

        d.addView(section("Root shell"));
        LinearLayout sh = hbox();
        EditText cmd = field("command (runs as root)", toolCmd, 2000);
        cmd.setTypeface(Typeface.MONOSPACE);
        cmd.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { toolCmd = s.toString(); }
        });
        sh.addView(cmd, lp(0, -2, 1));
        LinearLayout.LayoutParams rp = lp(-2, -2, 0);
        rp.setMargins(dp(8), 0, 0, 0);
        sh.addView(withIcon(button("Run", true, v -> { if (!toolCmd.trim().isEmpty()) tool(toolCmd.trim(), toolCmd, false); }, false), "play"), rp);
        d.addView(sh);
        String[][] qs = {{"oculus props", "getprop | grep -i oculus"}, {"battery", "dumpsys battery"}, {"storage", "df -h /sdcard /data"}, {"top", "top -b -n 1 | head -25"},
                {"temps", "for z in /sys/class/thermal/thermal_zone*; do echo \"$(cat $z/type): $(( $(cat $z/temp) / 1000 ))C\"; done 2>/dev/null"},
                {"memory", "head -5 /proc/meminfo"}, {"wifi", "dumpsys wifi | grep -m1 mWifiInfo; ip -4 addr show wlan0 | grep inet"},
                {"running apps", "dumpsys activity recents | grep -E 'realActivity|baseIntent' | grep -o '[a-z0-9_.]*\\.[A-Za-z0-9_]*/' | sort -u | tr -d /"}};
        for (int r = 0; r < qs.length; r += 4) {
            LinearLayout quick = hbox();
            for (int i = r; i < Math.min(qs.length, r + 4); i++) { String[] q = qs[i]; quick.addView(outlinedButton(q[0], v -> tool(q[1], q[1], false), false), lpm(0, -2, 1, 3)); }
            LinearLayout.LayoutParams qp = lp(-1, -2, 0);
            qp.setMargins(0, dp(6), 0, 0);
            d.addView(quick, qp);
        }
        TextView out = terminal(d, "output", 12);
        out.setText(toolOut.isEmpty() ? "run something above" : toolOut);
        out.setTextIsSelectable(true);
        return d;
    }
}
