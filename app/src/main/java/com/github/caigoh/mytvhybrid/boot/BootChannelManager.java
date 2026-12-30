package com.github.caigoh.mytvhybrid.boot;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import com.github.caigoh.mytvhybrid.store.LocalStore;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 开机通道开关（需要 root）：
 *  - 开：保存原开机通道备份 -> 把酷开原生 bootsource 改为 地面数字（DTMB，高清数字电视）-> 开启本应用开机自启；
 *  - 关：把 bootsource 还原为备份值 -> 关闭开机自启。
 * bootsource 存于 com.tianci.tv 的 config_db.tvconfig 表，值为 Java 序列化 Source 的 Base64 文本。
 * 只在下次开机时生效；写入连接本机 127.0.0.1 的回环服务，由原生 root shell 调 sqlite3 完成。
 */
public class BootChannelManager {
    private static final String TAG = "MHBoot";
    private static final String DB_PATH = "/data/data/com.tianci.tv/app_config_db/config_db.db";
    private static final String SQLITE = "/system/xbin/sqlite3";
    private static final String BACKUP_DIR = "/data/local/mytv_hybrid";
    private static final String BACKUP_FILE_NAME = "boot_original.txt";
    private static final String BACKUP_DB_NAME = "config_db.orig.db";

    /** 与酷开 com.tianci.tv 内部 Source.DTMB() 完全一致的 Java 序列化 Base64（id=...SourceDTMB-1，name=DTMB）。 */
    private static final String DTMB_B64 = "rO0ABXNyACJjb20udGlhbmNpLnR2LmRlZmluZS5vYmplY3QuU291cmNlRbT/soHPDqcCAAZJAAVpbmRleFoABWlzQXBrWgAMaXNGYWtlU291cmNlTAARZGVwZW5kZW5jeVBrZ05hbWV0ABBMamF2YS91dGlsL0xpc3Q7TAAHcGtnTmFtZXQAEkxqYXZhL2xhbmcvU3RyaW5nO0wAC3NpZ25hbFN0YXRldAA2TGNvbS90aWFuY2kvdHYvZGVmaW5lL1NreVR2RGVmaW5lJFNPVVJDRV9TSUdOQUxfU1RBVEU7eHIAJ2NvbS50aWFuY2kudHYuZGVmaW5lLm9iamVjdC5Ta3lUdk9iamVjdG5/LpEzWdFVAgAFSQAFaW5kZXhaAAdpbnZhbGlkTAALZGlzcGxheU5hbWVxAH4AAkwAAmlkcQB+AAJMAARuYW1lcQB+AAJ4cAAAAAAAdAAM5Zyw6Z2i5pWw5a2XdAAoY29tLnRpYW5jaS50di5kZWZpbmUub2JqZWN0LlNvdXJjZURUTUItMXQABERUTUL/////AABwcH5yADRjb20udGlhbmNpLnR2LmRlZmluZS5Ta3lUdkRlZmluZSRTT1VSQ0VfU0lHTkFMX1NUQVRFAAAAAAAAAAASAAB4cgAOamF2YS5sYW5nLkVudW0AAAAAAAAAABIAAHhwdAAITk9TSUdOQUw=";

