package com.github.caigoh.mytvhybrid.store;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * 本地数据持久化：收藏、最近观看、设置项全部保存在电视本机 filesDir。
 * 软路由只提供无状态辅助算力，不承担用户数据存储。
 * 写入采用 .tmp 临时文件改名，避免中途断电产生半个 JSON 损坏文件。
 */
public class LocalStore {
    private static final String FILE_NAME = "hybrid_store.json";
    private static final LocalStore INSTANCE = new LocalStore();

    private final Object lock = new Object();
    private JSONObject cache;

    public static LocalStore get() {
        return INSTANCE;
    }

    private JSONObject load(Context ctx) {
        if (cache != null) {
            return cache;
        }
        File f = new File(ctx.getFilesDir(), FILE_NAME);
        if (f.exists() && f.length() < 2 * 1024 * 1024) {
            try {
                byte[] buf = new byte[(int) f.length()];
                FileInputStream in = new FileInputStream(f);
                try {
                    int read = 0;
                    while (read < buf.length) {
                        int n = in.read(buf, read, buf.length - read);
                        if (n < 0) {
                            break;
                        }
                        read += n;
                    }
                } finally {
                    in.close();
                }
                cache = new JSONObject(new String(buf, "UTF-8"));
                return cache;
            } catch (Exception ignored) {
            }
        }
        cache = defaultRoot();
        return cache;
    }

    private JSONObject defaultRoot() {
        JSONObject root = new JSONObject();
        try {
            root.put("settings", defaultSettings());
            root.put("favorites", new org.json.JSONArray());
            root.put("history", new org.json.JSONArray());
        } catch (JSONException ignored) {
        }
        return root;
    }

    public JSONObject defaultSettings() {
        JSONObject s = new JSONObject();
        try {
            s.put("routerBaseUrl", "http://192.168.2.1:21088");
            s.put("upstreamM3u", "http://192.168.2.1:21029/m3u");
            s.put("bootAutoStart", false);
            s.put("autoPlayLast", true);
            s.put("decodeMode", "auto");
        } catch (JSONException ignored) {
        }
        return s;
    }

    public JSONObject getState(Context ctx) {
        synchronized (lock) {
            return load(ctx);
        }
    }

    public void saveSettings(Context ctx, JSONObject settings) {
        synchronized (lock) {
            try {
                JSONObject root = load(ctx);
                root.put("settings", settings);
                persist(ctx, root);
            } catch (JSONException ignored) {
            }
        }
    }

    public void saveLocalData(Context ctx, String key, org.json.JSONArray arr) {
        synchronized (lock) {
            try {
                JSONObject root = load(ctx);
                root.put(key, arr);
                persist(ctx, root);
            } catch (JSONException ignored) {
            }
        }
    }

    public void setBootAutoStart(Context ctx, boolean enabled) {
        synchronized (lock) {
            try {
                JSONObject root = load(ctx);
                JSONObject settings = root.optJSONObject("settings");
                if (settings == null) {
                    settings = defaultSettings();
                    root.put("settings", settings);
                }
                settings.put("bootAutoStart", enabled);
                root.put("settings", settings);
                persist(ctx, root);
            } catch (JSONException ignored) {
            }
        }
    }

    public boolean isBootAutoStart(Context ctx) {
        synchronized (lock) {
            return load(ctx).optJSONObject("settings") != null
                    && load(ctx).optJSONObject("settings").optBoolean("bootAutoStart", false);
        }
    }

    private void persist(Context ctx, JSONObject root) {
        File target = new File(ctx.getFilesDir(), FILE_NAME);
        File tmp = new File(ctx.getFilesDir(), FILE_NAME + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(root.toString().getBytes("UTF-8"));
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (target.exists()) {
                target.delete();
            }
            tmp.renameTo(target);
        } catch (IOException ignored) {
        }
    }
}
