package com.github.mytv.core.data.rust;

import java.nio.ByteBuffer;

/**
 * Rust 核心 JNI 入口（类名与原版 EPG 模组一致，供 libmytv_core.so 注册原生方法）。
 * 加载失败时不抛异常，由调用方读取 isAvailable()/loadError() 决定是否回退。
 */
public final class RustCore {
    private static final boolean LOADED;
    private static final String LOAD_ERROR;

    static {
        boolean ok = false;
        String err = null;
        try {
            System.loadLibrary("mytv_core");
            ok = true;
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        LOADED = ok;
        LOAD_ERROR = err;
    }

    private RustCore() {
    }

    public static boolean isAvailable() {
        return LOADED;
    }

    public static String loadError() {
        return LOAD_ERROR;
    }

    /** 核心 ABI 版本号（当前为 1）。 */
    public static native int nativeAbiVersion();

    /**
     * 解析 XMLTV 并写出 .epgb v2。
     *
     * @param xmlPath             输入 XMLTV 文件路径
     * @param outPath             输出 .epgb 文件路径
     * @param tzTable             升序 [时间戳毫秒, UTC 偏移毫秒, ...] 表，可为 null
     * @param preferredLanguage   语言偏好，如 "zh"
     * @param timeZoneOffsetHours 源级时间平移（小时）
     * @param cancelFlag          直接缓冲区（>=1 字节），首字节非 0 表示取消；可为 null
     * @return [频道数, 节目数]
     */
    public static native long[] xmltvToEpgb(String xmlPath, String outPath, long[] tzTable,
                                            String preferredLanguage, int timeZoneOffsetHours,
                                            ByteBuffer cancelFlag);
}