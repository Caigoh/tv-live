package com.tianci.tv.openepg.ysettings;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.tianci.openepg.OpenEPGActivity;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * “导视进来默认进入哪个选项”的 TV 本地记忆，以及 OpenEPG 启动后的默认焦点应用。
 * 文件放在 /skydir/config（世界可写，OpenEPG 进程可写），不依赖 root helper。
 */
public final class DefaultEntryHelper {
    private static final String TAG = "OpenEPGPlugin";
    private static final String CONF_PATH = "/skydir/config/openepg_caigoh.conf";
    private static final String FALLBACK_PATH = "/data/local/tmp/openepg_caigoh.conf";
    public static final String[] CODES = {"current", "tvlist", "detail", "lines", "settings"};
    public static final String[] LABELS = {"当前节目单", "频道列表", "当前节目详情", "线路切换", "直播设置"};
    private static final String[] APP_NAMES = {"当前节目单", "频道列表", "当前节目详情", "线路切换", "直播设置"};

    private static boolean started = false;
    private static boolean applied = false;

    private DefaultEntryHelper() {}

    public static String readCode() {
        String text = readFile(CONF_PATH);
        if (text == null) text = readFile(FALLBACK_PATH);
        if (text != null) {
            for (String raw : text.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("DEFAULT_ENTRY=")) {
                    String v = line.substring("DEFAULT_ENTRY=".length()).trim();
                    if (isValid(v)) return v;
                }
            }
        }
        return "current";
    }

    public static boolean writeCode(String code) {
        if (!isValid(code)) return false;
        String text = "DEFAULT_ENTRY=" + code + "\n";
        return writeFile(CONF_PATH, text) || writeFile(FALLBACK_PATH, text);
    }

    public static String labelFor(String code) {
        int i = indexOf(code);
        return LABELS[i < 0 ? 0 : i];
    }

    public static String nextCode(String code, int direction) {
        int i = indexOf(code);
        if (i < 0) i = 0;
        i = (i + direction + CODES.length) % CODES.length;
        return CODES[i];
    }

    private static boolean isValid(String code) {
        return indexOf(code) >= 0;
    }

    private static int indexOf(String code) {
        if (code == null) return -1;
        for (int i = 0; i < CODES.length; i++) {
            if (CODES[i].equals(code)) return i;
        }
        return -1;
    }

    private static String readFile(String path) {
        FileInputStream in = null;
        try {
            File f = new File(path);
            if (!f.exists()) return null;
            in = new FileInputStream(f);
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) return null;
            return new String(buf, 0, n, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean writeFile(String path, String text) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(path, false);
            out.write(text.getBytes("UTF-8"));
            out.close();
            out = null;
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    /** OpenEPG 启动后，等 Launcher 完成首次布局并把焦点移到配置的左侧栏项。 */
    public static void scheduleApplyDefaultFocus() {
        if (started) return;
        started = true;
        final Handler handler = new Handler(Looper.getMainLooper());
        final long startAt = SystemClock.uptimeMillis();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (applied) return;
                if (tryApply(handler, startAt)) {
                    applied = true;
                    return;
                }
                if (SystemClock.uptimeMillis() - startAt < 10000) {
                    handler.postDelayed(this, 120);
                }
            }
        }, 200);
    }

    private static boolean tryApply(Handler handler, long startAt) {
        try {
            Activity activity = OpenEPGActivity.activity;
            if (activity == null) return false;
            Class<?> launcherCls = Class.forName("com.tianci.openepg.launcher2.Launcher");
            Object launcher = launcherCls.getMethod("getInstance").invoke(null);
            if (launcher == null) return false;
            Field runField = launcherCls.getDeclaredField("isRun");
            runField.setAccessible(true);
            if (!runField.getBoolean(launcher)) return false;
            Field mapField = launcherCls.getDeclaredField("epgAppMap");
            mapField.setAccessible(true);
            Object cache = mapField.get(launcher);
            if (cache == null) return false;
            // launcher2 的 epgAppMap 是 SkyViewCache（不是 SkyTvCache），没有 getList()，
            // 只能通过 size() + getValueAt(i) 取左侧栏应用。
            int size = ((Integer) cache.getClass().getMethod("size").invoke(cache)).intValue();
            if (size <= 0) return false;

            String code = readCode();
            int idx = indexOf(code);
            String targetName = APP_NAMES[idx < 0 ? 0 : idx];
            Object target = null;
            Method valueAt = cache.getClass().getMethod("getValueAt", int.class);
            for (int i = 0; i < size; i++) {
                Object app = valueAt.invoke(cache, Integer.valueOf(i));
                if (app == null) continue;
                Object name = app.getClass().getMethod("getName").invoke(app);
                if (targetName.equals(name)) {
                    target = app;
                    break;
                }
            }
            if (target == null) return false;
            Class<?> appCls = Class.forName("com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp");
            Method focus = launcherCls.getMethod("requestFocusTo", appCls);
            focus.invoke(launcher, target);
            Log.d(TAG, "default entry applied: " + targetName + " (" + code + ")");
            return true;
        } catch (Throwable t) {
            if (SystemClock.uptimeMillis() - startAt > 3000) {
                Log.w(TAG, "apply default entry failed: " + t);
            }
            return false;
        }
    }
}