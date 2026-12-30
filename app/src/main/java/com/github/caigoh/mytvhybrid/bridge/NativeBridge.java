package com.github.caigoh.mytvhybrid.bridge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.github.caigoh.mytvhybrid.boot.BootChannelManager;
import com.github.caigoh.mytvhybrid.core.RustCoreBridge;
import com.github.caigoh.mytvhybrid.net.RouterClient;
import com.github.caigoh.mytvhybrid.player.PlayerController;
import com.github.caigoh.mytvhybrid.store.LocalStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 原生桥分发器：由本机回环服务 LocalWebServer 的 /api/invoke 调用，结果直接作为 HTTP 响应返回。
 * 原生 -> 前端事件走 /api/events 增量队列（无需 javascript: 注入）。
 */
public class NativeBridge {
    public interface Host {
        void setWebUiVisible(boolean visible);

        void requestExit();
    }

    public interface ResultCallback {
        void onResult(String resultJson, String error);
    }

    private static final String TAG = "MHBridge";
    private static final int MAX_EVENTS = 64;

    private final Context context;
    private final Host host;
    private final LocalStore store = LocalStore.get();
    private final RouterClient routerClient = new RouterClient();
    private final PlayerController player;
    private final BootChannelManager bootManager = new BootChannelManager();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Event> events = new ArrayList<>();
    private long eventSeq = 0;

    private static final class Event {
        final long id;
        final String name;
        final String detail;

        Event(long id, String name, String detail) {
            this.id = id;
            this.name = name;
            this.detail = detail;
        }
    }

    public NativeBridge(Context ctx, Host host, PlayerController player) {
        this.context = ctx.getApplicationContext();
        this.host = host;
        this.player = player;
    }

    public void invoke(final String action, final String payload, final ResultCallback cb) {
        Runnable task = new Runnable() {
            @Override
            public void run() {
                dispatch(action == null ? "" : action, payload == null ? "{}" : payload, cb);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            mainHandler.post(task);
        }
    }

    private void dispatch(final String action, String payload, final ResultCallback cb) {
        try {
            JSONObject p = new JSONObject(payload == null || payload.length() == 0 ? "{}" : payload);
            if ("getState".equals(action)) {
                cb.onResult(store.getState(context).toString(), null);
            } else if ("saveSettings".equals(action)) {
                store.saveSettings(context, p);
                cb.onResult("{\"ok\":true}", null);
            } else if ("saveLocalData".equals(action)) {
                store.saveLocalData(context, p.getString("key"), p.getJSONArray("value"));
                cb.onResult("{\"ok\":true}", null);
            } else if ("fetchRouter".equals(action)) {
                String base = p.optString("routerBaseUrl", "");
                if (base.length() == 0) {
                    JSONObject settings = store.getState(context).optJSONObject("settings");
                    base = settings == null ? "" : settings.optString("routerBaseUrl");
                }
                String path = p.optString("path", "/api/channels");
                routerClient.get(base, path, new RouterClient.Callback() {
                    @Override
                    public void onResult(String jsonText, String error) {
                        cb.onResult(jsonText, error);
                    }
                });
            } else if ("play".equals(action)) {
                JSONArray arr = p.optJSONArray("urls");
                List<String> urls = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        urls.add(arr.optString(i));
                    }
                }
                host.setWebUiVisible(false);
                player.play(urls, p.optInt("index", 0));
                cb.onResult("{\"ok\":true}", null);
            } else if ("stopPlayer".equals(action)) {
                player.stop();
                host.setWebUiVisible(true);
                cb.onResult("{\"ok\":true}", null);
            } else if ("showWebUi".equals(action)) {
                host.setWebUiVisible(true);
                cb.onResult("{\"ok\":true}", null);
            } else if ("coreInfo".equals(action)) {
                cb.onResult(RustCoreBridge.info().toString(), null);
            } else if ("parseXmltv".equals(action)) {
                final JSONObject params = p;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final String out = RustCoreBridge.parseXmltv(params).toString();
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    cb.onResult(out, null);
                                }
                            });
                        } catch (final Exception e) {
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    cb.onResult(null, e.getMessage() == null ? "解析失败" : e.getMessage());
                                }
                            });
                        }
                    }
                }, "mytv-xmltv").start();
            } else if ("bootStatus".equals(action)) {
                bootManager.status(context, new BootChannelManager.Callback() {
                    @Override
                    public void onResult(String json, String error) {
                        cb.onResult(json, error);
                    }
                });
            } else if ("setBootIptv".equals(action)) {
                boolean enabled = p.optBoolean("enabled", false);
                boolean setHd = p.optBoolean("setHdChannel", true);
                bootManager.apply(context, enabled, setHd, new BootChannelManager.Callback() {
                    @Override
                    public void onResult(String json, String error) {
                        cb.onResult(json, error);
                    }
                });
            } else if ("exitApp".equals(action)) {
                cb.onResult("{\"ok\":true}", null);
                host.requestExit();
            } else {
                cb.onResult(null, "未知桥接方法: " + action);
            }
        } catch (Exception e) {
            Log.w(TAG, "dispatch error: " + action, e);
            cb.onResult(null, e.getMessage() == null ? "执行异常" : e.getMessage());
        }
    }

    public void emit(String event, String detailText) {
        synchronized (events) {
            eventSeq++;
            events.add(new Event(eventSeq, event == null ? "" : event, detailText == null ? "" : detailText));
            while (events.size() > MAX_EVENTS) {
                events.remove(0);
            }
            events.notifyAll();
        }
    }

    public JSONObject pollEvents(long since) {
        JSONObject out = new JSONObject();
        JSONArray arr = new JSONArray();
        long next;
        synchronized (events) {
            for (Event e : events) {
                if (e.id > since) {
                    try {
                        JSONObject o = new JSONObject();
                        o.put("id", e.id);
                        o.put("event", e.name);
                        o.put("detail", e.detail);
                        arr.put(o);
                    } catch (Exception ignored) {
                    }
                }
            }
            next = eventSeq;
        }
        try {
            out.put("ok", true);
            out.put("next", next);
            out.put("events", arr);
        } catch (Exception ignored) {
        }
        return out;
    }

    public void release() {
        routerClient.shutdown();
        bootManager.shutdown();
    }
}
