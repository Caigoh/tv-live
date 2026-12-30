package com.tianci.tv.openepg.ysettings;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;
import org.json.JSONObject;

/**
 * 通过反射调用宿主的原生频道/系统 API，避免把宿主实现类打进插件 DEX。
 * 只用公开的 SkyTvEPGApi.getChannelList(Source) 与 SkyTvSystemApi.switchChannel(Channel)。
 */
final class ChannelListNativeApi {
    private ChannelListNativeApi() {}

    /**
     * 直接用当前 IPTV 源里的频道构造原生 Channel 并切台。
     * 原生 EPG 进程会缓存启动时的旧频道列表（曾出现界面 225 个、原生只有 117 个），
     * 按名字查旧库会报“原生频道库没有找到”；IPLive 插件实际只读取 Channel.liveOnlineResourceList，
     * 所以这里用当前频道序号/名称/代理 URL 构造对象即可切台，同时序号与 epg.db 的 ch_id 对齐。
     */
    /** 切台前请本机代理预热目标频道首片；失败或关闭时直接忽略，不阻塞切台。 */
    static void prewarm(String channelId) {
        if (channelId == null || channelId.length() == 0) return;
        HttpURLConnection conn = null;
        try {
            String url = "http://127.0.0.1:21088/api/native/prewarm?channel_id="
                    + URLEncoder.encode(channelId, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(9000);
            conn.setRequestMethod("GET");
            conn.getResponseCode();
            if (conn.getInputStream() != null) conn.getInputStream().close();
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 切台前向本机服务确认 4K/8K 兼容策略：play 直接播、redirect 改播降级频道、block 阻止切台。 */
    static JSONObject resolveChannel(String channelId) throws Exception {
        if (channelId == null || channelId.length() == 0) return null;
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String url = "http://127.0.0.1:21088/api/native/resolve?channel_id="
                    + URLEncoder.encode(channelId, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(3000);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String text = bos.toString("UTF-8");
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            return new JSONObject(text);
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 换线路后直接重切当前频道，让原生播放器重新拉本机代理的新线路。
     * 不走 CH+ / CH-，避免老电视时序错位时跳到相邻频道。
     */
    static boolean reloadCurrentChannel(Object context, String channelId, String channelName) throws Exception {
        ChannelListData data = ChannelListData.load();
        ChannelListData.ChannelItem item = data.findById(channelId);
        if (item == null) item = data.findByName(channelName);
        if (item == null) throw new IllegalStateException("频道列表里没有找到当前频道");
        Object listener = listenerOf(context);
        if (listener == null) throw new IllegalStateException("缺少 OpenEPG 上下文");
        prewarm(channelId);
        return switchChannelByItem(listener, item);
    }

    static boolean switchChannelByItem(Object listener, ChannelListData.ChannelItem item) throws Exception {
        if (listener == null) throw new IllegalStateException("缺少 OpenEPG 上下文");
        if (item == null) throw new IllegalStateException("频道为空");
        Object sysApi = newApi("com.tianci.tv.api.system.SkyTvSystemApi", listener);
        Object channel = buildLiveChannel(item);
        Class<?> channelCls = Class.forName("com.tianci.tv.define.object.Channel");
        Method switchMethod = sysApi.getClass().getMethod("switchChannel", channelCls);
        Object ret = switchMethod.invoke(sysApi, channel);
        return ret instanceof Boolean && ((Boolean) ret).booleanValue();
    }

    private static Object buildLiveChannel(ChannelListData.ChannelItem item) throws Exception {
        Class<?> channelCls = Class.forName("com.tianci.tv.define.object.Channel");
        Object ch = channelCls.getConstructor(String.class, String.class)
                .newInstance(String.valueOf(item.seq), item.name);
        Class<?> sourceCls = Class.forName("com.tianci.tv.define.object.Source");
        Object ipLive = sourceCls.getMethod("IPLive").invoke(null);
        setField(ch, "source", ipLive);
        setIntField(ch, "service_id", item.seq);
        setIntField(ch, "ch_type", 5180001);
        setIntField(ch, "index", item.seq);
        setField(ch, "icon", item.logo);
        setField(ch, "search_key_word", item.name);
        setField(ch, "bSkip", Boolean.FALSE);
        setField(ch, "invalid", Boolean.FALSE);
        String proxyUrl = "http://127.0.0.1:21088/live/" + item.id + ".m3u8";
        Class<?> resCls = Class.forName("com.tianci.tv.define.object.OnlineResource");
        Object res = resCls.getConstructor(String.class, String.class).newInstance("线路1", proxyUrl);
        java.lang.reflect.Field listF = channelCls.getField("liveOnlineResourceList");
        Object rawList = listF.get(ch);
        List<Object> list;
        if (rawList instanceof List) {
            list = (List<Object>) rawList;
            list.clear();
        } else {
            list = new java.util.ArrayList<Object>();
            listF.set(ch, list);
        }
        list.add(res);
        channelCls.getMethod("setObject", Object.class).invoke(ch, proxyUrl + "#");
        return ch;
    }

    private static void setField(Object obj, String name, Object value) {
        try {
            java.lang.reflect.Field f = obj.getClass().getField(name);
            f.set(obj, value);
        } catch (Throwable ignored) {
        }
    }

    private static void setIntField(Object obj, String name, int value) {
        try {
            java.lang.reflect.Field f = obj.getClass().getField(name);
            f.setInt(obj, value);
        } catch (Throwable ignored) {
        }
    }

    static boolean switchChannelByName(Object listener, String targetName) throws Exception {
        if (listener == null) throw new IllegalStateException("缺少 OpenEPG 上下文");
        Class<?> sourceCls = Class.forName("com.tianci.tv.define.object.Source");
        Object ipLive = sourceCls.getMethod("IPLive").invoke(null);
        Object epgApi = newApi("com.tianci.tv.api.epg.SkyTvEPGApi", listener);
        Object rawList = epgApi.getClass().getMethod("getChannelList", sourceCls).invoke(epgApi, ipLive);
        if (!(rawList instanceof List)) throw new IllegalStateException("原生频道库为空");
        List<?> nativeChannels = (List<?>) rawList;
        Object target = pickChannel(nativeChannels, targetName);
        Object sysApi = newApi("com.tianci.tv.api.system.SkyTvSystemApi", listener);
        Class<?> channelCls = Class.forName("com.tianci.tv.define.object.Channel");
        Method switchMethod = sysApi.getClass().getMethod("switchChannel", channelCls);
        if (target == null) {
            throw new IllegalStateException("原生频道库没有找到 " + targetName + "（共 " + nativeChannels.size() + " 个）");
        }
        Object ret = switchMethod.invoke(sysApi, target);
        return ret instanceof Boolean && ((Boolean) ret).booleanValue();
    }

    private static Object newApi(String className, Object listener) throws Exception {
        Class<?> cls = Class.forName(className);
        for (Constructor<?> ctor : cls.getConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 1 && params[0].isInstance(listener)) {
                return ctor.newInstance(listener);
            }
        }
        throw new IllegalStateException("无法创建 " + className);
    }

    private static Object pickChannel(List<?> list, String targetName) throws Exception {
        String want = normalize(targetName);
        Object firstMatch = null;
        for (Object ch : list) {
            if (ch == null) continue;
            String name = stringField(ch, "name");
            String display = stringField(ch, "displayName");
            if (targetName.equals(name) || targetName.equals(display)) return ch;
            String norm = normalize(name);
            if (norm.length() == 0) norm = normalize(display);
            if (norm.equals(want)) firstMatch = ch;
        }
        return firstMatch;
    }

    private static String stringField(Object obj, String field) {
        try {
            java.lang.reflect.Field f = obj.getClass().getField(field);
            Object v = f.get(obj);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 宿主运行时 listener 字段类型与编译桩不同，必须按字段名反射读取，避免 NoSuchFieldError。 */
    static Object listenerOf(Object context) {
        if (context == null) return null;
        Class<?> cls = context.getClass();
        while (cls != null) {
            try {
                java.lang.reflect.Field f = cls.getDeclaredField("listener");
                f.setAccessible(true);
                return f.get(context);
            } catch (Throwable ignored) {
                cls = cls.getSuperclass();
            }
        }
        return null;
    }

    private static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        String up = s.toUpperCase();
        for (int i = 0; i < up.length(); i++) {
            char c = up.charAt(i);
            if (Character.isWhitespace(c) || c == '-' || c == '_') continue;
            sb.append(c);
        }
        String n = sb.toString();
        if (n.endsWith("高清")) n = n.substring(0, n.length() - 2);
        if (n.endsWith("HD")) n = n.substring(0, n.length() - 2);
        return n;
    }

    static boolean focusSidebarApp(Object launcher, Object targetApp) {
        if (launcher == null || targetApp == null) return false;
        try {
            Class<?> appCls = Class.forName("com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp");
            Method m = launcher.getClass().getMethod("requestFocusTo", appCls);
            m.invoke(launcher, targetApp);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void finishOpenEpg() {
        try {
            if (com.tianci.openepg.OpenEPGActivity.activity != null) {
                com.tianci.openepg.OpenEPGActivity.activity.finish();
            }
        } catch (Throwable ignored) {
        }
    }
}