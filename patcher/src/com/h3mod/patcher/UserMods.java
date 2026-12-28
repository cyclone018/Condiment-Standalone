package com.h3mod.patcher;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Mods the player adds in the patcher (the mod installer). They're kept in the app's own folder and packed into
 *  the game's payload next to the bundled ones when the game is patched or updated:
 *    Plugin.dll           -> BepInEx/plugins/Plugin.dll
 *    native_mod.so        -> mods/native_mod.so
 *    SomeMod.zip          -> its BepInEx/plugins/, BepInEx/config/ and mods/ entries as they are; plugins/ and
 *                            config/ at the top level go under BepInEx/; other .so files to mods/; anything else
 *                            to BepInEx/plugins/SomeMod/ (BepInEx loads plugins from subfolders).
 *  Nothing can land outside BepInEx/plugins, BepInEx/config and mods/, and mods/config.ini is never replaced. */
final class UserMods {
    interface Log { void line(String s); }

    static File dir(Context c) { File d = new File(c.getFilesDir(), "user_mods"); d.mkdirs(); return d; }

    static List<File> list(Context c) {
        File[] fs = dir(c).listFiles();
        List<File> l = new ArrayList<>();
        if (fs != null) for (File f : fs) if (f.isFile() && kind(f.getName()) != null) l.add(f);
        l.sort(Comparator.comparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        return l;
    }

    /** "plugin", "native mod" or "mod package"; null for files we can't install. */
    static String kind(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".dll")) return "plugin";
        if (n.endsWith(".so")) return "native mod";
        if (n.endsWith(".zip")) return "mod package";
        return null;
    }

    /** Copies a picked file into the mod folder. Returns a line for the log. */
    static String add(Context c, Uri uri) {
        String name = displayName(c, uri);
        if (name == null || name.isEmpty()) name = uri.getLastPathSegment();
        name = new File(name).getName();
        if (kind(name) == null) return "Skipped " + name + ": not a .dll, .so or .zip";
        File dst = new File(dir(c), name), tmp = new File(dir(c), name + ".part");
        try (InputStream in = c.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) return "Couldn't open " + name;
            copy(in, out);
        } catch (IOException e) { tmp.delete(); return "Couldn't copy " + name + ": " + e.getMessage(); }
        return keep(c, name, tmp);
    }

    /** Saves a downloaded mod (Mods > Browse) if it has the expected size and SHA-256. Returns a line for the log. */
    static String save(Context c, String name, InputStream in, long size, String sha256) {
        name = new File(name).getName();
        if (kind(name) == null) return "Skipped " + name + ": not a .dll, .so or .zip";
        File tmp = new File(dir(c), name + ".part");
        try (OutputStream out = new FileOutputStream(tmp)) {
            MessageDigest h = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            long total = 0;
            for (int r; (r = in.read(b)) > 0; ) {
                if ((total += r) > size) throw new IOException("bigger than the mod list says");
                h.update(b, 0, r); out.write(b, 0, r);
            }
            if (total != size) throw new IOException("got " + total + " of " + size + " bytes");
            if (!ModRepo.hex(h.digest()).equals(sha256)) throw new IOException("the file doesn't match the mod list (SHA-256)");
        } catch (Exception e) { tmp.delete(); return "Couldn't download " + name + ": " + e.getMessage(); }
        return keep(c, name, tmp);
    }

    /** Checks a copied file (tmp) and moves it into the mod folder as name. */
    static String keep(Context c, String name, File tmp) {
        File dst = new File(dir(c), name);
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            int usable;
            try { usable = entries(tmp, null).size(); }
            catch (IOException e) { tmp.delete(); return "Skipped " + name + ": not a readable zip (" + e.getMessage() + ")"; }
            if (usable == 0) { tmp.delete(); return "Skipped " + name + ": nothing in it goes in plugins or mods"; }
        }
        boolean replaced = dst.exists();
        if (replaced) dst.delete();
        if (!tmp.renameTo(dst)) { tmp.delete(); return "Couldn't save " + name; }
        return (replaced ? "Replaced " : "Added ") + name + " (" + kind(name) + ")";
    }

    static String displayName(Context c, Uri uri) {
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) return cur.getString(0);
        } catch (Exception ignored) { }
        return null;
    }

    /** 12 hex digits over every added mod (name and bytes); "" when there are none. */
    static String hash(Context c) {
        List<File> mods = list(c);
        if (mods.isEmpty()) return "";
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (File f : mods) {
                h.update(f.getName().getBytes("UTF-8")); h.update((byte) 0);
                try (InputStream in = new FileInputStream(f)) { for (int r; (r = in.read(b)) > 0; ) h.update(b, 0, r); }
            }
            StringBuilder s = new StringBuilder();
            for (byte x : h.digest()) s.append(String.format("%02x", x));
            return s.substring(0, 12);
        } catch (Exception e) { return "unreadable"; }
    }

    /** Where each entry of a mod package goes: entry name -> destination (only the ones we install). */
    static Map<String, String> entries(File zip, Log log) throws IOException {
        String stem = zip.getName().replaceAll("(?i)\\.zip$", "");
        Map<String, String> m = new LinkedHashMap<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(zip))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                String n = e.getName().replace('\\', '/');
                while (n.startsWith("./")) n = n.substring(2);
                String d = destination(n, stem);
                if (d == null) { if (log != null) log.line("  " + zip.getName() + ": skipped " + n); continue; }
                m.put(e.getName(), d);
            }
        }
        return m;
    }

    static String destination(String n, String stem) {
        if (n.isEmpty() || n.startsWith("/") || n.contains("..") || n.startsWith("__MACOSX/")) return null;
        String lower = n.toLowerCase(Locale.ROOT);
        String d;
        if (lower.startsWith("bepinex/plugins/")) d = "BepInEx/plugins/" + n.substring(16);
        else if (lower.startsWith("bepinex/config/")) d = "BepInEx/config/" + n.substring(15);
        else if (lower.startsWith("bepinex/")) return null;                       // core, interop ...: never
        else if (lower.startsWith("mods/")) d = "mods/" + n.substring(5);
        else if (lower.startsWith("plugins/")) d = "BepInEx/plugins/" + n.substring(8);
        else if (lower.startsWith("config/")) d = "BepInEx/config/" + n.substring(7);
        else if (lower.endsWith(".so")) d = "mods/" + new File(n).getName();
        else d = "BepInEx/plugins/" + stem + "/" + n;
        if (d.equals("mods/config.ini")) return null;                              // the player's settings
        return d;
    }

    /** Writes base payload + added mods to out, with version line `version`. An added file wins over a bundled
     *  one at the same path. */
    static void merge(InputStream basePayload, File out, String version, Context c, Log log) throws IOException {
        Map<String, File> single = new LinkedHashMap<>();                 // destination -> .dll / .so
        Map<File, Map<String, String>> packages = new LinkedHashMap<>();  // zip -> entry -> destination
        Set<String> ours = new HashSet<>();
        for (File f : list(c)) {
            String n = f.getName();
            if (n.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                Map<String, String> e = entries(f, log);
                packages.put(f, e); ours.addAll(e.values());
            } else {
                String d = n.toLowerCase(Locale.ROOT).endsWith(".dll") ? "BepInEx/plugins/" + n : "mods/" + n;
                single.put(d, f); ours.add(d);
            }
        }
        Set<String> written = new HashSet<>();
        byte[] b = new byte[1 << 16];
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            z.setLevel(6);
            z.putNextEntry(new ZipEntry("h3mod_payload.txt"));               // first: the patcher reads it from the head
            z.write((version + "\n").getBytes("UTF-8")); z.closeEntry();
            written.add("h3mod_payload.txt");
            try (ZipInputStream in = new ZipInputStream(basePayload)) {
                for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    String n = e.getName();
                    if (e.isDirectory() || written.contains(n) || ours.contains(n)) continue;
                    z.putNextEntry(new ZipEntry(n)); copy(in, z, b); z.closeEntry(); written.add(n);
                }
            }
            for (Map.Entry<String, File> s : single.entrySet()) {
                if (!written.add(s.getKey())) continue;
                z.putNextEntry(new ZipEntry(s.getKey()));
                try (InputStream in = new FileInputStream(s.getValue())) { copy(in, z, b); }
                z.closeEntry();
                log.line("  + " + s.getKey());
            }
            for (Map.Entry<File, Map<String, String>> p : packages.entrySet()) {
                int n = 0;
                try (ZipInputStream in = new ZipInputStream(new FileInputStream(p.getKey()))) {
                    for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                        String d = p.getValue().get(e.getName());
                        if (d == null || !written.add(d)) continue;
                        z.putNextEntry(new ZipEntry(d)); copy(in, z, b); z.closeEntry(); n++;
                    }
                }
                log.line("  + " + p.getKey().getName() + " (" + n + " files)");
            }
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException { copy(in, out, new byte[1 << 16]); }
    static void copy(InputStream in, OutputStream out, byte[] b) throws IOException {
        for (int r; (r = in.read(b)) > 0; ) out.write(b, 0, r);
    }
}
