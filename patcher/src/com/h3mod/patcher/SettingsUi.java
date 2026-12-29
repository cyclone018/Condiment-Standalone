package com.h3mod.patcher;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.*;

/** SETTR: the mods' settings files (BepInEx/config/*.cfg, and the loader's mods/config.ini), edited on the headset. The
 *  game's latest copies come through the bridge; a change waits there and is put in place the next time it starts. */
final class SettingsUi {
    static final int GREY = ModsUi.GREY, BODY = ModsUi.BODY, AMBER = ModsUi.AMBER;

    final MainActivity a;
    final ScrollView view;
    final LinearLayout box;
    String path;                       // the file open in the editor, or null
    List<String> lines;                // its lines
    final List<Entry> entries = new ArrayList<>();
    final EditText search;

    /** one setting: its line, and what the comments above it say about it */
    static final class Entry {
        int line; String section = "", key, value, type = "", def = "", desc = ""; String[] choices;
    }

    SettingsUi(MainActivity a) {
        this.a = a;
        box = new LinearLayout(a); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 28), Ui.dp(a, 18), Ui.dp(a, 28), Ui.dp(a, 18));
        view = new ScrollView(a); view.addView(box);
        search = Ui.field(a, "Search settings");
        search.addTextChangedListener(new Ui.Changed(t -> { if (path == null) show(); }));
    }

    boolean back() { if (path == null) return false; path = null; show(); return true; }

    void show() {
        box.removeAllViews();
        if (search.getParent() != null) ((LinearLayout) search.getParent()).removeView(search);
        LinearLayout head = new LinearLayout(a); head.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = a.text("SETTR", 30, Color.WHITE); h.setTypeface(Ui.heavy()); h.setPadding(0, 0, Ui.dp(a, 20), 0); head.addView(h);
        if (path == null) head.addView(search, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);
        if (path == null) files(); else editor();
    }

    String title(String p) {
        String n = p.substring(p.lastIndexOf('/') + 1);
        return p.equals("mods/config.ini") ? "Condiment loader (config.ini)" : n.replaceAll("\\.cfg$", "");
    }

    void files() {
        List<String> l = Bridge.settings();
        TextView intro = a.text("Your mods' settings, as the game last saved them. A change is put in place the next time the game starts.", 15, GREY);
        intro.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10)); box.addView(intro);
        if (l.isEmpty()) { box.addView(a.text("Nothing yet: start the game once after patching with this patcher, and its settings show up here.", 15, GREY)); return; }
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        for (String p : l) {
            if (!q.isEmpty() && !title(p).toLowerCase(Locale.ROOT).contains(q) && !p.toLowerCase(Locale.ROOT).contains(q)) continue;
            LinearLayout r = new LinearLayout(a); r.setOrientation(LinearLayout.VERTICAL);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(Color.rgb(24, 34, 50)); g.setCornerRadius(Ui.dp(a, 6)); g.setStroke(Ui.dp(a, 1), Color.rgb(44, 58, 80));
            r.setBackground(g); r.setPadding(Ui.dp(a, 16), Ui.dp(a, 10), Ui.dp(a, 16), Ui.dp(a, 10));
            TextView t = a.text(title(p), 17, Color.WHITE); t.setTypeface(Typeface.DEFAULT_BOLD); r.addView(t);
            r.addView(a.text(p + (Bridge.editPending(p) ? "   \u25CF changed here, waiting for the next start" : ""), 13, Bridge.editPending(p) ? AMBER : GREY));
            r.setOnClickListener(v -> open(p));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(a, 8);
            box.addView(r, lp);
        }
    }

    void open(String p) {
        try { lines = new ArrayList<>(Arrays.asList(Bridge.readSettings(p).split("\n", -1))); }
        catch (Exception e) { Ui.tell(a, "Couldn't open it", e.getMessage()); return; }
        path = p; parse(); show(); view.scrollTo(0, 0);
    }

    void parse() {
        entries.clear();
        String section = "", desc = "", type = "", def = ""; String[] choices = null;
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i), s = raw.trim();
            if (s.isEmpty()) { desc = ""; type = ""; def = ""; choices = null; continue; }
            if (s.startsWith("[") && s.endsWith("]")) { section = s.substring(1, s.length() - 1); desc = ""; continue; }
            if (s.startsWith("## ")) { desc += (desc.isEmpty() ? "" : " ") + s.substring(3); continue; }
            if (s.startsWith("# Setting type:")) { type = s.substring(15).trim(); continue; }
            if (s.startsWith("# Default value:")) { def = s.substring(16).trim(); continue; }
            if (s.startsWith("# Acceptable values:")) { choices = s.substring(20).trim().split("\\s*,\\s*"); continue; }
            if (s.startsWith("#") || s.startsWith(";")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            Entry e = new Entry();
            e.line = i; e.section = section; e.key = s.substring(0, eq).trim(); e.value = s.substring(eq + 1).trim();
            e.type = type; e.def = def; e.desc = desc; e.choices = choices;
            if (e.choices == null && (type.equals("Boolean") || e.value.equalsIgnoreCase("true") || e.value.equalsIgnoreCase("false"))) e.choices = new String[] {"true", "false"};
            entries.add(e);
            desc = ""; type = ""; def = ""; choices = null;
        }
    }

    void editor() {
        Button back = Ui.flat(a, "\u2190  All settings", Ui.STEEL); back.setOnClickListener(v -> back());
        LinearLayout bar = new LinearLayout(a); bar.setPadding(0, Ui.dp(a, 8), 0, 0); bar.addView(back);
        Button save = Ui.flat(a, "Save", Ui.RELISH); save.setOnClickListener(v -> save());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); sp.leftMargin = Ui.dp(a, 10);
        bar.addView(save, sp);
        if (Bridge.editPending(path)) {
            Button undo = Ui.flat(a, "Undo my change", Ui.STEEL); undo.setOnClickListener(v -> {
                new File(Bridge.DIR, "edits/" + path).delete(); a.say("Undid the change to " + title(path) + "."); open(path);
            });
            bar.addView(undo, sp);
        }
        box.addView(bar);
        TextView t = a.text(title(path), 24, Color.WHITE); t.setTypeface(Ui.heavy()); t.setPadding(0, Ui.dp(a, 12), 0, 0); box.addView(t);
        box.addView(a.text(Bridge.editPending(path) ? "Changed here: put in place the next time the game starts." : "As the game last saved it.", 14, Bridge.editPending(path) ? AMBER : GREY));
        if (entries.isEmpty()) { box.addView(a.text("No settings in this file.", 15, GREY)); return; }
        String section = null;
        for (Entry e : entries) {
            if (!e.section.equals(section)) {
                section = e.section;
                if (!section.isEmpty()) { TextView h = a.text(section, 19, Color.WHITE); h.setTypeface(Ui.condensed()); h.setPadding(0, Ui.dp(a, 16), 0, Ui.dp(a, 4)); box.addView(h); }
            }
            box.addView(row(e));
        }
    }

    View row(Entry e) {
        LinearLayout r = new LinearLayout(a); r.setOrientation(LinearLayout.HORIZONTAL); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        LinearLayout info = new LinearLayout(a); info.setOrientation(LinearLayout.VERTICAL);
        info.addView(a.text(e.key, 16, Color.WHITE));
        String sub = e.desc + (e.def.isEmpty() ? "" : (e.desc.isEmpty() ? "" : "  ") + "(default " + e.def + ")");
        if (!sub.isEmpty()) info.addView(a.text(sub, 13, GREY));
        r.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        if (e.choices != null && e.choices.length > 0) {
            Button b = Ui.flat(a, label(e.value), e.value.equalsIgnoreCase("true") ? Ui.RELISH : Ui.STEEL);
            b.setOnClickListener(v -> {
                if (e.choices.length == 2 && "true".equals(e.choices[0])) { e.value = e.value.equalsIgnoreCase("true") ? "false" : "true"; show(); }
                else Ui.pick(a, e.key, e.choices, w -> { e.value = e.choices[w]; show(); });
            });
            r.addView(b);
        } else {
            EditText f = Ui.field(a, "");
            f.setText(e.value);
            if (e.type.equals("Int32") || e.type.equals("Single") || e.type.equals("Double") || e.type.equals("Int64"))
                f.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
            f.addTextChangedListener(new Ui.Changed(t -> e.value = t.trim()));
            r.addView(f, new LinearLayout.LayoutParams(Ui.dp(a, 260), LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        return r;
    }
    static String label(String v) { return v.equalsIgnoreCase("true") ? "On" : v.equalsIgnoreCase("false") ? "Off" : v; }

    void save() {
        List<String> out = new ArrayList<>(lines);
        for (Entry e : entries) {
            String raw = out.get(e.line);
            int eq = raw.indexOf('=');
            String lead = raw.substring(0, eq).replaceAll("\\s+$", "");
            out.set(e.line, lead + " = " + e.value.replace("\n", " "));
        }
        try {
            Bridge.writeSettings(path, String.join("\n", out));
            a.say("Saved " + title(path) + ": the game uses it from the next time it starts.");
            Bridge.Status st = Bridge.status();
            if (st != null && st.running()) Ui.tell(a, "Saved", "The game is running: restart it to use the new settings.");
            open(path);
        } catch (Exception e) { Ui.tell(a, "Couldn't save", e.getMessage()); }
    }
}
