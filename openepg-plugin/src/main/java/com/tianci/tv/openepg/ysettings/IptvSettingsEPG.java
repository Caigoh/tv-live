package com.tianci.tv.openepg.ysettings;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.tianci.openepg.OpenEPGActivity;
import com.tianci.tv.define.object.Source;
import com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * 直播助手左侧栏“直播设置”：线路自动切换/清晰度/缓冲/同步策略/导视默认进入。
 * 画面比例交给电视原生设置；直播源由上游 IPTV-API 管理，本页不处理订阅源。
 */
public class IptvSettingsEPG extends SkyOpenEPGPlusApp {
    private static final String API_BASE = "http://127.0.0.1:21088";
    private static final String APP_KEY = "com.tianci.tv.openepg.caigoh:sky.iptvsettings";
    private static final int PANEL_WIDTH = 1040;
    private static final String[] CRON_PRESETS = {
        "7 * * * *", "7 */6 * * *", "7 */12 * * *", "5 4 * * *"
    };
    private static final String[] CRON_PRESET_LABELS = {
        "每小时第7分", "每6小时第7分", "每12小时第7分", "每天04:05"
    };
    private static final String[] DELAY_LABELS = {"不延迟", "延迟5秒", "延迟10秒", "延迟15秒"};
    private static final int[] DELAY_VALUES = {0, 5, 10, 15};
    private static final String[] ANTI_VALUES = {"off", "warm", "steady"};
    private static final String[] ANTI_LABELS = {"关闭（直接切台）", "预热首片后切", "预热缓冲后切"};
    private static final String[] UHD_VALUES = {"auto", "block", "allow"};
    private static final String[] UHD_LABELS = {"自动降级普通频道（推荐）", "禁止4K/8K（最稳）", "允许直出（可能重启）"};
    private static final String[] BOOT_GUARD_VALUES = {"auto", "warm", "off"};
    private static final String[] BOOT_GUARD_LABELS = {"自动重试起播（推荐）", "只预加载上次频道", "关闭"};
    private static final String[] BOOT_CHANNEL_VALUES = {"native", "last"};
    private static final String[] BOOT_CHANNEL_LABELS = {"跟随电视原频道", "跟随直播助手上次频道"};

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private LinearLayout root;
    private SettingsListView list;
    private RowAdapter adapter;
    private TextView footer;
    private Bitmap iconSel;
    private Bitmap iconUnsel;
    private Bitmap iconLose;

    private final List<Row> rows = new ArrayList<Row>();
    private boolean started;
    private boolean inFullScene;
    private boolean closing;
    private boolean polling;
    private boolean building;

    private boolean syncEnabled = true;
    private String cron = "7 * * * *";
    private boolean bootSync = true;
    private String quality = "hd";
    private boolean bufferEnabled = false;
    private int bufferDelay = 0;
    private boolean autoLine = false;
    private String antiNosignal = "warm";
    private String uhdPolicy = "auto";
    private String bootGuard = "auto";
    private String bootChannel = "native";
    private String defaultEntry = "current";
    private String statusText = "正在读取设置…";

    public IptvSettingsEPG(com.tianci.tv.framework.epg.open.app.SkyOpenEPGContext context) {
        super(context);
    }

    @Override public String getName() { return "直播设置"; }
    @Override public String getAppKey() { return APP_KEY; }

    @Override
    public boolean enable(Source source) {
        return source != null && source.getSourceNameEnum() == Source.SOURCE_NAME_ENUM.IPLIVE;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        defaultEntry = DefaultEntryHelper.readCode();
        ensureUi();
    }

