package com.h3mod.patcher;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.*;

/** MODR: the mods page. Tabs: Installed (turn mods on and off, mod sets), Browse (Condiment-Mods and the player's own
 *  repositories), RETUBED (RETUBED-Mods, PC mods run through the compat layer). Tapping a mod opens its page. */
final class ModsUi {
    static final int INSTALLED = 0, BROWSE = 1, RETUBED = 2;
    static final String BADGE = MainActivity.BADGE;
    static final int GREY = Color.rgb(150, 155, 165), BODY = Color.rgb(220, 225, 235), AMBER = Color.rgb(255, 200, 90), RED = Color.rgb(255, 130, 110);

    final MainActivity a;
    final LinearLayout view, list;
    final ScrollView scroll;
    final Button tabInstalled, tabBrowse, tabRetubed, addMods;
    final EditText search;
    int tab = INSTALLED;
    ModRepo.Mod open;                                         // the mod whose page is showing, or null
    String openFile;                                          // ... or an installed file that's in no list

    final Map<String, List<ModRepo.Mod>> lists = new LinkedHashMap<>();   // source id -> its mods, once loaded
    final Map<String, String> notes = new HashMap<>();                    // source id -> loading / error line
    final Map<String, String> state = new HashMap<>();                    // mod key -> "installed" / "update"
    volatile boolean loading, working;

