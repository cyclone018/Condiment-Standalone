package com.h3mod.patcher;

import org.json.JSONObject;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** The patcher's side of the loader's bridge (loader/bridge.inc): Android/obb/<game>/condiment, a folder both apps can
 *  use. The game writes its status, logs and settings there; the patcher writes safe mode, the mods to keep out, and
 *  changed settings, which the loader applies the next time the game starts. */
final class Bridge {
    static final File DIR = new File("/sdcard/Android/obb/" + MainActivity.GAME + "/condiment");

    /** Android/obb/<game> keeps each app's own owner and mode (and apps start with umask 077), so whatever the patcher
     *  makes here is opened up for the game, as the loader does for the patcher. */
    static boolean ensure() { DIR.mkdirs(); share(DIR); return DIR.isDirectory(); }
    static void share(File f) {
        f.setReadable(true, false); f.setWritable(true, false);
        if (f.isDirectory()) f.setExecutable(true, false);
    }
    static void shareDirs(File f) { for (File d = f; d != null && d.getPath().startsWith(DIR.getPath()); d = d.getParentFile()) share(d); }

    // ------------------------------------------------------------ status
    static final class Status {
        String loader = "", stage = "";
        long started, updated, alive; boolean safe; int off;
        boolean running() { return System.currentTimeMillis() / 1000 - updated < 12; }
        /** the last start stopped while it was still starting (likely a crash, or the player quit right away) */
        boolean diedStarting() { return !running() && !"running".equals(stage) && alive < 90; }
    }

