package com.github.caigoh.mytvnativeswitch;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 单 app 管理电视端改动：首次启用自动备份原厂文件，所有目标文件由代码现场生成，
 * 一键还原时完整恢复配置、频道库、插件和白名单。
 */
public final class SwitchManager {
    public static final String DIR = "/data/local/mytv_native_switch";
    public static final String CONF = "/skydir/config/product/general_config.xml";
    public static final String EPG = "/data/data/com.tianci.tv/app_epg/epg.db";
    public static final String PLUGIN = "/skydir/plugins/tv/NTVplugin.jar";
    public static final String PLUGIN_CACHE = "/data/data/com.tianci.tv/app_dex/NTVplugin.dex";
    public static final String BACKDOOR = "/skydir/config/backdoorConfig.xml";
    public static final String OPENEPG_CONF = "/skydir/config/openepg_caigoh.conf";
    public static final String BOOT_FLAG = DIR + "/boot_iplive";
    public static final String PACKAGE = "com.tianci.tv.openepg.caigoh";
    public static final String CONFIG_DB = "/data/data/com.tianci.tv/app_config_db/config_db.db";
    public static final String CONFIG_DB_ORIG = DIR + "/config_db.orig.db";
    /** 原厂 SourceIPLIVE 的 Java 序列化 Base64（来自首次启用时的原厂备份）。 */
    private static final String IPLIVE_B64 = "rO0ABXNyACJjb20udGlhbmNpLnR2LmRlZmluZS5vYmplY3QuU291cmNlRbT/soHPDqcCAAZJAAVpbmRleFoABWlzQXBrWgAMaXNGYWtlU291cmNlTAARZGVwZW5kZW5jeVBrZ05hbWV0ABBMamF2YS91dGlsL0xpc3Q7TAAHcGtnTmFtZXQAEkxqYXZhL2xhbmcvU3RyaW5nO0wAC3NpZ25hbFN0YXRldAA2TGNvbS90aWFuY2kvdHYvZGVmaW5lL1NreVR2RGVmaW5lJFNPVVJDRV9TSUdOQUxfU1RBVEU7eHIAJ2NvbS50aWFuY2kudHYuZGVmaW5lLm9iamVjdC5Ta3lUdk9iamVjdG5/LpEzWdFVAgAFSQAFaW5kZXhaAAdpbnZhbGlkTAALZGlzcGxheU5hbWVxAH4AAkwAAmlkcQB+AAJMAARuYW1lcQB+AAJ4cAAAAAAAdAAISVDnm7Tmkq10ACpjb20udGlhbmNpLnR2LmRlZmluZS5vYmplY3QuU291cmNlSVBMSVZFLTF0AAZJUExJVkX/////AABwcH5yADRjb20udGlhbmNpLnR2LmRlZmluZS5Ta3lUdkRlZmluZSRTT1VSQ0VfU0lHTkFMX1NUQVRFAAAAAAAAAAASAAB4cgAOamF2YS5sYW5nLkVudW0AAAAAAAAAABIAAHhwdAAITk9TSUdOQUw=";

    public interface Callback {
        void onDone(Object result, String error);
    }

    public static final class Status {
        public boolean root;
        public boolean enabled;
        public boolean bootIplive;
        public int channels;
        public boolean agentRunning;
        public String agentVersion;
        public String syncMessage;
    }

    private static final SwitchManager INSTANCE = new SwitchManager();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private SwitchManager() {
    }

    public static SwitchManager get() {
        return INSTANCE;
    }

