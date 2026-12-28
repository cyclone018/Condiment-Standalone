package com.h3mod.patcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** PackageInstaller's answer: show its confirm dialog when it asks for one, otherwise report back. */
public class InstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ctx.startActivity(confirm); }
            return;
        }
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        MainActivity a = MainActivity.current;
        if (a == null) return;
        if (intent.getBooleanExtra("self", false)) a.runOnUiThread(() -> a.onSelfUpdateResult(status, msg == null ? "" : msg));
        else a.runOnUiThread(() -> a.onInstallResult(status, msg == null ? "" : msg));
    }
}
