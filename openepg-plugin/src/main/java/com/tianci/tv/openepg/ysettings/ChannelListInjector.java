package com.tianci.tv.openepg.ysettings;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.tianci.tv.framework.epg.open.app.SkyOpenEPGContext;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * 在 OpenEPG 启动后，把左侧栏“频道列表”对应的 xw 原生应用实例
 * 原地替换为 ChannelListEPG（保留同一侧栏槽位、图标、标题和顺序），
 * 从而让原生“频道列表”页改为直接展示软路由 IPTV-API 的分组与频道。
 */
public final class ChannelListInjector {
    private static final String TAG = "OpenEPGPlugin";
    private static final String TARGET_NAME = "频道列表";
    // 开机时插件可能比 OpenEPG 左侧栏更早初始化，必须持续等待到用户真正打开导视后再注入，
    // 不能几秒后放弃，否则会退回原生旧频道列表（117 个旧频道、切台无信号）。
    private static final long MAX_WAIT_MS = 12L * 60L * 60L * 1000L;

    private ChannelListInjector() {}

    public static void start(final SkyOpenEPGContext context) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final long startAt = SystemClock.uptimeMillis();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                boolean injected = false;
                try {
                    injected = tryInject(context);
                } catch (Throwable t) {
                    Log.w(TAG, "inject channel list failed: " + t);
                }
                if (injected) {
                    Log.i(TAG, "channel list injected");
                    DefaultEntryHelper.scheduleApplyDefaultFocus();
                    return;
                }
                if (SystemClock.uptimeMillis() - startAt < MAX_WAIT_MS) {
                    handler.postDelayed(this, 60L);
                } else {
                    Log.w(TAG, "inject channel list timeout, keep native page");
                    DefaultEntryHelper.scheduleApplyDefaultFocus();
                }
            }
        }, 60L);
    }

    private static boolean tryInject(SkyOpenEPGContext context) throws Exception {
        if (com.tianci.openepg.OpenEPGActivity.activity == null) return false;
        Class<?> launcherCls = Class.forName("com.tianci.openepg.launcher2.Launcher");
        Object launcher = launcherCls.getMethod("getInstance").invoke(null);
        if (launcher == null) return false;
        Field runField = launcherCls.getDeclaredField("isRun");
        runField.setAccessible(true);
        if (!runField.getBoolean(launcher)) return false;

        Field appMapField = launcherCls.getDeclaredField("epgAppMap");
        appMapField.setAccessible(true);
        Object appCache = appMapField.get(launcher);
        if (appCache == null) return false;
        int size = ((Integer) appCache.getClass().getMethod("size").invoke(appCache)).intValue();
        if (size <= 0) return false;

        int targetIndex = -1;
        Object existing = null;
        Method valueAt = appCache.getClass().getMethod("getValueAt", int.class);
        for (int i = 0; i < size; i++) {
            Object app = valueAt.invoke(appCache, Integer.valueOf(i));
            if (app == null) continue;
            if (app instanceof ChannelListEPG) return true;
            Object name = app.getClass().getMethod("getName").invoke(app);
            if (TARGET_NAME.equals(name)) {
                targetIndex = i;
                existing = app;
                break;
            }
        }
        if (existing == null || targetIndex < 0) return false;

        Object itemView = findItemView(launcherCls, launcher, existing);
        if (itemView == null) return false;
        Object sidebarKey = appCache.getClass().getMethod("getKeyAt", int.class)
                .invoke(appCache, Integer.valueOf(targetIndex));

        ChannelListEPG ours = new ChannelListEPG(context);
        initOurs(ours, existing, launcher, context);
        ours.attachHost(launcher, existing);

        replaceValue(appCache, sidebarKey, existing, ours);
        addItemAlias(launcherCls, launcher, ours, itemView);
        return true;
    }

    private static Object findItemView(Class<?> launcherCls, Object launcher, Object existing) throws Exception {
        Field itemMapField = launcherCls.getDeclaredField("epgItemViewMap");
        itemMapField.setAccessible(true);
        Object itemCache = itemMapField.get(launcher);
        if (itemCache == null) return null;
        Field idField = existing.getClass().getField("ID");
        Object existingId = idField.get(existing);
        return itemCache.getClass().getMethod("get", Object.class).invoke(itemCache, existingId);
    }

    private static void initOurs(ChannelListEPG ours, Object existing, Object launcher, SkyOpenEPGContext context) throws Exception {
        Class<?> base = Class.forName("com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp");
        Class<?> iApp = Class.forName("com.tianci.tv.framework.epg.open.app.SkyOpenEPGManager$IApp");
        base.getMethod("init", iApp).invoke(ours, launcher);
        Object fm = base.getMethod("getFragmentManager").invoke(existing);
        Class<?> fmCls = Class.forName("android.support.v4.app.FragmentManager");
        base.getMethod("setFragmentManager", fmCls).invoke(ours, fm);
        Object cid = base.getMethod("getFragmentContainerID").invoke(existing);
        base.getMethod("setFragmentManagerContainerID", int.class).invoke(ours, cid);
        base.getMethod("onCreate").invoke(ours);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void replaceValue(Object cache, Object key, Object oldValue, Object newValue) throws Exception {
        // SkyViewCache.put() 只新增不替换，且会打乱侧栏顺序；
        // 这里直接改内部的 map 与 values，保持 keys 顺序与侧栏槽位不变。
        Field mapField = cache.getClass().getDeclaredField("map");
        mapField.setAccessible(true);
        Map map = (Map) mapField.get(cache);
        map.put(key, newValue);
        Field valuesField = cache.getClass().getDeclaredField("values");
        valuesField.setAccessible(true);
        List values = (List) valuesField.get(cache);
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i) == oldValue) {
                values.set(i, newValue);
                break;
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void addItemAlias(Class<?> launcherCls, Object launcher, ChannelListEPG ours, Object itemView) throws Exception {
        // DefaultEntryHelper / Launcher.requestFocusTo 用 app.ID 查 epgItemViewMap；
        // 给替换后的实例补一个 newApp.ID -> 原侧栏 item 的别名，保证默认焦点也能定位。
        Field itemMapField = launcherCls.getDeclaredField("epgItemViewMap");
        itemMapField.setAccessible(true);
        Object itemCache = itemMapField.get(launcher);
        Field mapField = itemCache.getClass().getDeclaredField("map");
        mapField.setAccessible(true);
        Map map = (Map) mapField.get(itemCache);
        Object ourId = ours.getClass().getField("ID").get(ours);
        map.put(ourId, itemView);
    }
}