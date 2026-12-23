package dev.vrfrida;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Environment;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * First launch: welcome, access (root, files, installs), look, game, how to open the menu. One shape stays on screen the
 * whole time: it morphs and moves with each step, takes the picked colors and game icon, and grows into the app at the end.
 * startup() waits for the access step, so the root prompt shows up when the screen is talking about it.
 */
final class Setup extends FrameLayout {
    static final int WELCOME = 0, ACCESS = 1, LOOK = 2, GAME = 3, READY = 4;

    // shortcut: a Magisk app hidden under a random name isn't found, the row's text still says what to do
    static final String[] ROOT_APPS = {"com.topjohnwu.magisk", "io.github.huskydg.magisk", "io.github.vvb2060.magisk", "me.weishu.kernelsu",
            "com.rifsxd.ksunext", "com.sukisu.nova", "com.sukisu.ultra", "me.bmax.apatch"};

    final MainActivity a;
    final Hero hero;
    final LinearLayout box;
    ScrollView scroll;
    int step = WELCOME;
    boolean rootAppOpened, started, rootChecked, rootChecking, leaving;
    String sig = "", iconPkg = "";

    /** started: the app's startup already ran (setup opened again from Customize) */
    Setup(MainActivity a, boolean started) {
        super(a);
        this.a = a;
        this.started = started;
        rootChecked = started;
        setClickable(true);   // nothing behind it gets taps
        hero = new Hero();
        addView(hero, new LayoutParams(-1, -1));
        box = a.vbox();
        addView(box, new LayoutParams(-1, -1));
        show(1);
    }

    // ---------------------------------------------------------------- steps
    void go(int to) {
        if (leaving || to == step) return;
        int dir = to > step ? 1 : -1;
        hero.move(step, to);
        step = to;
        a.sfx.play(dir > 0 ? "select" : "close");
        if (to == ACCESS && !rootChecked) checkRoot();
        place(getWidth(), getHeight());
        show(dir);
    }

    boolean back() {
        if (step == WELCOME) return false;
        go(step - 1);
        return true;
    }

    void next() {
        if (step == ACCESS) start();
        go(step + 1);
    }

    /** runs what the app normally does on launch, once access is sorted out */
    void start() {
        if (started) return;
        started = true;
        a.bg.execute(a::startup);
    }

    void finish(int tab) {
        if (leaving) return;
        leaving = true;
        start();
        Settings.prefs(a).edit().putBoolean("setupDone", true).apply();
        a.sfx.play("success");
        a.setupCovers(false);
        a.goTab(tab);
        if (!a.st.motion()) { a.setupGone(); return; }
        box.animate().alpha(0).setDuration(a.mt(180)).start();
        hero.leaveAt = System.currentTimeMillis();
        hero.invalidate();
    }

    void checkRoot() {
        if (rootChecking) return;
        rootChecking = true;
        a.bg.execute(() -> {
            boolean ok = Root.available();
            if (ok && !files()) Root.sh("appops set --uid " + a.getPackageName() + " MANAGE_EXTERNAL_STORAGE allow");
            a.ui.post(() -> {
                rootChecking = false; rootChecked = true;
                if (ok != a.rootOk) started = false;   // startup does different things with root
                a.rootOk = ok;
                if (ok) { hero.kick(); a.sfx.play("on"); }
                refresh();
            });
        });
    }

    static boolean files() { return Environment.isExternalStorageManager(); }

    /** back in the app: root may have been allowed in the root app just now */
    void resumed() {
        if (rootAppOpened && !a.rootOk) checkRoot();
        rootAppOpened = false;
        refresh();
    }

    /** something outside changed (colors, scan finished, back from a settings page): redraw the step only if it shows */
    void refresh() {
        if (leaving) return;
        String now = sig();
        if (!now.equals(sig)) show(0);
    }

