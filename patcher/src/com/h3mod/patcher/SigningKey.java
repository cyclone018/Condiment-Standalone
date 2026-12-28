package com.h3mod.patcher;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Calendar;
import java.util.Date;
import javax.security.auth.x500.X500Principal;

/** The key the patched game is signed with.
 *  Personal build: assets/key.pk8 + cert.der (the PC's mod key, so PC- and patcher-made installs update each other).
 *  Share build: no key in the APK; one is made on first use inside this headset's Android Keystore, where it
 *  can't be read out, so every headset's patched game has its own key. */
final class SigningKey {
    static final String ALIAS = "h3mod-game-signing";
    final PrivateKey key; final X509Certificate cert;
    private SigningKey(PrivateKey k, X509Certificate c) { key = k; cert = c; }

    static SigningKey get(Context ctx) throws Exception {
        byte[] pk8 = asset(ctx, "key.pk8");
        if (pk8 != null) {
            X509Certificate c = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(asset(ctx, "cert.der")));
            return new SigningKey(KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pk8)), c);
        }
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            Calendar end = Calendar.getInstance(); end.add(Calendar.YEAR, 50);
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(new X500Principal("CN=H3VR2 mods (this headset)"))
                .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                .setCertificateNotBefore(new Date())
                .setCertificateNotAfter(end.getTime())
                .build());
            g.generateKeyPair();
        }
        return new SigningKey((PrivateKey) ks.getKey(ALIAS, null), (X509Certificate) ks.getCertificate(ALIAS));
    }
    /** The certificate without making a key (null if none yet): to tell whether the installed game is ours. */
    static byte[] certIfAny(Context ctx) {
        try {
            byte[] c = asset(ctx, "cert.der"); if (c != null) return c;
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
            return ks.containsAlias(ALIAS) ? ks.getCertificate(ALIAS).getEncoded() : null;
        } catch (Exception e) { return null; }
    }
    static byte[] asset(Context ctx, String name) throws IOException {
        try (InputStream in = ctx.getAssets().open(name)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[8192];
            for (int r; (r = in.read(b)) > 0; ) o.write(b, 0, r);
            return o.toByteArray();
        } catch (java.io.FileNotFoundException e) { return null; }
    }
}
