package com.h3mod.patcher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Mod lists (Mods > Browse, RETUBED, and the player's own repositories). Every entry has its file's size and SHA-256,
 *  and a download is kept only if it matches.
 *
 *  Condiment format (Condiment-Mods' index.json, built by its GitHub Action, and the player's own repositories):
 *    {"mods": [{"id", "name", "author", "version", "description", "game", "file", "path", "size", "sha256",
 *               "needs": [ids], "conflicts": [ids], "changes", "tags": [], "icon": "mods/<id>/icon.png", "home",
 *               "older_versions": [{"version", "path": "mods/<id>/versions/<version>/<file>", "size", "sha256", "game",
 *                             "needs", "conflicts", "changes", "date"}]}]}   (past releases, newest first)
 *    A needed or conflicting id is in the same list, or "<list>:<id>" for another (condiment:tubekit).
 *  RETUBED format (RETUBED-Mods' index.json): {"format": 1, "mods": [{"id", "kind", "name", "author", "description",
 *    "home", "license", "picture", "tags", "versions": [{"version", "url", "file", "size", "sha256", "dependencies"}]}]}.
 *    These are PC mods: on Quest they need the RETUBED Compat Layer, and TubeKit means Condiment's build of it. */
final class ModRepo {
    static final String BASE = "https://raw.githubusercontent.com/cyclone018/Condiment-Mods/main/";
    static final String PAGE = "https://github.com/cyclone018/Condiment-Mods";
    static final long MAX_SIZE = 300L * 1024 * 1024;
    static final Pattern PATH = Pattern.compile("^mods/[A-Za-z0-9][A-Za-z0-9._-]{0,63}/[A-Za-z0-9][A-Za-z0-9._ -]{0,127}$");
    static final Pattern VPATH = Pattern.compile("^mods/[A-Za-z0-9][A-Za-z0-9._-]{0,63}/versions/[A-Za-z0-9][A-Za-z0-9._+-]{0,63}/[A-Za-z0-9][A-Za-z0-9._ -]{0,127}$");
    static final Pattern FILE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._ -]{0,127}$");
    static final Pattern ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");
    static final Pattern HEX = Pattern.compile("^[0-9a-f]{64}$");
    static final String COMPAT = "condiment:retubed-compat", TUBEKIT = "condiment:tubekit";

    static final class Mod {
        Sources.Source source;
        String id, name, author, version, description, game = "", file, local, url, sha256;
        String changes = "", icon = "", picture = "", home = "", license = "";
        String blocked;                                // why it can't be installed here, or null
        boolean untested;                              // a PC mod (RETUBED-Mods), run on Quest through the compat layer
        Rating rating = Rating.NONE;                   // how it did when tried on Quest (quest-ratings.json)
        List<String> needs = new ArrayList<>(), conflicts = new ArrayList<>(), tags = new ArrayList<>();
        long size;
        String date = "";                              // when this version was released, if the list says
        List<Mod> versions = new ArrayList<>();        // its past releases, newest first (the version picker)
        Mod latest;                                    // for a past release: the current one; null for the current one
        String key() { return source.id + ":" + id; }
        boolean older() { return latest != null; }
        /** A past release of this mod, sharing everything but what differs per version. */
        Mod past(String version, String url, String sha256, long size) {
            Mod v = new Mod();
            v.source = source; v.id = id; v.name = name; v.author = author; v.description = description;
            v.file = file; v.local = local; v.icon = icon; v.picture = picture; v.home = home; v.license = license;
            v.tags = tags; v.untested = untested; v.blocked = blocked; v.rating = rating;
            v.version = version; v.url = url; v.sha256 = sha256; v.size = size; v.latest = this;
            return v;
        }
    }

    // ------------------------------------------------------------ Quest ratings
    /** Condiment's Quest test results, like a Steam Deck rating: quest-ratings.json in Condiment-Mods.
     *  {"format": 1, "mods": {"<list>:<id>": {"rating": "functional"|"borked", "version": "<tested version>",
     *   "game": "<game version>", "tested": "<date>", "why": "<what works or doesn't, and why>"}}}
     *  A mod with no entry, or a newer version than the one tested, is Not Tested. */
    static final String RATINGS = BASE + "quest-ratings.json";
    static final class Level { static final int FUNCTIONAL = 0, BORKED = 1, NOT_TESTED = 2; }
    static final class Rating {
        static final Rating NONE = new Rating(Level.NOT_TESTED, "", "", "", "");
        final int level; final String why, version, game, tested;
        Rating(int l, String why, String version, String game, String tested) { level = l; this.why = why; this.version = version; this.game = game; this.tested = tested; }
        String label() { return level == Level.FUNCTIONAL ? "Functional" : level == Level.BORKED ? "Borked" : "Not Tested"; }
    }
    static final java.util.Map<String, JSONObject> ratings = new java.util.HashMap<>();

    /** Downloads quest-ratings.json; the last good copy is kept on disk for when it can't be reached. */
    static void fetchRatings(Context c) {
        File cache = new File(c.getFilesDir(), "quest-ratings.json");
        String text = null;
        try (InputStream in = open(RATINGS)) { text = Updater.read(in, 1024 * 1024); }
        catch (Exception e) { android.util.Log.w("H3Patcher", "quest ratings: " + e); }
        if (text != null) try { new JSONObject(text); java.nio.file.Files.write(cache.toPath(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); } catch (Exception e) { text = null; }
        if (text == null && cache.isFile()) try { text = new String(java.nio.file.Files.readAllBytes(cache.toPath()), java.nio.charset.StandardCharsets.UTF_8); } catch (IOException ignored) { }
        synchronized (ratings) {
            ratings.clear();
            if (text == null) return;
            try {
                JSONObject root = new JSONObject(text);
                reportsUrl = https(root.optString("reports", "")).replaceAll("/+$", "");
                JSONObject mods = root.getJSONObject("mods");
                for (java.util.Iterator<String> k = mods.keys(); k.hasNext(); ) { String key = k.next(); JSONObject o = mods.optJSONObject(key); if (o != null) ratings.put(key, o); }
            } catch (org.json.JSONException ignored) { }
        }
    }

    /** The rating for this mod at this version. */
    static Rating rate(Mod m) {
        JSONObject o; synchronized (ratings) { o = ratings.get(m.key()); }
        if (o == null) return new Rating(Level.NOT_TESTED, m.untested ? "Nobody from Condiment has tried this PC mod on Quest yet. It runs through the RETUBED Compat Layer (alpha), so it may work, may only partly work, or may stop the game from starting."
                : m.source.reviewed ? "Not tried on Quest at this version yet." : "This list isn't Condiment's, so its mods aren't in Condiment's Quest tests.", "", "", "");
        String r = o.optString("rating"), v = o.optString("version"), why = o.optString("why").trim(), game = o.optString("game"), tested = o.optString("tested");
        int l = "functional".equalsIgnoreCase(r) ? Level.FUNCTIONAL : "borked".equalsIgnoreCase(r) ? Level.BORKED : Level.NOT_TESTED;
        if (!v.isEmpty() && !v.equals(m.version) && l != Level.NOT_TESTED)
            return new Rating(Level.NOT_TESTED, "Version " + v + " was tried on Quest and rated " + new Rating(l, "", "", "", "").label() + ": " + why
                    + "\n\nThis version (" + m.version + ") hasn't been tried yet, and may behave differently.", v, game, tested);
        return new Rating(l, why, v, game, tested);
    }

    // ------------------------------------------------------------ reports (Condiment Reports)
    /** "Report mod..." on a mod's page and "Report a problem..." in Tools send a report (a kind, a subject, a body and,
     *  if the player agrees, their redacted game logs) to reports/worker.js in Condiment-Standalone, where Condiment's
     *  review app picks it up; "My reports" shows each one's status and reply. The inbox's address is
     *  quest-ratings.json's "reports" field: none there, no reports. */
    static volatile String reportsUrl = "";

    /** This patcher's random install id: it ties the player's reports together for My reports. Nothing else about them is sent. */
    static String installId(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("patcher", 0);
        String install = p.getString("installId", "");
        if (!install.matches("[0-9a-f]{32}")) {
            byte[] b = new byte[16]; new java.security.SecureRandom().nextBytes(b);
            StringBuilder h = new StringBuilder(); for (byte x : b) h.append(String.format(Locale.ROOT, "%02x", x));
            install = h.toString(); p.edit().putString("installId", install).apply();
        }
        return install;
    }

    /** POSTs JSON to the inbox and returns its answer. Network: call it off the main thread. */
    static JSONObject inbox(String path, JSONObject body) throws IOException {
        if (!reportsUrl.startsWith("https://")) throw new IOException("reports aren't set up");
        HttpURLConnection h = (HttpURLConnection) new URL(reportsUrl + path).openConnection();
        try {
            h.setConnectTimeout(15000); h.setReadTimeout(60000); h.setDoOutput(true); h.setRequestMethod("POST");
            h.setRequestProperty("User-Agent", "CondimentPatcher"); h.setRequestProperty("Content-Type", "application/json");
            byte[] out = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            h.setFixedLengthStreamingMode(out.length);
            try (OutputStream o = h.getOutputStream()) { o.write(out); }
            int code = h.getResponseCode();
            if (code != 200) {
                String why = "HTTP " + code;
                try (InputStream e = h.getErrorStream()) { if (e != null) why = new JSONObject(Updater.read(e, 4096)).optString("error", why); } catch (Exception ignored) { }
                throw new IOException(why);
            }
            try (InputStream in = h.getInputStream()) { return new JSONObject(Updater.read(in, 1 << 20)); }
            catch (org.json.JSONException e) { throw new IOException("the inbox's answer isn't readable"); }
        } finally { h.disconnect(); }
    }

    /** Sends a report; m is null for a problem that isn't about one mod. Returns the report's id. */
    static String sendReport(Context c, Mod m, String kind, String subject, String text, byte[] logs, String game, String patcher) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("kind", kind).put("subject", clip(subject)).put("text", text.length() > 2000 ? text.substring(0, 2000) : text)
                .put("game", clip(game)).put("patcher", clip(patcher)).put("install", installId(c))
                .put("diagnosed", true);                 // the form's "I've narrowed it down" tick: Send needs it
            if (m != null) body.put("mod", m.key()).put("name", clip(m.name)).put("version", clip(m.version)).put("list", m.source.page == null ? "" : m.source.page);
            if (logs != null) body.put("logs", android.util.Base64.encodeToString(logs, android.util.Base64.NO_WRAP)).put("logs_consent", true);
        } catch (org.json.JSONException e) { throw new IOException(e.getMessage()); }
        String id = inbox("/v1/report", body).optString("id");
        // kept here too, so My reports can list it even when the inbox can't be reached
        try {
            JSONArray sent = sentReports(c);
            sent.put(new JSONObject().put("id", id).put("at", System.currentTimeMillis()).put("kind", kind).put("subject", clip(subject))
                    .put("name", m == null ? "" : clip(m.name)).put("version", m == null ? "" : clip(m.version)).put("status", "new"));
            saveSent(c, sent);
        } catch (org.json.JSONException ignored) { }
        return id;
    }

    /** This install's reports from the inbox (status, reply), newest first; also remembered here. */
    static JSONObject myReports(Context c) throws IOException {
        JSONObject r;
        try { r = inbox("/v1/mine", new JSONObject().put("install", installId(c))); }
        catch (org.json.JSONException e) { throw new IOException(e.getMessage()); }
        // what the inbox no longer has has expired: forget it here too (but keep the last hour's, in case it's catching up)
        JSONArray kept = new JSONArray(), rs = r.optJSONArray("reports");
        if (rs != null) for (int i = 0; i < rs.length(); i++) kept.put(rs.optJSONObject(i));
        JSONArray sent = sentReports(c);
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (int i = 0; i < kept.length(); i++) ids.add(kept.optJSONObject(i).optString("id"));
        for (int i = 0; i < sent.length(); i++) {
            JSONObject o = sent.optJSONObject(i);
            if (o != null && !ids.contains(o.optString("id")) && System.currentTimeMillis() - o.optLong("at") < 3600_000L) kept.put(o);
        }
        saveSent(c, kept);
        try { r.put("reports", kept); } catch (org.json.JSONException ignored) { }
        return r;
    }
    static JSONArray sentReports(Context c) {
        try { return new JSONArray(c.getSharedPreferences("patcher", 0).getString("sentReports", "[]")); } catch (org.json.JSONException e) { return new JSONArray(); }
    }
    static void saveSent(Context c, JSONArray a) { c.getSharedPreferences("patcher", 0).edit().putString("sentReports", a.toString()).apply(); }
    static String clip(String s) { s = s == null ? "" : s.replaceAll("[\\x00-\\x1f]", " ").trim(); return s.length() > 120 ? s.substring(0, 120) : s; }

    /** Downloads and checks a list's index.json. Entries that don't look right are left out. */
    static List<Mod> fetch(Sources.Source s) throws IOException {
        String text;
        try (InputStream in = open(s.index())) { text = Updater.read(in, 4 * 1024 * 1024); }
        try {
            JSONObject root = new JSONObject(text);
            JSONArray a = root.getJSONArray("mods");
            boolean retubed = a.length() > 0 && a.getJSONObject(0).has("versions") && !a.getJSONObject(0).has("path");
            List<Mod> mods = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                try {
                    Mod m = retubed ? retubedEntry(s, a.getJSONObject(i)) : condimentEntry(s, a.getJSONObject(i));
                    if (m != null) mods.add(m);
                } catch (Exception ignored) { }
            }
            return mods;
        } catch (org.json.JSONException e) { throw new IOException("index.json isn't readable: " + e.getMessage()); }
    }

    static List<String> strings(JSONArray a) {
        List<String> l = new ArrayList<>();
        if (a != null) for (int i = 0; i < a.length(); i++) { String x = a.optString(i, ""); if (!x.isEmpty() && x.length() < 200) l.add(x); }
        return l;
    }
    static String qualify(Sources.Source s, String id) { return id.contains(":") ? id : s.id + ":" + id; }
    static String https(String u) { return u != null && u.startsWith("https://") && u.length() < 600 ? u : ""; }

    static Mod condimentEntry(Sources.Source s, JSONObject j) {
        Mod m = new Mod();
        m.source = s;
        m.id = j.optString("id"); m.name = j.optString("name", m.id); m.author = j.optString("author");
        m.version = j.optString("version"); m.description = j.optString("description");
        m.game = j.optString("game", ""); m.file = j.optString("file"); m.local = m.file;
        String path = j.optString("path");
        m.sha256 = j.optString("sha256").toLowerCase(Locale.ROOT); m.size = j.optLong("size", -1);
        m.changes = j.optString("changes", ""); m.home = https(j.optString("home", ""));
        m.license = j.optString("license", "");
        for (String n : strings(j.optJSONArray("needs"))) m.needs.add(qualify(s, n));
        for (String n : strings(j.optJSONArray("conflicts"))) m.conflicts.add(qualify(s, n));
        m.tags = strings(j.optJSONArray("tags"));
        String icon = j.optString("icon", "");
        if (PATH.matcher(icon).matches() && !icon.contains("..")) m.icon = s.base + icon;
        m.url = s.base + path;
        m.date = j.optString("date", "");
        boolean ok = ID.matcher(m.id).matches() && PATH.matcher(path).matches() && !path.contains("..")
                && path.endsWith("/" + m.file) && UserMods.kind(m.file) != null
                && HEX.matcher(m.sha256).matches() && m.size > 0 && m.size <= MAX_SIZE;
        if (!ok) return null;
        JSONArray vs = j.optJSONArray("older_versions");
        if (vs != null) for (int i = 0; i < vs.length() && i < 100; i++) {
            JSONObject o = vs.optJSONObject(i);
            if (o == null) continue;
            String vp = o.optString("path");
            Mod v = m.past(o.optString("version"), s.base + vp, o.optString("sha256").toLowerCase(Locale.ROOT), o.optLong("size", -1));
            v.game = o.optString("game", ""); v.changes = o.optString("changes", ""); v.date = o.optString("date", "");
            for (String n : strings(o.optJSONArray("needs"))) v.needs.add(qualify(s, n));
            for (String n : strings(o.optJSONArray("conflicts"))) v.conflicts.add(qualify(s, n));
            if (!v.version.isEmpty() && !v.version.equals(m.version) && VPATH.matcher(vp).matches() && !vp.contains("..")
                    && vp.startsWith("mods/" + m.id + "/versions/") && vp.endsWith("/" + m.file)
                    && HEX.matcher(v.sha256).matches() && v.size > 0 && v.size <= MAX_SIZE) m.versions.add(v);
        }
        return m;
    }

    static Mod retubedEntry(Sources.Source s, JSONObject j) throws org.json.JSONException {
        if (!"bepinex".equals(j.optString("kind"))) return null;
        JSONArray vs = j.getJSONArray("versions");
        if (vs.length() == 0) return null;
        JSONObject v = vs.getJSONObject(0);
        Mod m = new Mod();
        m.source = s;
        m.id = j.optString("id"); m.name = j.optString("name", m.id); m.author = j.optString("author");
        m.description = j.optString("description"); m.home = https(j.optString("home")); m.license = j.optString("license");
        m.picture = https(j.optString("picture")); m.icon = m.picture; m.tags = strings(j.optJSONArray("tags"));
        m.version = v.optString("version"); m.url = https(v.optString("url")); m.file = v.optString("file");
        m.sha256 = v.optString("sha256").toLowerCase(Locale.ROOT); m.size = v.optLong("size", -1);
        m.untested = true;
        // RETUBED lists every release, newest first: the rest are its past versions
        for (int i = 1; i < vs.length() && i < 100; i++) {
            JSONObject o = vs.optJSONObject(i);
            if (o == null) continue;
            Mod p = m.past(o.optString("version"), https(o.optString("url")), o.optString("sha256").toLowerCase(Locale.ROOT), o.optLong("size", -1));
            p.file = o.optString("file");
            p.needs.add(COMPAT);
            JSONArray pd = o.optJSONArray("dependencies");
            if (pd != null) for (int k = 0; k < pd.length(); k++) {
                String d = pd.optJSONObject(k) == null ? "" : pd.optJSONObject(k).optString("id");
                if (!d.isEmpty()) p.needs.add("retubed.tubekit".equals(d) ? TUBEKIT : s.id + ":" + d);
            }
            if (!p.version.isEmpty() && !p.url.isEmpty() && HEX.matcher(p.sha256).matches() && p.size > 0 && p.size <= MAX_SIZE) m.versions.add(p);
        }
        if ("retubed.tubekit".equals(m.id)) return null;   // TubeKit comes from the Condiment list (its Quest build)
        if ("lionmanofgod.coop".equals(m.id)) m.blocked = "On Quest, install RETUBED Co-op (Quest port) from the Condiment list instead.";
        // RETUBED's zips carry their version (Author-Name-1.0.0.zip): the copy here doesn't, so a new version replaces it
        String stem = m.file.replaceAll("(?i)\\.zip$", "");
        if (stem.endsWith("-" + m.version)) stem = stem.substring(0, stem.length() - m.version.length() - 1);
        m.local = m.file.toLowerCase(Locale.ROOT).endsWith(".zip") ? stem + ".zip" : m.file;
        for (Mod p : m.versions) { p.local = m.local; p.blocked = m.blocked; }
        m.needs.add(COMPAT);
        JSONArray deps = v.optJSONArray("dependencies");
        if (deps != null) for (int i = 0; i < deps.length(); i++) {
            String d = deps.getJSONObject(i).optString("id");
            if (d.isEmpty()) continue;
            m.needs.add("retubed.tubekit".equals(d) ? TUBEKIT : s.id + ":" + d);
        }
        boolean ok = ID.matcher(m.id).matches() && !m.url.isEmpty() && FILE.matcher(m.local).matches()
                && UserMods.kind(m.local) != null && HEX.matcher(m.sha256).matches() && m.size > 0 && m.size <= MAX_SIZE;
        return ok ? m : null;
    }

    /** Downloads a mod into the mod folder, the same place "Add mods..." puts files, and records where it came from.
     *  An older copy of the same mod saved under another name is removed. Returns a line for the log; ok[0] says
     *  whether it worked. */
    static String install(Context c, Mod m, UserMods.Log progress, boolean[] ok) {
        Record before = null; String beforeFile = null;
        for (java.util.Map.Entry<String, Record> e : records(c).entrySet())
            if (e.getValue().matches(m)) { before = e.getValue(); beforeFile = e.getKey(); }
        progress.line("Downloading " + m.name + " " + m.version + " (" + kb(m.size) + ")...");
        String line;
        try (InputStream in = open(m.url)) { line = UserMods.save(c, m.local, in, m.size, m.sha256); }
        catch (IOException e) { line = "Couldn't download " + m.name + ": " + e.getMessage(); }
        File f = new File(UserMods.dir(c), m.local);
        ok[0] = f.isFile() && m.sha256.equals(sha256(f));
        if (ok[0]) {
            if (beforeFile != null && !beforeFile.equalsIgnoreCase(m.local)) new File(UserMods.dir(c), beforeFile).delete();
            Record r = new Record();
            r.id = m.id; r.source = m.source.id; r.version = m.version; r.sha256 = m.sha256; r.name = m.name;
            r.from = before != null && !before.version.equals(m.version) ? before.version : before != null ? before.from : "";
            r.pending = true;
            r.pinned = m.older();       // a past version picked by hand stays until another is picked
            put(c, m.local, r);
        }
        return line;
    }

    /** "installed", "held" (a past version the player picked is in the mod folder), "update" (another version of it is
     *  there) or null (not there). */
    static String state(Context c, Mod m) {
        File f = new File(UserMods.dir(c), m.local);
        if (f.isFile() && f.length() == m.size && m.sha256.equals(sha256(f))) return "installed";
        Record held = records(c).get(m.local);
        if (f.isFile() && held != null && held.matches(m) && held.pinned) return "held";
        if (f.isFile()) return "update";
        for (Record r : records(c).values()) if (r.matches(m)) return "update";
        return null;
    }
    /** The version a mod is held at by the player's own pick (a past one), or null when it follows the list. */
    static String pinned(Context c, Mod m) {
        for (Record r : records(c).values()) if (r.matches(m) && r.pinned) return r.version;
        return null;
    }
    /** The version of a mod that's installed from a list, or null. */
    static String installedVersion(Context c, Mod m) {
        for (Record r : records(c).values()) if (r.matches(m)) return r.version;
        return null;
    }
    /** The local file of an installed mod from a list, or null. */
    static String installedFile(Context c, String key) {
        for (java.util.Map.Entry<String, Record> e : records(c).entrySet()) if (e.getValue().key().equals(key)) return e.getKey();
        return null;
    }

    // ------------------------------------------------ installed versions (files/repo_mods.json)
    /** A mod file that came from a list: which list, mod and version, and whether it's waiting for the next game update. */
    static final class Record {
        String id, source = Sources.CONDIMENT, version, sha256, name = "", from = ""; boolean pending, pinned;
        String key() { return source + ":" + id; }
        boolean matches(Mod m) { return id.equals(m.id) && source.equals(m.source.id); }
    }

    static File recordsFile(Context c) { return new File(c.getFilesDir(), "repo_mods.json"); }

    /** file name -> record, for mod files still in the mod folder. */
    static synchronized java.util.Map<String, Record> records(Context c) {
        java.util.Map<String, Record> m = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        File f = recordsFile(c);
        if (!f.isFile()) return m;
        try (InputStream in = new FileInputStream(f)) {
            JSONObject j = new JSONObject(Updater.read(in, 1 << 20));
            for (java.util.Iterator<String> it = j.keys(); it.hasNext(); ) {
                String file = it.next(); JSONObject o = j.getJSONObject(file);
                if (!new File(UserMods.dir(c), file).isFile()) continue;
                Record r = new Record();
                r.id = o.optString("id"); r.source = o.optString("source", Sources.CONDIMENT); r.version = o.optString("version");
                r.sha256 = o.optString("sha256"); r.name = o.optString("name"); r.from = o.optString("from"); r.pending = o.optBoolean("pending");
                r.pinned = o.optBoolean("pinned");
                m.put(file, r);
            }
        } catch (Exception ignored) { }
        return m;
    }
    static synchronized void write(Context c, java.util.Map<String, Record> m) {
        try {
            JSONObject j = new JSONObject();
            for (java.util.Map.Entry<String, Record> e : m.entrySet()) {
                Record r = e.getValue();
                j.put(e.getKey(), new JSONObject().put("id", r.id).put("source", r.source).put("version", r.version).put("sha256", r.sha256)
                        .put("name", r.name).put("from", r.from).put("pending", r.pending).put("pinned", r.pinned));
            }
            File tmp = new File(recordsFile(c) + ".part");
            try (OutputStream o = new FileOutputStream(tmp)) { o.write(j.toString(1).getBytes("UTF-8")); }
            tmp.renameTo(recordsFile(c));
        } catch (Exception ignored) { }
    }
    static synchronized void put(Context c, String file, Record r) { java.util.Map<String, Record> m = records(c); m.put(file, r); write(c, m); }
    /** After the game was updated with the mod folder: nothing is waiting any more. */
    static synchronized void markApplied(Context c) {
        java.util.Map<String, Record> m = records(c);
        for (Record r : m.values()) { r.pending = false; r.from = ""; }
        write(c, m);
    }
    static int pending(Context c) { int n = 0; for (Record r : records(c).values()) if (r.pending) n++; return n; }

    /** Should this listed mod replace what's installed on its own? Only mods that came from that list, when it has a
     *  different file for them, and not when it was made for a different game version than the one installed. */
    static boolean autoUpdate(Context c, Mod m, Record r, String gameVersion) {
        if (r == null || !r.matches(m) || r.pinned || r.sha256.equals(m.sha256) || m.blocked != null) return false;
        if (!m.game.isEmpty() && !gameVersion.isEmpty() && !m.game.equals(gameVersion)) return false;
        return true;
    }

    static String sha256(File f) {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest h = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (int r; (r = in.read(b)) > 0; ) h.update(b, 0, r);
            return hex(h.digest());
        } catch (Exception e) { return ""; }
    }
    static String hex(byte[] d) { StringBuilder s = new StringBuilder(); for (byte x : d) s.append(String.format("%02x", x)); return s.toString(); }
    static String kb(long n) { return n >= 1024 * 1024 ? String.format(Locale.ROOT, "%.1f MB", n / 1048576.0) : Math.max(1, n / 1024) + " KB"; }

    /** An https GET that follows redirects (GitHub release downloads redirect), only ever to https. */
    static InputStream open(String url) throws IOException {
        for (int hop = 0; hop < 6; hop++) {
            if (!url.startsWith("https://")) throw new IOException("not an https address");
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000); h.setReadTimeout(30000);
            h.setRequestProperty("User-Agent", "CondimentPatcher");
            h.setRequestProperty("Cache-Control", "no-cache");
            int code = h.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String next = h.getHeaderField("Location"); h.disconnect();
                if (next == null) throw new IOException("HTTP " + code + " without a Location");
                url = new URL(new URL(url), next).toString();
                continue;
            }
            if (code != 200) { h.disconnect(); throw new IOException("HTTP " + code); }
            return h.getInputStream();
        }
        throw new IOException("too many redirects");
    }
}
