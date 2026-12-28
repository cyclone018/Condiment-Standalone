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

    TextView status, log; Button patch, launch, addMods; LinearLayout modList;
    static final int PICK_MODS = 7;
    final Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean busy; boolean waitingForUninstall;
    String payloadVersion = "";
    File built;   // signed APK ready to install

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 40, 48, 40);
        root.setBackgroundColor(Color.rgb(24, 26, 30));
        TextView title = text("Condiment Standalone Patcher", 30, Color.WHITE); title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        status = text("", 18, Color.rgb(200, 205, 215)); status.setPadding(0, 16, 0, 24);
        root.addView(status);
        LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        patch = new Button(this); patch.setTextSize(20); patch.setOnClickListener(v -> onPatch());
        launch = new Button(this); launch.setTextSize(20); launch.setText("Launch game");
        launch.setOnClickListener(v -> { Intent i = getPackageManager().getLaunchIntentForPackage(GAME); if (i != null) startActivity(i); });
        row.addView(patch); row.addView(launch);
        root.addView(row);
        // the mod installer: files picked here go into the game with the next patch / update
        LinearLayout modsHead = new LinearLayout(this); modsHead.setOrientation(LinearLayout.HORIZONTAL);
        modsHead.setGravity(Gravity.CENTER_VERTICAL); modsHead.setPadding(0, 24, 0, 0);
        TextView mh = text("Your mods", 22, Color.WHITE); mh.setTypeface(Typeface.DEFAULT_BOLD); mh.setPadding(0, 0, 24, 0);
        addMods = new Button(this); addMods.setTextSize(18); addMods.setText("Add mods...");
        addMods.setOnClickListener(v -> pickMods());
        modsHead.addView(mh); modsHead.addView(addMods);
        root.addView(modsHead);
        modList = new LinearLayout(this); modList.setOrientation(LinearLayout.VERTICAL);
        root.addView(modList);
        log = text("", 15, Color.rgb(150, 220, 160)); log.setTypeface(Typeface.MONOSPACE); log.setPadding(0, 24, 0, 0);
        ScrollView sv = new ScrollView(this); sv.addView(log);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        try (InputStream in = getAssets().open("payload.zip")) { payloadVersion = Patcher.payloadVersion(in); }
        catch (IOException e) { payloadVersion = ""; }
        // test hooks (adb shell am start -n com.h3mod.patcher/.MainActivity --ez probe_obb true | --ez auto true)
        if (BuildConfig.TEST_HOOKS) {
            if (getIntent().getBooleanExtra("probe_obb", false)) new Thread(this::probeObb, "probe").start();
            autoPatch = getIntent().getBooleanExtra("auto", false);
            buildOnly = getIntent().getBooleanExtra("build_only", false);
        }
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
        if (req != PICK_MODS || res != RESULT_OK || data == null) return;
        final java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null) for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        new Thread(() -> {
            for (Uri u : uris) say(UserMods.add(this, u));
            say("Tap \"Update mods\" to put them in the game (keeps your saves).");
            ui.post(this::refresh);
        }, "add-mods").start();
    }
    void showMods() {
        modList.removeAllViews();
        java.util.List<File> mods = UserMods.list(this);
        if (mods.isEmpty()) {
            modList.addView(text("None yet. Add BepInEx plugins (.dll), native mods (.so) or mod zips, e.g. from Downloads.", 15, Color.rgb(150, 155, 165)));
            return;
        }
        for (File f : mods) {
            LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL); r.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = text(f.getName() + "   (" + UserMods.kind(f.getName()) + ", " + Math.max(1, f.length() / 1024) + " KB)", 16, Color.rgb(220, 225, 235));
            Button rm = new Button(this); rm.setText("Remove"); rm.setTextSize(14);
            rm.setOnClickListener(v -> {
                if (busy) return;
                if (f.delete()) say("Removed " + f.getName() + ". Tap \"Update mods\" to take it out of the game.");
                refresh();
            });
            r.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            r.addView(rm);
            modList.addView(r);
        }
    }
    /** What the game gets: the bundled payload's version, plus a hash of the added mods. */
    String effectiveVersion() { String h = UserMods.hash(this); return h.isEmpty() ? payloadVersion : payloadVersion + "+" + h; }

    TextView text(String s, int sp, int color) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(color); return t; }

    @Override protected void onResume() {
        super.onResume(); current = this;
        if (waitingForUninstall && !busy) {
            waitingForUninstall = false;
            if (gameInfo() == null) { say("Store version removed. Installing the modded game..."); install(); return; }
            say("The game is still installed (uninstall cancelled). Tap the button to try again.");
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
        showMods();
        addMods.setEnabled(!busy);
        if (busy) return;
        PackageInfo p = gameInfo();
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
        StringBuilder s = new StringBuilder("Game version " + p.versionName + (ours ? " (modded)" : " (store)") + "\n");
        if (installed != null) s.append("Mods installed: ").append(installed).append("\n");
        s.append(mods);
        if (!tested) s.append("\n\nNot tested with game version ").append(p.versionName)
                      .append(": the loader should work, but mods that change game code may need updating.");
        status.setText(s);
        patch.setEnabled(true);
        patch.setText(installed != null && installed.equals(effectiveVersion()) ? "Reinstall mods"
                    : installed != null || ours ? "Update mods" : "Patch game");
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
            File dst = new File(to, f.getName());
            if (dst.exists()) dst.delete();
            if (f.renameTo(dst)) say("  moved " + f.getName() + " (" + f.length() / (1024 * 1024) + " MB)");
            else { ok = false; say("  couldn't move " + f.getName()); }
        }
        return ok;
    }
    /** After an install (or if the app was closed mid-way): put the game content back. */
    void restoreContent() {
        File[] kept = keepDir().listFiles();
        if (kept == null || kept.length == 0 || gameInfo() == null) return;
        say("Putting the game content back...");
        if (moveAll(keepDir(), OBB)) say("Game content restored.");
        else say("Some game content couldn't be moved back: it's in " + keepDir());
    }

    // ------------------------------------------------------------------ patch
    void onPatch() {
        if (busy) return;
        PackageInfo p = gameInfo();
        if (p == null && built != null) { install(); return; }
        if (p == null) return;
        if (!getPackageManager().canRequestPackageInstalls()) { askInstallPermission(); return; }
        busy = true; patch.setEnabled(false); addMods.setEnabled(false); log.setText("");
        final File src = new File(p.applicationInfo.sourceDir);
        final boolean ours = signedByUs(p);
        new Thread(() -> {
            try {
                File dir = getExternalCacheDir() != null ? getExternalCacheDir() : getCacheDir();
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
                say("Built in " + (System.currentTimeMillis() - t) / 1000 + " s (" + signed.length() / (1024 * 1024) + " MB)");
                built = signed;
                if (buildOnly) { say("build_only: signed with " + SigningKey.get(MainActivity.this).cert.getSubjectX500Principal().getName() + " -> " + signed); ui.post(() -> { busy = false; refresh(); }); return; }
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
        busy = true; patch.setEnabled(false);
        new Thread(() -> {
            try {
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(GAME);
                sp.setSize(built.length());
                int id = pi.createSession(sp);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (OutputStream o = s.openWrite("base.apk", 0, built.length()); InputStream in = new FileInputStream(built)) {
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
            restoreContent();
            say("First start: the mods unpack, then the game runs unmodded for a few minutes while Condiment prepares");
            say("the mods for this game version. When the controllers buzz, restart the game: the mods are loaded from then on.");
            say("If a mod uses the microphone: allow the game's microphone in Settings > Privacy > Microphone (or App permissions).");
            if (built != null) built.delete();
            built = null;
        } else say("Install didn't finish (" + status + "): " + message);
        refresh();
    }
}