    String sig() {
        return step + "|" + a.S + a.st.theme() + a.st.mode() + a.st.uiScale() + "|" + rootChecking + rootChecked + a.rootOk + files() + a.noRoot.canInstall()
                + "|" + a.scanDone + a.games.size() + (a.sel == null ? "" : a.sel.ai.packageName);
    }

    // ---------------------------------------------------------------- layout
    boolean wide(int w) { return w >= a.dp(820); }

    void place(int w, int h) {
        if (w == 0 || h == 0) return;
        LayoutParams p = new LayoutParams(-1, -1);
        int side = a.dp(32);
        if (step == WELCOME) { p.topMargin = Math.round(h * 0.56f); p.leftMargin = p.rightMargin = side; }
        else if (wide(w)) { p.width = Math.min(Math.round(w * 0.56f) - side, a.dp(720)); p.leftMargin = Math.round(w * 0.42f); p.topMargin = p.bottomMargin = a.dp(48); }
        else { p.topMargin = Math.round(h * 0.27f); p.leftMargin = p.rightMargin = side; p.bottomMargin = a.dp(16); }
        box.setLayoutParams(p);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        post(() -> { place(w, h); });
    }

    /** builds the current step. dir: 1 / -1 = came from the step before / after, 0 = redrawn in place */
    void show(int dir) {
        if (a.S == null) a.colorsNow();
        sig = sig();
        int y = dir == 0 && scroll != null ? scroll.getScrollY() : 0;
        hero.look();
        box.removeAllViews();
        box.setGravity(step == WELCOME ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
        LinearLayout body = a.vbox(), foot = new LinearLayout(a);
        foot.setGravity(step == WELCOME ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
        scroll = null;
        if (step == WELCOME) welcome(foot);
        else {
            scroll = new ScrollView(a);
            scroll.setVerticalScrollBarEnabled(false);
            if (step == ACCESS) access(body, foot);
            else if (step == LOOK) look(body, foot);
            else if (step == GAME) game(body, foot);
            else ready(body, foot);
            a.groupRows(body);
            scroll.addView(body);
            // short steps sit in the middle, long ones scroll above the buttons
            box.addView(scroll, a.lp(-1, 0, 1));
            scroll.setFillViewport(true);
            body.setGravity(Gravity.CENTER_VERTICAL);
            if (y > 0) { ScrollView s = scroll; s.post(() -> s.scrollTo(0, y)); }
        }
        box.addView(foot, a.lpGap(-1, -2, 0, 0, a.dp(20), 0, 0));
        if (dir != 0 && a.st.motion()) {
            List<View> in = new ArrayList<>();
            for (ViewGroup g : step == WELCOME ? new ViewGroup[]{box} : new ViewGroup[]{body, foot}) for (int i = 0; i < g.getChildCount(); i++) in.add(g.getChildAt(i));
            for (int i = 0; i < in.size(); i++) {
                View v = in.get(i);
                v.setAlpha(0);
                if (step == WELCOME) v.setTranslationY(a.dp(26)); else v.setTranslationX(a.dp(56) * dir);
                v.animate().alpha(1).translationX(0).translationY(0).setStartDelay(a.mt((step == WELCOME ? 420 : 90) + i * 55L)).setDuration(a.mt(560)).setInterpolator(a.spring()).start();
            }
        }
    }

    void head(LinearLayout to, String title, String sub) {
        TextView t = a.type(title, "headlineLarge", a.m3("onSurface")), s = a.type(sub, "bodyLarge", a.m3("onSurfaceVariant"));
        t.setTextSize(40 * a.st.uiScale());
        s.setTextSize(18 * a.st.uiScale());
        s.setPadding(0, a.dp(8), 0, a.dp(20));
        to.addView(t);
        to.addView(s);
    }

    /** Back on the left, the way forward on the right */
    void nav(LinearLayout foot, TextView... forward) {
        foot.addView(quiet("Back", v -> back()));
        foot.addView(new View(a), a.lp(0, 1, 1));
        for (TextView b : forward) foot.addView(b, a.lpGap(-2, -2, 0, a.dp(8), 0, 0, 0));
    }

    TextView quiet(String label, OnClickListener l) {
        TextView b = a.button(label, false, l, false);
        b.setBackground(a.ripple(a.rr(0, 22), a.m3("primary")));
        b.setTextColor(a.m3("primary"));
        return b;
    }

    TextView big(String label, OnClickListener l) {
        TextView b = a.button(label, true, l, false);
        b.setTextSize(16 * a.st.uiScale());
        b.setMinHeight(a.dp(56));
        b.setPadding(a.dp(32), a.dp(14), a.dp(32), a.dp(14));
        b.setBackground(a.ripple(a.rr(a.m3("primary"), 28), a.m3("onPrimary")));
        a.pressMotion(b);
        return b;
    }

    void welcome(LinearLayout foot) {
        TextView t = a.type("Welcome to vrfrida", "headlineLarge", a.m3("onSurface")), s = a.type("Puts a mod menu inside your Quest games. Let's get your headset ready, it takes about a minute.", "bodyLarge", a.m3("onSurfaceVariant"));
        t.setTextSize(52 * a.st.uiScale());
        t.setGravity(Gravity.CENTER);
        s.setGravity(Gravity.CENTER);
        s.setTextSize(18 * a.st.uiScale());
        s.setMaxWidth(a.dp(560));
        s.setPadding(0, a.dp(10), 0, a.dp(8));
        box.addView(t);
        box.addView(s, a.lp(-2, -2, 0));
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.addView(big("Get started", v -> next()), a.lp(-2, -2, 0));
        foot.addView(quiet("Skip setup", v -> finish(0)), a.lpGap(-2, -2, 0, 0, a.dp(6), 0, 0));
    }

    void access(LinearLayout body, LinearLayout foot) {
        head(body, "Give it access", "vrfrida checks these for you. Tap Allow on anything that's missing.");
        boolean f = files();
        body.addView(status("Root", rootChecking ? "Checking. If your headset asks, tap Allow or Grant."
                : a.rootOk ? "Found. The menu gets loaded each time you launch a game from here."
                : "Not found, and that's fine: vrfrida can patch the menu into a game instead. If you are rooted, allow vrfrida in your root app.",
                rootChecking ? 0 : a.rootOk ? 1 : 3, rootChecking ? null : "Check again", v -> { checkRoot(); refresh(); }));
        if (rootChecked && !rootChecking && !a.rootOk) for (String pkg : ROOT_APPS) {
            Intent i = a.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) continue;
            String name = String.valueOf(i.resolveActivityInfo(a.getPackageManager(), 0).loadLabel(a.getPackageManager()));
            body.addView(status(name, "Allow vrfrida in here, then come back. Root gets checked again by itself.", 3, "Open", v -> {
                try { a.startActivity(i); rootAppOpened = true; } catch (Exception e) { a.log("couldn't open " + name + ": " + e.getMessage()); a.snack("Couldn't open " + name, null, null); }
            }));
        }
        body.addView(status("Files", f ? "Allowed. Plugins, sounds and logs go in /sdcard/vrfrida." : "Needed for the menu, plugins and logs in /sdcard/vrfrida.", f ? 1 : 2, "Allow",
                v -> open(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)));
        if (rootChecked && !rootChecking && !a.rootOk) {
            boolean i = a.noRoot.canInstall();
            body.addView(status("Installing apps", i ? "Allowed. Patched games can be installed." : "Needed to install a game after patching it.", i ? 1 : 2, "Allow",
                    v -> open(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)));
        }
        boolean ok = f && rootChecked && !rootChecking;
        TextView n = big("Continue", v -> next());
        n.setEnabled(ok);
        n.setAlpha(ok ? 1f : 0.38f);
        nav(foot, n);
    }

    void open(String page) {
        try { a.startActivity(new Intent(page, Uri.parse("package:" + a.getPackageName()))); }
        catch (Exception e) { a.log("couldn't open the settings page: " + e.getMessage()); a.snack("This headset has no page for that setting", null, null); }
    }

    /** state: 0 = checking, 1 = good, 2 = missing, 3 = optional and not there (both show the button) */
    View status(String name, String what, int state, String action, OnClickListener l) {
        LinearLayout r = new LinearLayout(a), words = a.vbox();
        r.setTag("row");
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(a.dp(20), a.dp(18), a.dp(16), a.dp(18));
        View mark = state == 0 ? new Widgets.Loading(a, a.m3("primary"), 0) : a.iconView(state == 1 ? "check" : state == 2 ? "warning" : action.equals("Open") ? "bolt" : "clear", a.m3(state == 1 ? "onSuccessContainer" : state == 2 ? "onWarningContainer" : "onSurfaceVariant"), 22);
        if (state != 0) mark.setBackground(a.rr(a.m3(state == 1 ? "successContainer" : state == 2 ? "warningContainer" : "surfaceContainerHighest"), 20));
        r.addView(mark, a.lp(a.dp(40), a.dp(40), 0));
        words.addView(a.type(name, "titleLarge", a.m3("onSurface")));
        words.addView(a.type(what, "bodyLarge", a.m3("onSurfaceVariant")));
        r.addView(words, a.lpGap(0, -2, 1, a.dp(16), 0, a.dp(12), 0));
        if (state >= 2 && action != null) r.addView(a.button(action, state == 2, l, false), a.lp(-2, -2, 0));
        r.setLayoutParams(a.lp(-1, -2, 0));
        return r;
    }

    void look(LinearLayout body, LinearLayout foot) {
        head(body, "Make it yours", "Pick a color and watch it change. There's a lot more in Look > Customize later.");
        body.addView(a.themeSwatches());
        body.addView(a.sChoice("Mode", "mode", AppStyle.MODES, AppStyle.MODE_LABELS, a.st.mode()));
        body.addView(a.sSlider("UI size", "uiScale", a.st.uiScale(), 0.7, 1.5, 2, true));
        body.addView(a.sBool("UI sounds", "sfx", a.st.sfx(), "clicks and little chimes", false));
        nav(foot, big("Continue", v -> next()));
    }

    void game(LinearLayout body, LinearLayout foot) {
        List<MainActivity.Game> all;
        synchronized (a.games) { all = new ArrayList<>(a.games); }
        head(body, "Pick a game", !a.scanDone ? "Looking for games the menu works in..."
                : all.isEmpty() ? "No Unity il2cpp games on this headset yet. Install one, then press Refresh in vrfrida."
                : "The menu works in these. Start with one, you can use the rest anytime.");
        if (!a.scanDone) body.addView(new Widgets.Shimmer(a, 4, true, a.m3("surfaceContainerHigh"), a.m3("surfaceContainerHighest")), a.lp(-1, a.dp(260), 0));
        LinearLayout r = null;
        int per = wide(getWidth()) ? 4 : 3;
        for (int i = 0; i < all.size(); i++) {
            if (i % per == 0) { r = new LinearLayout(a); body.addView(r, a.lp(-1, -2, 0)); }
            MainActivity.Game g = all.get(i);
            boolean on = g == a.sel;
            LinearLayout c = a.vbox();
            c.setGravity(Gravity.CENTER_HORIZONTAL);
            c.setPadding(a.dp(8), a.dp(14), a.dp(8), a.dp(10));
            android.widget.ImageView icon = new android.widget.ImageView(a);
            icon.setImageBitmap(g.icon);
            c.addView(icon, a.lp(a.dp(44), a.dp(44), 0));
            TextView n = a.type(g.label, "labelLarge", a.m3(on ? "onSecondaryContainer" : "onSurface"));
            n.setGravity(Gravity.CENTER);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            n.setPadding(0, a.dp(8), 0, 0);
            c.addView(n, a.lp(-1, -2, 0));
            c.setBackground(a.ripple(a.rr(on ? a.m3("secondaryContainer") : 0, 20), a.m3("onSurface")));
            c.setFocusable(true);
            c.setSelected(on);
            c.setOnClickListener(v -> { a.sfx.play("on"); hero.kick(); a.select(g); });
            a.pressMotion(c);
            r.addView(c, a.lpm(0, -2, 1, 3));
        }
        for (int k = all.size() % per; k > 0 && k < per; k++) r.addView(new View(a), a.lpm(0, 1, 1, 3));
        nav(foot, big("Continue", v -> next()));
    }

    void ready(LinearLayout body, LinearLayout foot) {
        String g = a.sel == null ? "a game" : a.sel.label;
        int wait = a.cfg == null ? Settings.DEFAULT_DELAY : a.cfg.delay;
        head(body, "You're ready", "Here's how you get the menu in " + g + ".");
        String[][] s = a.rootOk ? new String[][]{
                {"Press Launch + inject", "It's on the game's page, right after this."},
                {"Wait about " + wait + " seconds", "The menu loads once the game is up."},
                {"Press Y on your left controller", "That opens and closes the menu. You can change the button in the menu."}}
                : new String[][]{
                {"Press Patch + install", "It's on the game's page, right after this. The store copy gets replaced, which deletes data saved only on the headset."},
                {"Open the game", "The menu loads after about " + wait + " seconds, every time."},
                {"Press Y on your left controller", "That opens and closes the menu. You can change the button in the menu."}};
        for (int i = 0; i < s.length; i++) {
            LinearLayout r = new LinearLayout(a), words = a.vbox();
            r.setTag("row");
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(18));
            TextView n = a.type(String.valueOf(i + 1), "titleLarge", a.m3("onPrimaryContainer"));
            n.setGravity(Gravity.CENTER);
            n.setBackground(a.rr(a.m3("primaryContainer"), 22));
            r.addView(n, a.lp(a.dp(44), a.dp(44), 0));
            words.addView(a.type(s[i][0], "titleLarge", a.m3("onSurface")));
            words.addView(a.type(s[i][1], "bodyLarge", a.m3("onSurfaceVariant")));
            r.addView(words, a.lpGap(0, -2, 1, a.dp(16), 0, 0, 0));
            r.setLayoutParams(a.lp(-1, -2, 0));
            body.addView(r);
        }
        nav(foot, a.withIcon(a.button("Get plugins", false, v -> finish(2), false), "store"), big(a.sel == null ? "Open vrfrida" : "Go to " + (g.length() > 18 ? "the game" : g), v -> finish(0)));
    }

