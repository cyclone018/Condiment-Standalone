package com.h3mod.patcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Where mod lists come from: Condiment-Mods (reviewed, built in), RETUBED-Mods (PC mods, built in, untested on
 *  Quest) and the repositories the player adds (files/sources.json). Each is a folder on the web with an index.json
 *  in Condiment-Mods' format or RETUBED-Mods' format. */
final class Sources {
    static final String CONDIMENT = "condiment", RETUBED = "retubed";

    static final class Source {
        String id, name, page, base;
        boolean builtIn, reviewed;     // reviewed: Condiment's own list, the only one checked before mods are listed
        boolean noWarn;                // the player said not to warn again for this repository
        String index() { return base + "index.json"; }
    }

    static Source condiment() {
        Source s = new Source();
        s.id = CONDIMENT; s.name = "Condiment-Mods"; s.page = ModRepo.PAGE; s.base = ModRepo.BASE; s.builtIn = true; s.reviewed = true;
        return s;
    }
    static Source retubed() {
        Source s = new Source();
        s.id = RETUBED; s.name = "RETUBED-Mods"; s.page = "https://github.com/TimBuckrue/RETUBED-Mods";
        s.base = "https://raw.githubusercontent.com/TimBuckrue/RETUBED-Mods/main/"; s.builtIn = true;
        return s;
    }

    static File file(Context c) { return new File(c.getFilesDir(), "sources.json"); }

    /** the player's own repositories */
    static synchronized List<Source> custom(Context c) {
        List<Source> l = new ArrayList<>();
        File f = file(c);
        if (!f.isFile()) return l;
        try (InputStream in = new FileInputStream(f)) {
            JSONArray a = new JSONArray(Updater.read(in, 1 << 20));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Source s = new Source();
                s.id = o.optString("id"); s.name = o.optString("name"); s.page = o.optString("page"); s.base = o.optString("base");
                s.noWarn = o.optBoolean("noWarn");
                if (s.id.startsWith("repo") && s.base.startsWith("https://")) l.add(s);
            }
        } catch (Exception ignored) { }
        return l;
    }
    static synchronized void save(Context c, List<Source> l) {
        try {
            JSONArray a = new JSONArray();
            for (Source s : l) a.put(new JSONObject().put("id", s.id).put("name", s.name).put("page", s.page).put("base", s.base).put("noWarn", s.noWarn));
            File tmp = new File(file(c) + ".part");
            try (OutputStream o = new FileOutputStream(tmp)) { o.write(a.toString(1).getBytes("UTF-8")); }
            tmp.renameTo(file(c));
        } catch (Exception ignored) { }
    }

    static List<Source> all(Context c) {
        List<Source> l = new ArrayList<>();
        l.add(condiment()); l.add(retubed()); l.addAll(custom(c));
        return l;
    }
    static Source byId(Context c, String id) {
        for (Source s : all(c)) if (s.id.equals(id)) return s;
        return null;
    }

    static final Pattern GITHUB = Pattern.compile("^https://github\\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?(?:/tree/([A-Za-z0-9_./-]+?))?/?$");

    /** What the player typed: a GitHub repository (github.com/owner/repo, optionally /tree/branch), or the https
     *  address of an index.json or of the folder holding it. Null when it isn't one of those. */
    static Source parse(String input) {
        String u = input == null ? "" : input.trim();
        if (u.startsWith("github.com/")) u = "https://" + u;
        if (!u.startsWith("https://") || u.contains(" ") || u.length() > 400) return null;
        Source s = new Source();
        Matcher m = GITHUB.matcher(u);
        if (m.matches()) {
            String branch = m.group(3) != null ? m.group(3) : "main";
            s.page = "https://github.com/" + m.group(1) + "/" + m.group(2);
            s.base = "https://raw.githubusercontent.com/" + m.group(1) + "/" + m.group(2) + "/" + branch + "/";
            s.name = m.group(1) + "/" + m.group(2);
        } else {
            String base = u.endsWith("/index.json") ? u.substring(0, u.length() - "index.json".length()) : u.endsWith("/") ? u : u + "/";
            s.page = base; s.base = base;
            s.name = base.replaceFirst("^https://", "").replaceAll("/$", "");
        }
        s.id = "repo" + Integer.toHexString(s.base.toLowerCase(Locale.ROOT).hashCode());
        return s;
    }

    /** Adds (or keeps) a repository; false when it's already there or is one of the built-in lists. */
    static synchronized boolean add(Context c, Source s) {
        for (Source x : all(c)) if (x.base.equalsIgnoreCase(s.base)) return false;
        List<Source> l = custom(c); l.add(s); save(c, l);
        return true;
    }
    static synchronized void remove(Context c, String id) {
        List<Source> l = custom(c);
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id.equals(id)) l.remove(i);
        save(c, l);
    }
    static synchronized void setNoWarn(Context c, String id) {
        List<Source> l = custom(c);
        for (Source s : l) if (s.id.equals(id)) s.noWarn = true;
        save(c, l);
    }
}
