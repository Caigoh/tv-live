package com.github.caigoh.mytvnativeswitch;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * 内置 Rust 本机服务的释放、哈希升级、启动、健康检查与失败回滚。
 * 只在版本变化时写文件，常规 15 分钟看门狗巡检不产生额外 eMMC 写入。
 */
public final class AgentManager {
    private static final String TAG = "MytvAgent";
    private static final String DIR = "/data/local/mytv_native_switch";
    private static final String BIN = DIR + "/mytv-agent";
    private static final String ASSET = "mytv-agent";
    private static final String PLUGIN_ASSET = "NTVplugin.patched.jar";
    private static final String HEALTH_URL = "http://127.0.0.1:21088/health";

    private AgentManager() {
    }

    public static void ensurePatchedPlugin(Context context) {
        try {
            syncAssetIfChanged(context, PLUGIN_ASSET, new File(context.getFilesDir(), PLUGIN_ASSET));
        } catch (Throwable e) {
            Log.w(TAG, "copy patched plugin failed: " + e);
        }
    }

    /** 后台线程或看门狗调用；失败只记日志，下一轮会重试。 */
    public static void ensureStarted(Context context) {
        try {
            Context app = context.getApplicationContext();
            ensurePatchedPlugin(app);
            File asset = new File(app.getFilesDir(), "mytv-agent.asset");
            String wantHash = syncAssetIfChanged(app, ASSET, asset);
            String deployed = remoteHash();
            boolean running = isRunning();
            String health = running ? healthJson() : null;
            if (wantHash.equals(deployed) && running && health != null) {
                saveVersionIfChanged(wantHash);
                saveApkCopyIfNeeded(app);
                return;
            }
            if (wantHash.equals(deployed)) {
                if (!running || health == null) {
                    stop(1500);
                    start(app);
                    if (healthJson() != null) saveVersionIfChanged(wantHash);
                }
                saveApkCopyIfNeeded(app);
                return;
            }
            // 哈希变化：备份旧版 -> 原子替换 -> 启动 -> 健康检查；失败回滚旧版
            boolean hadOld = !deployed.isEmpty();
            String install =
                    "D=" + DIR + "\n" +
                    "mkdir -p $D/control $D/state && chmod 755 $D\n" +
                    "cp " + q(asset.getAbsolutePath()) + " $D/mytv-agent.new || exit 41\n" +
                    "chmod 755 $D/mytv-agent.new || exit 42\n" +
                    (hadOld ? "[ -f $D/mytv-agent ] && cp $D/mytv-agent $D/mytv-agent.bak || true\n" : "") +
                    "mv $D/mytv-agent.new $D/mytv-agent || exit 43\n";
            execOrThrow(install, 8000);
            stop(1500);
            start(app);
            if (healthJson() != null) {
                saveVersionIfChanged(wantHash);
            } else if (hadOld) {
                Log.w(TAG, "new agent failed health check, rolling back");
                execOrThrow("D=" + DIR + "\n[ -f $D/mytv-agent.bak ] && cp $D/mytv-agent.bak $D/mytv-agent && chmod 755 $D/mytv-agent\n", 6000);
                stop(1500);
                start(app);
            }
            saveApkCopyIfNeeded(app);
        } catch (Throwable e) {
            Log.w(TAG, "agent ensure failed: " + e);
        }
    }

    public static boolean isRunning() {
        try {
            String out = LocalAdbShell.exec("ps | /system/bin/busybox grep '/data/local/mytv_native_switch/mytv-agent' | /system/bin/busybox grep -v grep", 5000);
            return out != null && out.contains(BIN);
        } catch (Throwable e) {
            return false;
        }
    }

    public static void stop(int timeoutMs) {
        try {
            LocalAdbShell.exec("/system/bin/busybox killall mytv-agent 2>/dev/null; /system/bin/busybox killall mytv-router-agent 2>/dev/null; sleep 0.3; true", Math.max(2000, timeoutMs));
        } catch (Throwable ignored) {
        }
    }

