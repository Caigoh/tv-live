package com.github.caigoh.mytvhybrid.tv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.github.caigoh.mytvhybrid.MainActivity;
import com.github.caigoh.mytvhybrid.store.LocalStore;

/**
 * 开机自启：尊重设置页「开机直接进 IPTV（高清）」开关（默认关闭）。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        if (!LocalStore.get().isBootAutoStart(context)) {
            return;
        }
        Intent launch = new Intent(context, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(launch);
    }
}