    public void status(final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    cb.onDone(readStatus(), null);
                } catch (Exception e) {
                    cb.onDone(null, msg(e));
                }
            }
        });
    }

    public void enableNative(final Context ctx, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureOriginals();
                    AgentManager.ensurePatchedPlugin(app);
                    String orig = LocalAdbShell.exec("cat " + DIR + "/general_config.xml.orig", 8000);
                    if (orig.trim().isEmpty()) throw new Exception("无法读取原厂配置文件");
                    String enabledConf = injectIplive(orig);
                    String origBackdoor = LocalAdbShell.exec("cat " + DIR + "/backdoorConfig.orig.xml 2>/dev/null || cat " + BACKDOOR, 8000);
                    if (origBackdoor.trim().isEmpty()) throw new Exception("无法读取原厂白名单");
                    String enabledBackdoor = injectPluginEntries(origBackdoor);

                    File stage = new File(app.getFilesDir(), "stage");
                    if (!stage.exists() && !stage.mkdirs()) throw new Exception("创建暂存目录失败");
                    File confTmp = new File(stage, "general_config.xml");
                    File backTmp = new File(stage, "backdoorConfig.xml");
                    writeText(confTmp, enabledConf);
                    writeText(backTmp, enabledBackdoor);

                    String script =
                            "D=" + DIR + "\n" +
                            "mkdir -p $D/control $D/state && chmod 755 $D\n" +
                            "cp " + q(confTmp.getAbsolutePath()) + " " + CONF + ".new && chown system.system " + CONF + ".new && chmod 644 " + CONF + ".new && mv " + CONF + ".new " + CONF + " || exit 21\n" +
                            "cp " + q(backTmp.getAbsolutePath()) + " " + BACKDOOR + ".new && chown system.system " + BACKDOOR + ".new && chmod 644 " + BACKDOOR + ".new && mv " + BACKDOOR + ".new " + BACKDOOR + " || exit 22\n" +
                            "cp $D/epg.db.enabled " + EPG + ".new 2>/dev/null || cp $D/epg.db.orig " + EPG + ".new || exit 23\n" +
                            "chown system.system " + EPG + ".new && chmod 600 " + EPG + ".new && mv " + EPG + ".new " + EPG + " || exit 24\n" +
                            "rm -f " + EPG + "-journal\n" +
                            "cp " + q(new File(app.getFilesDir(), "NTVplugin.patched.jar").getAbsolutePath()) + " " + PLUGIN + ".new && chown system.system " + PLUGIN + ".new && chmod 644 " + PLUGIN + ".new && mv " + PLUGIN + ".new " + PLUGIN + " || exit 25\n" +
                            "rm -f " + PLUGIN_CACHE + " 2>/dev/null || true\n" +
                            "rm -f $D/state/pushed.sha $D/state/sync.request /data/local/tmp/mytv_boot_watch_done\n" +
                            "echo 1 > $D/enabled && chmod 644 $D/enabled\n" +
                            "if [ -f $D/boot_iplive ]; then\n" +
                            setBootsourceSql(IPLIVE_B64) +
                            "fi\n" +
                            "sync\n";
                    runOrThrow(script);
                    AgentManager.ensureStarted(app);
                    LocalAdbShell.exec("mkdir -p " + DIR + "/state; echo force=1 > " + DIR + "/state/sync.request; echo reason=enable >> " + DIR + "/state/sync.request; echo reload=1 >> " + DIR + "/state/sync.request", 6000);
                    cb.onDone(readStatus(), null);
                } catch (Exception e) {
                    cb.onDone(null, msg(e));
                }
            }
        });
    }

    public void restoreFactory(final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String script =
                            "D=" + DIR + "\n" +
                            "[ -f $D/general_config.xml.orig ] || { echo 缺少原始配置备份; exit 11; }\n" +
                            "[ -f $D/epg.db.orig ] || { echo 缺少原始频道库备份; exit 12; }\n" +
                            "[ -f $D/NTVplugin.orig.jar ] || { echo 缺少原始插件备份; exit 13; }\n" +
                            "rm -f $D/boot_iplive $D/enabled\n" +
                            "cp $D/general_config.xml.orig " + CONF + ".new || exit 21\n" +
                            "chown system.system " + CONF + ".new && chmod 644 " + CONF + ".new && mv " + CONF + ".new " + CONF + " || exit 22\n" +
                            "cp $D/epg.db.orig " + EPG + ".new || exit 23\n" +
                            "chown system.system " + EPG + ".new && chmod 600 " + EPG + ".new && mv " + EPG + ".new " + EPG + " || exit 24\n" +
                            "rm -f " + EPG + "-journal\n" +
                            "cp $D/NTVplugin.orig.jar " + PLUGIN + ".new || exit 25\n" +
                            "chown system.system " + PLUGIN + ".new && chmod 644 " + PLUGIN + ".new && mv " + PLUGIN + ".new " + PLUGIN + " || exit 26\n" +
                            "if [ -f $D/backdoorConfig.orig.xml ]; then cp $D/backdoorConfig.orig.xml " + BACKDOOR + ".new && chown system.system " + BACKDOOR + ".new && chmod 644 " + BACKDOOR + ".new && mv " + BACKDOOR + ".new " + BACKDOOR + "; fi\n" +
                            "rm -f " + OPENEPG_CONF + " $D/state/pushed.sha $D/state/sync.request $D/state/channel_lines.txt $D/state/channels_cache.json /data/local/tmp/mytv_boot_sync_done /data/local/tmp/mytv_boot_watch_done\n" +
                            restoreBootsourceCmd() +
                            "rm -f " + PLUGIN_CACHE + " 2>/dev/null || true\n" +
                            "sync\n";
                    runOrThrow(script);
                    AgentManager.stop(2000);
                    cb.onDone(readStatus(), null);
                } catch (Exception e) {
                    cb.onDone(null, msg(e));
                }
            }
        });
    }

    public void triggerSync(final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    runOrThrow("mkdir -p " + DIR + "/state\n"
                            + "echo force=1 > " + DIR + "/state/sync.request\n"
                            + "echo reason=manual >> " + DIR + "/state/sync.request\n"
                            + "echo reload=1 >> " + DIR + "/state/sync.request\n");
                    cb.onDone(readStatus(), null);
                } catch (Exception e) {
                    cb.onDone(null, msg(e));
                }
            }
        });
    }

    public void setBootIplive(final boolean on, final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    if (on) {
                        String script = "D=" + DIR + "\n" +
                                "mkdir -p $D && chmod 755 $D\n" +
                                setBootsourceSql(IPLIVE_B64) +
                                "echo 1 > " + BOOT_FLAG + "\nchmod 644 " + BOOT_FLAG + "\nrm -f /data/local/tmp/mytv_boot_watch_done\nsync\n";
                        runOrThrow(script);
                    } else {
                        String script = "D=" + DIR + "\n" +
                                restoreBootsourceCmd() +
                                "rm -f " + BOOT_FLAG + " /data/local/tmp/mytv_boot_watch_done\nsync\n";
                        runOrThrow(script);
                    }
                    cb.onDone(readStatus(), null);
                } catch (Exception e) {
                    cb.onDone(null, msg(e));
                }
            }
        });
    }

    public void reboot(final Callback cb) {
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    LocalAdbShell.exec("reboot", 4000);
                } catch (Exception ignored) {
                }
                cb.onDone(Boolean.TRUE, null);
            }
        });
    }

    private void ensureOriginals() throws Exception {
        String script =
                "D=" + DIR + "\n" +
                "mkdir -p $D && chmod 755 $D\n" +
                "[ -f $D/general_config.xml.orig ] || cp " + CONF + " $D/general_config.xml.orig || exit 31\n" +
                "[ -f $D/epg.db.orig ] || cp " + EPG + " $D/epg.db.orig || exit 32\n" +
                "[ -f $D/NTVplugin.orig.jar ] || cp " + PLUGIN + " $D/NTVplugin.orig.jar || exit 33\n" +
                "[ -f $D/backdoorConfig.orig.xml ] || cp " + BACKDOOR + " $D/backdoorConfig.orig.xml || exit 34\n" +
                "[ -f $D/config_db.orig.db ] || cp " + CONFIG_DB + " $D/config_db.orig.db || exit 35\n" +
                "chmod 644 $D/general_config.xml.orig $D/epg.db.orig $D/NTVplugin.orig.jar $D/backdoorConfig.orig.xml $D/config_db.orig.db\n" +
                "sync\n";
        runOrThrow(script);
    }

    static String injectIplive(String xml) {
        if (xml.contains("IPLIVE")) return xml;
        if (xml.contains("CONFIG_SOURCE_LIST")) {
            return xml.replaceFirst("value\\s*=\\s*\"([^\"]*DVBC)([^\"]*)\"",
                    "value=\"$1|IPLIVE$2\"");
        }
        return xml.replace("</SkyGeneralCfgs>",
                "\t<config name=\"CONFIG_SOURCE_LIST\" value=\"ATV|DTMB|DVBC|IPLIVE|AV|HDMI@0|HDMI@1|VGA\"/>\n</SkyGeneralCfgs>");
    }

    static String injectPluginEntries(String xml) {
        if (!xml.contains("com.tianci.tv.openepg.caigoh:sky.iptvsettings")) {
            xml = xml.replace("</app_config>",
                    "\t<app key=\"" + PACKAGE + ":sky.iptvsettings\" enable=\"true\" extra=\"\"/>\n"
                            + "\t<app key=\"" + PACKAGE + ":sky.iptvlines\" enable=\"true\" extra=\"\"/>\n</app_config>");
        }
        return xml;
    }

    private Status readStatus() throws Exception {
        String script =
                "D=" + DIR + "\n" +
                "CONF=" + CONF + "\n" +
                "EPG=" + EPG + "\n" +
                "echo __UID:$(id)\n" +
                "if [ -f $D/enabled ]; then echo __ENABLED:1; else echo __ENABLED:0; fi\n" +
                "if [ -f $D/boot_iplive ]; then echo __BOOT:1; else echo __BOOT:0; fi\n" +
                "echo __CH:$(/system/xbin/sqlite3 $EPG 'select count(*) from channel;' 2>/dev/null)\n" +
                "if ps | /system/bin/busybox grep -q '/data/local/mytv_native_switch/mytv-agent'; then echo __AGENT:1; else echo __AGENT:0; fi\n" +
                "echo __VER:$(cat $D/state/agent.version 2>/dev/null)\n" +
                "echo __MSG:$(/system/bin/busybox grep '^message=' $D/state/last_result 2>/dev/null | /system/bin/busybox cut -d= -f2- 2>/dev/null)\n";
        String out = LocalAdbShell.exec(script, 12000);
        Status st = new Status();
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("__UID:")) st.root = line.contains("uid=0");
            else if (line.startsWith("__ENABLED:")) st.enabled = "1".equals(line.substring(10).trim());
            else if (line.startsWith("__BOOT:")) st.bootIplive = "1".equals(line.substring(7).trim());
            else if (line.startsWith("__CH:")) {
                try { st.channels = Integer.parseInt(line.substring(5).trim()); } catch (Exception ignored) { st.channels = 0; }
            } else if (line.startsWith("__AGENT:")) st.agentRunning = "1".equals(line.substring(8).trim());
            else if (line.startsWith("__VER:")) st.agentVersion = line.substring(6).trim();
            else if (line.startsWith("__MSG:")) st.syncMessage = line.substring(6).trim();
        }
        return st;
    }

    /** 写入开机输入源（config_db.tvconfig.bootsource），并保持 system:system 属主与 0600 权限。 */
    private static String setBootsourceSql(String b64) {
        return "/system/xbin/sqlite3 " + CONFIG_DB
                + " \"UPDATE tvconfig SET value='" + b64 + "' WHERE key='bootsource';\" || exit 41\n"
                + "chown system.system " + CONFIG_DB + " 2>/dev/null || true\n"
                + "chmod 600 " + CONFIG_DB + " 2>/dev/null || true\n"
                + "if [ -f " + CONFIG_DB + "-journal ]; then chown system.system " + CONFIG_DB + "-journal 2>/dev/null || true; chmod 600 " + CONFIG_DB + "-journal 2>/dev/null || true; fi\n";
    }

    /** 恢复首次启用时备份的原厂 bootsource；备份缺失则保持电视当前设置不动。 */
    private static String restoreBootsourceCmd() {
        return "ORIG=\"\"\n"
                + "if [ -f $D/config_db.orig.db ]; then ORIG=$(/system/xbin/sqlite3 $D/config_db.orig.db \"SELECT value FROM tvconfig WHERE key='bootsource';\" 2>/dev/null); fi\n"
                + "if [ -z \"$ORIG\" ] && [ -f $D/orig_bootsource.txt ]; then ORIG=$(cat $D/orig_bootsource.txt 2>/dev/null); fi\n"
                + "if [ -n \"$ORIG\" ]; then\n"
                + "  /system/xbin/sqlite3 " + CONFIG_DB + " \"UPDATE tvconfig SET value='$ORIG' WHERE key='bootsource';\" || exit 42\n"
                + "  chown system.system " + CONFIG_DB + " 2>/dev/null || true\n"
                + "  chmod 600 " + CONFIG_DB + " 2>/dev/null || true\n"
                + "  if [ -f " + CONFIG_DB + "-journal ]; then chown system.system " + CONFIG_DB + "-journal 2>/dev/null || true; chmod 600 " + CONFIG_DB + "-journal 2>/dev/null || true; fi\n"
                + "fi\n";
    }

    private static void writeText(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private static String q(String path) {
        return "'" + path.replace("'", "'\\''") + "'";
    }

    private static void runOrThrow(String script) throws Exception {
        String cmd = "(\n" + script + "\n)\nRC=$?\necho __RC:$RC\n";
        String out = LocalAdbShell.exec(cmd, 30000);
        int idx = out.lastIndexOf("__RC:");
        if (idx < 0 || !out.substring(idx).startsWith("__RC:0")) {
            String tail = out.trim();
            if (tail.length() > 180) tail = tail.substring(tail.length() - 180);
            throw new Exception("执行失败: " + tail.replace('\n', ' '));
        }
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return m == null || m.length() == 0 ? e.toString() : m;
    }
}
