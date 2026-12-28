package com.h3mod.patcher;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.security.KeyStore;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The modded game waits here between being built and being installed (across the store version's uninstall).
 * It's kept in the patcher's private storage, which other apps, file managers and adb can't read, and encrypted,
 * so a copy taken off the headset is useless: each build gets a random AES-256 key, and that key is stored
 * wrapped by a key in this headset's Android Keystore, which never leaves the headset. The last build is kept, so
 * the modded game can be installed again without rebuilding; the next build replaces it.
 *
 * File: "CMV1", wrapped-key length (int), GCM IV (12), wrapped key, CTR IV (16), encrypted APK.
 */
final class BuildVault {
    static final String ALIAS = "condiment-build-vault";
    static final byte[] MAGIC = {'C', 'M', 'V', '1'};

    static File file(Context ctx) { return new File(new File(ctx.getFilesDir(), "build"), "game.vault"); }
    static File workDir(Context ctx) { File d = new File(ctx.getFilesDir(), "build"); d.mkdirs(); return d; }

    /** Encrypts apk into the vault, then deletes apk. */
    static File seal(Context ctx, File apk) throws Exception {
        byte[] key = new byte[32], ctrIv = new byte[16];
        SecureRandom r = new SecureRandom(); r.nextBytes(key); r.nextBytes(ctrIv);
        Cipher wrap = Cipher.getInstance("AES/GCM/NoPadding");
        wrap.init(Cipher.ENCRYPT_MODE, keystoreKey());
        byte[] wrapped = wrap.doFinal(key), gcmIv = wrap.getIV();
        Cipher ctr = Cipher.getInstance("AES/CTR/NoPadding");
        ctr.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(ctrIv));
        java.util.Arrays.fill(key, (byte) 0);
        File out = file(ctx), tmp = new File(out.getPath() + ".part");
        out.getParentFile().mkdirs();
        try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 1 << 20))) {
            o.write(MAGIC); o.writeInt(wrapped.length); o.write(gcmIv); o.write(wrapped); o.write(ctrIv);
            try (CipherOutputStream c = new CipherOutputStream(o, ctr); InputStream in = new FileInputStream(apk)) {
                byte[] b = new byte[1 << 20]; for (int n; (n = in.read(b)) > 0; ) c.write(b, 0, n);
            }
        } catch (Exception e) { tmp.delete(); throw e; }
        finally { apk.delete(); }
        if (!tmp.renameTo(out)) { tmp.delete(); throw new IOException("couldn't store the build"); }
        return out;
    }

    /** Size of the APK inside the vault. */
    static long apkLength(File vault) throws IOException {
        try (DataInputStream in = new DataInputStream(new FileInputStream(vault))) {
            in.skipBytes(4); int n = in.readInt();
            return vault.length() - (4 + 4 + 12 + n + 16);
        }
    }

    /** The decrypted APK, as a stream. */
    static InputStream open(File vault) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(vault), 1 << 20));
        try {
            byte[] magic = new byte[4]; in.readFully(magic);
            if (!java.util.Arrays.equals(magic, MAGIC)) throw new IOException("not a Condiment build");
            int n = in.readInt();
            byte[] gcmIv = new byte[12], wrapped = new byte[n], ctrIv = new byte[16];
            in.readFully(gcmIv); in.readFully(wrapped); in.readFully(ctrIv);
            Cipher unwrap = Cipher.getInstance("AES/GCM/NoPadding");
            unwrap.init(Cipher.DECRYPT_MODE, keystoreKey(), new GCMParameterSpec(128, gcmIv));
            byte[] key = unwrap.doFinal(wrapped);
            Cipher ctr = Cipher.getInstance("AES/CTR/NoPadding");
            ctr.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(ctrIv));
            java.util.Arrays.fill(key, (byte) 0);
            return new CipherInputStream(in, ctr);
        } catch (Exception e) { in.close(); throw e; }
    }

    /** Removes the vault and everything left in the build folder. */
    static void clear(Context ctx) {
        File[] fs = workDir(ctx).listFiles();
        if (fs != null) for (File f : fs) f.delete();
    }

    static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }
}
