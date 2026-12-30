package com.github.caigoh.mytvhybrid;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import com.github.caigoh.mytvhybrid.bridge.NativeBridge;
import com.github.caigoh.mytvhybrid.player.PlayerController;
import com.github.caigoh.mytvhybrid.web.LocalWebServer;

import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;

/**
 * 入口 Activity：
 * 底层：原生 SurfaceView（本机硬解视频画面）
 * 上层：GeckoView 69 独立浏览器内核（渲染原版风格 Web UI）
 * 中间：LocalWebServer 把 assets/web 通过本机回环 HTTP 以 UTF-8 提供，并承载原生桥 API。
 * 使用回环 HTTP 而不是 resource:// + iframe/javascript: 注入，解决旧内核启动 40 秒卡顿与中文乱码。
 */
public class MainActivity extends Activity implements NativeBridge.Host, PlayerController.Listener {
    private GeckoView geckoView;
    private GeckoSession session;
    private GeckoRuntime runtime;
    private FrameLayout rootLayout;
    private PlayerController playerController;
    private NativeBridge bridge;
    private LocalWebServer webServer;
    private static final String TAG = "MyTVHybrid";
    private boolean pageRetried = false;
    private String entryUrl = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#111415"));
        setContentView(rootLayout);

        // 1. 底层原生视频 SurfaceView
        SurfaceView surfaceView = new SurfaceView(this);
        rootLayout.addView(surfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        playerController = new PlayerController(this, this);
        playerController.attachHolder(surfaceView.getHolder());

        // 2. 原生桥 + 本机回环 Web 服务（必须在加载页面前启动）
        bridge = new NativeBridge(this, this, playerController);
        webServer = new LocalWebServer(this, bridge);
        int port = 0;
        try {
            port = webServer.start();
        } catch (Exception e) {
            Log.e(TAG, "failed to start local web server", e);
        }
        entryUrl = "http://127.0.0.1:" + port + "/index.html?platform=native";

        // 3. 独立浏览器内核 GeckoView 69
        runtime = GeckoRuntime.getDefault(this);
        runtime.getSettings().setJavaScriptEnabled(true);
        session = new GeckoSession();
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStop(GeckoSession s, boolean success) {
                Log.i(TAG, "page stop success=" + success);
                if (!success && !pageRetried && entryUrl.length() > 0) {
                    pageRetried = true;
                    s.loadUri(entryUrl);
                }
            }
        });
        session.open(runtime);

        geckoView = new GeckoView(this);
        geckoView.setSession(session);
        geckoView.setBackgroundColor(Color.TRANSPARENT);
        geckoView.setFocusable(true);
        geckoView.setFocusableInTouchMode(true);
        rootLayout.addView(geckoView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 4. 全屏纯播放态的触摸拦截层：GeckoView 隐藏时触摸落在根布局，任意触摸唤醒面板
        rootLayout.setClickable(true);
        rootLayout.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (geckoView != null && geckoView.getVisibility() != View.VISIBLE) {
                    if (event.getAction() == MotionEvent.ACTION_DOWN) {
                        wakeUi("touch");
                    }
                    return true;
                }
                return false;
            }
        });

        if (port > 0) {
            session.loadUri(entryUrl);
        }
    }

    @Override
    public void setWebUiVisible(final boolean visible) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (geckoView != null) {
                    geckoView.setVisibility(visible ? View.VISIBLE : View.GONE);
                    if (visible) {
                        geckoView.requestFocus();
                    }
                }
            }
        });
    }

    @Override
    public void requestExit() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        });
    }

    @Override
    public void onVideoEvent(String event, String detail) {
        bridge.emit("playerEvent", event + "|" + (detail == null ? "" : detail));
    }

    /** 全屏纯播放态被按键或触摸唤醒时，恢复 Web UI 并通知前端弹出面板 */
    private void wakeUi(String source) {
        if (geckoView == null || geckoView.getVisibility() == View.VISIBLE) {
            return;
        }
        geckoView.setVisibility(View.VISIBLE);
        geckoView.requestFocus();
        bridge.emit("wakeOverlay", source);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // 全屏纯播放画面下（WebView 隐藏）：方向键/OK/菜单键唤醒控制面板；返回键唤醒并回退
        if (geckoView != null && geckoView.getVisibility() != View.VISIBLE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                wakeUi(String.valueOf(event.getKeyCode()));
            }
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
            bridge.emit("back", "");
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_UP) {
            bridge.emit("menu", "");
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        if (playerController != null) {
            playerController.release();
        }
        if (bridge != null) {
            bridge.release();
        }
        if (webServer != null) {
            webServer.stop();
        }
        if (session != null) {
            session.close();
            session = null;
        }
        super.onDestroy();
    }
}
