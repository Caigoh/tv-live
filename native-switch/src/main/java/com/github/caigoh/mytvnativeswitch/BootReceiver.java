package com.github.caigoh.mytvnativeswitch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后启动 IP直播首连守护，并安排 agent 定时看门狗。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            BootTrace.log(context, "BootReceiver onReceive " + a);
            // 电视系统自带的休眠策略会导致长时间观看时自动休眠，开机时固定保持常亮。
            try { LocalAdbShell.exec("settings put global stay_on_while_plugged_in 7", 3000); } catch (Throwable ignored) {}
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
                // 覆盖安装后 OpenEPG 宿主进程仍持有旧插件，会表现为遥控器右键打不开直播助手、按键无响应；
                // 这里重启宿主进程，下次按右键时由系统用新 APK 重新加载插件。
                try { LocalAdbShell.exec("am force-stop com.tianci.openepg", 4000); } catch (Throwable ignored) {}
            }
            WatchReceiver.schedule(context);
            // 只在真正开机时做首连守护；覆盖安装时不要切信号源，避免打断正在看的画面。
            if (Intent.ACTION_BOOT_COMPLETED.equals(a)) {
                BootKickReceiver.schedule(context);
                try {
                    context.startService(new Intent(context, BootWatchService.class));
                    BootTrace.log(context, "BootReceiver startService ok");
                } catch (Throwable t) {
                    BootTrace.log(context, "BootReceiver startService fail: " + t);
                }
            }
        }
    }
}