    ModsUi(MainActivity a) {
        this.a = a;
        view = new LinearLayout(a); view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(Ui.dp(a, 28), Ui.dp(a, 18), Ui.dp(a, 28), Ui.dp(a, 12));
        LinearLayout head = new LinearLayout(a); head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = a.text("MODR", 30, Color.WHITE); h.setTypeface(Ui.heavy()); h.setPadding(0, 0, Ui.dp(a, 20), 0);
        head.addView(h);
        tabInstalled = Ui.flat(a, "Installed", Ui.STEEL); tabInstalled.setOnClickListener(v -> setTab(INSTALLED));
        tabBrowse = Ui.flat(a, "Browse", Ui.STEEL); tabBrowse.setOnClickListener(v -> setTab(BROWSE));
        tabRetubed = Ui.flat(a, "RETUBED", Ui.STEEL); tabRetubed.setOnClickListener(v -> setTab(RETUBED));
        addMods = Ui.flat(a, "Add mods...", Ui.KETCHUP); addMods.setOnClickListener(v -> addFiles());
        for (Button b : new Button[] {tabInstalled, tabBrowse, tabRetubed, addMods}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(a, 10); head.addView(b, lp);
        }
        search = Ui.field(a, "Search mods");
        search.addTextChangedListener(new Ui.Changed(t -> show()));
        head.addView(search, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        view.addView(head);
        list = new LinearLayout(a); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(0, Ui.dp(a, 14), 0, 0);
        scroll = new ScrollView(a); scroll.addView(list);
        view.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
    }

    void setTab(int t) {
        tab = t; open = null; openFile = null;
        if (t != INSTALLED && lists.isEmpty()) load(false);
        else if (t != INSTALLED) updateState();
        show(); scroll.scrollTo(0, 0);
    }
    /** Back from a mod's page; false when there's none open. */
    boolean back() { if (open == null && openFile == null) return false; open = null; openFile = null; show(); return true; }

    // ------------------------------------------------------------ the lists
    void load(boolean auto) {
        if (loading) return;
        loading = true;
        for (Sources.Source s : Sources.all(a)) notes.put(s.id, "Loading " + s.name + "...");
        show();
        new Thread(() -> {
            ModRepo.fetchRatings(a);
            for (Sources.Source s : Sources.all(a)) {
                try {
                    List<ModRepo.Mod> l = ModRepo.fetch(s);
                    for (ModRepo.Mod m : l) m.rating = ModRepo.rate(m);
                    synchronized (lists) { lists.put(s.id, l); }
                    notes.remove(s.id);
                    android.util.Log.i("H3Patcher", "Mod list " + s.name + ": " + l.size() + " mod(s)");
                } catch (Exception e) {
                    notes.put(s.id, "Couldn't load " + s.name + " (" + e.getMessage() + ").");
                    android.util.Log.w("H3Patcher", "Mod list " + s.name + ": " + e);
                }
            }
            synchronized (lists) { lists.keySet().retainAll(idsOf(Sources.all(a))); }
            if (auto) autoUpdate();
            updateStateNow();
            loading = false;
            a.ui.post(a::refresh);
        }, "mod-lists").start();
    }
    static Set<String> idsOf(List<Sources.Source> l) { Set<String> s = new HashSet<>(); for (Sources.Source x : l) s.add(x.id); return s; }

    List<ModRepo.Mod> all() { List<ModRepo.Mod> l = new ArrayList<>(); synchronized (lists) { for (List<ModRepo.Mod> x : lists.values()) l.addAll(x); } return l; }
    ModRepo.Mod find(String key) { for (ModRepo.Mod m : all()) if (m.key().equals(key)) return m; return null; }
    String nameOf(String key) { ModRepo.Mod m = find(key); return m != null ? m.name : key.substring(key.indexOf(':') + 1); }

    /** Mods installed from a list that have a new version there: downloaded (the next game update puts them in). */
    void autoUpdate() {
        if (a.busy) return;
        Map<String, ModRepo.Record> recs = ModRepo.records(a);
        String game = a.installedGameVersion();
        int n = 0;
        for (ModRepo.Mod m : all()) {
            for (ModRepo.Record r : recs.values()) {
                if (!ModRepo.autoUpdate(a, m, r, game)) continue;
                boolean[] ok = {false};
                String line = ModRepo.install(a, m, a::say, ok);
                if (ok[0]) { n++; a.say("Updated " + m.name + " " + r.version + " -> " + m.version); } else a.say(line);
            }
        }
        if (n > 0) { UserMods.syncOff(a); a.say(n + " mod update(s) downloaded. Tap PATCHR (Update game) to put them in the game (keeps your saves)."); }
    }
    void updateState() { new Thread(() -> { updateStateNow(); a.ui.post(a::refresh); }, "mod-state").start(); }
    void updateStateNow() {
        Map<String, String> m = new HashMap<>();
        for (ModRepo.Mod x : all()) { String st = ModRepo.state(a, x); if (st != null) m.put(x.key(), st); }
        synchronized (state) { state.clear(); state.putAll(m); }
    }
    String stateOf(ModRepo.Mod m) { synchronized (state) { return state.get(m.key()); } }
    boolean installed(String key) { return ModRepo.installedFile(a, key) != null; }
    int updates() { int n = 0; synchronized (state) { for (String v : state.values()) if ("update".equals(v)) n++; } return n; }
    int updates(String sourceId) { int n = 0; synchronized (state) { for (Map.Entry<String, String> e : state.entrySet()) if ("update".equals(e.getValue()) && e.getKey().startsWith(sourceId + ":")) n++; } return n; }

    boolean matches(ModRepo.Mod m) {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        String hay = (m.name + " " + m.author + " " + m.description + " " + m.id + " " + String.join(" ", m.tags)).toLowerCase(Locale.ROOT);
        for (String w : q.split("\\s+")) if (!hay.contains(w)) return false;
        return true;
    }

    // ------------------------------------------------------------ drawing
    void show() {
        list.removeAllViews();
        int waiting = ModRepo.pending(a), upC = 0, upR = 0;
        synchronized (state) { for (Map.Entry<String, String> e : state.entrySet()) if ("update".equals(e.getValue())) { if (e.getKey().startsWith(Sources.RETUBED + ":")) upR++; else upC++; } }
        tabInstalled.setText(waiting > 0 ? "Installed" + BADGE + waiting : "Installed");
        tabBrowse.setText(upC > 0 ? "Browse" + BADGE + upC : "Browse");
        tabRetubed.setText(upR > 0 ? "RETUBED" + BADGE + upR : "RETUBED");
        tabInstalled.setBackground(Ui.plate(a, tab == INSTALLED ? Ui.BLUE : Ui.STEEL, 4));
        tabBrowse.setBackground(Ui.plate(a, tab == BROWSE ? Ui.BLUE : Ui.STEEL, 4));
        tabRetubed.setBackground(Ui.plate(a, tab == RETUBED ? Ui.BLUE : Ui.STEEL, 4));
        Ui.enable(addMods, !a.busy);
        if (open != null) { page(open); return; }
        if (openFile != null) { filePage(new File(UserMods.dir(a), openFile)); return; }
        if (tab == INSTALLED) installedTab(); else browseTab(tab == RETUBED);
    }

    LinearLayout card() {
        LinearLayout r = new LinearLayout(a); r.setOrientation(LinearLayout.HORIZONTAL); r.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(Color.rgb(24, 34, 50)); g.setCornerRadius(Ui.dp(a, 6)); g.setStroke(Ui.dp(a, 1), Color.rgb(44, 58, 80));
        r.setBackground(g);
        r.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(a, 10); r.setLayoutParams(lp);
        return r;
    }
    ImageView icon(String url, String name, int dp) {
        ImageView v = new ImageView(a);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        android.graphics.drawable.GradientDrawable clip = new android.graphics.drawable.GradientDrawable(); clip.setCornerRadius(Ui.dp(a, 8));
        v.setBackground(clip); v.setClipToOutline(true);
        Images.show(a, v, url, name, Ui.dp(a, dp));
        return v;
    }
    void addIcon(LinearLayout row, String url, String name) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 56)); lp.rightMargin = Ui.dp(a, 14);
        row.addView(icon(url, name, 56), lp);
    }
    TextView line(String s, int sp, int color) { return a.text(s, sp, color); }

    /** The Quest rating badge: Functional (green), Borked (red), Not Tested (grey). */
    static final int GREEN = Color.rgb(96, 200, 120), BORKED = Color.rgb(232, 92, 80), UNTESTED = Color.rgb(118, 126, 140);
    static int ratingColor(ModRepo.Rating r) { return r.level == ModRepo.Level.FUNCTIONAL ? GREEN : r.level == ModRepo.Level.BORKED ? BORKED : UNTESTED; }
    TextView badge(ModRepo.Rating r, int sp) {
        String mark = r.level == ModRepo.Level.FUNCTIONAL ? "\u2713  " : r.level == ModRepo.Level.BORKED ? "\u2715  " : "?  ";
        TextView t = line(mark + r.label().toUpperCase(Locale.ROOT), sp, Color.WHITE);
        t.setTypeface(Ui.condensed(), Typeface.BOLD);
        t.setPadding(Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(ratingColor(r)); g.setCornerRadius(Ui.dp(a, 4));
        t.setBackground(g);
        return t;
    }
    /** A mod's name with its rating badge beside it. */
    LinearLayout nameRow(TextView name, ModRepo.Rating r) {
        LinearLayout row = new LinearLayout(a); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(name);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.leftMargin = Ui.dp(a, 10);
        row.addView(badge(r, 12), lp);
        return row;
    }
    void note(String s) { list.addView(line(s, 15, GREY)); }

    // Installed ---------------------------------------------------------------------------------------------------
    void installedTab() {
        LinearLayout top = new LinearLayout(a); top.setOrientation(LinearLayout.HORIZONTAL); top.setGravity(Gravity.CENTER_VERTICAL);
        List<File> files = UserMods.list(a);
        Set<String> off = UserMods.off(a);
        int offN = 0; for (File f : files) if (off.contains(f.getName())) offN++;
        Map<String, List<Bridge.GameFile>> others = gameOnly(files);
        for (String g : others.keySet()) if (off.contains(UserMods.GAME + g)) offN++;
        top.addView(line((files.size() + others.size()) + " mod(s)" + (offN > 0 ? ", " + offN + " turned off" : "") + ". Turning one off or on takes effect the next time the game starts.", 15, GREY),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button sets = Ui.flat(a, "Mod sets...", Ui.TEAL); sets.setOnClickListener(v -> modSets());
        top.addView(sets);
        list.addView(top);
        if (files.isEmpty() && others.isEmpty()) { note("None yet. Find mods under Browse or RETUBED, or add your own BepInEx plugins (.dll), native mods (.so) or mod zips."); return; }
        Map<String, ModRepo.Record> recs = ModRepo.records(a);
        for (File f : files) {
            ModRepo.Record rec = recs.get(f.getName());
            ModRepo.Mod m = rec == null ? null : find(rec.key());
            String name = rec != null && !rec.name.isEmpty() ? rec.name : m != null ? m.name : f.getName();
            if (!matchesText(name + " " + f.getName())) continue;
            boolean isOff = off.contains(f.getName());
            LinearLayout r = card();
            addIcon(r, m == null ? "" : m.icon, name);
            LinearLayout info = new LinearLayout(a); info.setOrientation(LinearLayout.VERTICAL);
            TextView t = line(name + (rec == null ? "" : "  " + rec.version), 17, isOff ? GREY : Color.WHITE); t.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(m != null ? nameRow(t, m.rating) : t);
            Sources.Source src = rec == null ? null : Sources.byId(a, rec.source);
            info.addView(line(f.getName() + "  ·  " + UserMods.kind(f.getName()) + ", " + ModRepo.kb(f.length())
                    + "  ·  " + (src == null ? "your own file" : "from " + src.name), 14, GREY));
            if (rec != null && rec.pending) info.addView(line(BADGE.trim() + (rec.from.isEmpty() ? " New, not in the game yet: tap PATCHR." : " Updated from " + rec.from + ", not in the game yet: tap PATCHR."), 14, AMBER));
            if (isOff) info.addView(line("Off: kept out of the game.", 14, GREY));
            List<String> missing = missingNeeds(m);
            if (!missing.isEmpty()) info.addView(line("Needs " + names(missing) + ", which isn't installed.", 14, RED));
            r.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            Button toggle = Ui.flat(a, isOff ? "Turn on" : "Turn off", isOff ? Ui.RELISH : Ui.STEEL);
            toggle.setOnClickListener(v -> turn(f.getName(), isOff));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 8);
            r.addView(toggle, lp);
            Button rm = Ui.flat(a, "Remove", Ui.STEEL); Ui.enable(rm, !a.busy);
            rm.setOnClickListener(v -> remove(f));
            r.addView(rm);
            r.setOnClickListener(v -> { if (m != null) open = m; else openFile = f.getName(); show(); scroll.scrollTo(0, 0); });
            list.addView(r);
        }
        if (!others.isEmpty()) gameOnlySection(others, off);
    }

    // mods in the game that the patcher didn't put there (copied in by hand, or Condiment's own) ----------------------
    static final String HOST = "mods/dotnet_host.so";

    /** the game's mod files (installed.txt) that none of the patcher's mods account for, by plugin folder or file */
    Map<String, List<Bridge.GameFile>> gameOnly(List<File> files) {
        Set<String> ours = new HashSet<>();
        for (File f : files) for (String d : UserMods.destinations(f)) ours.add(d.toLowerCase(Locale.ROOT));
        Set<String> leaving = Bridge.removePending();
        Map<String, List<Bridge.GameFile>> m = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Bridge.GameFile g : Bridge.installed()) {
            if (ours.contains(g.path.toLowerCase(Locale.ROOT)) || leaving.contains(g.path)) continue;
            m.computeIfAbsent(g.group(), k -> new ArrayList<>()).add(g);
        }
        // a plugin folder that's partly the patcher's (a mod zip with extra files) is the patcher's
        for (java.util.Iterator<String> it = m.keySet().iterator(); it.hasNext(); ) {
            String g = it.next();
            for (String o : ours) if (o.startsWith(g.toLowerCase(Locale.ROOT) + "/")) { it.remove(); break; }
        }
        return m;
    }

    void gameOnlySection(Map<String, List<Bridge.GameFile>> others, Set<String> off) {
        TextView h = line("Also in the game", 18, Color.WHITE); h.setTypeface(Ui.condensed()); h.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 2));
        list.addView(h);
        long at = Bridge.installedAt();
        note("Mods the patcher didn't add: copied in another way, or part of Condiment. As of the game's last start"
                + (at > 0 ? " (" + Bridge.ago(at / 1000) + ")" : "") + ".");
        for (Map.Entry<String, List<Bridge.GameFile>> e : others.entrySet()) {
            String group = e.getKey(); List<Bridge.GameFile> fs = e.getValue();
            String last = group.substring(group.lastIndexOf('/') + 1);
            String name = last.replaceAll("(?i)\\.(dll|so)$", "");
            if (!matchesText(name + " " + group)) continue;
            boolean condiment = group.equalsIgnoreCase(HOST);
            boolean isOff = off.contains(UserMods.GAME + group);
            long size = 0; for (Bridge.GameFile g : fs) size += g.size;
            LinearLayout r = card();
            addIcon(r, "", name);
            LinearLayout info = new LinearLayout(a); info.setOrientation(LinearLayout.VERTICAL);
            TextView t = line(condiment ? "Condiment (runs BepInEx and the plugins)" : name, 17, isOff ? GREY : Color.WHITE); t.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(t);
            String kind = group.startsWith("mods/") ? "native mod" : "plugin";
            info.addView(line(group + "  ·  " + kind + (fs.size() > 1 ? ", " + fs.size() + " files" : "") + ", " + ModRepo.kb(size)
                    + "  ·  " + (condiment ? "part of Condiment" : "not added in the patcher"), 14, GREY));
            if (isOff) info.addView(line(fs.get(0).off ? "Off: kept out of the game." : "Off from the next time the game starts.", 14, GREY));
            r.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            if (!condiment) {
                Button toggle = Ui.flat(a, isOff ? "Turn on" : "Turn off", isOff ? Ui.RELISH : Ui.STEEL);
                toggle.setOnClickListener(v -> {
                    UserMods.turn(a, UserMods.GAME + group, isOff);
                    a.say((isOff ? "Turned on " : "Turned off ") + name + ": from the next time the game starts.");
                    show();
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 8);
                r.addView(toggle, lp);
                Button rm = Ui.flat(a, "Remove", Ui.STEEL); Ui.enable(rm, !a.busy);
                rm.setOnClickListener(v -> Ui.confirm(a, "Remove " + name + "?",
                        "It's deleted from the game the next time the game starts" + (fs.size() > 1 ? " (" + fs.size() + " files in " + group + ")" : "") + ". The patcher has no copy of it.",
                        "Remove", () -> {
                            List<String> paths = new ArrayList<>(); for (Bridge.GameFile g : fs) paths.add(g.path);
                            if (Bridge.writeRemove(paths)) {
                                Set<String> o = UserMods.off(a); o.remove(UserMods.GAME + group); UserMods.setOff(a, o); UserMods.syncOff(a);
                                a.say("Removed " + name + ": it comes out of the game the next time the game starts.");
                            } else a.say("Couldn't reach the game's folder to remove " + name + ".");
                            show();
                        }));
                r.addView(rm);
            }
            list.addView(r);
        }
    }
    boolean matchesText(String s) {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        String hay = s.toLowerCase(Locale.ROOT);
        for (String w : q.split("\\s+")) if (!hay.contains(w)) return false;
        return true;
    }
    List<String> missingNeeds(ModRepo.Mod m) {
        List<String> l = new ArrayList<>();
        if (m != null) for (String n : m.needs) if (!installed(n)) l.add(n);
        return l;
    }
    String names(Collection<String> keys) { List<String> l = new ArrayList<>(); for (String k : keys) l.add(nameOf(k)); return String.join(", ", l); }

    void turn(String file, boolean on) { a.say(UserMods.turn(a, file, on)); show(); }

    void remove(File f) {
        if (a.busy) return;
        ModRepo.Record rec = ModRepo.records(a).get(f.getName());
        List<String> users = new ArrayList<>();
        if (rec != null) for (Map.Entry<String, ModRepo.Record> e : ModRepo.records(a).entrySet()) {
            ModRepo.Mod other = find(e.getValue().key());
            if (other != null && other.needs.contains(rec.key())) users.add(other.name);
        }
        Runnable go = () -> {
            List<String> paths = UserMods.destinations(f);   // read before the file goes (a zip's entries)
            if (f.delete()) {
                // out of the game at its next start (also when it was off: the kept-out copy goes too), no update needed
                boolean told = Bridge.writeRemove(paths);
                UserMods.syncOff(a);
                a.say("Removed " + f.getName() + (told ? ": it comes out of the game the next time the game starts." : ". Tap PATCHR (Update game) to take it out of the game."));
            }
            open = null; openFile = null; updateState(); a.refresh();
        };
        String name = rec != null && !rec.name.isEmpty() ? rec.name : f.getName();
        if (users.isEmpty()) Ui.confirm(a, "Remove " + name + "?", "It comes out of the game at the next PATCHR (Update game).", "Remove", go);
        else Ui.confirm(a, "Remove " + name + "?", String.join(", ", users) + (users.size() == 1 ? " needs" : " need") + " it, and won't work without it.", "Remove anyway", go);
    }

    void modSets() {
        Map<String, List<String>> sets = UserMods.sets(a);
        List<String> items = new ArrayList<>(); final List<Runnable> acts = new ArrayList<>();
        items.add("Save the mods that are on now as a set..."); acts.add(() -> Ui.prompt(a, "Save mod set", "A name for the mods that are on now.", "e.g. Co-op night", "", "Save", n -> {
            if (n.isEmpty()) return;
            UserMods.saveSet(a, n); a.say("Saved mod set " + n + ".");
        }));
        for (String n : sets.keySet()) { items.add("Use \u201C" + n + "\u201D (" + sets.get(n).size() + " on)"); acts.add(() -> { a.say(UserMods.applySet(a, n)); show(); }); }
        if (!sets.isEmpty()) { items.add("Delete a set..."); acts.add(() -> {
            String[] names = sets.keySet().toArray(new String[0]);
            Ui.pick(a, "Delete which set?", names, w -> { Map<String, List<String>> m = UserMods.sets(a); m.remove(names[w]); UserMods.saveSets(a, m); a.say("Deleted mod set " + names[w] + "."); });
        }); }
        Ui.pick(a, "Mod sets", items.toArray(new String[0]), w -> acts.get(w).run());
    }

    // Browse / RETUBED -------------------------------------------------------------------------------------------
    void browseTab(boolean retubed) {
        LinearLayout top = new LinearLayout(a); top.setOrientation(LinearLayout.HORIZONTAL); top.setGravity(Gravity.CENTER_VERTICAL);
        List<Sources.Source> srcs = new ArrayList<>();
        for (Sources.Source s : Sources.all(a)) if (retubed == Sources.RETUBED.equals(s.id)) srcs.add(s);
        int total = 0; synchronized (lists) { for (Sources.Source s : srcs) { List<ModRepo.Mod> l = lists.get(s.id); if (l != null) total += l.size(); } }
        top.addView(line(loading ? "Loading the mod lists..." : total + " mod(s) from " + (retubed ? "RETUBED-Mods" : srcs.size() == 1 ? "Condiment-Mods" : srcs.size() + " lists"), 15, GREY),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (!retubed) { Button repos = Ui.flat(a, "Repositories...", Ui.TEAL); repos.setOnClickListener(v -> repositories());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 8);
            top.addView(repos, lp); }
        Button again = Ui.flat(a, "Refresh", Ui.STEEL); Ui.enable(again, !loading);
        again.setOnClickListener(v -> load(true));
        top.addView(again);
        list.addView(top);
        if (retubed) {
            TextView warn = line("PC mods from RETUBED-Mods, the list RETUBED's Mod browser uses. On Quest they run through the RETUBED Compat Layer (alpha): "
                    + "each one's badge says how it did on Quest (Functional, Borked or Not Tested; tap a mod for why). Untested ones may not load, may break parts of the game, or may stop it from starting. "
                    + "If the game won't start, use TOOLR \u2192 Start without mods.", 15, AMBER);
            warn.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
            list.addView(warn);
        }
        for (Sources.Source s : srcs) {
            String n = notes.get(s.id);
            List<ModRepo.Mod> l; synchronized (lists) { l = lists.get(s.id); }
            if (!retubed && srcs.size() > 1) {
                TextView h = line(s.name + (s.reviewed ? "" : "  \u00B7  not reviewed by Condiment"), 18, s.reviewed ? Color.WHITE : AMBER);
                h.setTypeface(Ui.condensed()); h.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 6)); list.addView(h);
            }
            if (n != null) note(n);
            if (l == null) continue;
            if (l.isEmpty()) note("No mods listed yet.");
            for (ModRepo.Mod m : l) if (matches(m)) list.addView(modCard(m));
        }
    }

    View modCard(ModRepo.Mod m) {
        LinearLayout r = card();
        addIcon(r, m.icon, m.name);
        LinearLayout info = new LinearLayout(a); info.setOrientation(LinearLayout.VERTICAL);
        TextView name = line(m.name + "  " + m.version, 17, Color.WHITE); name.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(nameRow(name, m.rating));
        info.addView(line("by " + m.author + "  \u00B7  " + UserMods.kind(m.local) + ", " + ModRepo.kb(m.size), 14, GREY));
        if (!m.description.isEmpty()) { TextView d = line(m.description, 15, BODY); d.setMaxLines(2); d.setEllipsize(android.text.TextUtils.TruncateAt.END); info.addView(d); }
        String st = stateOf(m);
        String flag = flags(m, st);
        if (!flag.isEmpty()) info.addView(line(flag, 14, m.blocked != null ? RED : AMBER));
        r.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button b = Ui.flat(a, "", Ui.RELISH);
        b.setText("installed".equals(st) ? "Installed" : "held".equals(st) ? "Held" : "update".equals(st) ? "Update" + BADGE : "Install");
        Ui.enable(b, !a.busy && !working && !loading && !"installed".equals(st) && !"held".equals(st) && m.blocked == null);
        b.setOnClickListener(v -> install(m));
        r.addView(b);
        r.setOnClickListener(v -> { open = m; show(); scroll.scrollTo(0, 0); });
        return r;
    }
    String flags(ModRepo.Mod m, String st) {
        List<String> l = new ArrayList<>();
        if (m.blocked != null) l.add(m.blocked);
        if ("update".equals(st)) l.add(BADGE.trim() + " Update to " + m.version);
        if ("held".equals(st)) l.add("Held at " + ModRepo.pinned(a, m) + " (newest is " + m.version + ")");
        if (!m.game.isEmpty() && !m.game.equals(a.installedGameVersion())) l.add("Made for game " + m.game);
        List<String> need = new ArrayList<>(); for (String n : m.needs) if (!installed(n)) need.add(n);
        if (!need.isEmpty() && st == null) l.add("Also installs " + names(need));
        return String.join("  \u00B7  ", l);
    }

    // The full page ------------------------------------------------------------------------------------------------
    void page(ModRepo.Mod m) {
        Button back = Ui.flat(a, "\u2190  Back to the list", Ui.STEEL); back.setOnClickListener(v -> back());
        LinearLayout bar = new LinearLayout(a); bar.addView(back); list.addView(bar);
        String big = !m.picture.isEmpty() ? m.picture : m.icon;
        LinearLayout head = new LinearLayout(a); head.setOrientation(LinearLayout.HORIZONTAL); head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 10));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(Ui.dp(a, 96), Ui.dp(a, 96)); ip.rightMargin = Ui.dp(a, 18);
        head.addView(icon(m.icon, m.name, 96), ip);
        LinearLayout t = new LinearLayout(a); t.setOrientation(LinearLayout.VERTICAL);
        TextView n = line(m.name, 28, Color.WHITE); n.setTypeface(Ui.heavy()); t.addView(nameRow(n, m.rating));
        t.addView(line("Version " + m.version + "  \u00B7  by " + m.author, 16, BODY));
        t.addView(line("From " + m.source.name + (m.source.reviewed ? " (Condiment's own list)" : m.untested ? " (PC mods, untested on Quest)" : " (not reviewed by Condiment)"),
                15, m.source.reviewed ? GREY : AMBER));
        head.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        list.addView(head);

        String st = stateOf(m);
        LinearLayout buttons = new LinearLayout(a); buttons.setOrientation(LinearLayout.HORIZONTAL); buttons.setPadding(0, 0, 0, Ui.dp(a, 12));
        Button main = Ui.flat(a, "installed".equals(st) ? "Installed" : "held".equals(st) ? "Back to " + m.version : "update".equals(st) ? "Update to " + m.version + BADGE : "Install", Ui.RELISH);
        Ui.enable(main, !a.busy && !working && !"installed".equals(st) && m.blocked == null);
        main.setOnClickListener(v -> { if ("held".equals(st)) choose(m); else install(m); });
        addButton(buttons, main);
        if (!m.versions.isEmpty()) {
            Button vb = Ui.flat(a, "Versions...", Ui.STEEL);
            Ui.enable(vb, !a.busy && !working && m.blocked == null);
            vb.setOnClickListener(v -> versions(m));
            addButton(buttons, vb);
        }
        String file = ModRepo.installedFile(a, m.key());
        if (file != null) {
            boolean isOff = UserMods.isOff(a, file);
            Button tg = Ui.flat(a, isOff ? "Turn on" : "Turn off", isOff ? Ui.RELISH : Ui.STEEL); tg.setOnClickListener(v -> turn(file, isOff)); addButton(buttons, tg);
            Button rm = Ui.flat(a, "Remove", Ui.STEEL); Ui.enable(rm, !a.busy); rm.setOnClickListener(v -> remove(new File(UserMods.dir(a), file))); addButton(buttons, rm);
        }
        if (!m.home.isEmpty()) { Button h = Ui.flat(a, "Mod's web page", Ui.TEAL); h.setOnClickListener(v -> browse(m.home)); addButton(buttons, h); }
        Button lp = Ui.flat(a, "List's web page", Ui.TEAL); lp.setOnClickListener(v -> browse(m.source.page)); addButton(buttons, lp);
        if (!ModRepo.reportsUrl.isEmpty()) { Button rp = Ui.flat(a, "Report mod...", Ui.STEEL); rp.setOnClickListener(v -> a.reports.form(m, a.modsPage)); addButton(buttons, rp); }
        list.addView(buttons);

        if (m.blocked != null) section(null, m.blocked, RED);
        {
            ModRepo.Rating r = m.rating;
            String when = r.tested.isEmpty() ? "" : "Tested " + r.tested + (r.version.isEmpty() ? "" : " with version " + r.version) + (r.game.isEmpty() ? "" : ", game " + r.game) + ".";
            section("On Quest: " + r.label(), r.why + (when.isEmpty() ? "" : "\n\n" + when), r.level == ModRepo.Level.BORKED ? RED : r.level == ModRepo.Level.FUNCTIONAL ? BODY : GREY);
        }
        if (m.untested && m.rating.level != ModRepo.Level.NOT_TESTED) section(null, "A PC mod for RETUBED, run on Quest through the RETUBED Compat Layer (alpha).", GREY);
        else if (m.untested) { }
        else if (!m.source.reviewed) section(null, "This list isn't Condiment's. Its mods haven't been looked at by anyone from Condiment: a mod is code that runs inside the game, so only install from people you trust.", AMBER);
        if (!big.isEmpty()) {
            ImageView pic = new ImageView(a); pic.setAdjustViewBounds(true); pic.setScaleType(ImageView.ScaleType.FIT_START);
            pic.setMaxHeight(Ui.dp(a, 320));
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); pp.bottomMargin = Ui.dp(a, 12);
            list.addView(pic, pp);
            Images.showLarge(a, pic, big);
        }
        if (!m.description.isEmpty()) section("About", m.description, BODY);
        if ("held".equals(st)) section(null, "You picked version " + ModRepo.pinned(a, m) + " of this mod, so the patcher doesn't update it on its own. "
                + "Tap Back to " + m.version + " to follow the newest again, or Versions... to pick another.", AMBER);
        if (!m.changes.isEmpty()) section("What's new in " + m.version, m.changes, BODY);
        if (!m.needs.isEmpty()) {
            StringBuilder s = new StringBuilder();
            for (String k : m.needs) s.append(installed(k) ? "\u2713  " : "\u2022  ").append(nameOf(k)).append(installed(k) ? " (installed)" : " (installed with it)").append("\n");
            section("Needs", s.toString().trim(), BODY);
        }
        if (!m.conflicts.isEmpty()) {
            StringBuilder s = new StringBuilder();
            for (String k : m.conflicts) s.append(installed(k) ? "\u26A0  " : "\u2022  ").append(nameOf(k)).append(installed(k) ? " (installed!)" : "").append("\n");
            section("Doesn't work with", s.toString().trim(), installedAny(m.conflicts) ? RED : BODY);
        }
        StringBuilder d = new StringBuilder();
        d.append("File: ").append(m.local).append(" (").append(UserMods.kind(m.local)).append(", ").append(ModRepo.kb(m.size)).append(")\n");
        if (!m.license.isEmpty()) d.append("License: ").append(m.license).append("\n");
        if (!m.game.isEmpty()) d.append("Made for game version: ").append(m.game).append(m.game.equals(a.installedGameVersion()) ? " (yours)" : " (yours is " + a.installedGameVersion() + ")").append("\n");
        if (!m.tags.isEmpty()) d.append("Tags: ").append(String.join(", ", m.tags)).append("\n");
        d.append("ID: ").append(m.key()).append("\nSHA-256: ").append(m.sha256);
        section("Details", d.toString(), GREY);
    }
    boolean installedAny(List<String> keys) { for (String k : keys) if (installed(k)) return true; return false; }
    void addButton(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 10);
        row.addView(b, lp);
    }
    void section(String title, String body, int color) {
        if (title != null) { TextView h = line(title, 18, Color.WHITE); h.setTypeface(Ui.condensed()); h.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 2)); list.addView(h); }
        TextView b = line(body, 15, color); b.setPadding(0, 0, 0, Ui.dp(a, 8)); b.setLineSpacing(0, 1.12f); list.addView(b);
    }
    void browse(String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception e) { a.say("Couldn't open the browser: " + e.getMessage()); }
    }
    /** The page of an installed file that isn't from a list. */
    void filePage(File f) {
        Button back = Ui.flat(a, "\u2190  Back to the list", Ui.STEEL); back.setOnClickListener(v -> back());
        LinearLayout bar = new LinearLayout(a); bar.addView(back); list.addView(bar);
        TextView n = line(f.getName(), 28, Color.WHITE); n.setTypeface(Ui.heavy()); n.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 6)); list.addView(n);
        section(null, "Your own file (" + UserMods.kind(f.getName()) + ", " + ModRepo.kb(f.length()) + "), added with Add mods... It isn't from a list, so nobody has checked it.", AMBER);
        StringBuilder s = new StringBuilder();
        for (String d : UserMods.destinations(f)) s.append(d).append("\n");
        section("What it puts in the game", s.length() == 0 ? "nothing that goes in plugins or mods" : s.toString().trim(), GREY);
        LinearLayout buttons = new LinearLayout(a);
        boolean isOff = UserMods.isOff(a, f.getName());
        Button tg = Ui.flat(a, isOff ? "Turn on" : "Turn off", isOff ? Ui.RELISH : Ui.STEEL); tg.setOnClickListener(v -> turn(f.getName(), isOff)); addButton(buttons, tg);
        Button rm = Ui.flat(a, "Remove", Ui.STEEL); rm.setOnClickListener(v -> remove(f)); addButton(buttons, rm);
        list.addView(buttons);
    }

    // ------------------------------------------------------------ versions
    /** The mod's releases, newest first: picking one installs it in place of the one there. */
    void versions(ModRepo.Mod m) {
        List<ModRepo.Mod> all = new ArrayList<>(); all.add(m); all.addAll(m.versions);
        String have = ModRepo.installedVersion(a, m);
        String[] items = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            ModRepo.Mod v = all.get(i);
            List<String> bits = new ArrayList<>();
            if (i == 0) bits.add("newest");
            if (v.version.equals(have)) bits.add("installed");
            if (!v.date.isEmpty()) bits.add(v.date);
            if (!v.game.isEmpty() && !v.game.equals(a.installedGameVersion())) bits.add("made for game " + v.game);
            items[i] = (v.version.equals(have) ? "\u2713  " : "     ") + v.version + (bits.isEmpty() ? "" : "   (" + String.join(", ", bits) + ")");
        }
        Ui.pick(a, m.name + ": pick a version", items, i -> choose(all.get(i)));
    }
    /** Installs this version of a mod after saying what that means. */
    void choose(ModRepo.Mod v) {
        ModRepo.Mod newest = v.older() ? v.latest : v;
        String have = ModRepo.installedVersion(a, newest);
        if (v.version.equals(have) && v.older() == (ModRepo.pinned(a, newest) != null) && "installed".equals(ModRepo.state(a, v))) {
            Ui.tell(a, v.name, "Version " + v.version + " is already installed."); return;
        }
        StringBuilder s = new StringBuilder();
        if (v.older()) s.append("Version ").append(v.version).append(" replaces the one installed. It stays on ").append(v.version)
                .append(": the patcher won't update this mod on its own until you pick another version, or tap Back to ").append(newest.version).append(" on its page.");
        else s.append("Version ").append(v.version).append(" is the newest. The patcher keeps this mod up to date again from now on.");
        if (!v.game.isEmpty() && !v.game.equals(a.installedGameVersion())) s.append("\n\nIt was made for game ").append(v.game).append(", and yours is ").append(a.installedGameVersion()).append(": it may not work.");
        if (!v.changes.isEmpty()) s.append("\n\nWhat's in ").append(v.version).append(":\n").append(v.changes);
        s.append("\n\nThe game gets it with your next Update game.");
        Ui.confirm(a, "Switch " + v.name + " to " + v.version + "?", s.toString(), "Switch", () -> { switching = true; install(v); });
    }
    boolean switching;     // the version picker already said what's coming: no "Update to" dialog as well

    // ------------------------------------------------------------ installing
    /** Install or update, with what it needs: after the checks and warnings that apply. */
    void install(ModRepo.Mod m) {
        boolean picked = switching; switching = false;
        if (a.busy || working) return;
        if (m.blocked != null) { Ui.tell(a, m.name, m.blocked); return; }
        // what it needs, and what that needs
        List<ModRepo.Mod> plan = new ArrayList<>(); List<String> unknown = new ArrayList<>();
        need(m, plan, unknown, new HashSet<>());
        if (!unknown.isEmpty()) {
            Ui.tell(a, "Can't install " + m.name, "It needs " + String.join(", ", unknown) + ", which isn't in the mod lists here. Try Refresh, or install it yourself first.");
            return;
        }
        List<Runnable> steps = new ArrayList<>();
        // conflicts, both ways, with what's installed and what comes with it
        List<String> clash = new ArrayList<>();
        for (ModRepo.Mod x : plan) {
            for (String k : x.conflicts) if (installed(k) || inPlan(plan, k)) clash.add(x.name + " and " + nameOf(k));
            for (ModRepo.Mod other : all()) if (installed(other.key()) && other.conflicts.contains(x.key())) clash.add(other.name + " and " + x.name);
        }
        if (!clash.isEmpty()) steps.add(() -> Ui.confirm(a, "These don't work together", new LinkedHashSet<>(clash).toString().replaceAll("[\\[\\]]", "").replace(", ", "\n")
                + "\n\nWith both installed, the game may not start or a mod may not work. Install anyway?", "Install anyway", this::advance));
        boolean borked = false; for (ModRepo.Mod x : plan) borked |= x.rating.level == ModRepo.Level.BORKED;
        if (borked) steps.add(() -> Ui.confirm(a, "Borked on Quest", "These were tried on Quest and don't work there:\n\n" + borkedWhy(plan)
                + "\n\nInstall anyway?", "Install anyway", this::advance));
        boolean untested = false; for (ModRepo.Mod x : plan) untested |= x.untested && x.rating.level == ModRepo.Level.NOT_TESTED;
        if (untested) steps.add(() -> Ui.confirm(a, "Untested mods", "RETUBED mods are made for the PC game. On Quest they run through the RETUBED Compat Layer, which is an alpha, "
                + "and these haven't been tested on Quest (at this version):\n\n" + untestedNames(plan) + "\n\nThey may not load, may break parts of the game, or may stop it from starting. "
                + "If that happens, open TOOLR and use \"Start without mods\" or \"Find the mod that breaks the game\".", "Install anyway", this::advance));
        for (Sources.Source s : outside(plan)) steps.add(() -> Ui.confirmWithBox(a, "Mods from outside Condiment's list",
                "These come from " + s.name + ", which you added. Nobody from Condiment has looked at them. A mod is code that runs inside the game with all its "
                + "permissions: it could break your game or saves, or do something harmful, like sending your data somewhere. Only install mods from people you trust.",
                "Don't warn me again for this repository", "Install", noWarn -> { if (noWarn) Sources.setNoWarn(a, s.id); advance(); }));
        if (plan.size() > 1) steps.add(() -> Ui.confirm(a, "Install " + m.name + "?", "It needs these too, so they'll be installed with it:\n\n" + othersNames(plan, m), "Install all", this::advance));
        else if (!picked && "update".equals(stateOf(m)) && !m.changes.isEmpty()) steps.add(() -> Ui.confirm(a, "Update " + m.name + " to " + m.version + "?", m.changes, "Update", this::advance));
        steps.add(() -> download(plan));
        run(steps);
    }
    // the steps run one after another: each dialog's OK starts the next
    List<Runnable> running; int at;
    void run(List<Runnable> steps) { running = steps; at = 0; steps.get(0).run(); }
    void advance() { at++; if (running != null && at < running.size()) running.get(at).run(); }

    void need(ModRepo.Mod m, List<ModRepo.Mod> plan, List<String> unknown, Set<String> seen) {
        if (!seen.add(m.key())) return;
        for (String k : m.needs) {
            if (installed(k)) continue;
            ModRepo.Mod d = find(k);
            if (d == null) { unknown.add(k.substring(k.indexOf(':') + 1)); continue; }
            need(d, plan, unknown, seen);
        }
        plan.add(m);   // what it needs comes first
    }
    static boolean inPlan(List<ModRepo.Mod> plan, String key) { for (ModRepo.Mod x : plan) if (x.key().equals(key)) return true; return false; }
    static String borkedWhy(List<ModRepo.Mod> plan) { StringBuilder s = new StringBuilder(); for (ModRepo.Mod x : plan) if (x.rating.level == ModRepo.Level.BORKED) s.append("\u2022  ").append(x.name).append(": ").append(x.rating.why).append("\n"); return s.toString().trim(); }
    static String untestedNames(List<ModRepo.Mod> plan) { StringBuilder s = new StringBuilder(); for (ModRepo.Mod x : plan) if (x.untested && x.rating.level == ModRepo.Level.NOT_TESTED) s.append("\u2022  ").append(x.name).append("\n"); return s.toString().trim(); }
    static String othersNames(List<ModRepo.Mod> plan, ModRepo.Mod m) { StringBuilder s = new StringBuilder(); for (ModRepo.Mod x : plan) if (x != m) s.append("\u2022  ").append(x.name).append(" ").append(x.version).append("\n"); return s.toString().trim(); }
    static List<Sources.Source> outside(List<ModRepo.Mod> plan) {
        List<Sources.Source> l = new ArrayList<>();
        for (ModRepo.Mod x : plan) if (!x.source.builtIn && !x.source.noWarn && !l.contains(x.source)) { boolean dup = false; for (Sources.Source s : l) dup |= s.id.equals(x.source.id); if (!dup) l.add(x.source); }
        return l;
    }

    void download(List<ModRepo.Mod> plan) {
        working = true; a.refresh();
        new Thread(() -> {
            int ok = 0;
            for (ModRepo.Mod m : plan) {
                if ("installed".equals(ModRepo.state(a, m))) continue;
                boolean[] done = {false};
                a.say(ModRepo.install(a, m, a::say, done));
                if (done[0]) ok++; else { a.say("Stopped: " + m.name + " didn't download."); break; }
            }
            UserMods.syncOff(a);
            updateStateNow();
            if (ok > 0) a.say("Tap PATCHR (" + a.patch.sub.getText() + ") to put " + (ok == 1 ? "it" : "them") + " in the game (keeps your saves once the game is modded).");
            working = false;
            a.ui.post(a::refresh);
        }, "mod-download").start();
    }

    // ------------------------------------------------------------ own files and repositories
    void addFiles() {
        if (a.getSharedPreferences("patcher", 0).getBoolean("noWarnFiles", false)) { a.pickMods(); return; }
        Ui.confirmWithBox(a, "Mods from your own files",
                "Mods you add yourself haven't been checked by anyone from Condiment. A mod is code that runs inside the game with all its permissions: it could break "
                + "your game or saves, or do something harmful, like sending your data somewhere. Only add mods from people you trust.",
                "Don't warn me again", "Choose files", noWarn -> {
                    if (noWarn) a.getSharedPreferences("patcher", 0).edit().putBoolean("noWarnFiles", true).apply();
                    a.pickMods();
                });
    }

    void repositories() {
        List<Sources.Source> mine = Sources.custom(a);
        List<String> items = new ArrayList<>();
        items.add("Add a repository...");
        for (Sources.Source s : mine) items.add("Remove " + s.name);
        Ui.pick(a, "Your repositories", items.toArray(new String[0]), w -> {
            if (w == 0) addRepository();
            else {
                Sources.Source s = mine.get(w - 1);
                Ui.confirm(a, "Remove " + s.name + "?", "Its mods stop showing under Browse. Mods you installed from it stay installed.", "Remove", () -> {
                    Sources.remove(a, s.id); synchronized (lists) { lists.remove(s.id); } notes.remove(s.id); a.say("Removed the repository " + s.name + "."); show();
                });
            }
        });
    }
    void addRepository() {
        Ui.prompt(a, "Add a repository", "A GitHub repository with a mod list (an index.json in Condiment-Mods' format), e.g. https://github.com/someone/their-mods, "
                + "or the https address of an index.json.", "https://github.com/...", "", "Next", text -> {
            Sources.Source s = Sources.parse(text);
            if (s == null) { Ui.tell(a, "That doesn't look right", "Give a GitHub repository (https://github.com/owner/repo) or an https address."); return; }
            Ui.confirm(a, "Add " + s.name + "?", "Its mods will show under Browse, marked as not reviewed.\n\nNobody from Condiment looks at mods in lists you add. A mod is code that "
                    + "runs inside the game with all its permissions: it could break your game or saves, or do something harmful. Only add repositories from people you trust.",
                    "Add it", () -> {
                if (!Sources.add(a, s)) { Ui.tell(a, "Already there", s.name + " is already one of your lists."); return; }
                a.say("Added the repository " + s.name + " (" + s.index() + ").");
                tab = BROWSE; load(false);
            });
        });
    }

    // ------------------------------------------------------------ before a game update
    /** Warnings about what's going into the game (conflicts, mods made for another game version), then go. */
    void beforePatch(Runnable go) {
        Map<String, ModRepo.Record> recs = ModRepo.records(a);
        Set<String> off = UserMods.off(a);
        List<String> warn = new ArrayList<>();
        String game = a.installedGameVersion();
        for (Map.Entry<String, ModRepo.Record> e : recs.entrySet()) {
            if (off.contains(e.getKey())) continue;
            ModRepo.Mod m = find(e.getValue().key());
            if (m == null) continue;
            if (!m.game.isEmpty() && !game.isEmpty() && !m.game.equals(game)) warn.add(m.name + " was made for game " + m.game + " (yours is " + game + ").");
            for (String k : m.conflicts) { String f = ModRepo.installedFile(a, k); if (f != null && !off.contains(f)) warn.add(m.name + " doesn't work with " + nameOf(k) + "."); }
            for (String k : m.needs) if (!installed(k)) warn.add(m.name + " needs " + nameOf(k) + ", which isn't installed.");
        }
        if (warn.isEmpty()) { go.run(); return; }
        Ui.confirm(a, "Before updating the game", String.join("\n", warn) + "\n\nThe game may not start, or a mod may not work. Turn mods off or remove them under MODR, or go ahead anyway.",
                "Go ahead", go);
    }
}
