package com.github.caigoh.mytvnativeswitch;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** 开机后额外定时补拉 BootWatchService，避免 BOOT_COMPLETED 时服务被系统延迟或错过。 */
public class BootKickReceiver extends BroadcastReceiver {
    public static final String ACTION_KICK = "com.github.caigoh.mytvnativeswitch.BOOT_KICK";

    @Override
    public void onReceive(Context context, Intent intent) {
        BootTrace.log(context, "BootKickReceiver onReceive " + (intent == null ? "" : intent.getAction()));
        try {
            context.startService(new Intent(context, BootWatchService.class));
            BootTrace.log(context, "BootKickReceiver startService ok");
        } catch (Throwable t) {
            BootTrace.log(context, "BootKickReceiver startService fail: " + t);
        }
    }

    static void schedule(Context context) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long now = SystemClock.elapsedRealtime();
            long[] delays = {20000L, 50000L};
            int[] codes = {9138, 9139};
            for (int i = 0; i < delays.length; i++) {
                Intent intent = new Intent(context, BootKickReceiver.class);
                intent.setAction(ACTION_KICK);
                PendingIntent pi = PendingIntent.getBroadcast(context, codes[i], intent, PendingIntent.FLAG_UPDATE_CURRENT);
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + delays[i], pi);
            }
            BootTrace.log(context, "BootKick scheduled +20s,+50s");
        } catch (Throwable t) {
            BootTrace.log(context, "BootKick schedule fail: " + t);
        }
    }
}
