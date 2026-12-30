package com.github.caigoh.mytvnativeswitch;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 开机守护调试轨迹（写在应用私有目录，极小体积，方便排查开机无信号问题）。 */
final class BootTrace {
    private static final String FILE = "bootwatch.log";
    private static final long MAX_BYTES = 128 * 1024;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    private BootTrace() {}

    static synchronized void log(Context context, String message) {
        if (context == null) return;
        try {
            File f = new File(context.getFilesDir(), FILE);
            if (f.length() > MAX_BYTES) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            String line = FMT.format(new Date()) + " " + message + "\n";
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write(line.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {
        }
    }
}
