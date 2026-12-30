package com.github.caigoh.mytvhybrid.player;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.view.SurfaceHolder;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 原生硬件解码播放器（起点默认实现：系统 MediaPlayer，原生硬解 H.264）。
 * 设计上以单一路流地址为输入：当 decodeMode 需要软路由转流时，
 * 上层传入软路由辅助后端给出的流地址即可复用同一播放管线。
 */
public class PlayerController implements SurfaceHolder.Callback {
    public interface Listener {
        void onVideoEvent(String event, String detail);
    }

    private final Context context;
    private final Listener listener;
    private MediaPlayer player;
    private SurfaceHolder holder;
    private String currentUrl;
    private Map<String, String> headers;

    public PlayerController(Context ctx, Listener l) {
        this.context = ctx.getApplicationContext();
        this.listener = l;
    }

    public void attachHolder(SurfaceHolder h) {
        holder = h;
        if (holder != null) {
            holder.addCallback(this);
        }
    }

    public void surfaceCreated(SurfaceHolder holder) {
        this.holder = holder;
        if (currentUrl != null) {
            startInternal(currentUrl);
        }
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    public void surfaceDestroyed(SurfaceHolder holder) {
        stopInternal();
        this.holder = null;
    }

    public void play(List<String> candidates, int index) {
        if (candidates == null || candidates.isEmpty()) {
            notifyEvent("error", "该频道暂无可用线路");
            return;
        }
        int idx = Math.max(0, Math.min(index, candidates.size() - 1));
        playUrl(candidates.get(idx));
    }

    public void playUrl(String url) {
        currentUrl = url;
        headers = new HashMap<>();
        headers.put("User-Agent", "MyTV-Hybrid/0.1");
        if (holder != null) {
            startInternal(url);
        }
    }

    private void startInternal(String url) {
        stopInternal();
        try {
            player = new MediaPlayer();
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setScreenOnWhilePlaying(true);
            if (holder != null) {
                player.setDisplay(holder);
            }
            player.setDataSource(context, Uri.parse(url), headers);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    mp.start();
                    notifyEvent("playing", currentUrl);
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    notifyEvent("error", "播放解码错误 what=" + what + " extra=" + extra);
                    return true;
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    notifyEvent("ended", currentUrl);
                }
            });
            notifyEvent("loading", url);
            player.prepareAsync();
        } catch (IOException e) {
            notifyEvent("error", "无法打开流地址: " + e.getMessage());
        }
    }

    public void stop() {
        currentUrl = null;
        stopInternal();
    }

    private void stopInternal() {
        if (player != null) {
            try {
                player.reset();
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    public void release() {
        stop();
        if (holder != null) {
            holder.removeCallback(this);
            holder = null;
        }
    }

    private void notifyEvent(String event, String detail) {
        if (listener != null) {
            listener.onVideoEvent(event, detail);
        }
    }
}