    static Status status() {
        File f = new File(DIR, "status.json");
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            JSONObject j = new JSONObject(Updater.read(in, 1 << 16));
            Status s = new Status();
            s.loader = j.optString("loader"); s.stage = j.optString("stage"); s.started = j.optLong("started");
            s.updated = j.optLong("updated"); s.alive = j.optLong("alive"); s.safe = j.optBoolean("safe_mode"); s.off = j.optInt("off");
            return s;
        } catch (Exception e) { return null; }
    }

    static String describe(Status s) {
        if (s == null) return "The game hasn't started with this patcher's loader yet: patch or update the game, then start it once.";
        String when = ago(s.started);
        if (s.running()) return "The game is running (started " + when + (s.safe ? ", in safe mode" : "") + ").";
        String how = "running".equals(s.stage) ? "ran for " + duration(s.alive)
                   : "stopped " + duration(s.alive) + " after starting, while " + ("loading".equals(s.stage) ? "loading mods" : "mods_loaded".equals(s.stage) ? "the game was loading" : "starting");
        String line = "Last start " + when + ": " + how + (s.safe ? " (safe mode)" : "") + ".";
        if (s.diedStarting()) line += "\nIf the game quit on its own, a mod may be stopping it: try \"Start without mods\", or \"Find the mod that breaks the game\".";
        return line;
    }
    static String ago(long t) {
        long d = System.currentTimeMillis() / 1000 - t;
        return d < 90 ? "just now" : d < 5400 ? (d / 60) + " min ago" : d < 172800 ? (d / 3600) + " h ago" : (d / 86400) + " days ago";
    }
    static String duration(long s) { return s < 90 ? s + " s" : (s / 60) + " min"; }

    // ------------------------------------------------------------ patcher -> game
    static boolean safeMode() {
        if (!ensure()) return false;
        File f = new File(DIR, "safe_mode");
        try (OutputStream o = new FileOutputStream(f)) { o.write('1'); }
        catch (IOException e) { return false; }
        share(f); return true;
    }
    static boolean safeModePending() { return new File(DIR, "safe_mode").isFile(); }

    static boolean writeOff(List<String> paths) {
        if (!ensure()) return false;
        File f = new File(DIR, "off.txt"), tmp = new File(DIR, "off.txt.part");
        try (OutputStream o = new FileOutputStream(tmp)) {
            for (String p : paths) o.write((p + "\n").getBytes("UTF-8"));
        } catch (IOException e) { return false; }
        share(tmp);
        f.delete();
        return tmp.renameTo(f);
    }

    // ------------------------------------------------------------ mod files in the game
    /** A mod file in the game, from installed.txt (the loader writes it each start): path under files/. */
    static final class GameFile {
        String path; long size; boolean off;
        /** what a player thinks of as one mod: its plugin folder, or the file */
        String group() {
            if (path.startsWith("BepInEx/plugins/")) { int s = path.indexOf('/', 16); return s > 0 ? path.substring(0, s) : path; }
            return path;
        }
    }
    static List<GameFile> installed() {
        List<GameFile> l = new ArrayList<>();
        File f = new File(DIR, "installed.txt");
        if (!f.isFile()) return l;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            for (String line; (line = in.readLine()) != null; ) {
                String[] p = line.split("\t");
                if (p.length < 3 || !(p[0].startsWith("BepInEx/plugins/") || p[0].startsWith("mods/")) || p[0].contains("..")) continue;
                GameFile g = new GameFile();
                g.path = p[0]; g.off = "off".equals(p[2]);
                try { g.size = Long.parseLong(p[1]); } catch (NumberFormatException e) { continue; }
                l.add(g);
            }
        } catch (IOException ignored) { }
        return l;
    }
    /** when the game last said what it has, or 0 */
    static long installedAt() { return new File(DIR, "installed.txt").lastModified(); }

    /** mod files for the loader to delete at the next game start (ones the patcher didn't put there) */
    static boolean writeRemove(List<String> paths) {
        if (!ensure()) return false;
        java.util.Set<String> all = new java.util.TreeSet<>(removePending());
        all.addAll(paths);
        File f = new File(DIR, "remove.txt"), tmp = new File(DIR, "remove.txt.part");
        try (OutputStream o = new FileOutputStream(tmp)) { for (String p : all) o.write((p + "\n").getBytes("UTF-8")); }
        catch (IOException e) { return false; }
        share(tmp); f.delete();
        return tmp.renameTo(f);
    }
    /** takes paths back off remove.txt (the player added that mod again) */
    static void unremove(java.util.Collection<String> paths) {
        java.util.Set<String> all = removePending();
        if (!all.removeAll(paths)) return;
        File f = new File(DIR, "remove.txt");
        if (all.isEmpty()) { f.delete(); return; }
        File tmp = new File(DIR, "remove.txt.part");
        try (OutputStream o = new FileOutputStream(tmp)) { for (String p : all) o.write((p + "\n").getBytes("UTF-8")); }
        catch (IOException e) { return; }
        share(tmp); f.delete(); tmp.renameTo(f);
    }
    static java.util.Set<String> removePending() {
        java.util.Set<String> s = new java.util.TreeSet<>();
        File f = new File(DIR, "remove.txt");
        if (!f.isFile()) return s;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
            for (String line; (line = in.readLine()) != null; ) if (!line.trim().isEmpty()) s.add(line.trim());
        } catch (IOException ignored) { }
        return s;
    }

    // ------------------------------------------------------------ settings
    static final Pattern SETTINGS = Pattern.compile("^(BepInEx/config/[^/]+\\.cfg|mods/config\\.ini)$");

    /** settings files the game has, as paths under files/ (BepInEx/config/x.cfg, mods/config.ini) */
    static List<String> settings() {
        List<String> l = new ArrayList<>();
        File cfg = new File(DIR, "config/BepInEx/config");
        File[] fs = cfg.listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".cfg")) l.add("BepInEx/config/" + f.getName());
        java.util.Collections.sort(l, String.CASE_INSENSITIVE_ORDER);
        if (new File(DIR, "config/mods/config.ini").isFile()) l.add(0, "mods/config.ini");
        return l;
    }
    /** a settings file's text: the patcher's own change when one is waiting, else the game's latest copy */
    static String readSettings(String path) throws IOException {
        if (!SETTINGS.matcher(path).matches()) throw new IOException("not a settings file");
        File edit = new File(DIR, "edits/" + path), copy = new File(DIR, "config/" + path);
        try (InputStream in = new FileInputStream(edit.isFile() ? edit : copy)) { return Updater.read(in, 4 << 20); }
    }
    static boolean editPending(String path) { return new File(DIR, "edits/" + path).isFile(); }
    static void writeSettings(String path, String text) throws IOException {
        if (!SETTINGS.matcher(path).matches()) throw new IOException("not a settings file");
        File f = new File(DIR, "edits/" + path);
        ensure();
        f.getParentFile().mkdirs(); shareDirs(f.getParentFile());
        File tmp = new File(f + ".part");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(text.getBytes("UTF-8")); }
        share(tmp);
        f.delete();
        if (!tmp.renameTo(f)) throw new IOException("couldn't save " + f);
    }

    // ------------------------------------------------------------ logs
    /** name in the shared zip -> file, for the logs there are */
    static List<File[]> logs() {
        List<File[]> l = new ArrayList<>();
        for (String n : new String[] {"loader.log", "LogOutput.log"}) {
            File cur = new File(DIR, "logs/" + n), prev = new File(DIR, "logs/previous/" + n);
            if (cur.isFile()) l.add(new File[] {cur, new File("last-run/" + n)});
            if (prev.isFile()) l.add(new File[] {prev, new File("run-before/" + n)});
        }
        return l;
    }
    static String readLog(String n, boolean previous) {
        File f = new File(DIR, previous ? "logs/previous/" + n : "logs/" + n);
        try (InputStream in = new FileInputStream(f)) { return redact(Updater.read(in, 8 << 20)); }
        catch (IOException e) { return null; }
    }

    static final Pattern IPV4 = Pattern.compile("\\b(?!127\\.0\\.0\\.1\\b)(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\b");
    static final Pattern IPV6 = Pattern.compile("\\b(?:[0-9a-fA-F]{1,4}:){4,7}[0-9a-fA-F]{1,4}\\b");
    static final Pattern IDS = Pattern.compile("(?i)\\b(epic|account|user|product|puid|steam)(_?id)?\\s*[:=]\\s*[A-Za-z0-9_-]{8,}");
    /** Takes out network addresses and account IDs before logs leave the headset. */
    static String redact(String s) {
        s = IPV4.matcher(s).replaceAll("x.x.x.x");
        s = IPV6.matcher(s).replaceAll("x:x:x:x");
        s = IDS.matcher(s).replaceAll("$1$2=<removed>");
        return s;
    }

    /** Writes the logs (redacted), the installed mod list and the patcher's status into a zip. */
    static int writeLogZip(OutputStream out, String about) throws IOException { return writeLogZip(out, about, Integer.MAX_VALUE); }
    /** The same, keeping only the last maxChars of each log (for a mod report, which has a size limit). */
    static int writeLogZip(OutputStream out, String about, int maxChars) throws IOException {
        int n = 0;
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("about.txt")); z.write(about.getBytes("UTF-8")); z.closeEntry();
            for (File[] l : logs()) {
                String text;
                try (InputStream in = new FileInputStream(l[0])) { text = redact(Updater.read(in, 16 << 20)); }
                if (text.length() > maxChars) text = "[only the last " + maxChars + " characters]\n" + text.substring(text.length() - maxChars);
                z.putNextEntry(new ZipEntry(l[1].getPath())); z.write(text.getBytes("UTF-8")); z.closeEntry(); n++;
            }
            File st = new File(DIR, "status.json");
            if (st.isFile()) {
                z.putNextEntry(new ZipEntry("status.json"));
                try (InputStream in = new FileInputStream(st)) { z.write(Updater.read(in, 1 << 16).getBytes("UTF-8")); }
                z.closeEntry();
            }
        }
        return n;
    }

    static String stamp() { return new java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new java.util.Date()); }
}
