package com.h3mod.patcher;

import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** Reports: the form ("Report mod..." on a mod's page, "Report a problem..." in Tools) and My reports, the player's
 *  sent reports with their status and Condiment's reply. The inbox is reports/worker.js (ModRepo.inbox). */
final class ReportsUi {
    static final int GREY = ModsUi.GREY, BODY = ModsUi.BODY, AMBER = ModsUi.AMBER, RED = ModsUi.RED;
    static final int MIN_SUBJECT = 3, MAX_SUBJECT = 120, MIN_BODY = 10, MAX_BODY = 2000;

    final MainActivity a;
    final ScrollView view;
    final LinearLayout box;
    View returnTo;                   // the page Back goes to
    boolean listing;                 // My reports (else the form)
    boolean formFromList;            // the form was opened from My reports: Back returns there
    // the form
    ModRepo.Mod mod;                 // the mod being reported, or null for a problem report
    String kind; String subject = "", body = ""; boolean logs = true, sending;
    boolean diagnosed, consent;      // the ticks before Send: "I've narrowed it down", "I agree to send my logs"
    // My reports
    JSONObject mine; String mineError; boolean loading;

    ReportsUi(MainActivity a) {
        this.a = a;
        box = new LinearLayout(a); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(a, 28), Ui.dp(a, 18), Ui.dp(a, 28), Ui.dp(a, 18));
        view = new ScrollView(a); view.addView(box);
    }

    /** The report form, for a mod or (m == null) a problem; Back returns to from. */
    void form(ModRepo.Mod m, View from) {
        if (sending) { a.showPage(a.reportsPage); return; }
        mod = m; kind = m == null ? "problem" : null; subject = ""; body = ""; logs = true; diagnosed = false; consent = false;
        listing = false; formFromList = from == null; if (from != null) returnTo = from;
        a.showPage(a.reportsPage); view.scrollTo(0, 0);
    }
    /** My reports; Back returns to from. */
    void list(View from) {
        listing = true; returnTo = from; mine = null; mineError = null;
        a.showPage(a.reportsPage); view.scrollTo(0, 0);
        load();
    }
    /** Back: from the form to where it came from; false when Back should leave this page. */
    boolean back() {
        if (sending) return true;
        if (!listing && formFromList) { listing = true; show(); return true; }
        return false;
    }

    void show() {
        box.removeAllViews();
        if (ModRepo.reportsUrl.isEmpty() && !loading) {
            loading = true;                                   // the address comes with the ratings; fetch them if no one has yet
            new Thread(() -> { ModRepo.fetchRatings(a); loading = false; a.ui.post(this::show); }, "report-setup").start();
        }
        Button back = Ui.flat(a, "\u2190  Back", Ui.STEEL); Ui.enable(back, !sending);
        back.setOnClickListener(v -> { if (!back()) a.showPage(returnTo != null ? returnTo : a.home); });
        LinearLayout bar = new LinearLayout(a); bar.addView(back); box.addView(bar);
        if (ModRepo.reportsUrl.isEmpty()) {
            text(loading ? "Connecting..." : "Reports aren't available right now: Condiment's mod list doesn't name a report inbox. Try again later.", GREY);
            return;
        }
        if (listing) listPage(); else formPage();
    }

    // ------------------------------------------------------------ the form
    void formPage() {
        title(mod == null ? "Report a problem" : "Report " + mod.name + " " + mod.version);
        text(mod == null
                ? "For a problem with the patcher, the loader, or the game with mods. If it's about one mod, use Report mod... on that mod's page instead."
                : "Goes to the people who run Condiment's mod lists, who read every report. It's how a rating gets changed or a mod gets taken off a list.", GREY);
        Button my = Ui.flat(a, "My reports", Ui.TEAL); my.setOnClickListener(v -> { listing = true; formFromList = false; show(); load(); });
        LinearLayout top = new LinearLayout(a); addButton(top, my); box.addView(top);

        Button send = Ui.flat(a, sending ? "Sending..." : "Send report", Ui.RELISH);
        TextView hint = a.text("", 14, GREY);
        Runnable ready = () -> {
            String why = kind == null ? "Pick what's wrong first." : subject.trim().length() < MIN_SUBJECT ? "Give it a subject."
                    : body.trim().length() < MIN_BODY ? "Say a little more in the description."
                    : !diagnosed ? "Tick that you've narrowed it down first."
                    : logs && !consent ? "Tick that you agree to send your logs, or don't attach them." : "";
            Ui.enable(send, !sending && why.isEmpty());
            hint.setText(why);
        };

        if (mod != null) {
            heading("What's wrong?");
            String[][] kinds = {{"broken", "Broken mod", "It doesn't work, or it stops the game from starting or crashes it."},
                                {"malicious", "Malicious mod", "It does something harmful or sneaky: takes data, changes things it shouldn't, hides what it does."},
                                {"other", "Other issue", "Anything else: wrong description, wrong rating, a missing file, a license problem."}};
            for (String[] k : kinds) {
                boolean on = k[0].equals(kind);
                LinearLayout c = new LinearLayout(a); c.setOrientation(LinearLayout.VERTICAL);
                c.setBackground(Ui.plate(a, on ? Ui.BLUE : Color.rgb(24, 34, 50), 6));
                c.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
                TextView h = a.text((on ? "\u25C9  " : "\u25CB  ") + k[1], 18, Color.WHITE); h.setTypeface(Typeface.DEFAULT_BOLD); c.addView(h);
                c.addView(a.text(k[2], 14, on ? Color.WHITE : GREY));
                c.setOnClickListener(v -> { if (!sending) { kind = k[0]; show(); } });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.bottomMargin = Ui.dp(a, 8);
                box.addView(c, lp);
            }
            if ("malicious".equals(kind)) text("If you think it's harmful, turn it off or remove it now (on the mod's page), then send this.", AMBER);
        }

        heading("Subject");
        EditText subj = Ui.field(a, mod == null ? "e.g. The game won't start after patching" : "e.g. Freezes on the loading screen");
        subj.setSingleLine(true); subj.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(MAX_SUBJECT)});
        subj.setText(subject); subj.setEnabled(!sending);
        subj.addTextChangedListener(new Typed(t -> { subject = t; ready.run(); }));
        box.addView(subj, wide());

        heading("Description");
        text("What you did, what you expected, what happened instead. Up to " + MAX_BODY + " characters.", GREY);
        EditText f = Ui.field(a, "e.g. After installing it the game freezes on the loading screen every time.");
        f.setSingleLine(false); f.setMinLines(5); f.setMaxLines(12); f.setGravity(Gravity.TOP | Gravity.START);
        f.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(MAX_BODY)});
        f.setText(body); f.setEnabled(!sending);
        f.addTextChangedListener(new Typed(t -> { body = t; ready.run(); }));
        box.addView(f, wide());

        CheckBox lg = new CheckBox(a);
        lg.setText("Attach my game logs"); lg.setTextColor(Color.WHITE); lg.setTextSize(16);
        lg.setChecked(logs); lg.setEnabled(!sending);
        lg.setOnCheckedChangeListener((v, on) -> { logs = on; show(); });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); cp.topMargin = Ui.dp(a, 12);
        box.addView(lg, cp);
        text("The loader and BepInEx logs from your last two game starts, your installed mod list, and your game and patcher versions. "
                + "Network addresses and account IDs are taken out first. They help find out what went wrong.", GREY);

        heading("Before you send");
        CheckBox dg = tick(mod == null ? "I've gone through a proper diagnosis and narrowed it down to this issue."
                                       : "I've gone through a proper diagnosis and narrowed it down to this mod.", diagnosed);
        dg.setOnCheckedChangeListener((v, on) -> { diagnosed = on; ready.run(); });
        TextView how = a.text(mod == null
                ? "Diagnosis in a nutshell:\n"
                  + "1. Restart the game and the headset, and make sure the patcher is up to date.\n"
                  + "2. Start without mods (Tools > Start without mods). If the problem goes away, it's a mod: use Find the mod "
                  + "that breaks the game in Tools, then Report mod... on that mod's page.\n"
                  + "3. If it happens without mods too, note exactly when it happens and what you see, and put that in the description."
                : "Diagnosis in a nutshell:\n"
                  + "1. Start without mods (Tools > Start without mods). If the problem is still there, it isn't a mod: use "
                  + "Report a problem in Tools instead.\n"
                  + "2. Turn your mods back on and use Find the mod that breaks the game in Tools, or turn mods off a few at a "
                  + "time, until the problem comes and goes with this one.\n"
                  + "3. Check this mod is up to date and that what it needs is installed (Needs, on its page).\n"
                  + "4. Try once more with only this mod (and what it needs) turned on. If it still happens, it's this mod.", 14, GREY);
        how.setLineSpacing(0, 1.15f); how.setPadding(Ui.dp(a, 32), 0, 0, Ui.dp(a, 4));
        box.addView(how);
        Button tools = Ui.flat(a, "Open Tools", Ui.STEEL); Ui.enable(tools, !sending);
        tools.setOnClickListener(v -> a.showPage(a.toolsPage));
        LinearLayout tr = new LinearLayout(a); tr.setPadding(Ui.dp(a, 32), 0, 0, Ui.dp(a, 8)); addButton(tr, tools); box.addView(tr);
        if (logs) {
            CheckBox cs = tick("I agree to send my logs to Condiment's maintainers. Even with network addresses and account IDs taken out, "
                    + "they may still contain details about my headset or personal information, such as my player name.", consent);
            cs.setOnCheckedChangeListener((v, on) -> { consent = on; ready.run(); });
        }

        ready.run();
        send.setOnClickListener(v -> send());
        LinearLayout row = new LinearLayout(a); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 12));
        addButton(row, send); row.addView(hint);
        box.addView(row);
    }

    void send() {
        if (sending || kind == null) return;
        sending = true; show();
        ModRepo.Mod m = mod;
        String k = kind, subj = subject.trim(), text = body.trim(), game = a.installedGameVersion(), patcher = a.versionName();
        boolean withLogs = logs;
        new Thread(() -> {
            String err = null;
            try {
                byte[] zip = null;
                if (withLogs) {
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    String about = a.tools.about() + "\nReport: " + (m == null ? "a problem" : m.key() + " " + m.version) + "\n";
                    Bridge.writeLogZip(b, about, 2_000_000);
                    zip = b.toByteArray();
                    if (zip.length > 3_800_000) { b.reset(); Bridge.writeLogZip(b, about, 500_000); zip = b.toByteArray(); }
                }
                ModRepo.sendReport(a, m, k, subj, text, zip, game, patcher);   // only reachable with both ticks (ready)
            } catch (Exception e) { err = e.getMessage(); android.util.Log.w("H3Patcher", "report: " + e); }
            String fail = err;
            a.ui.post(() -> {
                sending = false;
                if (fail != null) { Ui.tell(a, "Couldn't send the report", fail + "\n\nWhat you wrote is still here: try again in a bit."); show(); return; }
                Ui.tell(a, "Report sent", "Thanks. You can follow it in My reports.");
                listing = true; formFromList = false; mine = null; show(); load();
            });
        }, "report-send").start();
    }

    // ------------------------------------------------------------ My reports
    void load() {
        if (loading) return;
        loading = true; mineError = null; show();
        new Thread(() -> {
            JSONObject r = null; String err = null;
            try { if (ModRepo.reportsUrl.isEmpty()) ModRepo.fetchRatings(a); r = ModRepo.myReports(a); }
            catch (Exception e) { err = e.getMessage(); }
            JSONObject got = r; String fail = err;
            a.ui.post(() -> { loading = false; mine = got; mineError = fail; if (listing) show(); });
        }, "my-reports").start();
    }

    void listPage() {
        title("My reports");
        LinearLayout top = new LinearLayout(a);
        Button refresh = Ui.flat(a, loading ? "Checking..." : "Refresh", Ui.STEEL); Ui.enable(refresh, !loading); refresh.setOnClickListener(v -> load());
        Button problem = Ui.flat(a, "Report a problem...", Ui.TEAL); problem.setOnClickListener(v -> form(null, null));
        addButton(top, refresh); addButton(top, problem);
        box.addView(top);
        int keepClosed = mine != null ? mine.optInt("keep_closed_days", 30) : 30, keep = mine != null ? mine.optInt("keep_days", 180) : 180;
        text("The reports sent from this headset, and what's happened to them. Each one is removed " + keepClosed
                + " days after it's resolved or closed, and " + keep + " days after you sent it at the latest.", GREY);

        JSONArray rs;
        if (mine != null) rs = mine.optJSONArray("reports");
        else {
            rs = ModRepo.sentReports(a);
            if (mineError != null) text("Couldn't reach the report inbox (" + mineError + "). Showing what this headset remembers; statuses may be out of date.", AMBER);
            else if (loading) text("Checking for updates...", GREY);
        }
        if (rs == null || rs.length() == 0) { text(loading ? "" : "No reports yet.", GREY); return; }
        java.util.List<JSONObject> l = new java.util.ArrayList<>();
        for (int i = 0; i < rs.length(); i++) if (rs.optJSONObject(i) != null) l.add(rs.optJSONObject(i));
        java.util.Collections.sort(l, (x, y) -> Long.compare(y.optLong("at"), x.optLong("at")));
        for (JSONObject r : l) box.addView(card(r, keep, keepClosed));
    }

    View card(JSONObject r, int keep, int keepClosed) {
        LinearLayout c = new LinearLayout(a); c.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(Color.rgb(24, 34, 50)); g.setCornerRadius(Ui.dp(a, 6)); g.setStroke(Ui.dp(a, 1), Color.rgb(44, 58, 80));
        c.setBackground(g);
        c.setPadding(Ui.dp(a, 14), Ui.dp(a, 10), Ui.dp(a, 14), Ui.dp(a, 12));
        String status = r.optString("status", "new");
        LinearLayout head = new LinearLayout(a); head.setGravity(Gravity.CENTER_VERTICAL);
        TextView s = a.text(r.optString("subject", "(no subject)"), 18, Color.WHITE); s.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(s, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        head.addView(badge(status));
        c.addView(head);
        String what = "problem".equals(r.optString("kind")) ? "Problem report"
                : kindName(r.optString("kind")) + ": " + r.optString("name") + (r.optString("version").isEmpty() ? "" : " " + r.optString("version"));
        c.addView(a.text(what + "  \u00B7  sent " + date(r.optLong("at")), 14, GREY));
        String reply = r.optString("reply", "").trim();
        if (!reply.isEmpty()) {
            TextView rh = a.text("Reply from Condiment", 14, Color.WHITE); rh.setTypeface(Ui.condensed()); rh.setPadding(0, Ui.dp(a, 8), 0, 0); c.addView(rh);
            TextView rb = a.text(reply, 15, BODY); rb.setLineSpacing(0, 1.12f); c.addView(rb);
        }
        long closed = r.optLong("closed", 0), at = r.optLong("at");
        String gone = closed > 0 ? "Removed from this list on " + date(closed + keepClosed * 86400_000L) + "."
                : "Removed on " + date(at + keep * 86400_000L) + " if it isn't resolved sooner.";
        TextView gt = a.text(gone, 13, GREY); gt.setPadding(0, Ui.dp(a, 6), 0, 0); c.addView(gt);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.bottomMargin = Ui.dp(a, 10);
        c.setLayoutParams(lp);
        return c;
    }

    static String kindName(String k) { return "broken".equals(k) ? "Broken mod" : "malicious".equals(k) ? "Malicious mod" : "other".equals(k) ? "Other issue" : "Problem"; }
    TextView badge(String status) {
        String label; int color;
        switch (status) {
            case "looking": label = "BEING LOOKED AT"; color = Ui.MUSTARD; break;
            case "resolved": label = "\u2713  RESOLVED"; color = ModsUi.GREEN; break;
            case "dismissed": label = "CLOSED"; color = ModsUi.UNTESTED; break;
            default: label = "RECEIVED"; color = Ui.BLUE;
        }
        TextView t = a.text(label, 12, Color.WHITE); t.setTypeface(Ui.condensed(), Typeface.BOLD);
        t.setPadding(Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2));
        t.setBackground(Ui.plate(a, color, 4));
        return t;
    }
    static String date(long ms) { return new java.text.SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(new java.util.Date(ms)); }

    // ------------------------------------------------------------ bits
    CheckBox tick(String label, boolean on) {
        CheckBox c = new CheckBox(a);
        c.setText(label); c.setTextColor(Color.WHITE); c.setTextSize(15); c.setChecked(on); c.setEnabled(!sending);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.topMargin = Ui.dp(a, 4);
        box.addView(c, lp);
        return c;
    }
    void title(String s) { TextView t = a.text(s, 26, Color.WHITE); t.setTypeface(Ui.heavy()); t.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 4)); box.addView(t); }
    void heading(String s) { TextView t = a.text(s, 18, Color.WHITE); t.setTypeface(Ui.condensed()); t.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 4)); box.addView(t); }
    void text(String s, int color) { if (s.isEmpty()) return; TextView t = a.text(s, 15, color); t.setLineSpacing(0, 1.12f); t.setPadding(0, 0, 0, Ui.dp(a, 6)); box.addView(t); }
    static LinearLayout.LayoutParams wide() { return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); }
    void addButton(LinearLayout row, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT); lp.rightMargin = Ui.dp(a, 10);
        row.addView(b, lp);
    }

    /** Calls back with the text after every change (a named class: D8 chokes on an anonymous TextWatcher here). */
    static final class Typed implements android.text.TextWatcher {
        interface Then { void got(String text); }
        final Then then;
        Typed(Then then) { this.then = then; }
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
        @Override public void afterTextChanged(android.text.Editable s) { then.got(s.toString()); }
    }
}