    public interface Callback {
        void onResult(String json, String error);
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    public void status(final Context ctx, final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    cb.onResult(buildStatus(ctx.getApplicationContext()).toString(), null);
                } catch (Exception e) {
                    cb.onResult(null, msg(e));
                }
            }
        });
    }

    public void apply(final Context ctx, final boolean enable, final boolean setHdChannel, final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject result = doApply(ctx.getApplicationContext(), enable, setHdChannel);
                    cb.onResult(result.toString(), null);
                } catch (Exception e) {
                    Log.w(TAG, "apply failed", e);
                    cb.onResult(null, msg(e));
                }
            }
        });
    }

    public void shutdown() {
        worker.shutdownNow();
    }

    private JSONObject doApply(Context ctx, boolean enable, boolean setHdChannel) throws Exception {
        LocalStore store = LocalStore.get();
        boolean root = isRootAvailable();
        String current = root ? queryBootsource() : "";
        File backupFile = new File(ctx.getFilesDir(), BACKUP_FILE_NAME);
        String[] backup = readBackup(backupFile);
        if (backup == null && current != null && current.length() > 0) {
            backup = new String[]{current, labelOf(current)};
            writeBackup(ctx, backupFile, backup[0], backup[1], root);
        }
        String originalB64 = backup == null ? "" : backup[0];

        if (enable) {
            // 先写原生开机通道并回读校验，成功后才打开本应用开机自启，避免半成功状态
            if (root && setHdChannel && !DTMB_B64.equals(current)) {
                writeBootsource(DTMB_B64);
            }
            store.setBootAutoStart(ctx, true);
        } else {
            if (root && originalB64.length() > 0 && !originalB64.equals(current)) {
                writeBootsource(originalB64);
            }
            store.setBootAutoStart(ctx, false);
        }
        JSONObject status = buildStatus(ctx);
        status.put("applied", true);
        return status;
    }

    private JSONObject buildStatus(Context ctx) throws Exception {
        LocalStore store = LocalStore.get();
        boolean root = isRootAvailable();
        String current = root ? queryBootsource() : "";
        File backupFile = new File(ctx.getFilesDir(), BACKUP_FILE_NAME);
        String[] backup = readBackup(backupFile);
        String originalB64 = backup == null ? current : backup[0];
        String originalLabel = backup == null ? labelOf(current) : backup[1];
        boolean bootIptv = store.isBootAutoStart(ctx);

        JSONObject o = new JSONObject();
        o.put("root", root);
        o.put("supported", true);
        o.put("nativeChannelWritable", root);
        o.put("bootIptv", bootIptv);
        o.put("originalLabel", originalLabel == null || originalLabel.length() == 0 ? "原设置" : originalLabel);
        o.put("currentChannel", labelOf(current));
        o.put("hdChannel", "地面数字（高清）");
        if (!root) {
            o.put("message", "未取得 root：切换只控制本应用开机自启，不改电视原生开机通道");
        } else {
            o.put("message", "开启后开机通道改为「地面数字（高清）」并自动进入本应用；关闭恢复为「"
                    + (originalLabel == null || originalLabel.length() == 0 ? "原设置" : originalLabel) + "」，下次开机生效");
        }
        return o;
    }

    private void writeBackup(Context ctx, File backupFile, String b64, String label, boolean root) {
        try {
            File tmp = new File(ctx.getFilesDir(), BACKUP_FILE_NAME + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write((b64 + "\n" + label + "\n").getBytes("UTF-8"));
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (backupFile.exists()) {
                backupFile.delete();
            }
            tmp.renameTo(backupFile);
        } catch (Exception e) {
            Log.w(TAG, "write backup failed: " + e.getMessage());
        }
        if (root) {
            String script = "mkdir -p " + BACKUP_DIR + "\n"
                    + "[ -f " + BACKUP_DIR + "/" + BACKUP_DB_NAME + " ] || cp " + DB_PATH + " " + BACKUP_DIR + "/" + BACKUP_DB_NAME + "\n"
                    + "echo '" + b64 + "' > " + BACKUP_DIR + "/orig_bootsource.txt\n"
                    + "echo '" + label.replace("'", "") + "' >> " + BACKUP_DIR + "/orig_bootsource.txt\n";
            try {
                execSu(script);
            } catch (Exception e) {
                Log.w(TAG, "root backup copy failed: " + e.getMessage());
            }
        }
    }

    private static String[] readBackup(File f) {
        if (!f.exists() || f.length() <= 0) {
            return null;
        }
        try {
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            in.close();
            String[] lines = new String(buf.toByteArray(), "UTF-8").split("\n");
            if (lines.length >= 2 && lines[0].trim().length() > 0) {
                return new String[]{lines[0].trim(), lines[1].trim()};
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String labelOf(String b64) {
        if (b64 == null || b64.length() == 0) {
            return "原设置";
        }
        try {
            String s = new String(Base64.decode(b64, Base64.DEFAULT), "UTF-8");
            if (s.contains("SourceATV")) return "模拟电视";
            if (s.contains("SourceDTMB")) return "地面数字";
            if (s.contains("SourceDVBC")) return "有线数字";
            if (s.contains("SourceHDMI0")) return "HDMI1";
            if (s.contains("SourceHDMI1")) return "HDMI2";
            if (s.contains("SourceAV0")) return "视频1";
            if (s.contains("SourceAV1")) return "视频2";
            if (s.contains("SourceVGA")) return "VGA";
            if (s.contains("SourceYUV")) return "分量";
            if (s.contains("SourceREMEMBER")) return "记忆";
            return "原设置";
        } catch (Exception e) {
            return "原设置";
        }
    }

    private static boolean isRootAvailable() {
        try {
            String out = execSu("id\n");
            return out.contains("uid=0");
        } catch (Exception e) {
            return false;
        }
    }

    private static String queryBootsource() {
        try {
            String out = execSu(SQLITE + " '" + DB_PATH + "' \"SELECT value FROM tvconfig WHERE key='bootsource';\"\n");
            String[] lines = out.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String line = lines[i].trim();
                if (line.startsWith("rO0AB") && line.length() > 100 && line.indexOf(' ') < 0) {
                    return line;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "query bootsource failed: " + e.getMessage());
        }
        return "";
    }

    private void writeBootsource(String b64) throws Exception {
        String cmd = SQLITE + " -cmd \".timeout 4000\" '" + DB_PATH + "' \"UPDATE tvconfig SET value='" + b64 + "' WHERE key='bootsource';\"\n";
        String out = execSu(cmd);
        if (out.toLowerCase().contains("error") || out.toLowerCase().contains("locked")) {
            throw new Exception("写入开机通道失败: " + out.trim());
        }
        String after = queryBootsource();
        if (!b64.equals(after)) {
            throw new Exception("开机通道写入校验不一致");
        }
    }

    private static String execSu(String commands) throws Exception {
        return LocalAdbShell.exec(commands.trim(), 10000);
    }

    private static String msg(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