    private void ensureUi() {
        if (root != null || building) return;
        building = true;
        try {
            final Context ctx = mContext.apk.apkContext;
            BackDismissLayout backRoot = new BackDismissLayout(ctx);
            backRoot.setBackHandler(new BackDismissLayout.BackHandler() {
                @Override public boolean onBack() {
                    if (!inFullScene) return false;
                    closeOverlay();
                    return true;
                }
            });
            root = backRoot;
            root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutParams(new ViewGroup.LayoutParams(PANEL_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT));
            root.setBackgroundColor(0xF20A1722);

            LinearLayout header = new LinearLayout(ctx);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setBackgroundDrawable(new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[] {0xFF00A5EC, 0xFF0077B8}));
            TextView title = new TextView(ctx);
            title.setText("直播设置");
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 50f);
            title.setGravity(Gravity.CENTER);
            header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
            root.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 132));

            list = new SettingsListView(ctx);
            list.setDivider(new ColorDrawable(0x26FFFFFF));
            list.setDividerHeight(1);
            list.setSelector(new ColorDrawable(0));
            list.setCacheColorHint(0);
            list.setVerticalScrollBarEnabled(false);
            list.setFocusable(false);
            list.setFocusableInTouchMode(false);
            list.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            list.setSoundEffectsEnabled(false);
            list.setChoiceMode(AbsListView.CHOICE_MODE_SINGLE);
            adapter = new RowAdapter(ctx);
            list.setAdapter(adapter);
            list.setCallbacks(new ListCallbacks() {
                @Override public void onAdjust(int position, int direction) {
                    if (position >= 0 && position < rows.size()) adjustRow(rows.get(position), direction);
                }
                @Override public void onActivate(int position) {
                    if (position >= 0 && position < rows.size()) activateRow(rows.get(position));
                }
            });
            root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

            footer = new TextView(ctx);
            footer.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f);
            footer.setTextColor(0xFFB8D8E8);
            footer.setPadding(36, 0, 36, 0);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setBackgroundColor(0x99040D14);
            footer.setSingleLine(true);
            footer.setText(statusText);
            root.addView(footer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64));

            rebuildRows();
            list.setSelectedPos(0);
        } finally {
            building = false;
        }
    }

    private void rebuildRows() {
        rows.clear();
        rows.add(new Row("autoline", "线路自动切换", autoLine ? "开启" : "关闭"));
        rows.add(new Row("quality", "清晰度优先", qualityLabel()));
        rows.add(new Row("uhd", "4K/8K兼容保护", uhdLabel(uhdPolicy)));
        rows.add(new Row("buffer", "缓冲加速", bufferEnabled ? "开启" : "关闭"));
        rows.add(new Row("delay", "延迟缓冲", bufferEnabled ? delayLabel(bufferDelay) : "需开启缓冲加速"));
        rows.add(new Row("nosignal", "切台防无信号", antiLabel(antiNosignal)));
        rows.add(new Row("bootguard", "开机防无信号", bootGuardLabel(bootGuard)));
        rows.add(new Row("bootchannel", "开机续播频道", bootChannelLabel(bootChannel)));
        rows.add(new Row("sync", "自动同步", syncEnabled ? "开启" : "关闭"));
        rows.add(new Row("cron", "定时同步", cron + "  (" + cronLabel(cron) + ")"));
        rows.add(new Row("boot", "开机自动拉取", bootSync ? "开启" : "关闭"));
        rows.add(new Row("syncnow", "立即同步", "按确定键执行"));
        rows.add(new Row("default", "导视默认进入", DefaultEntryHelper.labelFor(defaultEntry)));
        if (adapter != null) adapter.notifyDataSetChanged();
        if (statusText != null && footer != null) footer.setText(statusText);
    }

    private String qualityLabel() {
        if ("sd".equals(quality)) return "标清优先";
        if ("uhd".equals(quality)) return "4K/8K优先";
        return "高清优先";
    }

    private String nextQuality(String current) {
        if ("hd".equals(current)) return "uhd";
        if ("uhd".equals(current)) return "sd";
        return "hd";
    }

    private String delayLabel(int value) {
        for (int i = 0; i < DELAY_VALUES.length; i++) {
            if (DELAY_VALUES[i] == value) return DELAY_LABELS[i];
        }
        return "延迟" + value + "秒";
    }

    private int nextDelay(int current, int direction) {
        int idx = 0;
        for (int i = 0; i < DELAY_VALUES.length; i++) {
            if (DELAY_VALUES[i] == current) { idx = i; break; }
        }
        idx = (idx + direction + DELAY_VALUES.length) % DELAY_VALUES.length;
        return DELAY_VALUES[idx];
    }

    private String antiLabel(String value) {
        for (int i = 0; i < ANTI_VALUES.length; i++) {
            if (ANTI_VALUES[i].equals(value)) return ANTI_LABELS[i];
        }
        return ANTI_LABELS[1];
    }

    private String nextAnti(String current, int direction) {
        int idx = 1;
        for (int i = 0; i < ANTI_VALUES.length; i++) {
            if (ANTI_VALUES[i].equals(current)) { idx = i; break; }
        }
        idx = (idx + direction + ANTI_VALUES.length) % ANTI_VALUES.length;
        return ANTI_VALUES[idx];
    }

    private String uhdLabel(String value) {
        for (int i = 0; i < UHD_VALUES.length; i++) {
            if (UHD_VALUES[i].equals(value)) return UHD_LABELS[i];
        }
        return UHD_LABELS[0];
    }

    private String nextUhd(String current, int direction) {
        int idx = 0;
        for (int i = 0; i < UHD_VALUES.length; i++) {
            if (UHD_VALUES[i].equals(current)) { idx = i; break; }
        }
        idx = (idx + direction + UHD_VALUES.length) % UHD_VALUES.length;
        return UHD_VALUES[idx];
    }

    private String bootGuardLabel(String value) {
        for (int i = 0; i < BOOT_GUARD_VALUES.length; i++) {
            if (BOOT_GUARD_VALUES[i].equals(value)) return BOOT_GUARD_LABELS[i];
        }
        return BOOT_GUARD_LABELS[0];
    }

    private String nextBootGuard(String current, int direction) {
        int idx = 0;
        for (int i = 0; i < BOOT_GUARD_VALUES.length; i++) {
            if (BOOT_GUARD_VALUES[i].equals(current)) { idx = i; break; }
        }
        idx = (idx + direction + BOOT_GUARD_VALUES.length) % BOOT_GUARD_VALUES.length;
        return BOOT_GUARD_VALUES[idx];
    }

    private String bootChannelLabel(String value) {
        for (int i = 0; i < BOOT_CHANNEL_VALUES.length; i++) {
            if (BOOT_CHANNEL_VALUES[i].equals(value)) return BOOT_CHANNEL_LABELS[i];
        }
        return BOOT_CHANNEL_LABELS[0];
    }

    private String nextBootChannel(String current, int direction) {
        int idx = 0;
        for (int i = 0; i < BOOT_CHANNEL_VALUES.length; i++) {
            if (BOOT_CHANNEL_VALUES[i].equals(current)) { idx = i; break; }
        }
        idx = (idx + direction + BOOT_CHANNEL_VALUES.length) % BOOT_CHANNEL_VALUES.length;
        return BOOT_CHANNEL_VALUES[idx];
    }

    private String cronLabel(String value) {
        for (int i = 0; i < CRON_PRESETS.length; i++) {
            if (CRON_PRESETS[i].equals(value)) return CRON_PRESET_LABELS[i];
        }
        return "自定义";
    }

    @Override public View getContentView() { ensureUi(); return root; }

    @Override
    public void onStart() {
        super.onStart();
        started = true;
        refreshConfig(true);
        startPolling();
    }

    @Override
    public void onStop() {
        started = false;
        stopPolling();
        super.onStop();
    }

    @Override
    public void onResume() {
        super.onResume();
        closing = false;
        inFullScene = true;
        started = true;
        refreshConfig(false);
        startPolling();
        if (list != null) {
            list.setFocusable(true);
            list.setFocusableInTouchMode(true);
            list.setSelectedPos(0);
            list.requestFocus();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        inFullScene = false;
        leaveFullScene();
    }

    @Override
    public void requestFocus() {
        super.requestFocus();
        if (list != null) {
            list.setFocusable(true);
            list.setFocusableInTouchMode(true);
            list.requestFocus();
        }
    }

    private void leaveFullScene() {
        if (list != null) {
            list.setFocusable(false);
            list.setFocusableInTouchMode(false);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && inFullScene) {
            closeOverlay();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void closeOverlay() {
        if (closing) return;
        if (!inFullScene) {
            if (OpenEPGActivity.activity != null) OpenEPGActivity.activity.finish();
            return;
        }
        closing = true;
        Runnable close = new Runnable() {
            @Override public void run() {
                inFullScene = false;
                leaveFullScene();
                finish(IptvSettingsEPG.this);
                if (OpenEPGActivity.activity != null) OpenEPGActivity.activity.finish();
            }
        };
        if (root != null) root.postDelayed(close, 160);
        else close.run();
    }

    private void adjustRow(Row row, int direction) {
        String key = row.key;
        if ("autoline".equals(key)) {
            autoLine = !autoLine;
            rebuildRows();
            JSONObject patch = new JSONObject();
            try { patch.put("auto_line", autoLine); } catch (Exception ignored) {}
            postConfigPatch(patch, true, autoLine ? "自动切线路已开启" : "自动切线路已关闭");
        } else if ("quality".equals(key)) {
            quality = nextQuality(quality);
            rebuildRows();
            postConfig("quality", quality, true, "清晰度已切为" + qualityLabel() + "，正在同步…");
        } else if ("uhd".equals(key)) {
            uhdPolicy = nextUhd(uhdPolicy, direction);
            rebuildRows();
            postConfig("uhd_policy", uhdPolicy, false,
                    "4K/8K兼容保护已设为" + uhdLabel(uhdPolicy));
        } else if ("buffer".equals(key)) {
            bufferEnabled = !bufferEnabled;
            rebuildRows();
            postConfig("buffer_enabled", Boolean.valueOf(bufferEnabled), true,
                    bufferEnabled ? "缓冲加速已开启，正在同步频道库…" : "缓冲加速已关闭（保留最小缓冲与线路切换），正在同步…");
        } else if ("delay".equals(key)) {
            if (!bufferEnabled) {
                setStatus("请先开启缓冲加速，再调整延迟缓冲");
                return;
            }
            bufferDelay = nextDelay(bufferDelay, direction);
            rebuildRows();
            postConfig("buffer_delay", Integer.valueOf(bufferDelay), true,
                    "延迟缓冲已设为" + delayLabel(bufferDelay) + "，正在同步…");
        } else if ("nosignal".equals(key)) {
            antiNosignal = nextAnti(antiNosignal, direction);
            rebuildRows();
            postConfig("anti_nosignal", antiNosignal, false,
                    "切台防无信号已设为" + antiLabel(antiNosignal));
        } else if ("bootguard".equals(key)) {
            bootGuard = nextBootGuard(bootGuard, direction);
            rebuildRows();
            postConfig("boot_guard", bootGuard, false,
                    "开机防无信号已设为" + bootGuardLabel(bootGuard) + "（下次开机生效）");
        } else if ("bootchannel".equals(key)) {
            bootChannel = nextBootChannel(bootChannel, direction);
            rebuildRows();
            postConfig("boot_channel", bootChannel, false,
                    "开机续播频道已设为" + bootChannelLabel(bootChannel) + "（下次开机生效）");
        } else if ("sync".equals(key)) {
            syncEnabled = !syncEnabled;
            rebuildRows();
            postConfig("sync_enabled", Boolean.valueOf(syncEnabled), false,
                    syncEnabled ? "自动同步已开启" : "自动同步已关闭");
        } else if ("boot".equals(key)) {
            bootSync = !bootSync;
            rebuildRows();
            postConfig("boot_sync", Boolean.valueOf(bootSync), false,
                    bootSync ? "开机自动拉取已开启" : "开机自动拉取已关闭");
        } else if ("cron".equals(key)) {
            cron = nextCronPreset(cron, direction);
            rebuildRows();
            postConfig("cron", cron, false, "定时策略已设为 " + cron);
        } else if ("syncnow".equals(key)) {
            triggerSync();
        } else if ("default".equals(key)) {
            defaultEntry = DefaultEntryHelper.nextCode(defaultEntry, direction);
            boolean ok = DefaultEntryHelper.writeCode(defaultEntry);
            rebuildRows();
            setStatus(ok ? "导视默认进入已设为 " + DefaultEntryHelper.labelFor(defaultEntry) + "（下次按导视生效）"
                    : "保存默认进入设置失败");
        }
    }

    private void activateRow(Row row) {
        if ("cron".equals(row.key)) showCronDialog();
        else if ("syncnow".equals(row.key)) triggerSync();
        else if ("default".equals(row.key)) showDefaultEntryDialog();
        else adjustRow(row, 1);
    }

    private void showDefaultEntryDialog() {
        Activity activity = OpenEPGActivity.activity;
        if (activity == null) { setStatus("无法打开默认进入选项"); return; }
        int currentIndex = 0;
        for (int i = 0; i < DefaultEntryHelper.CODES.length; i++) {
            if (DefaultEntryHelper.CODES[i].equals(defaultEntry)) { currentIndex = i; break; }
        }
        new AlertDialog.Builder(activity)
                .setTitle("按“导视”键时默认进入")
                .setSingleChoiceItems(DefaultEntryHelper.LABELS, currentIndex, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        defaultEntry = DefaultEntryHelper.CODES[which];
                        boolean ok = DefaultEntryHelper.writeCode(defaultEntry);
                        rebuildRows();
                        setStatus(ok ? "导视默认进入已设为 " + DefaultEntryHelper.labelFor(defaultEntry) + "（下次按导视生效）"
                                : "保存默认进入设置失败");
                        focusListLater();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { focusListLater(); }
                }).show();
    }

    private String nextCronPreset(String current, int direction) {
        int idx = -1;
        for (int i = 0; i < CRON_PRESETS.length; i++) {
            if (CRON_PRESETS[i].equals(current)) { idx = i; break; }
        }
        if (idx < 0) return CRON_PRESETS[0];
        idx = (idx + direction + CRON_PRESETS.length) % CRON_PRESETS.length;
        return CRON_PRESETS[idx];
    }

    private void showCronDialog() {
        Activity activity = OpenEPGActivity.activity;
        if (activity == null) { setStatus("无法打开 cron 输入框"); return; }
        final EditText edit = new EditText(activity);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setText(cron);
        edit.setSelection(edit.getText().length());
        edit.setHint("分 时 日 月 周，例如 7 * * * *");
        new AlertDialog.Builder(activity)
                .setTitle("定时同步 cron（分 时 日 月 周）")
                .setView(edit)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String value = edit.getText().toString().trim();
                        postConfig("cron", value, false, "定时策略已设为 " + value);
                        focusListLater();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { focusListLater(); }
                }).show();
    }

    private void focusListLater() {
        if (list == null) return;
        list.postDelayed(new Runnable() {
            @Override public void run() { list.requestFocus(); }
        }, 350);
    }

    private void refreshConfig(final boolean showLoading) {
        if (showLoading) setStatus("正在读取设置…");
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    String body = httpGet("/api/native/config");
                    final JSONObject j = new JSONObject(body);
                    main.post(new Runnable() {
                        @Override public void run() { applyConfig(j, null); }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (showLoading) setStatus("无法连接本机服务 " + API_BASE.replace("http://", ""));
                        }
                    });
                }
            }
        });
    }

    private void applyConfig(JSONObject j, String newStatus) {
        syncEnabled = j.optBoolean("sync_enabled", syncEnabled);
        cron = j.optString("cron", cron);
        bootSync = j.optBoolean("boot_sync", bootSync);
        quality = j.optString("quality", quality);
        bufferEnabled = j.optBoolean("buffer_enabled", bufferEnabled);
        bufferDelay = j.optInt("buffer_delay", bufferDelay);
        autoLine = j.optBoolean("auto_line", autoLine);
        antiNosignal = j.optString("anti_nosignal", antiNosignal);
        uhdPolicy = j.optString("uhd_policy", uhdPolicy);
        bootGuard = j.optString("boot_guard", bootGuard);
        bootChannel = j.optString("boot_channel", bootChannel);
        if (newStatus != null) statusText = newStatus;
        rebuildRows();
    }

    private void postConfig(final String key, final Object value, final boolean trigger, final String okMessage) {
        JSONObject patch = new JSONObject();
        try { patch.put(key, value); } catch (Exception ignored) {}
        postConfigPatch(patch, trigger, okMessage);
    }

    private void postConfigPatch(final JSONObject patch, final boolean trigger, final String okMessage) {
        setStatus("正在保存…");
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    String resp = httpPost("/api/native/config", patch.toString());
                    final JSONObject j = new JSONObject(resp);
                    if (!j.optBoolean("ok", true)) throw new IllegalStateException(j.optString("error", "保存失败"));
                    main.post(new Runnable() {
                        @Override public void run() { applyConfig(j, okMessage); }
                    });
                    if (trigger) {
                        String tr = httpPost("/api/native/trigger?reason=config&force=1", "");
                        JSONObject tj = new JSONObject(tr);
                        if (!tj.optBoolean("ok", false)) throw new IllegalStateException(tj.optString("error", "触发同步失败"));
                        main.post(new Runnable() {
                            @Override public void run() { setStatus(okMessage + "，已提交同步"); }
                        });
                    }
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            String msg = e.getMessage();
                            setStatus("保存失败：" + (msg == null ? "本机服务不可达" : msg));
                        }
                    });
                    refreshConfig(false);
                }
            }
        });
    }

    private void triggerSync() {
        setStatus("正在提交同步任务…");
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    String resp = httpPost("/api/native/trigger?reason=manual&force=1", "");
                    JSONObject j = new JSONObject(resp);
                    if (!j.optBoolean("ok", false)) throw new IllegalStateException(j.optString("error", "提交失败"));
                    main.post(new Runnable() {
                        @Override public void run() {
                            setStatus("已提交同步任务，本机服务正在拉取最新频道与节目单…");
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            setStatus("同步提交失败：" + (e.getMessage() == null ? "本机服务不可达" : e.getMessage()));
                        }
                    });
                }
            }
        });
    }

    private void startPolling() {
        if (polling) return;
        polling = true;
        main.postDelayed(pollTask, 1500);
    }

    private void stopPolling() {
        polling = false;
        main.removeCallbacks(pollTask);
    }

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            if (!polling || !started) return;
            io.execute(new Runnable() {
                @Override public void run() {
                    try {
                        JSONObject j = new JSONObject(httpGet("/api/native/status"));
                        final JSONObject st = j.optJSONObject("status");
                        if (st != null) {
                            final boolean queued = st.optBoolean("queued", false);
                            final String msg = st.optString("message", "");
                            main.post(new Runnable() {
                                @Override public void run() {
                                    if (queued) setStatus("同步进行中…");
                                    else if (msg != null && msg.length() > 0) setStatus(msg);
                                    else setStatus("本机服务空闲 · 定时 " + cron);
                                }
                            });
                        }
                    } catch (Exception e) {
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (statusText.startsWith("正在读取") || statusText.startsWith("本机服务空闲")) {
                                    setStatus("本机服务未连接");
                                }
                            }
                        });
                    }
                }
            });
            main.postDelayed(this, 4000);
        }
    };

    private void setStatus(String text) {
        statusText = text;
        if (footer != null) footer.setText(text == null ? "" : text);
    }

    private String httpGet(String path) throws Exception { return request("GET", path, null); }
    private String httpPost(String path, String body) throws Exception { return request("POST", path, body == null ? "" : body); }

    private String request(String method, String path, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(API_BASE + path).openConnection();
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
        conn.setRequestMethod(method);
        if ("POST".equals(method)) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = conn.getOutputStream();
            os.write((body == null ? "" : body).getBytes("UTF-8"));
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        if (is != null) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            is.close();
        }
        conn.disconnect();
        String text = bos.toString("UTF-8");
        if (code < 200 || code >= 300) {
            String err = "HTTP " + code;
            try { err = new JSONObject(text).optString("error", err); } catch (Exception ignored) {}
            throw new IllegalStateException(err);
        }
        return text;
    }

    // ---------- 左侧栏图标（与其他几项统一：41x41 圆形描边 + 线性符号） ----------

    private Bitmap makeIcon(int color, int alpha) {
        Bitmap bm = Bitmap.createBitmap(41, 41, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.1f);
        c.drawCircle(20.5f, 20.5f, 18.3f, p);
        p.setStrokeWidth(1.9f);
        float[] xs = {12.7f, 20.5f, 28.3f};
        for (float x : xs) c.drawLine(x, 10.5f, x, 30.5f, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(xs[0], 24.5f, 2.9f, p);
        c.drawCircle(xs[1], 15.5f, 2.9f, p);
        c.drawCircle(xs[2], 21.5f, 2.9f, p);
        return bm;
    }

    @Override public Bitmap getIconSel() { if (iconSel == null) iconSel = makeIcon(Color.WHITE, 255); return iconSel; }
    @Override public Bitmap getIconUnsel() { if (iconUnsel == null) iconUnsel = makeIcon(Color.WHITE, 153); return iconUnsel; }
    @Override public Bitmap getIconlosefoucs() { if (iconLose == null) iconLose = makeIcon(0xFF59759C, 255); return iconLose; }

    private static class Row {
        final String key;
        final String label;
        final String value;
        Row(String key, String label, String value) { this.key = key; this.label = label; this.value = value; }
    }

    private class RowAdapter extends BaseAdapter {
        private final Context ctx;
        private int selected = 0;

        RowAdapter(Context ctx) { this.ctx = ctx; }
        void setSelected(int pos) {
            if (pos != selected) { selected = pos; notifyDataSetChanged(); }
        }
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = rows.get(position);
            boolean sel = position == selected;
            LinearLayout rowView;
            TextView label;
            TextView value;
            if (convertView instanceof LinearLayout) {
                rowView = (LinearLayout) convertView;
                label = (TextView) rowView.getChildAt(0);
                value = (TextView) rowView.getChildAt(1);
            } else {
                rowView = new LinearLayout(ctx);
                rowView.setOrientation(LinearLayout.HORIZONTAL);
                rowView.setGravity(Gravity.CENTER_VERTICAL);
                rowView.setPadding(42, 0, 36, 0);
                label = new TextView(ctx);
                label.setSingleLine(true);
                label.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
                rowView.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
                value = new TextView(ctx);
                value.setSingleLine(true);
                value.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
                rowView.addView(value, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
                rowView.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 77));
            }
            rowView.setBackgroundColor(sel ? 0xDD0C86C8 : 0x55040C12);
            label.setText(row.label);
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f);
            label.setTextColor(sel ? Color.WHITE : 0xFFE8F4FA);
            value.setText(row.value);
            value.setTextSize(TypedValue.COMPLEX_UNIT_PX, 27f);
            value.setTextColor(sel ? Color.WHITE : 0xFF8FDFFF);
            return rowView;
        }
    }

    private interface ListCallbacks {
        void onAdjust(int position, int direction);
        void onActivate(int position);
    }

    private class SettingsListView extends ListView {
        private ListCallbacks callbacks;
        private int selectedPos = 0;

        SettingsListView(Context context) { super(context); }
        void setCallbacks(ListCallbacks callbacks) { this.callbacks = callbacks; }
        void setSelectedPos(int pos) {
            if (rows.isEmpty()) { selectedPos = 0; return; }
            if (pos < 0) pos = 0;
            if (pos >= rows.size()) pos = rows.size() - 1;
            selectedPos = pos;
            adapter.setSelected(pos);
            setSelection(pos);
        }
        int getSelectedPos() { return selectedPos; }
        private boolean move(int delta, int count) {
            int next = selectedPos + delta;
            if (next < 0 || next >= count) return true;
            setSelectedPos(next);
            return true;
        }
        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (callbacks == null || rows.isEmpty()) return super.onKeyDown(keyCode, event);
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return move(1, rows.size());
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return move(-1, rows.size());
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) { callbacks.onAdjust(selectedPos, -1); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) { callbacks.onAdjust(selectedPos, 1); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                callbacks.onActivate(selectedPos);
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
    }
}