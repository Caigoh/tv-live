package com.github.caigoh.mytvhybrid.web;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.github.caigoh.mytvhybrid.bridge.NativeBridge;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 本机回环 Web 服务：把 assets/web 以显式 UTF-8 提供给 GeckoView，并承载 /api/invoke 与 /api/events。
 * 替代旧版 iframe + javascript: 桥：不再出现 20 秒超时，也不会把 UTF-8 页面误按 GBK 解码。
 */
public class LocalWebServer {
    private static final String TAG = "MHWebServer";
    private static final int MAX_BODY = 2 * 1024 * 1024;

    private final Context context;
    private final NativeBridge bridge;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;
    private int port;

    public LocalWebServer(Context ctx, NativeBridge bridge) {
        this.context = ctx.getApplicationContext();
        this.bridge = bridge;
    }

    public synchronized int start() throws IOException {
        if (running) {
            return port;
        }
        serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        serverSocket.setReuseAddress(true);
        port = serverSocket.getLocalPort();
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "mytv-web-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        Log.i(TAG, "local web server started on 127.0.0.1:" + port);
        return port;
    }

    public int getPort() {
        return port;
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        acceptThread = null;
    }

    private void acceptLoop() {
        while (running) {
            Socket socket = null;
            try {
                socket = serverSocket.accept();
                socket.setSoTimeout(8000);
                handleConnection(socket);
            } catch (Exception e) {
                if (running) {
                    Log.w(TAG, "connection error: " + e.getMessage());
                }
            } finally {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private void handleConnection(Socket socket) throws IOException {
        BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
        OutputStream out = socket.getOutputStream();
        String requestLine = readLine(in);
        if (requestLine == null || requestLine.length() == 0) {
            return;
        }
        Map<String, String> headers = new HashMap<>();
        String line;
        while ((line = readLine(in)) != null && line.length() > 0) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                headers.put(line.substring(0, colon).trim().toLowerCase(), line.substring(colon + 1).trim());
            }
        }
        int contentLength = 0;
        try {
            String cl = headers.get("content-length");
            if (cl != null) {
                contentLength = Integer.parseInt(cl);
            }
        } catch (NumberFormatException ignored) {
        }
        if (contentLength < 0 || contentLength > MAX_BODY) {
            sendJson(out, 413, "{\"ok\":false,\"error\":\"请求过大\"}");
            return;
        }
        byte[] body = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
            int n = in.read(body, read, contentLength - read);
            if (n < 0) {
                break;
            }
            read += n;
        }

        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            sendText(out, 400, "text/plain; charset=utf-8", "bad request");
            return;
        }
        String method = parts[0];
        String target = parts[1];
        String path = target;
        String query = "";
        int q = target.indexOf('?');
        if (q >= 0) {
            path = target.substring(0, q);
            query = target.substring(q + 1);
        }

