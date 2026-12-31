package com.h3mod.patcher;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.*;
import java.util.Arrays;

/** Patch (or update) the installed game with the mods this app carries, plus the ones the player adds. */
public class MainActivity extends Activity {
    static final String GAME = "com.rustltd.h3vr2";
    static MainActivity current;

    TextView status, log, onlineChip, gameChip, versionTag;
    Ui.Tile patch, launch, updateSelf, modsTile, logTile, helpTile, toolsTile, settingsTile;
    android.widget.FrameLayout pages; android.view.View home, modsPage, logPage, toolsPage, settingsPage, reportsPage, backButton;
    ModsUi mods; ToolsUi tools; SettingsUi settings; ReportsUi reports;
    volatile Boolean online;                           // did the start-up check reach GitHub (null: not known yet)
    volatile Updater.Release patcherUpdate;            // a newer patcher on GitHub, if the start-up check found one
    static final String BADGE = " \u25CF";             // the update badge
    static final int PICK_MODS = 7;
    final Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean busy; boolean waitingForUninstall;
    String payloadVersion = "";
    File built;   // signed APK ready to install

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // The look follows the game's VendO kiosk: a framed dark screen, a slim top bar, and big coloured tiles.
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.FRAME);
        int pad = Ui.dp(this, 14);
        root.setPadding(pad, pad, pad, pad);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable sb = new android.graphics.drawable.GradientDrawable();
        sb.setColor(Ui.SCREEN); sb.setCornerRadius(Ui.dp(this, 8)); sb.setStroke(Ui.dp(this, 6), Color.rgb(60, 66, 76));
        screen.setBackground(sb);
        screen.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        root.addView(screen, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // top bar: Back / Exit, version, title, status chips
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL); bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.BAR); bar.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout left = new LinearLayout(this); left.setOrientation(LinearLayout.HORIZONTAL); left.setGravity(Gravity.CENTER_VERTICAL);
        backButton = Ui.roundButton(this, "\u2190", "Back", v -> showPage(home));
        left.addView(backButton);
        left.addView(Ui.roundButton(this, "\u2715", "Exit", v -> finish()));
        versionTag = text("", 15, Ui.DIM); versionTag.setTypeface(Ui.condensed()); versionTag.setPadding(Ui.dp(this, 18), 0, 0, 0);
        left.addView(versionTag);
        bar.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        // the logo (patcher/images/brand.png); the name in text if it can't be read
        android.graphics.Bitmap logo = null;
        try (java.io.InputStream in = getAssets().open("brand.png")) { logo = android.graphics.BitmapFactory.decodeStream(in); } catch (Exception ignored) { }
        if (logo != null) {
            android.widget.ImageView brand = new android.widget.ImageView(this);
            brand.setImageBitmap(logo); brand.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            brand.setContentDescription("Condiment Standalone");
            int h = Ui.dp(this, 54), w = h * logo.getWidth() / logo.getHeight();   // its own shape, never stretched
            bar.addView(brand, new LinearLayout.LayoutParams(w, h));
        } else {
            TextView title = text("CONDIMENT", 34, Color.WHITE); title.setTypeface(Ui.title(this)); title.setGravity(Gravity.CENTER);
            bar.addView(title);
        }
        LinearLayout chips = new LinearLayout(this); chips.setOrientation(LinearLayout.HORIZONTAL); chips.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        onlineChip = Ui.chip(this); gameChip = Ui.chip(this);
        chips.addView(onlineChip);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = Ui.dp(this, 10);
        chips.addView(gameChip, gap);
        bar.addView(chips, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        screen.addView(bar);

        pages = new android.widget.FrameLayout(this);
        screen.addView(pages, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        // home: the tiles, and what the patcher knows about the game underneath
        LinearLayout homeL = new LinearLayout(this); homeL.setOrientation(LinearLayout.VERTICAL);
        homeL.setPadding(Ui.dp(this, 36), Ui.dp(this, 26), Ui.dp(this, 36), Ui.dp(this, 16));
        patch = new Ui.Tile(this, "PATCHR", Ui.MUSTARD); patch.setOnClickListener(v -> onPatch());
        launch = new Ui.Tile(this, "LAUNCHR", Ui.RELISH); launch.setText("Start the game");
        launch.setOnClickListener(v -> startGame());
        modsTile = new Ui.Tile(this, "MODR", Ui.KETCHUP); modsTile.setOnClickListener(v -> showPage(modsPage));
        updateSelf = new Ui.Tile(this, "UPDATR", Ui.BLUE); updateSelf.setOnClickListener(v -> onUpdateSelf());
        logTile = new Ui.Tile(this, "LOGR", Ui.STEEL); logTile.setText("What the patcher did"); logTile.setOnClickListener(v -> showPage(logPage));
        helpTile = new Ui.Tile(this, "HELPR", Ui.TEAL); helpTile.setText("Install guide (web)");
        helpTile.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cyclone018/Condiment-Standalone/blob/main/docs/INSTALL.md"))); }
            catch (Exception e) { say("Couldn't open the browser: " + e.getMessage()); }
        });
        toolsTile = new Ui.Tile(this, "TOOLR", Ui.STEEL); toolsTile.setOnClickListener(v -> showPage(toolsPage));
        settingsTile = new Ui.Tile(this, "SETTR", Ui.RELISH); settingsTile.setOnClickListener(v -> showPage(settingsPage));
        Ui.Tile[][] grid = {{patch, launch, modsTile, settingsTile}, {updateSelf, toolsTile, logTile, helpTile}};
        for (Ui.Tile[] rowTiles : grid) {
            LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL);
            for (Ui.Tile t : rowTiles) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                int m = Ui.dp(this, 9); lp.setMargins(m, m, m, m);
                r.addView(t, lp);
            }
            homeL.addView(r);
        }
        status = text("", 17, Ui.TEXT); status.setPadding(Ui.dp(this, 10), Ui.dp(this, 22), Ui.dp(this, 10), 0);
        status.setLineSpacing(0, 1.15f);
        homeL.addView(status);
        ScrollView homeScroll = new ScrollView(this); homeScroll.addView(homeL);
        home = homeScroll;

        // mods, tools, settings
        mods = new ModsUi(this); modsPage = mods.view;
        tools = new ToolsUi(this); toolsPage = tools.view;
        settings = new SettingsUi(this); settingsPage = settings.view;
        reports = new ReportsUi(this); reportsPage = reports.view;

        // log
        LinearLayout logL = new LinearLayout(this); logL.setOrientation(LinearLayout.VERTICAL);
        logL.setPadding(Ui.dp(this, 28), Ui.dp(this, 18), Ui.dp(this, 28), Ui.dp(this, 18));
        TextView lh = text("LOGR", 30, Color.WHITE); lh.setTypeface(Ui.heavy());
        logL.addView(lh);
        log = text("", 15, Color.rgb(150, 220, 160)); log.setTypeface(Typeface.MONOSPACE); log.setPadding(0, Ui.dp(this, 12), 0, 0);
        log.setHint("Nothing yet. Patching, updates and mod downloads show their progress here.");
        log.setHintTextColor(Ui.DIM);
        logL.addView(log);
        ScrollView sv = new ScrollView(this); sv.addView(logL);
        logPage = sv;

        for (android.view.View pg : new android.view.View[] {home, modsPage, logPage, toolsPage, settingsPage, reportsPage}) pages.addView(pg);
        showPage(home);
        setContentView(root);
        try (InputStream in = getAssets().open("payload.zip")) { payloadVersion = Patcher.payloadVersion(in); }
        catch (IOException e) { payloadVersion = ""; }
        // test hooks (adb shell am start -n com.h3mod.patcher/.MainActivity --ez probe_obb true | --ez auto true)
        if (BuildConfig.TEST_HOOKS) {
            if (getIntent().getBooleanExtra("probe_obb", false)) new Thread(this::probeObb, "probe").start();
            autoPatch = getIntent().getBooleanExtra("auto", false);
            buildOnly = getIntent().getBooleanExtra("build_only", false);
            String snap = getIntent().getStringExtra("snapshot");   // home / mods / log: saves the window as a PNG
            if (snap != null) ui.postDelayed(() -> {
                showPage(snap.startsWith("mods") ? modsPage : "log".equals(snap) ? logPage : "tools".equals(snap) ? toolsPage : "settings".equals(snap) ? settingsPage : home);
                if (snap.equals("mods-browse")) mods.setTab(ModsUi.BROWSE);
                if (snap.equals("mods-retubed")) mods.setTab(ModsUi.RETUBED);
                String page = getIntent().getStringExtra("snapshot_mod");   // a mod's page, by list:id
                if (page != null) ui.postDelayed(() -> { ModRepo.Mod m = mods.find(page); if (m != null) { mods.open = m; mods.show(); } }, 3000);
                String cfg = getIntent().getStringExtra("snapshot_settings");
                if (cfg != null) settings.open(cfg);
                ui.postDelayed(() -> {
                    try {
                        View v = getWindow().getDecorView();
                        android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(v.getWidth(), v.getHeight(), android.graphics.Bitmap.Config.ARGB_8888);
                        v.draw(new android.graphics.Canvas(bm));
                        File f = new File(getExternalFilesDir(null), "snapshot-" + snap + ".png");
                        try (OutputStream o = new FileOutputStream(f)) { bm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o); }
                        say("snapshot: " + f);
                    } catch (Exception e) { say("snapshot: " + e); }
                }, getIntent().getIntExtra("snapshot_wait", 800));
            }, 4000);
            String other = getIntent().getStringExtra("check_package");
            if (other != null) {
                try {
                    PackageInfo o = getPackageManager().getPackageInfo(other, PackageManager.GET_SIGNING_CERTIFICATES);
                    say("check_package " + other + ": installer " + GameSource.installer(this, other) + ", refused: " + GameSource.refuse(this, o));
                } catch (Exception e) { say("check_package " + other + ": " + e); }
            }
            if (getIntent().getBooleanExtra("check_source", false)) {
                PackageInfo g = gameInfo();
                say("check_source: installer " + (g == null ? "-" : GameSource.installer(this, GAME)) + ", developer-signed "
                    + (g != null && GameSource.signedByDeveloper(g)) + ", ours " + (g != null && signedByUs(g))
                    + ", refused: " + (g == null ? "no game" : String.valueOf(GameSource.refuse(this, g)))
                    + ", kept build " + (BuildVault.file(this).exists() ? BuildVault.file(this).length() / (1024 * 1024) + " MB" : "none"));
            }
        }
        cleanBuilds();
        startupChecks();
    }
    /** The last build stays (encrypted, private): if the game is gone, it can be installed again without rebuilding.
     *  Older patchers kept builds in shared storage; those are removed. */
    void cleanBuilds() {
        File ext = getExternalCacheDir();
        if (ext != null) for (String n : new String[] {"h3vr2_modded.apk", "unsigned.apk", "payload.zip"}) new File(ext, n).delete();
        File vault = BuildVault.file(this);
        if (vault.exists() && gameInfo() == null) { built = vault; say("A modded game is ready to install. Tap PATCHR (Install modded game)."); }
    }
    void showPage(android.view.View page) {
        for (android.view.View pg : new android.view.View[] {home, modsPage, logPage, toolsPage, settingsPage, reportsPage}) pg.setVisibility(pg == page ? View.VISIBLE : View.GONE);
        if (page == toolsPage) tools.show();
        if (page == settingsPage) { settings.path = null; settings.show(); }
        if (page == modsPage) mods.show();
        if (page == reportsPage) reports.show();
        backButton.setAlpha(page == home ? 0.35f : 1f);
        if (page == logPage) ui.post(() -> ((ScrollView) logPage).fullScroll(View.FOCUS_DOWN));
    }
    @Override public void onBackPressed() {
        if (modsPage.getVisibility() == View.VISIBLE && mods.back()) return;
        if (toolsPage.getVisibility() == View.VISIBLE && tools.back()) return;
        if (settingsPage.getVisibility() == View.VISIBLE && settings.back()) return;
        if (reportsPage.getVisibility() == View.VISIBLE) { if (!reports.back()) showPage(reports.returnTo != null ? reports.returnTo : home); return; }
        if (home.getVisibility() != View.VISIBLE) showPage(home); else super.onBackPressed();
    }
    /** Starts the game. */
    void startGame() {
        Intent i = getPackageManager().getLaunchIntentForPackage(GAME);
        if (i != null) startActivity(i); else say("The game isn't installed.");
    }
    /** On start: is there a newer patcher, and do mods from the list have updates (downloaded right away)? */
    void startupChecks() {
        new Thread(() -> {
            try {
                Updater.Release r = Updater.check(versionName());
                patcherUpdate = r; online = true;
                if (r != null) say("Patcher " + r.version + " is out (this is " + versionName() + "). Tap UPDATR.");
                android.util.Log.i("H3Patcher", "Update check: " + (r == null ? "up to date" : r.version + " available"));
            } catch (IOException e) { online = false; android.util.Log.w("H3Patcher", "Update check: " + e); }
            ui.post(this::refresh);
        }, "update-check").start();
        if (!ModRepo.records(this).isEmpty()) mods.load(true);
    }
    boolean autoPatch, buildOnly;
    /** Moves Android/obb/<game>/h3probe.tmp to the keep folder and back, the way the real content is moved. */
    void probeObb() {
        File f = new File(OBB, "h3probe.tmp"), kept = new File(keepDir(), "h3probe.tmp");
        say("probe: install permission " + getPackageManager().canRequestPackageInstalls());
        File[] list = OBB.listFiles();
        say("probe: can list " + OBB + ": " + (list == null ? "NO" : list.length + " entries"));
        say("probe: dummy exists " + f.exists() + ", readable " + f.canRead());
        keepDir().mkdirs();
        say("probe: keep folder " + keepDir() + " exists " + keepDir().exists());
        boolean out = f.renameTo(kept);
        say("probe: move out " + out + " (kept exists " + kept.exists() + ", original gone " + !f.exists() + ")");
        boolean back = out && kept.renameTo(f);
        say("probe: move back " + back + " (original exists " + f.exists() + ")");
        say("probe: " + (out && back ? "OK" : "FAILED"));
    }
    // ------------------------------------------------------------ mod installer
    void pickMods() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(i, PICK_MODS); }
        catch (Exception e) { say("Couldn't open the file picker: " + e); }
    }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (data.getData() != null && tools.onResult(req, data.getData())) return;
        if (req != PICK_MODS) return;
        final java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null) for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        new Thread(() -> {
            for (Uri u : uris) say(UserMods.add(this, u));
            UserMods.syncOff(this);
            say("Tap PATCHR (Update game) to put them in the game (keeps your saves).");
            ui.post(this::refresh);
        }, "add-mods").start();
    }
    String installedGameVersion() { PackageInfo p = gameInfo(); return p == null ? "" : p.versionName; }

    /** What the game gets: the bundled payload's version, plus a hash of the added mods. */
    String effectiveVersion() { String h = UserMods.hash(this); return h.isEmpty() ? payloadVersion : payloadVersion + "+" + h; }

    TextView text(String s, int sp, int color) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color); return t; }

    @Override protected void onResume() {
        super.onResume(); current = this;
        if (waitingForUninstall && !busy) {
            waitingForUninstall = false;
            if (gameInfo() == null) { say("Store version removed. Installing the modded game..."); install(); return; }
            say("The game is still installed (uninstall cancelled). Tap PATCHR to try again.");
            built = null;
            restoreContent();
        }
        if (!busy && !waitingForUninstall && built == null) restoreContent();
        refresh();
        if (autoPatch) { autoPatch = false; onPatch(); }
    }
    @Override protected void onPause() { super.onPause(); }

    // ------------------------------------------------------------------ state
    PackageInfo gameInfo() {
        try { return getPackageManager().getPackageInfo(GAME, PackageManager.GET_SIGNING_CERTIFICATES); }
        catch (PackageManager.NameNotFoundException e) { return null; }
    }
    String gameVersion() { String v = payloadVersion; int d = v.indexOf('-'); return d > 0 ? v.substring(0, d) : v; }
    boolean signedByUs(PackageInfo p) {
        byte[] ours = SigningKey.certIfAny(this);
        if (ours == null || p.signingInfo == null) return false;
        for (Signature s : p.signingInfo.getApkContentsSigners()) if (Arrays.equals(s.toByteArray(), ours)) return true;
        return false;
    }
    void refresh() {
        if (modsPage.getVisibility() == View.VISIBLE) mods.show();
        Updater.Release up = patcherUpdate;
        if (up != null) { updateSelf.setText("Patcher " + up.version + " is out" + BADGE); updateSelf.setEnabled(!busy); }
        else { updateSelf.setText(online == null ? "Checking for updates..." : online ? "Patcher is up to date" : "Offline"); updateSelf.setEnabled(false); }
        versionTag.setText("CMOD_" + versionName());
        Boolean on = online;
        onlineChip.setText(on == null ? "\u25CF  ..." : on ? "\u25CF  Connected" : "\u25CF  Offline");
        onlineChip.setTextColor(on == null ? Ui.DIM : on ? Ui.GOOD : Ui.WARN);
        int waitingMods = ModRepo.pending(this), listed = UserMods.list(this).size();
        modsTile.setText(listed + (listed == 1 ? " mod" : " mods") + (waitingMods > 0 ? "  " + BADGE + " " + waitingMods + " new" : "") + "  \u00B7  browse & add");
        Bridge.Status bs = Bridge.status();
        toolsTile.setText(bs == null ? "Safe mode, logs, backups" : bs.running() ? "Game running" : bs.diedStarting() ? "Last start stopped early" + BADGE : "Safe mode, logs, backups");
        int cfgs = Bridge.settings().size();
        settingsTile.setText(cfgs == 0 ? "Mod settings" : cfgs + " settings files");
        PackageInfo p = gameInfo();
        gameChip.setText(p == null ? "No game" : (signedByUs(p) ? "Modded " : "Store ") + p.versionName);
        gameChip.setTextColor(p == null ? Ui.WARN : signedByUs(p) ? Ui.ACCENT : Ui.TEXT);
        if (busy) return;
        String mods = "Condiment Standalone CMOD_" + versionName() + "  (tested with game " + gameVersion() + ")";
        launch.setEnabled(p != null);
        if (p == null) {
            status.setText("H3VR2 is not installed.\nInstall it from the store first, then come back.\n\n" + mods);
            patch.setEnabled(built != null); patch.setText(built != null ? "Install modded game" : "Patch game");
            return;
        }
        String installed = Patcher.installedPayload(new File(p.applicationInfo.sourceDir));
        boolean ours = signedByUs(p);
        boolean tested = gameVersion().equals(p.versionName);
        String refused = ours ? null : GameSource.refuse(this, p);
        if (refused != null) {
            status.setText("Game version " + p.versionName + "\n\n" + refused + "\n\n" + mods);
            patch.setEnabled(false); patch.setText("Patch game");
            return;
        }
        StringBuilder s = new StringBuilder("Game version " + p.versionName + (ours ? " (modded)" : " (store)") + "\n");
        if (installed != null) s.append("Mods installed: ").append(installed).append("\n");
        s.append(mods);
        if (!tested) s.append("\n\nNot tested with game version ").append(p.versionName)
                      .append(": the loader should work, but mods that change game code may need updating.");
        status.setText(s);
        patch.setEnabled(true);
        int waiting = ModRepo.pending(this);
        patch.setText(installed != null && installed.equals(effectiveVersion()) ? "Refresh game"
                    : installed != null || ours ? (waiting > 0 ? "Update game" + BADGE + waiting : "Update game") : "Patch game");
    }
    String versionName() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; } }

    void say(String s) { android.util.Log.i("H3Patcher", s); ui.post(() -> log.append(s + "\n")); }
    byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[1 << 16];
            for (int r; (r = in.read(b)) > 0; ) o.write(b, 0, r);
            return o.toByteArray();
        }
    }

    // ------------------------------------------------------- game content (OBB)
    // The game's levels and assets live in Android/obb/<game>/ (footlong.base.hdog, ~3 GB), which an
    // uninstall deletes. Holding REQUEST_INSTALL_PACKAGES lets us move it aside first and back after.
    static final File OBB = new File("/sdcard/Android/obb/" + GAME);
    File keepDir() { return new File("/sdcard/Android/obb/" + getPackageName(), "game_content"); }
    boolean moveAll(File from, File to) {
        File[] fs = from.listFiles();
        if (fs == null || fs.length == 0) return true;
        to.mkdirs();
        boolean ok = true;
        for (File f : fs) {
            // the patcher's own bridge folder isn't game content: it may stay and go with the uninstall (the patcher
            // writes what it needs there again), and Android may refuse to move it
            if (f.getName().equals(Bridge.DIR.getName())) continue;
            File dst = new File(to, f.getName());
            if (dst.exists()) dst.delete();
            long size = size(f);   // before the move: the old path is empty after it
            if (f.renameTo(dst)) say("  moved " + f.getName() + " (" + size / (1024 * 1024) + " MB)");
            else { ok = false; say("  couldn't move " + f.getName()); }
        }
        return ok;
    }
    static long size(File f) {
        if (!f.isDirectory()) return f.length();
        long n = 0; File[] fs = f.listFiles();
        if (fs != null) for (File x : fs) n += size(x);
        return n;
    }
    /** After an install (or if the app was closed mid-way): put the game content back. */
    void restoreContent() {
        File[] kept = keepDir().listFiles();
        if (kept == null || kept.length == 0 || gameInfo() == null) return;
        say("Putting the game content back...");
        if (moveAll(keepDir(), OBB)) say("Game content restored.");
        else say("Some game content couldn't be moved back: it's in " + keepDir());
        UserMods.syncOff(this);   // the bridge went with the uninstall: tell the new game which mods are off
    }

    // ------------------------------------------------------------------ patch
    void onPatch() {
        if (busy) return;
        if (gameInfo() != null) mods.beforePatch(this::patchNow); else patchNow();
    }
    void patchNow() {
        if (busy) return;
        PackageInfo p = gameInfo();
        if (p == null && built != null) { install(); return; }
        if (p == null) return;
        if (!signedByUs(p)) {
            String refused = GameSource.refuse(this, p);
            if (refused != null) { say(refused); refresh(); return; }
        }
        if (!getPackageManager().canRequestPackageInstalls()) { askInstallPermission(); return; }
        busy = true; patch.setEnabled(false); log.setText(""); showPage(logPage);
        final File src = new File(p.applicationInfo.sourceDir);
        final boolean ours = signedByUs(p);
        new Thread(() -> {
            try {
                BuildVault.clear(this); built = null;
                File dir = BuildVault.workDir(this);   // private to the patcher
                File payload = new File(dir, "payload.zip"), unsigned = new File(dir, "unsigned.apk"), signed = new File(dir, "h3vr2_modded.apk");
                say("Unpacking mods...");
                java.util.List<File> added = UserMods.list(this);
                if (added.isEmpty()) {
                    try (InputStream in = getAssets().open("payload.zip"); OutputStream out = new FileOutputStream(payload)) {
                        byte[] b = new byte[1 << 20]; for (int r; (r = in.read(b)) > 0; ) out.write(b, 0, r);
                    }
                } else {
                    say("Adding your " + added.size() + " mod file(s)...");
                    try (InputStream in = getAssets().open("payload.zip")) { UserMods.merge(in, payload, effectiveVersion(), this, this::say); }
                }
                say("Building the modded game (about a minute)...");
                long t = System.currentTimeMillis();
                Patcher.patch(src, asset("libmain.so"), payload, unsigned, this::say);
                payload.delete();
                say("Signing...");
                SigningKey k = SigningKey.get(MainActivity.this);
                Patcher.sign(unsigned, signed, k.key, k.cert);
                unsigned.delete();
                long size = signed.length();
                built = BuildVault.seal(this, signed);
                say("Built in " + (System.currentTimeMillis() - t) / 1000 + " s (" + size / (1024 * 1024) + " MB)");
                if (buildOnly) { say("build_only: signed with " + SigningKey.get(MainActivity.this).cert.getSubjectX500Principal().getName() + " -> " + built); ui.post(() -> { busy = false; refresh(); }); return; }
                ui.post(() -> {
                    busy = false;
                    if (ours) { say("Installing the update (keeps your saves)..."); install(); }
                    else {
                        say("\nThe store version has a different signature, so Android needs it removed first.\n"
                          + "This deletes the game's saves and settings (the game content is kept aside and put back).");
                        say("Keeping the game content safe...");
                        File[] obb = OBB.listFiles();
                        if (obb != null && obb.length > 0 && !moveAll(OBB, keepDir())) {
                            say("Stopped: couldn't move the game content out of " + OBB + ", so uninstalling would delete it.");
                            moveAll(keepDir(), OBB); refresh(); return;
                        }
                        if (obb == null) {
                            say("Stopped: can't see the game content in " + OBB + " (no access), and uninstalling would delete it.");
                            refresh(); return;
                        }
                        say("Confirm the uninstall, and the modded game installs right after.");
                        waitingForUninstall = true;
                        startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + GAME)));
                    }
                });
            } catch (Throwable e) {
                say("FAILED: " + e);
                ui.post(() -> { busy = false; refresh(); });
            }
        }, "patch").start();
    }

    // ---------------------------------------------------------------- install
    void install() {
        if (built == null || !built.exists()) { say("Nothing built yet."); return; }
        if (!getPackageManager().canRequestPackageInstalls()) { askInstallPermission(); return; }
        busy = true; patch.setEnabled(false); showPage(logPage);
        new Thread(() -> {
            try {
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(GAME);
                long size = BuildVault.apkLength(built);
                sp.setSize(size);
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (OutputStream o = s.openWrite("base.apk", 0, size); InputStream in = BuildVault.open(built)) {
                        byte[] b = new byte[1 << 20]; for (int r; (r = in.read(b)) > 0; ) o.write(b, 0, r);
                        s.fsync(o);
                    }
                    Intent i = new Intent(this, InstallReceiver.class);
                    PendingIntent pend = PendingIntent.getBroadcast(this, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(pend.getIntentSender());
                }
                say("Waiting for the installer...");
            } catch (Throwable e) {
                say("Install failed: " + e);
                ui.post(() -> { busy = false; refresh(); });
            }
        }, "install").start();
    }

    // ---------------------------------------------------------- self-update
    void onUpdateSelf() {
        final Updater.Release r = patcherUpdate;
        if (busy || r == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) { askInstallPermission(); return; }
        busy = true; refresh(); showPage(logPage);
        new Thread(() -> {
            try {
                say("Downloading patcher " + r.version + " (" + ModRepo.kb(r.size) + ")...");
                File dir = getExternalCacheDir() != null ? getExternalCacheDir() : getCacheDir();
                File apk = Updater.download(r, dir);
                say("Installing patcher " + r.version + ". The patcher closes and restarts when it's done.");
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(getPackageName());
                sp.setSize(apk.length());
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (OutputStream o = s.openWrite("base.apk", 0, apk.length()); InputStream in = new FileInputStream(apk)) {
                        byte[] b = new byte[1 << 20]; for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                        s.fsync(o);
                    }
                    Intent i = new Intent(this, InstallReceiver.class).putExtra("self", true);
                    PendingIntent pend = PendingIntent.getBroadcast(this, id, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                    s.commit(pend.getIntentSender());
                }
            } catch (Throwable e) {
                say("Patcher update failed: " + e.getMessage());
                ui.post(() -> { busy = false; refresh(); });
            }
        }, "self-update").start();
    }
    /** From InstallReceiver, for the patcher's own update (on success Android restarts the app instead). */
    void onSelfUpdateResult(int status, String message) {
        busy = false;
        say(status == PackageInstaller.STATUS_SUCCESS ? "Patcher updated." : "Patcher update didn't finish (" + status + "): " + message);
        refresh();
    }

    void askInstallPermission() {
        say("First allow this app to install apps (it also needs that to keep the game content safe), then tap the button again.");
        try { startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); }
        catch (Exception e) { say("Couldn't open that setting. From a PC:  adb shell appops set " + getPackageName() + " REQUEST_INSTALL_PACKAGES allow"); }
        refresh();
    }

    /** From InstallReceiver. */
    void onInstallResult(int status, String message) {
        busy = false;
        if (status == PackageInstaller.STATUS_SUCCESS) {
            say("Installed!");
            ModRepo.markApplied(this);
            UserMods.syncOff(this);
            restoreContent();
            say("The first start after patching takes 2-3 minutes: the game waits on its first screen while Condiment");
            say("reads this game version, then restarts by itself with your mods loaded.");
            say("If a mod uses the microphone: allow the game's microphone in Settings > Privacy > Microphone (or App permissions).");
            built = null;   // the encrypted build stays, for a reinstall without rebuilding
        } else say("Install didn't finish (" + status + "): " + message);
        refresh();
    }
}
