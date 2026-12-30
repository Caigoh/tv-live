package com.github.caigoh.mytvhybrid.bridge;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Map;

/**
 * JS 与原生层通信协议常量。
 * 主通道采用虚拟 HTTP 主机（http://mytvhybrid.local/...）保证 100% 触发 onLoadRequest，
 * 同时兼容 mytvhybrid:// 自定义 scheme。
 */
public final class BridgeProtocol {
    public static final String SCHEME = "mytvhybrid";
    /** 主通道：虚拟 http 主机，保证 Gecko 100% 触发 onLoadRequest 而不弹外部协议 */
    public static final String BRIDGE_HOST_PREFIX = "http://mytvhybrid.local/";

    private BridgeProtocol() {
    }

    public static Map<String, String> parseQuery(String uriText) {
        Map<String, String> map = new HashMap<>();
        if (uriText == null) {
            return map;
        }
        int q = uriText.indexOf('?');
        if (q < 0 || q >= uriText.length() - 1) {
            return map;
        }
        String query = uriText.substring(q + 1);
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = urlDecode(pair.substring(0, eq));
            String v = urlDecode(pair.substring(eq + 1));
            map.put(k, v);
        }
        return map;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    public static String quote(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                default:
                    if (c < 32) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