    // ---------------------------------------------------------------- the shape
    final class Hero extends View {
        final int[] SHAPE = {0, 1, 2, 3, 5};   // AppBgView's shapes: cookie, clover, flower, burst, sunny
        final String[] ICON = {null, "build", "palette", "games", "games"}, ROLES = {"surface", "primaryContainer", "onPrimaryContainer", "primary", "secondary", "tertiary"};
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path(), mark = new Path();
        final float d = getResources().getDisplayMetrics().density;
        final float[] at = new float[3], from = new float[3], to = new float[3];
        long t0 = System.currentTimeMillis(), moveAt, kickAt, leaveAt;
        int prev = WELCOME;
        float progress;
        int[] col;                              // ROLES, sliding toward the current theme
        final int[] want = new int[ROLES.length];
        Drawable icon, oldIcon;
        String iconKey = "";
        long iconAt;

        Hero() { super(Setup.this.a); }

        void move(int a, int b) { prev = a; moveAt = System.currentTimeMillis(); invalidate(); }
        void kick() { kickAt = System.currentTimeMillis(); invalidate(); }

        /** picks up the theme colors and this step's icon (the picked game's own one from the game step on) */
        void look() {
            for (int i = 0; i < want.length; i++) want[i] = a.m3(ROLES[i]);
            if (col == null || !a.st.motion()) col = want.clone();
            String pkg = step >= GAME && a.sel != null ? a.sel.ai.packageName : "", key = pkg.isEmpty() ? "" + ICON[step] : pkg;
            if (!key.equals(iconKey)) {
                oldIcon = icon; iconAt = System.currentTimeMillis(); iconKey = key;
                if (pkg.isEmpty()) icon = ICON[step] == null ? null : a.icon(ICON[step], 0xFFFFFFFF, 24);
                else {
                    int px = a.dp(150);
                    Bitmap b = MainActivity.iconBitmap(a.sel.ai.loadIcon(a.getPackageManager()), px);
                    icon = b == null ? null : new android.graphics.drawable.BitmapDrawable(getResources(), b);
                }
            }
            invalidate();
        }

