package com.h3mod.patcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.*;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Mod icons and pictures from the lists: downloaded once (https only, 8 MB at most), kept in the app's cache, and
 *  shown scaled down. A mod without one gets a tile with its initial. */
final class Images {
    static final ExecutorService POOL = Executors.newFixedThreadPool(3);
    static final Handler UI = new Handler(Looper.getMainLooper());
    static final LruCache<String, Bitmap> MEMORY = new LruCache<>(160);   // icons are small: by count
    static final long MAX = 8L * 1024 * 1024;

    static File cached(Context c, String url) {
        File d = new File(c.getCacheDir(), "img"); d.mkdirs();
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-1");
            return new File(d, ModRepo.hex(h.digest(url.getBytes("UTF-8"))));
        } catch (Exception e) { return new File(d, Integer.toHexString(url.hashCode())); }
    }

    /** the picture's file in the cache, downloading it if needed; null when it can't be had */
    static File fetch(Context c, String url) {
        if (url == null || !url.startsWith("https://")) return null;
        File f = cached(c, url);
        if (f.isFile() && f.length() > 0) return f;
        File tmp = new File(f + ".part");
        try (InputStream in = ModRepo.open(url); OutputStream o = new FileOutputStream(tmp)) {
            byte[] b = new byte[1 << 15]; long total = 0;
            for (int r; (r = in.read(b)) > 0; ) { if ((total += r) > MAX) throw new IOException("too big"); o.write(b, 0, r); }
        } catch (IOException e) { tmp.delete(); return null; }
        return tmp.renameTo(f) ? f : null;
    }

    static Bitmap decode(File f, int px) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        int sample = 1;
        while (o.outWidth / (sample * 2) >= px && o.outHeight / (sample * 2) >= px) sample *= 2;
        o = new BitmapFactory.Options(); o.inSampleSize = sample;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    /** Shows the picture in v (scaled to about px), the initial tile until then or when there's none. */
    static void show(Context c, ImageView v, String url, String name, int px) {
        v.setTag(url);
        String key = url + "@" + px;
        Bitmap hit = url == null || url.isEmpty() ? null : MEMORY.get(key);
        if (hit != null) { v.setImageBitmap(hit); return; }
        v.setImageBitmap(initial(c, name, px));
        if (url == null || url.isEmpty()) return;
        final Context app = c.getApplicationContext();
        POOL.execute(() -> {
            File f = fetch(app, url);
            Bitmap b = f == null ? null : decode(f, px);
            if (b == null) return;
            MEMORY.put(key, b);
            UI.post(() -> { if (url.equals(v.getTag())) v.setImageBitmap(b); });
        });
    }

    /** The full-size picture for a mod's page; an animated GIF plays. */
    static void showLarge(Context c, ImageView v, String url) {
        v.setTag(url);
        final Context app = c.getApplicationContext();
        POOL.execute(() -> {
            File f = fetch(app, url);
            if (f == null) { UI.post(() -> v.setVisibility(android.view.View.GONE)); return; }
            try {
                Drawable d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(f),
                        (decoder, info, src) -> {
                            int w = info.getSize().getWidth();
                            if (w > 1400) decoder.setTargetSampleSize(w / 1400 + 1);
                        });
                UI.post(() -> {
                    if (!url.equals(v.getTag())) return;
                    v.setImageDrawable(d);
                    if (d instanceof android.graphics.drawable.AnimatedImageDrawable) ((android.graphics.drawable.AnimatedImageDrawable) d).start();
                });
            } catch (Exception e) {
                Bitmap b = decode(f, 1200);
                UI.post(() -> { if (b == null) v.setVisibility(android.view.View.GONE); else if (url.equals(v.getTag())) v.setImageBitmap(b); });
            }
        });
    }

    static final int[] TILE = {Ui.MUSTARD, Ui.KETCHUP, Ui.RELISH, Ui.BLUE, Ui.TEAL, Color.rgb(120, 70, 140)};
    /** A rounded tile with the mod's first letter, in a colour picked from its name. */
    static Bitmap initial(Context c, String name, int px) {
        String key = "initial:" + name + "@" + px;
        Bitmap hit = MEMORY.get(key);
        if (hit != null) return hit;
        Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(TILE[Math.abs((name == null ? "" : name).hashCode()) % TILE.length]);
        cv.drawRoundRect(0, 0, px, px, px * 0.18f, px * 0.18f, p);
        p.setColor(Color.WHITE); p.setTextAlign(Paint.Align.CENTER); p.setTextSize(px * 0.5f); p.setTypeface(Ui.heavy());
        String letter = name == null || name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
        cv.drawText(letter, px / 2f, px / 2f - (p.descent() + p.ascent()) / 2, p);
        MEMORY.put(key, b);
        return b;
    }
}
