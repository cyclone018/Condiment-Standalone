package com.h3mod.patcher;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;

import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** TOOLR: when the game won't start (safe mode, finding the mod that breaks it), its logs, and backups. Works through
 *  the loader's bridge (Bridge). */
final class ToolsUi {
    static final int SAVE_LOGS = 8, BACKUP = 9, RESTORE = 10;
    static final int GREY = ModsUi.GREY, BODY = ModsUi.BODY, AMBER = ModsUi.AMBER;

    final MainActivity a;
    final ScrollView view;
    final LinearLayout box;
    String showingLog;               // a log open in the viewer, or null

    ToolsUi(MainActivity a) {
        this.a = a;
        box = new LinearLayout(a); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 28), Ui.dp(a, 18), Ui.dp(a, 28), Ui.dp(a, 18));
        view = new ScrollView(a); view.addView(box);
    }

    SharedPreferences prefs() { return a.getSharedPreferences("patcher", 0); }
    boolean back() { if (showingLog == null) return false; showingLog = null; show(); return true; }

    void show() {
        box.removeAllViews();
        TextView h = a.text("TOOLR", 30, Color.WHITE); h.setTypeface(Ui.heavy()); box.addView(h);
        if (showingLog != null) { logViewer(); return; }

        heading("The game");
        Bridge.Status st = Bridge.status();
        text(Bridge.describe(st), st != null && st.diedStarting() ? AMBER : BODY);
        if (Bridge.safeModePending()) text("Safe mode is set: the next start loads no mods.", AMBER);
        row(button("Start without mods", Ui.MUSTARD, v -> safeStart()), button("Start the game", Ui.RELISH, v -> a.startGame()), button("Check again", Ui.STEEL, v -> show()));

        heading("Find the mod that breaks the game");
        bisectBlock();

        heading("Logs");
        text("What the loader and BepInEx wrote, for a mod's author or for help. Network addresses and account IDs are taken out; your player name may still be in them, so look before you post them.", GREY);
        row(button("Show the BepInEx log", Ui.STEEL, v -> { showingLog = "LogOutput.log"; show(); }),
            button("Show the loader log", Ui.STEEL, v -> { showingLog = "loader.log"; show(); }),
            button("Save logs to a file...", Ui.TEAL, v -> create(SAVE_LOGS, "condiment-logs-" + Bridge.stamp() + ".zip")));

        heading("Problems and reports");
        text("Something wrong with the patcher, the loader or the game with mods? Send a report, with your logs if you like. "
                + "To report one mod, use Report mod... on its page. My reports shows what you've sent and what's happened to it.", GREY);
        row(button("Report a problem...", Ui.TEAL, v -> a.reports.form(null, a.toolsPage)),
            button("My reports", Ui.STEEL, v -> a.reports.list(a.toolsPage)));

        heading("Back up");
        text("Your mods, which are on, your mod sets, your repositories and your mods' settings, in one zip. Restore puts them back, e.g. after reinstalling the patcher.", GREY);
        row(button("Back up...", Ui.TEAL, v -> create(BACKUP, "condiment-backup-" + Bridge.stamp() + ".zip")),
            button("Restore...", Ui.STEEL, v -> openZip()));
    }

    void heading(String s) { TextView t = a.text(s, 20, Color.WHITE); t.setTypeface(Ui.condensed()); t.setPadding(0, Ui.dp(a, 18), 0, Ui.dp(a, 4)); box.addView(t); }
    void text(String s, int color) { TextView t = a.text(s, 15, color); t.setLineSpacing(0, 1.12f); t.setPadding(0, 0, 0, Ui.dp(a, 6)); box.addView(t); }
    Button button(String s, int color, View.OnClickListener l) { Button b = Ui.flat(a, s, color); b.setOnClickListener(l); return b; }
    void row(Button... bs) {
        LinearLayout r = new LinearLayout(a); r.setOrientation(LinearLayout.HORIZONTAL); r.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
        for (Button b : bs) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 10);
            r.addView(b, lp);
        }
        box.addView(r);
    }

    void safeStart() {
        Ui.confirm(a, "Start without mods?", "The game starts once with no mods at all (the loader keeps them out), so you can check it works without them, "
                + "or get to your saves. The time after, mods load again.", "Start", () -> {
            if (!Bridge.safeMode()) { Ui.tell(a, "Couldn't set safe mode", "The patcher can't reach " + Bridge.DIR + ". Is the game installed, and was it patched with this patcher?"); return; }
            a.say("Safe mode: the next start loads no mods.");
            a.startGame();
        });
    }

    // ------------------------------------------------------------ finding the mod that breaks the game
    // Halving: of the mods still suspected, only half are on for a start. If the game starts, the culprit is in the
    // other half; if not, in that half. The mods the player had off stay off, and everything is put back at the end.
    List<String> load(String key) {
        List<String> l = new ArrayList<>();
        try { JSONArray j = new JSONArray(prefs().getString(key, "[]")); for (int i = 0; i < j.length(); i++) l.add(j.getString(i)); } catch (Exception ignored) { }
        return l;
    }
    void store(String key, List<String> l) { prefs().edit().putString(key, new JSONArray(l).toString()).apply(); }
    boolean bisecting() { return prefs().getBoolean("bisect", false); }

    void bisectBlock() {
        if (!bisecting()) {
            text("If the game stops while starting, this finds which mod does it: it turns half your mods off, you start the game, you say whether it started, and "
                    + "it halves again, a few starts in all. Your mods are put back the way they were at the end.", GREY);
            row(button("Start looking", Ui.KETCHUP, v -> bisectStart()));
            return;
        }
        List<String> suspects = load("bisect_suspects"), test = load("bisect_test");
        int step = prefs().getInt("bisect_step", 1);
        text("Step " + step + ": " + test.size() + " of the " + suspects.size() + " suspected mods are on for this start (with what they need):\n" + bullet(test), BODY);
        Bridge.Status st = Bridge.status();
        long since = prefs().getLong("bisect_since", 0);
        if (st != null && st.started >= since && !st.running()) text(st.diedStarting() ? "The last start looks like it stopped early." : "The last start looks like it went fine.", AMBER);
        text("Start the game. When it's at the main menu (or when it has quit), come back and say how it went.", GREY);
        row(button("Start the game", Ui.RELISH, v -> a.startGame()), button("It started fine", Ui.BLUE, v -> bisectAnswer(true)),
            button("It didn't start", Ui.KETCHUP, v -> bisectAnswer(false)), button("Stop", Ui.STEEL, v -> bisectStop("Stopped looking; your mods are back the way they were.")));
    }
    static String bullet(List<String> l) { StringBuilder s = new StringBuilder(); for (String x : l) s.append("\u2022  ").append(x).append("\n"); return s.toString().trim(); }

    void bisectStart() {
        Set<String> off = UserMods.off(a);
        List<String> on = new ArrayList<>();
        for (File f : UserMods.list(a)) if (!off.contains(f.getName())) on.add(f.getName());
        if (on.size() < 1) { Ui.tell(a, "No mods are on", "With no mods on, a mod can't be what stops the game. Check \"Start without mods\"."); return; }
        if (!Bridge.ensure()) { Ui.tell(a, "Can't reach the game", "The patcher can't reach " + Bridge.DIR + ". Is the game installed, and patched with this patcher?"); return; }
        store("bisect_before", new ArrayList<>(off));
        prefs().edit().putBoolean("bisect", true).putInt("bisect_step", 0).apply();
        bisectNext(on);
    }
    void bisectNext(List<String> suspects) {
        if (suspects.size() == 1) {
            String found = suspects.get(0);
            bisectStop(null);
            Ui.tell(a, "Found it", found + " stops the game from starting (with the mods you had on).\n\nTurn it off or remove it under MODR, and tell its author. "
                    + "Your other mods are back the way they were. (Sometimes it's two mods together: if turning this one off doesn't fix it, look again with it off.)");
            a.say("Finding the mod that breaks the game: " + found + ".");
            return;
        }
        List<String> test = new ArrayList<>(suspects.subList(0, (suspects.size() + 1) / 2));
        store("bisect_suspects", suspects); store("bisect_test", test);
        prefs().edit().putInt("bisect_step", prefs().getInt("bisect_step", 0) + 1).putLong("bisect_since", System.currentTimeMillis() / 1000).apply();
        // only the half under test is on, with what those mods need (else a mod fails just for missing TubeKit)
        Set<String> on = new TreeSet<>(String.CASE_INSENSITIVE_ORDER); on.addAll(test);
        Map<String, ModRepo.Record> recs = ModRepo.records(a);
        for (boolean grew = true; grew; ) {
            grew = false;
            for (String f : new ArrayList<>(on)) {
                ModRepo.Record r = recs.get(f);
                ModRepo.Mod m = r == null ? null : a.mods.find(r.key());
                if (m == null) continue;
                for (String k : m.needs) { String dep = ModRepo.installedFile(a, k); if (dep != null && on.add(dep)) grew = true; }
            }
        }
        Set<String> off = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (File f : UserMods.list(a)) if (!on.contains(f.getName())) off.add(f.getName());
        UserMods.setOff(a, off);
        UserMods.syncOff(a);
        show();
    }
    void bisectAnswer(boolean started) {
        List<String> suspects = load("bisect_suspects"), test = load("bisect_test");
        List<String> next = new ArrayList<>();
        if (started) { for (String s : suspects) if (!test.contains(s)) next.add(s); }
        else next.addAll(test);
        if (next.isEmpty()) {
            bisectStop(null);
            Ui.tell(a, "No single mod found", started ? "The game started with every suspected mod tried. It may only fail now and then, or with mods together." : "The game didn't start even with that half. Try \"Start without mods\": if that fails too, it isn't a mod.");
            return;
        }
        bisectNext(next);
    }
    void bisectStop(String line) {
        Set<String> off = new TreeSet<>(String.CASE_INSENSITIVE_ORDER); off.addAll(load("bisect_before"));
        UserMods.setOff(a, off);
        UserMods.syncOff(a);
        prefs().edit().putBoolean("bisect", false).apply();
        if (line != null) a.say(line);
        show();
    }

    // ------------------------------------------------------------ logs
    void logViewer() {
        Button back = Ui.flat(a, "\u2190  Back to TOOLR", Ui.STEEL); back.setOnClickListener(v -> back());
        LinearLayout bar = new LinearLayout(a); bar.addView(back); box.addView(bar);
        String cur = Bridge.readLog(showingLog, false), prev = Bridge.readLog(showingLog, true);
        if (cur == null && prev == null) { text("No " + showingLog + " yet: start the game once after patching with this patcher.", GREY); return; }
        String body = cur != null ? cur : prev;
        int max = 60000;
        if (body.length() > max) body = "(the last " + max / 1000 + "k characters)\n" + body.substring(body.length() - max);
        heading(showingLog + (cur != null ? " (latest start)" : " (the start before)"));
        TextView t = a.text(body, 12, Color.rgb(150, 220, 160)); t.setTypeface(Typeface.MONOSPACE); t.setTextIsSelectable(true);
        box.addView(t);
        view.post(() -> view.fullScroll(View.FOCUS_DOWN));
    }

    // ------------------------------------------------------------ files the player picks
    void create(int req, String name) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name);
        try { a.startActivityForResult(i, req); } catch (Exception e) { a.say("Couldn't open the file picker: " + e); }
    }
    void openZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { a.startActivityForResult(i, RESTORE); } catch (Exception e) { a.say("Couldn't open the file picker: " + e); }
    }
    boolean onResult(int req, Uri uri) {
        if (req != SAVE_LOGS && req != BACKUP && req != RESTORE) return false;
        new Thread(() -> {
            try {
                if (req == SAVE_LOGS) try (OutputStream o = a.getContentResolver().openOutputStream(uri)) {
                    int n = Bridge.writeLogZip(o, about());
                    a.say(n == 0 ? "Saved, but there were no logs yet (start the game once after patching)." : "Saved " + n + " log(s).");
                }
                if (req == BACKUP) try (OutputStream o = a.getContentResolver().openOutputStream(uri)) { a.say(backup(o)); }
                if (req == RESTORE) try (InputStream in = a.getContentResolver().openInputStream(uri)) { a.say(restore(in)); }
            } catch (Exception e) { a.say("Didn't work: " + e.getMessage()); }
            a.ui.post(a::refresh);
        }, "tools-file").start();
        return true;
    }

    String about() {
        StringBuilder s = new StringBuilder();
        s.append("Condiment Standalone patcher ").append(a.versionName()).append("\n");
        s.append("Game ").append(a.installedGameVersion()).append("\n");
        Bridge.Status st = Bridge.status();
        s.append(Bridge.describe(st)).append("\n\nMods (").append(UserMods.list(a).size()).append("):\n");
        Map<String, ModRepo.Record> recs = ModRepo.records(a);
        Set<String> off = UserMods.off(a);
        for (File f : UserMods.list(a)) {
            ModRepo.Record r = recs.get(f.getName());
            s.append("  ").append(f.getName()).append(r == null ? "  (own file)" : "  " + r.key() + " " + r.version).append(off.contains(f.getName()) ? "  OFF" : "").append("\n");
        }
        return s.toString();
    }

    static final String[] STATE = {"repo_mods.json", "off_mods.json", "mod_sets.json", "sources.json"};

    String backup(OutputStream out) throws IOException {
        int mods = 0, settings = 0;
        byte[] b = new byte[1 << 16];
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(out))) {
            z.putNextEntry(new ZipEntry("condiment-backup.txt")); z.write(("Condiment Standalone backup\n" + about()).getBytes("UTF-8")); z.closeEntry();
            for (File f : UserMods.list(a)) {
                z.putNextEntry(new ZipEntry("mods/" + f.getName()));
                try (InputStream in = new FileInputStream(f)) { UserMods.copy(in, z, b); }
                z.closeEntry(); mods++;
            }
            for (String n : STATE) {
                File f = new File(a.getFilesDir(), n);
                if (!f.isFile()) continue;
                z.putNextEntry(new ZipEntry("state/" + n));
                try (InputStream in = new FileInputStream(f)) { UserMods.copy(in, z, b); }
                z.closeEntry();
            }
            for (String p : Bridge.settings()) {
                z.putNextEntry(new ZipEntry("settings/" + p)); z.write(Bridge.readSettings(p).getBytes("UTF-8")); z.closeEntry(); settings++;
            }
        }
        return "Backed up " + mods + " mod(s) and " + settings + " settings file(s).";
    }

    String restore(InputStream in) throws IOException {
        int mods = 0, settings = 0; boolean ours = false;
        byte[] b = new byte[1 << 16];
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(in))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName();
                if (e.isDirectory() || n.contains("..") || n.startsWith("/")) continue;
                if (n.equals("condiment-backup.txt")) ours = true;
                else if (n.startsWith("mods/") && n.indexOf('/', 5) < 0 && UserMods.kind(n.substring(5)) != null) {
                    File tmp = new File(UserMods.dir(a), n.substring(5) + ".part");
                    try (OutputStream o = new FileOutputStream(tmp)) { UserMods.copy(z, o, b); }
                    a.say(UserMods.keep(a, n.substring(5), tmp)); mods++;
                } else if (n.startsWith("state/") && Arrays.asList(STATE).contains(n.substring(6))) {
                    File f = new File(a.getFilesDir(), n.substring(6));
                    try (OutputStream o = new FileOutputStream(f)) { UserMods.copy(z, o, b); }
                } else if (n.startsWith("settings/") && Bridge.SETTINGS.matcher(n.substring(9)).matches()) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream(); UserMods.copy(z, o, b);
                    try { Bridge.writeSettings(n.substring(9), o.toString("UTF-8")); settings++; } catch (IOException ignored) { }
                }
            }
        }
        if (!ours) return "That isn't a Condiment backup.";
        UserMods.syncOff(a);
        return "Restored " + mods + " mod(s) and " + settings + " settings file(s). Tap PATCHR (Update game) to put the mods in the game; settings apply the next time it starts.";
    }
}
