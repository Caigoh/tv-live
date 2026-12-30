package com.github.caigoh.mytvnativeswitch;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** 每 15 分钟检查一次 agent；崩溃/被杀时自动重新拉起。 */
public class WatchReceiver extends BroadcastReceiver {
    public static final int INTERVAL_MS = 15 * 60 * 1000;

    @Override
    public void onReceive(final Context context, Intent intent) {
        schedule(context);
        final Context app = context.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                AgentManager.ensureStarted(app);
            }
        }, "mytv-watch");
        t.setDaemon(true);
        t.start();
    }

    public static void schedule(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, WatchReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(context, 9137, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + INTERVAL_MS, INTERVAL_MS, pi);
        } catch (Throwable ignored) {
        }
    }
}
