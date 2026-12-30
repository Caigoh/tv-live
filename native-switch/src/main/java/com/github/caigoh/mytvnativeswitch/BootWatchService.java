package com.github.caigoh.mytvnativeswitch;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 开机首连守护：
 * 1) 等网络和本机服务频道缓存就绪（agent 已在启动时预加载/预热上次频道）；
 * 2) 检测代理是否已有电视的播放请求；有则不动，避免误切正在播的画面；
 * 3) 若开机后仍停在无信号，只在 IP直播源内发送 CH+ 让原生播放器重新切台/起流，不切到其他信号源。
 * 行为由直播设置里的“开机防无信号”控制：auto 自动重试 / warm 只预加载 / off 关闭。
 */
public class BootWatchService extends Service {
    private static final String API_BASE = "http://127.0.0.1:21088";
    private static final String STATUS_URL = API_BASE + "/api/proxy/status";
    private static final String HEALTH_URL = API_BASE + "/health";
    private static final String CONFIG_URL = API_BASE + "/api/native/config";
    private static final String CHANNELS_URL = API_BASE + "/api/channels";
    private static final String STATE_DIR = "/data/local/mytv_native_switch/state";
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
            long t0 = System.currentTimeMillis();
            if (!waitForReady(90000)) {
                BootTrace.log(app, "waitForReady timeout (" + (System.currentTimeMillis() - t0) + "ms)");
                return;
            }
            BootTrace.log(app, "ready in " + (System.currentTimeMillis() - t0) + "ms");
            String mode = readBootGuard();
            BootTrace.log(app, "mode=" + mode);
            if ("off".equals(mode)) return;
            String bootChannel = readBootChannel();
            BootTrace.log(app, "boot_channel=" + bootChannel);
            int targetIndex = -1;
            String targetId = null;
            int channelCount = 0;
            if ("last".equals(bootChannel)) {
                targetId = readLastChannelId();
                channelCount = fetchChannelCount();
                if (targetId != null && channelCount > 0) {
                    targetIndex = findChannelIndex(targetId);
                }
                BootTrace.log(app, "last_target=" + targetId + " index=" + targetIndex + "/" + channelCount);
            }

            Thread.sleep(300);
            JSONObject status = fetchStatus();
            BootTrace.log(app, "status=" + (status == null ? "null" : "ok"));
            if (targetIndex > 0 && isPlaying(status) && targetAlreadyPlaying(targetId)) {
                BootTrace.log(app, "already playing last channel");
                return;
            }
            if (isPlaying(status) && targetIndex <= 0) {
                BootTrace.log(app, "already playing");
                return;
            }
            if ("warm".equals(mode)) {
                BootTrace.log(app, "warm mode: preload only");
                return;
            }
            // 如果电视已经向代理发过请求、只是还在缓冲，先等它自然出画面，避免误切。
            if (hasClientSession(status) && targetIndex <= 0) {
                BootTrace.log(app, "session exists, wait playing");
                if (waitPlaying(12000)) {
                    BootTrace.log(app, "playing after wait");
                    return;
                }
            }

