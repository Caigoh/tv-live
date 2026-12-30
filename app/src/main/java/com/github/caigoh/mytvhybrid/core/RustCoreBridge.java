package com.github.caigoh.mytvhybrid.core;

import com.github.mytv.core.data.rust.RustCore;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * 本地 EPG 引擎桥：向 Web 前端暴露 Rust 核心（libmytv_core.so）的状态与 XMLTV 解析能力。
 * 所有失败都转为 error 文本返回，不向调用方抛异常。
 */
public final class RustCoreBridge {
    private RustCoreBridge() {
    }

    public static JSONObject info() throws JSONException {
        JSONObject o = new JSONObject();
        boolean available = RustCore.isAvailable();
        o.put("available", available);
        if (available) {
            try {
                o.put("abi", RustCore.nativeAbiVersion());
            } catch (Throwable t) {
                o.put("available", false);
                o.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        } else {
            o.put("error", RustCore.loadError() == null ? "native library not loaded" : RustCore.loadError());
        }
        return o;
    }

    /** payload: {xmlPath, outPath, language?, tzOffsetHours?, tzTable?[]} */
    public static JSONObject parseXmltv(JSONObject payload) throws JSONException {
        String xmlPath = payload.optString("xmlPath", "");
        String outPath = payload.optString("outPath", "");
        if (xmlPath.length() == 0 || outPath.length() == 0) {
            throw new JSONException("缺少 xmlPath 或 outPath");
        }
        File xmlFile = new File(xmlPath);
        if (!xmlFile.isFile()) {
            throw new JSONException("XMLTV 文件不存在: " + xmlPath);
        }
        if (!RustCore.isAvailable()) {
            throw new IllegalStateException("Rust 核心未加载: " + RustCore.loadError());
        }

        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("无法创建输出目录: " + parent);
        }

        JSONArray tzArray = payload.optJSONArray("tzTable");
        long[] tzTable = null;
        if (tzArray != null && tzArray.length() > 0) {
            tzTable = new long[tzArray.length()];
            for (int i = 0; i < tzTable.length; i++) {
                tzTable[i] = tzArray.optLong(i);
            }
        }
        String language = payload.optString("language", "zh");
        int tzOffset = payload.optInt("tzOffsetHours", 0);

        long t0 = System.currentTimeMillis();
        long[] counts = RustCore.xmltvToEpgb(xmlPath, outPath, tzTable, language, tzOffset, null);
        long costMs = System.currentTimeMillis() - t0;

        JSONObject o = new JSONObject();
        o.put("channels", counts != null && counts.length > 0 ? counts[0] : 0);
        o.put("programmes", counts != null && counts.length > 1 ? counts[1] : 0);
        o.put("outPath", outPath);
        o.put("sizeBytes", outFile.exists() ? outFile.length() : 0);
        o.put("costMs", costMs);
        return o;
    }
}