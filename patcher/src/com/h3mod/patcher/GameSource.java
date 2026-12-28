package com.h3mod.patcher;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.security.MessageDigest;

/**
 * Only a game this headset got from the Meta store is patched, so the patcher isn't a way to mod a copy from
 * somewhere else. Before the first patch the game must be:
 *  - installed by the Meta store app (com.oculus.ocms), and
 *  - signed by the game's developer (RUST LTD.'s certificate, the same for every game version so far).
 * A game this patcher already modded (signed with this headset's patcher key, or installed by the patcher) is the
 * patcher's own install, which it only made from a store copy, so updates and refreshes go on as before.
 * This raises the bar, it isn't DRM: Condiment is open source, so a determined person can remove the check.
 */
final class GameSource {
    static final String STORE = "com.oculus.ocms";
    static final String DEVELOPER_CERT_SHA256 = "b4e24397fbfe3bccd9a332f017ef1289e2f28c9940d7efc2744d25ab12c82315";

    /** Null when the game may be patched for the first time, otherwise why not, for the user. */
    static String refuse(Context ctx, PackageInfo game) {
        String installer = installer(ctx, game.packageName);
        if (ctx.getPackageName().equals(installer)) return null;   // the patcher's own install (made from a store copy)
        if (!STORE.equals(installer))
            return "This copy of the game wasn't installed by the Meta store (installed by "
                 + (installer == null ? "a computer or an unknown source" : installer) + ").\n"
                 + "Condiment only patches a game bought and installed from the store. Uninstall this copy, "
                 + "install H3VR2 from the store, then patch again.";
        if (!signedByDeveloper(game))
            return "This copy of the game isn't the one the developer published (its signature doesn't match).\n"
                 + "Uninstall it, install H3VR2 from the store, then patch again.";
        return null;
    }

    static String installer(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        try {
            if (Build.VERSION.SDK_INT >= 30) return pm.getInstallSourceInfo(pkg).getInstallingPackageName();
            return pm.getInstallerPackageName(pkg);
        } catch (Exception e) { return null; }
    }

    static boolean signedByDeveloper(PackageInfo game) {
        if (game.signingInfo == null || game.signingInfo.hasMultipleSigners()) return false;
        for (Signature s : game.signingInfo.getSigningCertificateHistory())
            if (DEVELOPER_CERT_SHA256.equals(sha256(s.toByteArray()))) return true;
        return false;
    }

    static String sha256(byte[] b) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
            return s.toString();
        } catch (Exception e) { return ""; }
    }
}