    /** 返回 /health JSON，失败返回 null。 */
    public static String healthJson() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(HEALTH_URL).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void start(Context app) throws Exception {
        String cmd =
                "D=" + DIR + "\n" +
                "mkdir -p $D/control $D/state\n" +
                "/system/bin/busybox nohup /system/bin/sh -c '" +
                "D=" + DIR + "; " +
                "export MH_LISTEN=127.0.0.1:21088 " +
                "MH_UPSTREAM_M3U=http://192.168.2.1:21029/m3u " +
                "MH_UPSTREAM_EPG=http://192.168.2.1:21029/epg/epg.gz " +
                "MH_LAN_BASE=http://127.0.0.1:21088 " +
                "MH_NATIVE_CONFIG=$D/control/config " +
                "MH_NATIVE_STATE_DIR=$D/state; " +
                "exec $D/mytv-agent' </dev/null >>$D/agent.log 2>&1 &\n" +
                "settings put global stay_on_while_plugged_in 7\n" +
                "sleep 1\n";
        LocalAdbShell.exec(cmd, 8000);
    }

    /** 返回本地 asset 与目标文件同步后的 SHA-256；相同则不重写。 */
    private static String syncAssetIfChanged(Context context, String assetName, File dst) throws Exception {
        String want = sha256Asset(context, assetName);
        if (dst.exists() && dst.length() > 0) {
            String have = sha256File(dst);
            if (want.equals(have)) return want;
        }
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        InputStream in = context.getAssets().open(assetName);
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            out.close();
        }
        if (dst.exists()) //noinspection ResultOfMethodCallIgnored
            dst.delete();
        if (!tmp.renameTo(dst)) throw new Exception("无法写入 " + dst);
        return want;
    }

    private static String remoteHash() {
        try {
            String out = LocalAdbShell.exec("/system/bin/busybox sha256sum " + BIN + " 2>/dev/null", 5000);
            String t = out == null ? "" : out.trim();
            int sp = t.indexOf(' ');
            return sp > 0 ? t.substring(0, sp).toLowerCase() : "";
        } catch (Throwable e) {
            return "";
        }
    }

    private static void saveVersionIfChanged(String hash) {
        String ver = hash.length() > 12 ? hash.substring(0, 12) : hash;
        try {
            String cur = LocalAdbShell.exec("cat " + DIR + "/state/agent.version 2>/dev/null", 4000);
            if (cur != null && cur.trim().equals(ver)) return;
            LocalAdbShell.exec("mkdir -p " + DIR + "/state; echo " + ver + " > " + DIR + "/state/agent.version", 5000);
        } catch (Throwable ignored) {
        }
    }

    private static void saveApkCopyIfNeeded(Context context) {
        try {
            String src = context.getPackageCodePath();
            if (src == null || src.length() == 0) return;
            String cmd =
                    "D=" + DIR + "\n" +
                    "S=" + q(src) + "\n" +
                    "mkdir -p $D\n" +
                    "A=$(/system/bin/busybox md5sum $D/app.apk 2>/dev/null | /system/bin/busybox cut -d' ' -f1)\n" +
                    "B=$(/system/bin/busybox md5sum \"$S\" 2>/dev/null | /system/bin/busybox cut -d' ' -f1)\n" +
                    "if [ -z \"$A\" ] || [ \"$A\" != \"$B\" ]; then cp \"$S\" $D/app.apk.tmp && chmod 644 $D/app.apk.tmp && mv $D/app.apk.tmp $D/app.apk; fi\n";
            LocalAdbShell.exec(cmd, 5000);
        } catch (Throwable ignored) {
        }
    }

    private static void execOrThrow(String cmd, int timeout) throws Exception {
        String wrapped = "(\n" + cmd + "\n)\nRC=$?\necho __RC:$RC\n";
        String out = LocalAdbShell.exec(wrapped, timeout);
        int idx = out.lastIndexOf("__RC:");
        if (idx < 0 || !out.substring(idx).startsWith("__RC:0")) {
            throw new Exception("root 操作失败: " + out.trim());
        }
    }

    private static String sha256Asset(Context context, String assetName) throws Exception {
        InputStream in = context.getAssets().open(assetName);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        return hex(md.digest());
    }

    private static String sha256File(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        return hex(md.digest());
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static String q(String path) {
        return "'" + path.replace("'", "'\\''") + "'";
    }
}
