package com.h3mod.patcher;

import com.android.apksig.ApkSigner;

import java.io.*;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Collections;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Builds the modded game APK from the installed one:
 *   lib/arm64-v8a/libmain.so -> libmain_orig.so, the modloader as libmain.so,
 *   assets/h3mod/payload.zip (every mod file; the loader unpacks it on start),
 *   RECORD_AUDIO in the manifest (voice chat), old signature dropped, then signed with the mod key. */
final class Patcher {
    interface Log { void line(String s); }

    static final String LIB = "lib/arm64-v8a/";
    static final String PAYLOAD = "assets/h3mod/payload.zip";

    /** "20261221A-2ddaef17a152" from the first entry of a payload zip. */
    static String payloadVersion(InputStream payloadZip) throws IOException {
        try (ZipInputStream z = new ZipInputStream(payloadZip)) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; )
                if (e.getName().equals("h3mod_payload.txt")) {
                    BufferedReader r = new BufferedReader(new InputStreamReader(z));
                    String v = r.readLine(); return v == null ? "" : v.trim();
                }
        }
        return "";
    }

    /** The payload version baked into an installed APK, or null if it has none. */
    static String installedPayload(File apk) {
        RawZip z = null;
        try {
            z = new RawZip(apk);
            RawZip.Entry e = z.find(PAYLOAD);
            if (e == null) return null;
            byte[] head = new byte[(int) Math.min(e.csize, 1 << 16)];
            z.file.seek(z.dataOffset(e)); z.file.readFully(head);
            return payloadVersion(new ByteArrayInputStream(head));
        } catch (IOException x) { return null; }
        finally { if (z != null) z.close(); }
    }

    static void patch(File src, byte[] loader, File payload, File unsigned, Log log) throws IOException {
        RawZip in = new RawZip(src);
        boolean already = in.find(LIB + "libmain_orig.so") != null;   // re-patching a modded install
        if (in.find(LIB + "libmain.so") == null) throw new IOException("no " + LIB + "libmain.so: not the game?");
        log.line(already ? "Updating an already modded game" : "Patching the store game");
        int copied = 0;
        try (RawZip.Writer out = new RawZip.Writer(unsigned)) {
            for (RawZip.Entry e : in.entries) {
                String n = e.name;
                if (n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith(".EC") || n.endsWith(".DSA") || n.equals("META-INF/MANIFEST.MF"))) continue;
                if (n.equals(PAYLOAD)) continue;                       // replaced below
                if (n.equals("AndroidManifest.xml")) { out.deflated(n, ManifestPerm.add(in.read(e), "android.permission.RECORD_AUDIO")); continue; }
                if (n.equals(LIB + "libmain.so")) {
                    if (already) continue;                             // our old loader: replaced below
                    e.name = LIB + "libmain_orig.so";                  // the game's own, loaded by ours
                }
                out.copy(in, e); copied++;
            }
            out.deflated(LIB + "libmain.so", loader);
            out.stored(PAYLOAD, payload);
        } finally { in.close(); }
        log.line("Copied " + copied + " game files, added the loader and " + (payload.length() / (1024 * 1024)) + " MB of mods");
    }

    static void sign(File unsigned, File signed, PrivateKey key, X509Certificate cert) throws Exception {
        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("h3mod", key, Collections.singletonList(cert)).build();
        new ApkSigner.Builder(Collections.singletonList(sc))
            .setInputApk(unsigned).setOutputApk(signed)
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(false)
            .build().sign();
    }
}
