package com.h3mod.patcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.security.MessageDigest;
import java.util.Locale;

/** Checks Condiment-Standalone's latest GitHub release for a newer patcher and downloads it. Android only installs
 *  it over this app if it's signed with the same key, and the download is checked against the asset's SHA-256
 *  when GitHub gives one. */
final class Updater {
    static final String LATEST = "https://api.github.com/repos/cyclone018/Condiment-Standalone/releases/latest";
    static final String PREFIX = "https://github.com/cyclone018/Condiment-Standalone/releases/download/";

    static final class Release { String version, url, sha256; long size; }

    /** The latest release if it's newer than `current`, else null. */
    static Release check(String current) throws IOException {
        JSONObject j;
        try (InputStream in = ModRepo.open(LATEST)) { j = new JSONObject(read(in, 1 << 20)); }
        catch (org.json.JSONException e) { throw new IOException("unreadable release info"); }
        String tag = j.optString("tag_name").replaceFirst("^v", "");
        if (compare(tag, current) <= 0) return null;
        JSONArray assets = j.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null || !a.optString("name").toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
            Release r = new Release();
            r.version = tag; r.url = a.optString("browser_download_url"); r.size = a.optLong("size", -1);
            String d = a.optString("digest", "");
            r.sha256 = d.startsWith("sha256:") ? d.substring(7).toLowerCase(Locale.ROOT) : "";
            if (!r.url.startsWith(PREFIX) || r.size <= 0 || r.size > 200L * 1024 * 1024) continue;
            return r;
        }
        return null;
    }

    static File download(Release r, File dir) throws IOException {
        File out = new File(dir, "patcher_update.apk"), part = new File(dir, "patcher_update.apk.part");
        try (InputStream in = ModRepo.open(r.url); OutputStream o = new FileOutputStream(part)) {
            MessageDigest h;
            try { h = MessageDigest.getInstance("SHA-256"); } catch (Exception e) { throw new IOException(e); }
            byte[] b = new byte[1 << 16]; long total = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                if ((total += n) > r.size) throw new IOException("bigger than the release says");
                h.update(b, 0, n); o.write(b, 0, n);
            }
            if (total != r.size) throw new IOException("got " + total + " of " + r.size + " bytes");
            if (!r.sha256.isEmpty() && !ModRepo.hex(h.digest()).equals(r.sha256)) throw new IOException("SHA-256 doesn't match the release");
        } catch (IOException e) { part.delete(); throw e; }
        if (out.exists()) out.delete();
        if (!part.renameTo(out)) throw new IOException("couldn't save the download");
        return out;
    }

    /** Compares dotted versions numerically ("0.1.10" > "0.1.9"); non-numbers count as 0. */
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        // a test build ("0.2.3-T4") comes before the release of the same number
        boolean ta = a.contains("-"), tb = b.contains("-");
        return ta == tb ? 0 : ta ? -1 : 1;
    }
    static int num(String s) { try { return Integer.parseInt(s.replaceAll("[^0-9].*$", "")); } catch (Exception e) { return 0; } }

    static String read(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[1 << 14];
        for (int r, t = 0; (r = in.read(b)) > 0; ) { if ((t += r) > max) throw new IOException("too big"); o.write(b, 0, r); }
        return o.toString("UTF-8");
    }
}