            // 只有用户明确选了“跟随直播助手上次频道”且目标不是默认首频道时，才按序号在
            // IP直播源内用 CH+/CH- 切到目标频道（不切其他信号源）；否则保持原逻辑 CH+→CH- 重试。
            if (targetIndex > 0) {
                for (int attempt = 1; attempt <= 2; attempt++) {
                    BootTrace.log(app, "switch to last channel attempt " + attempt + " index=" + targetIndex + "/" + channelCount);
                    if (switchToIndex(targetIndex, channelCount)) {
                        if (waitPlaying(10)) {
                            BootTrace.log(app, "playing last channel after switch attempt " + attempt);
                            return;
                        }
                    }
                    BootTrace.log(app, "last channel attempt " + attempt + " not playing yet");
                }
                BootTrace.log(app, "last channel failed, fallback to native retune");
            }
            // 始终停留在 IP直播源内重试：CH+ 再 CH-，回到原频道并让原生播放器重新拉本机代理，
            // 不切到模拟电视或其他输入源，避免出现切换信号源画面。
            for (int attempt = 1; attempt <= 4; attempt++) {
                BootTrace.log(app, "trigger CH+/CH- attempt " + attempt);
                pressKey(166);
                Thread.sleep(650);
                pressKey(167);
                if (waitPlaying(8)) {
                    BootTrace.log(app, "playing after retune attempt " + attempt);
                    return;
                }
                BootTrace.log(app, "attempt " + attempt + " not playing yet");
            }
            BootTrace.log(app, "all retries finished, still no playback");
        } catch (Throwable e) {
            BootTrace.log(app, "watch error: " + e);
        } finally {
            ACTIVE.set(false);
            stopSelf();
        }
    }

    private void pressKey(int keyCode) throws Exception {
        LocalAdbShell.exec("input keyevent " + keyCode, 4000);
        Thread.sleep(200);
    }

    /** 向 SkyLauncher 发原生换台热键广播（166=上，167=下），比每次起 input 进程快。 */
    private void sendHotKey(int specialKey) throws Exception {
        Intent i = new Intent("com.android.sky.SendHotKey");
        i.putExtra("specialKey", specialKey);
        sendBroadcast(i);
        Thread.sleep(350);
    }

    /**
     * 从原生启动首频道（序号 0）按最短环绕路径切到 targetIndex。
     * 频道列表首尾可循环：CH+ 从 0 走到 1..；CH- 从 0 包到最后一个。
     */
    private boolean switchToIndex(int targetIndex, int total) throws Exception {
        if (targetIndex <= 0 || total <= 0 || targetIndex >= total) return false;
        int forward = targetIndex;
        int backward = total - targetIndex;
        boolean useUp = forward <= backward;
        int steps = useUp ? forward : backward;
        BootTrace.log(getApplicationContext(), "nav " + (useUp ? "CH+" : "CH-") + " steps=" + steps);
        for (int i = 0; i < steps; i++) {
            sendHotKey(useUp ? 166 : 167);
        }
        Thread.sleep(600);
        return true;
    }

    private String readBootChannel() {
        try {
            JSONObject root = httpJson(CONFIG_URL, 1500);
            if (root != null) {
                String v = root.optString("boot_channel", "native");
                if ("native".equals(v) || "last".equals(v)) return v;
            }
        } catch (Throwable ignored) {
        }
        return "native";
    }

    private String readLastChannelId() {
        String cid = readChannelIdFrom(new File(STATE_DIR, "last_channel.json"));
        if (cid != null) return cid;
        return readChannelIdFrom(new File(STATE_DIR, "playback.json"));
    }

    private String readChannelIdFrom(File f) {
        try {
            String text = readFileText(f);
            if (text == null) return null;
            JSONObject j = new JSONObject(text);
            String id = j.optString("channel_id", "");
            return id.length() > 0 ? id : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private String readFileText(File f) {
        FileInputStream in = null;
        try {
            if (!f.exists()) return null;
            in = new FileInputStream(f);
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
            return sb.toString();
        } catch (Throwable e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private int fetchChannelCount() {
        JSONArray arr = fetchChannels();
        return arr == null ? 0 : arr.length();
    }

    private int findChannelIndex(String channelId) {
        JSONArray arr = fetchChannels();
        if (arr == null) return -1;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && channelId.equals(o.optString("id", ""))) return i;
        }
        return -1;
    }

    private JSONArray fetchChannels() {
        try {
            // 优先读本地频道缓存文件（与 /api/channels 同序），开机时毫秒级取到，避免 HTTP 拉全量频道慢。
            String text = readFileText(new File(STATE_DIR, "channels_cache.json"));
            if (text != null && text.length() > 0) {
                JSONArray cached = new JSONArray(text);
                if (cached.length() > 0) return cached;
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONObject root = httpJson(CHANNELS_URL, 2000);
            if (root == null) return null;
            JSONArray arr = root.optJSONArray("channels");
            if (arr == null) arr = root.optJSONArray("data");
            if (arr == null && root.has("id")) arr = new JSONArray().put(root);
            return arr;
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean targetAlreadyPlaying(String targetId) {
        try {
            String cur = readChannelIdFrom(new File(STATE_DIR, "playback.json"));
            return targetId != null && targetId.equals(cur);
        } catch (Throwable e) {
            return false;
        }
    }

    private boolean waitForReady(long timeoutMs) throws InterruptedException {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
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
