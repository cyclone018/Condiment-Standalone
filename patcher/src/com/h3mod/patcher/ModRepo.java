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

/** The mod list in the public Condiment-Mods repo (Mods > Browse). Its index.json is built by that repo's
 *  GitHub Action: every entry has the file's path, size and SHA-256, and a download is kept only if it matches. */
final class ModRepo {
    static final String BASE = "https://raw.githubusercontent.com/cyclone018/Condiment-Mods/main/";
    static final String PAGE = "https://github.com/cyclone018/Condiment-Mods";
    static final long MAX_SIZE = 100L * 1024 * 1024;
    static final Pattern PATH = Pattern.compile("^mods/[A-Za-z0-9][A-Za-z0-9._-]{0,63}/[A-Za-z0-9][A-Za-z0-9._ -]{0,127}$");
    static final Pattern HEX = Pattern.compile("^[0-9a-f]{64}$");

    static final class Mod {
        String id, name, author, version, description, game, file, path, sha256;
        long size;
    }

    /** Downloads and checks index.json. Entries that don't look right are left out. */
    static List<Mod> fetch() throws IOException {
        String text;
        try (InputStream in = open(BASE + "index.json")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 14];
            for (int r, total = 0; (r = in.read(b)) > 0; ) {
                if ((total += r) > 4 * 1024 * 1024) throw new IOException("index.json is too big");
                o.write(b, 0, r);
            }
            text = o.toString("UTF-8");
        }
        List<Mod> mods = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(text).getJSONArray("mods");
            for (int i = 0; i < a.length(); i++) {
                JSONObject j = a.getJSONObject(i);
                Mod m = new Mod();
                m.id = j.optString("id"); m.name = j.optString("name", m.id); m.author = j.optString("author");
                m.version = j.optString("version"); m.description = j.optString("description");
                m.game = j.optString("game", ""); m.file = j.optString("file"); m.path = j.optString("path");
                m.sha256 = j.optString("sha256").toLowerCase(Locale.ROOT); m.size = j.optLong("size", -1);
                boolean ok = PATH.matcher(m.path).matches() && !m.path.contains("..")
                        && m.path.endsWith("/" + m.file) && UserMods.kind(m.file) != null
                        && HEX.matcher(m.sha256).matches() && m.size > 0 && m.size <= MAX_SIZE;
                if (ok) mods.add(m);
            }
        } catch (org.json.JSONException e) { throw new IOException("index.json isn't readable: " + e.getMessage()); }
        return mods;
    }

    /** Downloads a mod into the mod folder, the same place "Add mods..." puts files, and records its version.
     *  Returns a line for the log; ok[0] says whether it worked. */
    static String install(Context c, Mod m, UserMods.Log progress, boolean[] ok) {
        Record before = records(c).get(m.file);
        progress.line("Downloading " + m.name + " " + m.version + " (" + kb(m.size) + ")...");
        String line;
        try (InputStream in = open(BASE + m.path)) { line = UserMods.save(c, m.file, in, m.size, m.sha256); }
        catch (IOException e) { line = "Couldn't download " + m.name + ": " + e.getMessage(); }
        ok[0] = new File(UserMods.dir(c), m.file).isFile() && m.sha256.equals(sha256(new File(UserMods.dir(c), m.file)));
        if (ok[0]) {
            Record r = new Record();
            r.id = m.id; r.version = m.version; r.sha256 = m.sha256;
            r.from = before != null && !before.version.equals(m.version) ? before.version : before != null ? before.from : "";
            r.pending = true;
            put(c, m.file, r);
        }
        return line;
    }

    /** "installed", "update" (a different file of that name is in the mod folder) or null (not there). */
    static String state(Context c, Mod m) {
        File f = new File(UserMods.dir(c), m.file);
        if (!f.isFile()) return null;
        return f.length() == m.size && m.sha256.equals(sha256(f)) ? "installed" : "update";
    }

    // ------------------------------------------------ installed versions (files/repo_mods.json)
    /** A mod file that came from the list: which mod and version, and whether it's waiting for the next game update. */
    static final class Record { String id, version, sha256, from = ""; boolean pending; }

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
                r.id = o.optString("id"); r.version = o.optString("version"); r.sha256 = o.optString("sha256");
                r.from = o.optString("from"); r.pending = o.optBoolean("pending");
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
                j.put(e.getKey(), new JSONObject().put("id", r.id).put("version", r.version).put("sha256", r.sha256)
                        .put("from", r.from).put("pending", r.pending));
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

    /** Should this listed mod replace what's installed on its own? Only mods that came from the list, when the list
     *  has a different file for them, and not when it was made for a different game version than the one installed. */
    static boolean autoUpdate(Context c, Mod m, Record r, String gameVersion) {
        if (r == null || !r.id.equals(m.id) || r.sha256.equals(m.sha256)) return false;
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

    static InputStream open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000); h.setReadTimeout(30000);
        h.setRequestProperty("User-Agent", "CondimentPatcher");
        h.setRequestProperty("Cache-Control", "no-cache");
        int code = h.getResponseCode();
        if (code != 200) { h.disconnect(); throw new IOException("HTTP " + code); }
        return h.getInputStream();
    }
}
