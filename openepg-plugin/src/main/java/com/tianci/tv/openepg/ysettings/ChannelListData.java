package com.tianci.tv.openepg.ysettings;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 频道列表数据：直接读取软路由 IPTV-API 的 /api/channels，
 * 分类顺序与 IPTV-API 频道分组保持一致，不在电视端写死分类。
 */
final class ChannelListData {
    static final String API_URL = "http://127.0.0.1:21088/api/channels";
    static final String ALL_GROUP = "所有频道";

    static final class ChannelItem {
        final String id;
        final String name;
        final String group;
        final String logo;
        /** 与 epg.db 中 channel.ch_id 对齐的 1-based 序号（列表顺序与同步写库顺序一致）。 */
        final int seq;

        ChannelItem(String id, String name, String group, String logo, int seq) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.group = group == null ? "" : group;
            this.logo = logo == null ? "" : logo;
            this.seq = seq;
        }
    }

    static final class GroupItem {
        final String name;
        final List<ChannelItem> channels = new ArrayList<ChannelItem>();

        GroupItem(String name) {
            this.name = name;
        }
    }

    /** 第一个永远是“所有频道”，其余全部来自 IPTV-API 的真实分组。 */
    final List<GroupItem> groups = new ArrayList<GroupItem>();

    static ChannelListData load() throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(API_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return parse(bos.toString("UTF-8"));
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (conn != null) conn.disconnect();
        }
    }

    static ChannelListData parse(String jsonText) throws Exception {
        JSONObject root = new JSONObject(jsonText);
        JSONArray arr = root.optJSONArray("channels");
        ChannelListData data = new ChannelListData();
        Map<String, GroupItem> byName = new LinkedHashMap<String, GroupItem>();
        if (arr != null) {
            int seq = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String name = o.optString("name", "").trim();
                if (name.length() == 0) continue;
                seq++;
                String group = cleanGroup(o.optString("group", ""));
                GroupItem gi = byName.get(group);
                if (gi == null) {
                    gi = new GroupItem(group);
                    byName.put(group, gi);
                }
                gi.channels.add(new ChannelItem(id, name, group, o.optString("logo", ""), seq));
            }
        }
        GroupItem all = new GroupItem(ALL_GROUP);
        for (GroupItem gi : byName.values()) {
            sortWithinGroup(gi);
            all.channels.addAll(gi.channels);
        }
        data.groups.add(all);
        data.groups.addAll(byName.values());
        if (data.groups.size() == 1) {
            // 空源时仍给出一页可读的提示，避免列表完全空白
            data.groups.get(0).channels.clear();
        }
        return data;
    }

    static String cleanGroup(String raw) {
        if (raw == null) return "其他频道";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < raw.length()) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= 0x1F000) continue;
            if (cp >= 0x2600 && cp <= 0x27BF) continue;
            if (cp >= 0xFE00 && cp <= 0xFE0F) continue;
            sb.appendCodePoint(cp);
        }
        String s = sb.toString().trim();
        return s.length() == 0 ? "其他频道" : s;
    }

    private static void sortWithinGroup(GroupItem gi) {
        if (!gi.name.contains("央视")) return; // 其它分组保持 IPTV-API 原始顺序
        final Map<ChannelItem, Integer> origin = new java.util.IdentityHashMap<ChannelItem, Integer>();
        for (int i = 0; i < gi.channels.size(); i++) origin.put(gi.channels.get(i), Integer.valueOf(i));
        Collections.sort(gi.channels, new Comparator<ChannelItem>() {
            @Override
            public int compare(ChannelItem a, ChannelItem b) {
                int ka = cctvRank(a.name);
                int kb = cctvRank(b.name);
                if (ka != kb) return ka < kb ? -1 : 1;
                return origin.get(a).compareTo(origin.get(b));
            }
        });
    }

    /** CCTV-1..17 按数字排序，CCTV-5+ 紧跟在 CCTV-5 后，CGTN 排最后。 */
    private static int cctvRank(String name) {
        String n = name == null ? "" : name.trim().toUpperCase();
        if (n.startsWith("CCTV-")) {
            String rest = n.substring(5);
            boolean plus = rest.endsWith("+");
            if (plus) rest = rest.substring(0, rest.length() - 1);
            int num = 0;
            int digits = 0;
            while (digits < rest.length() && Character.isDigit(rest.charAt(digits))) {
                num = num * 10 + (rest.charAt(digits) - '0');
                digits++;
            }
            if (digits > 0) return 100 + num * 2 + (plus ? 1 : 0);
        }
        if (n.startsWith("CGTN")) return 9000;
        return 8000;
    }

    ChannelItem findById(String channelId) {
        if (channelId == null || channelId.length() == 0) return null;
        int start = groups.size() > 1 ? 1 : 0;
        for (int g = start; g < groups.size(); g++) {
            for (ChannelItem item : groups.get(g).channels) {
                if (channelId.equals(item.id)) return item;
            }
        }
        return null;
    }

    ChannelItem findByName(String channelName) {
        if (channelName == null || channelName.length() == 0) return null;
        int start = groups.size() > 1 ? 1 : 0;
        for (int g = start; g < groups.size(); g++) {
            for (ChannelItem item : groups.get(g).channels) {
                if (channelName.equals(item.name)) return item;
            }
        }
        return null;
    }

    List<ChannelItem> channelsFor(int groupIndex) {
        if (groupIndex < 0 || groupIndex >= groups.size()) return new ArrayList<ChannelItem>();
        return groups.get(groupIndex).channels;
    }
}
