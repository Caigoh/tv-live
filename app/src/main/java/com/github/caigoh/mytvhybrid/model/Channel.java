package com.github.caigoh.mytvhybrid.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 频道数据模型（与软路由 router-agent 输出的 JSON 字段保持一致）。
 */
public class Channel {
    public String id;
    public String name;
    public String group = "默认分组";
    public String logo = "";
    public final List<String> urls = new ArrayList<>();
    public String epgNow = "";
    public String epgNext = "";

    public static List<Channel> fromJsonArray(JSONArray arr) {
        List<Channel> list = new ArrayList<>();
        if (arr == null) {
            return list;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) {
                continue;
            }
            Channel c = new Channel();
            c.id = obj.optString("id", "ch_" + i);
            c.name = obj.optString("name", "未命名");
            c.group = obj.optString("group", "默认分组");
            c.logo = obj.optString("logo", "");
            c.epgNow = obj.optString("epgNow", "");
            c.epgNext = obj.optString("epgNext", "");
            JSONArray u = obj.optJSONArray("urls");
            if (u != null) {
                for (int j = 0; j < u.length(); j++) {
                    String s = u.optString(j, "");
                    if (s.startsWith("http://") || s.startsWith("https://")) {
                        c.urls.add(s);
                    }
                }
            }
            list.add(c);
        }
        return list;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("name", name);
            o.put("group", group);
            o.put("logo", logo);
            JSONArray u = new JSONArray();
            for (String s : urls) {
                u.put(s);
            }
            o.put("urls", u);
        } catch (JSONException ignored) {
        }
        return o;
    }
}