        void spot(int s, float w, float h, float[] o) {
            float m = Math.min(w, h);
            if (s == WELCOME) { o[0] = w / 2; o[1] = h * 0.29f; o[2] = m * 0.155f; }
            else if (wide((int) w)) { o[0] = w * 0.21f; o[1] = h * 0.46f; o[2] = Math.min(w * 0.12f, m * 0.21f); }
            else { o[0] = w / 2; o[1] = h * 0.135f; o[2] = h * 0.085f; }
        }

        void drawIcon(Canvas c, Drawable i, float cx, float cy, float R, float k) {
            if (i == null || k <= 0.01f) return;
            boolean game = i instanceof android.graphics.drawable.BitmapDrawable;
            float s = R * (game ? 0.5f : 0.42f) * k;
            if (!game) i.setTint(col[2]);
            i.setAlpha(Math.round(255 * Math.min(1, k)));
            i.setBounds(Math.round(cx - s), Math.round(cy - s), Math.round(cx + s), Math.round(cy + s));
            c.save();
            if (game) { mark.reset(); mark.addRoundRect(cx - s, cy - s, cx + s, cy + s, s * 0.5f, s * 0.5f, Path.Direction.CW); c.clipPath(mark); }
            i.draw(c);
            c.restore();
        }

        @Override protected void onDraw(Canvas c) {
            long now = System.currentTimeMillis();
            float speed = a.st.motionSpeed(), w = getWidth(), h = getHeight();
            boolean motion = a.st.motion();
            float t = motion ? (now - t0) / 1000f : 0, k = motion ? BootView.spring((now - moveAt) / 900f * speed) : 1, in = motion ? BootView.spring(t / 0.9f) : 1;
            float lt = leaveAt == 0 ? 0 : (now - leaveAt) / 700f * speed;
            if (lt >= 1) { post(a::setupGone); return; }
            float grow = BootView.ease(lt / 0.75f);
            Setup.this.setAlpha(1 - BootView.ease((lt - 0.4f) / 0.6f));
            for (int i = 0; i < col.length; i++) if (col[i] != want[i]) { int n = M3.mix(col[i], want[i], 0.14); col[i] = n == col[i] ? want[i] : n; }

            spot(prev, w, h, from); spot(step, w, h, to);
            for (int i = 0; i < 3; i++) at[i] = from[i] + (to[i] - from[i]) * k;
            float cx = at[0], cy = at[1], ks = (now - kickAt) / 600f, R = at[2] * in * (motion && ks < 1 ? 1 + 0.14f * (float) (Math.sin(ks * Math.PI * 3) * (1 - ks)) : 1);

            c.drawColor(col[0]);
            float glow = Math.max(w, h) * 0.55f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000);
            p.setShader(new RadialGradient(cx, cy, glow, BootView.a(col[1], 0.4f), BootView.a(col[1], 0), Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, glow, p);
            p.setShader(null);

            for (int i = 0; i < 3; i++) {
                float ki = motion ? BootView.spring((t - 0.35f - i * 0.12f) / 0.9f) : 1;
                if (ki <= 0) continue;
                double ang = t * 0.35 + step * 0.9 * k + i * Math.PI * 2 / 3 - 0.6;
                float orb = at[2] * (1.45f + 0.06f * (float) Math.sin(t * 1.1 + i)) * (1 + grow * 2);
                int n = (SHAPE[step] + i + 1) % AppBgView.SHAPE_N.length;
                AppBgView.shapePath(path, cx + (float) Math.cos(ang) * orb, cy + (float) Math.sin(ang) * orb, at[2] * 0.17f * ki, AppBgView.SHAPE_N[n], AppBgView.SHAPE_A[n], AppBgView.SHAPE_N[n], AppBgView.SHAPE_A[n], 0, t * 40 * (i % 2 == 0 ? 1 : -1));
                p.setColor(BootView.a(col[3 + i], 0.9f * (1 - grow)));
                c.drawPath(path, p);
            }

            int s1 = SHAPE[prev], s2 = SHAPE[step];
            AppBgView.shapePath(path, cx, cy, R + ((float) Math.hypot(w, h) * 1.3f - R) * grow, AppBgView.SHAPE_N[s1], AppBgView.SHAPE_A[s1], AppBgView.SHAPE_N[s2], AppBgView.SHAPE_A[s2], k, t * 12 + step * 60 * k);
            p.setColor(col[1]);
            c.drawPath(path, p);

            // inside it: the v mark on the welcome screen, then the step's icon
            float ik = motion ? BootView.spring((now - iconAt - 120) / 700f * speed) : 1, ok = motion ? 1 - BootView.ease((now - iconAt) / 180f * speed) : 0;
            float vk = (step == WELCOME ? (moveAt == 0 ? BootView.ease((t - 0.3f) / 0.6f) : ik) : prev == WELCOME ? ok : 0) * (1 - grow);
            if (!motion) vk = step == WELCOME ? 1 : 0;
            if (vk > 0.01f) {
                float s = R * 0.36f * vk;
                mark.reset();
                mark.moveTo(cx - s, cy - s * 0.62f); mark.lineTo(cx, cy + s * 0.72f); mark.lineTo(cx + s, cy - s * 0.62f);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(R * 0.085f); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
                p.setColor(BootView.a(col[2], vk));
                c.drawPath(mark, p);
            }
            drawIcon(c, oldIcon, cx, cy, R, ok * (1 - grow));
            drawIcon(c, icon, cx, cy, R, ik * (1 - grow));

            // how far along: M3's wavy line, only once setup has begun
            float show = (step == WELCOME ? 1 - k : prev == WELCOME ? k : 1) * (1 - grow), goal = step / (float) READY;
            progress = motion ? progress + (goal - progress) * 0.09f : goal;
            show = Math.max(0, Math.min(1, show));
            if (show > 0.01f && wide((int) w)) {
                float bw = at[2] * 1.7f, bx = cx - bw / 2, by = cy + at[2] * 1.95f, done = bw * Math.max(0.03f, progress), amp = progress > 0.985f ? 0 : 3.5f * d;
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(5 * d); p.setStrokeCap(Paint.Cap.ROUND);
                path.reset();
                for (float x = 0; x <= done; x += 2 * d) {
                    float y = by + (float) Math.sin(x / (34 * d) * Math.PI * 2 - t * 4) * amp * Math.min(1, x / (12 * d));
                    if (x == 0) path.moveTo(bx, y); else path.lineTo(bx + x, y);
                }
                if (done + 14 * d < bw) { p.setColor(BootView.a(col[1], show)); c.drawLine(bx + done + 12 * d, by, bx + bw, by, p); }
                p.setColor(BootView.a(col[3], show));
                c.drawPath(path, p);
            }
            if (motion) postInvalidateOnAnimation();
        }
    }
}
