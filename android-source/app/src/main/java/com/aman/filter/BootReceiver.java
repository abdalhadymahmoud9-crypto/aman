package com.aman.filter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Restarts the filter after a reboot, but only if the user left it ON.
 * "want_on" is the user's intent (set when they start it, cleared when they
 * pause it), kept separate from "running" so a crash or a reboot never
 * silently changes their choice. Android may refuse a background VPN start;
 * that is recorded so the app can say so instead of pretending to filter.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        SharedPreferences p = ctx.getSharedPreferences(Stats.PREFS, Context.MODE_PRIVATE);
        if (!p.getBoolean("want_on", false)) return;
        try {
            ctx.startForegroundService(new Intent(ctx, FilterVpnService.class)
                    .setAction(FilterVpnService.ACTION_START));
        } catch (Exception e) {
            p.edit().putBoolean("running", false)
                    .putString("stop_reason", "boot_blocked")
                    .apply();
        }
    }
}
