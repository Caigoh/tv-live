package com.github.caigoh.mytvnativeswitch;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.IBinder;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 开机首连守护：
 * 1) 等网络和本机服务频道缓存就绪（agent 启动时已预加载/预热上次频道）；
 * 2) 检测代理是否已有电视的播放请求；有则不动，避免误切正在播的画面；
 * 3) 仍无画面时，只在 IP直播源内做一次 CH+→CH- 唤醒重试，不切其他信号源、不逐个跳台。
 * 行为由直播设置里的“开机防无信号”控制：auto 自动单次重试 / warm 只预加载 / off 关闭。
 * 每次开机只处理一次，后续补拉不会重复换台。
 */
public class BootWatchService extends Service {
    private static final String API_BASE = "http://127.0.0.1:21088";
    private static final String STATUS_URL = API_BASE + "/api/proxy/status";
    private static final String HEALTH_URL = API_BASE + "/health";
    private static final String CONFIG_URL = API_BASE + "/api/native/config";
    private static final String DONE_MARKER = "/data/local/tmp/mytv_boot_watch_done";
    private static final AtomicBoolean ACTIVE = new AtomicBoolean(false);

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final Context app = getApplicationContext();
        BootTrace.log(app, "BootWatchService onStartCommand");
        Thread starter = new Thread(new Runnable() {
            @Override
            public void run() {
                AgentManager.ensureStarted(app);
            }
        }, "mytv-agent-start");
        starter.setDaemon(true);
        starter.start();
        if (ACTIVE.compareAndSet(false, true)) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    watchOnce(app);
                }
            }, "mytv-boot-watch");
            t.setDaemon(true);
            t.start();
        } else {
            BootTrace.log(app, "BootWatch already running");
        }
        return START_NOT_STICKY;
    }

    private void watchOnce(Context app) {
        try {
            if (!new File(SwitchManager.BOOT_FLAG).exists()) {
                BootTrace.log(app, "skip: boot_iplive flag missing");
                return;
            }
            if (new File(DONE_MARKER).exists()) {
                BootTrace.log(app, "skip: already handled this boot");
                return;
            }
            long t0 = SystemClock.elapsedRealtime();
            if (!waitForReady(90000)) {
                BootTrace.log(app, "waitForReady timeout (" + (SystemClock.elapsedRealtime() - t0) + "ms)");
                return;
            }
            BootTrace.log(app, "ready in " + (SystemClock.elapsedRealtime() - t0) + "ms");
            String mode = readBootGuard();
            BootTrace.log(app, "mode=" + mode);
            if ("off".equals(mode)) {
                markDone(app, "off");
                return;
            }

            Thread.sleep(300);
            JSONObject status = fetchStatus();
            BootTrace.log(app, "status=" + (status == null ? "null" : "ok"));
            if (isPlaying(status)) {
                BootTrace.log(app, "already playing");
                markDone(app, "already playing");
                return;
            }
            if ("warm".equals(mode)) {
                BootTrace.log(app, "warm mode: preload only");
                markDone(app, "warm");
                return;
            }

            // 先等电视自然起播；有客户端请求说明原生播放器已经在拉流，只是还在缓冲。
            if (hasClientSession(status)) {
                BootTrace.log(app, "session exists, wait playing");
                if (waitPlaying(12)) {
                    BootTrace.log(app, "playing after wait");
                    markDone(app, "playing after wait");
                    return;
                }
            } else if (waitPlaying(8)) {
                BootTrace.log(app, "playing while waiting");
                markDone(app, "playing while waiting");
                return;
            }

            // 只做一次 CH+→CH- 唤醒：回到原频道并让原生播放器重新拉本机代理；
            // 不逐个跳台、不循环重试，避免播不起来时在频道间来回乱跳。
            BootTrace.log(app, "single retune CH+/CH-");
            pressKey(166);
            Thread.sleep(650);
            pressKey(167);
            if (waitPlaying(8)) {
                BootTrace.log(app, "playing after single retune");
                markDone(app, "playing after single retune");
                return;
            }
            BootTrace.log(app, "still no playback after single retune");
            markDone(app, "no playback after retune");
        } catch (Throwable e) {
            BootTrace.log(app, "watch error: " + e);
        } finally {
            ACTIVE.set(false);
            stopSelf();
        }
    }

    private void markDone(Context app, String reason) {
        try {
            LocalAdbShell.exec("echo 1 > " + DONE_MARKER, 2000);
            BootTrace.log(app, "done: " + reason);
        } catch (Throwable t) {
            BootTrace.log(app, "markDone fail: " + t);
        }
    }

    private void pressKey(int keyCode) throws Exception {
        LocalAdbShell.exec("input keyevent " + keyCode, 4000);
        Thread.sleep(200);
    }

    private boolean waitForReady(long timeoutMs) throws InterruptedException {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            NetworkInfo info = cm == null ? null : cm.getActiveNetworkInfo();
            boolean networkOk = info != null && info.isConnected();
            if (networkOk && channelsReady()) {
                return true;
            }
            Thread.sleep(800);
        }
        return false;
    }

    private boolean channelsReady() {
        try {
            JSONObject root = httpJson(HEALTH_URL, 1500);
            return root != null && root.optBoolean("ok", false) && root.optInt("channels_cached", 0) > 0;
        } catch (Throwable e) {
            return false;
        }
    }

    private String readBootGuard() {
        try {
            JSONObject root = httpJson(CONFIG_URL, 1500);
            if (root != null) {
                String v = root.optString("boot_guard", "auto");
                if ("off".equals(v) || "warm".equals(v) || "auto".equals(v)) return v;
            }
        } catch (Throwable ignored) {
        }
        return "auto";
    }

    private JSONObject fetchStatus() {
        try {
            return httpJson(STATUS_URL, 900);
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean hasClientSession(JSONObject root) {
        try {
            if (root == null) return false;
            JSONArray sessions = root.optJSONArray("sessions");
            if (sessions == null) return false;
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (s != null && !s.optBoolean("stopped", false)
                        && s.optInt("client_idle_s", 9999) <= 10) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean isPlaying(JSONObject root) {
        try {
            if (root == null) return false;
            JSONArray sessions = root.optJSONArray("sessions");
            if (sessions == null) return false;
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (s == null || s.optBoolean("stopped", false)) continue;
                int idle = s.optInt("idle_s", 999);
                int clientIdle = s.optInt("client_idle_s", 9999);
                int segments = s.optInt("segments", 0);
                int freshAge = s.optInt("last_new_segment_age_s", 999);
                // 必须是电视播放器真实请求过（client_idle_s），后台预热不算起播。
                if (idle <= 15 && clientIdle <= 8 && segments >= 2 && freshAge <= 15) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean waitPlaying(int seconds) throws InterruptedException {
        for (int i = 0; i < seconds; i++) {
            Thread.sleep(1000);
            if (isPlaying(fetchStatus())) return true;
        }
        return false;
    }

    private JSONObject httpJson(String url, int timeoutMs) {
        HttpURLConnection conn = null;
        BufferedReader reader = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() != 200) return null;
            reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            return new JSONObject(sb.toString());
        } catch (Throwable e) {
            return null;
        } finally {
            if (reader != null) try { reader.close(); } catch (Throwable ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