        if ("/api/invoke".equals(path)) {
            if (!"POST".equals(method)) {
                sendJson(out, 405, "{\"ok\":false,\"error\":\"需要 POST\"}");
                return;
            }
            handleInvoke(out, new String(body, "UTF-8"));
        } else if ("/api/events".equals(path)) {
            handleEvents(out, query);
        } else if ("/api/ping".equals(path)) {
            sendJson(out, 200, "{\"ok\":true,\"service\":\"mytv-local-bridge\"}");
        } else if ("GET".equals(method)) {
            serveAsset(out, path);
        } else {
            sendText(out, 405, "text/plain; charset=utf-8", "method not allowed");
        }
    }

    private void handleInvoke(OutputStream out, String bodyText) throws IOException {
        String action;
        String payload = "{}";
        try {
            JSONObject req = new JSONObject(bodyText);
            action = req.optString("action", "");
            Object p = req.opt("payload");
            if (p instanceof JSONObject) {
                payload = p.toString();
            } else if (p instanceof String && ((String) p).length() > 0) {
                payload = (String) p;
            }
        } catch (Exception e) {
            sendJson(out, 400, "{\"ok\":false,\"error\":\"请求 JSON 无效\"}");
            return;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] resultHolder = new String[2];
        bridge.invoke(action, payload, new NativeBridge.ResultCallback() {
            @Override
            public void onResult(String resultJson, String error) {
                resultHolder[0] = resultJson;
                resultHolder[1] = error;
                latch.countDown();
            }
        });
        boolean done;
        try {
            done = latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            done = false;
        }
        JSONObject resp = new JSONObject();
        try {
            if (!done) {
                resp.put("ok", false);
                resp.put("error", "原生处理超时: " + action);
            } else if (resultHolder[1] != null) {
                resp.put("ok", false);
                resp.put("error", resultHolder[1]);
            } else {
                resp.put("ok", true);
                String r = resultHolder[0];
                if (r == null || r.length() == 0) {
                    resp.put("result", JSONObject.NULL);
                } else {
                    try {
                        Object parsed = new JSONTokener(r).nextValue();
                        resp.put("result", parsed);
                    } catch (Exception parseErr) {
                        resp.put("result", r);
                    }
                }
            }
        } catch (Exception e) {
            resp = new JSONObject();
            try {
                resp.put("ok", false);
                resp.put("error", "响应编码失败");
            } catch (Exception ignored) {
            }
        }
        sendJson(out, 200, resp.toString());
    }

    private void handleEvents(OutputStream out, String query) throws IOException {
        long since = 0;
        if (query != null) {
            String[] pairs = query.split("&");
            for (String pair : pairs) {
                int eq = pair.indexOf('=');
                if (eq > 0 && "since".equals(pair.substring(0, eq))) {
                    try {
                        since = Long.parseLong(pair.substring(eq + 1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        sendJson(out, 200, bridge.pollEvents(since).toString());
    }

    private void serveAsset(OutputStream out, String rawPath) throws IOException {
        String path;
        try {
            path = URLDecoder.decode(rawPath, "UTF-8");
        } catch (Exception e) {
            path = rawPath;
        }
        if (path == null || path.length() == 0 || "/".equals(path)) {
            path = "/index.html";
        }
        if (!path.startsWith("/") || path.contains("..")) {
            sendText(out, 403, "text/plain; charset=utf-8", "forbidden");
            return;
        }
        String assetPath = "web" + path;
        AssetManager assets = context.getAssets();
        InputStream assetIn = null;
        try {
            assetIn = assets.open(assetPath);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = assetIn.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            byte[] data = buf.toByteArray();
            String mime = mimeType(path);
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: ").append(mime).append("\r\n");
            head.append("Content-Length: ").append(data.length).append("\r\n");
            head.append("Cache-Control: no-cache\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("UTF-8"));
            out.write(data);
            out.flush();
        } catch (IOException e) {
            sendText(out, 404, "text/plain; charset=utf-8", "not found: " + path);
        } finally {
            if (assetIn != null) {
                try {
                    assetIn.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String mimeType(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "text/html; charset=utf-8";
        }
        if (lower.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (lower.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (lower.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml; charset=utf-8";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".woff2")) {
            return "font/woff2";
        }
        if (lower.endsWith(".woff")) {
            return "font/woff";
        }
        return "application/octet-stream";
    }

    private static void sendJson(OutputStream out, int code, String json) throws IOException {
        sendText(out, code, "application/json; charset=utf-8", json);
    }

    private static void sendText(OutputStream out, int code, String mime, String text) throws IOException {
        byte[] data = text.getBytes("UTF-8");
        String reason = code == 200 ? "OK" : (code == 404 ? "Not Found" : (code == 403 ? "Forbidden" : (code == 405 ? "Method Not Allowed" : (code == 413 ? "Payload Too Large" : "Bad Request"))));
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        head.append("Content-Type: ").append(mime).append("\r\n");
        head.append("Content-Length: ").append(data.length).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        out.write(data);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                buf.write(c);
            }
            if (buf.size() > 16384) {
                break;
            }
        }
        if (c < 0 && buf.size() == 0) {
            return null;
        }
        return new String(buf.toByteArray(), "UTF-8");
    }
}
