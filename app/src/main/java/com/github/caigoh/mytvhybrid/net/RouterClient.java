package com.github.caigoh.mytvhybrid.net;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 软路由辅助接口客户端。
 * 所有 HTTP 拉取在原生 Java 层执行，再回调给前端渲染，
 * 避免浏览器内跨域(CORS)与证书握手限制。
 */
public class RouterClient {
    public interface Callback {
        void onResult(String jsonText, String error);
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public void get(final String baseUrl, final String path, final Callback cb) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                String text = null;
                String err = null;
                try {
                    String url = baseUrl.replaceAll("/+$", "") + path;
                    text = httpGet(url);
                } catch (Exception e) {
                    String m = e.getMessage();
                    err = (m == null || m.length() == 0) ? e.getClass().getSimpleName() : m;
                }
                final String finalText = text;
                final String finalErr = err;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onResult(finalText, finalErr);
                    }
                });
            }
        });
    }

    private String httpGet(String urlText) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlText).openConnection();
        try {
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "MyTV-Hybrid/0.1 (Android)");
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                try {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                } finally {
                    reader.close();
                }
            }
            if (code < 200 || code >= 300) {
                throw new Exception("软路由返回状态码 " + code);
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
