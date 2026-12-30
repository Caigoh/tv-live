package com.tianci.tv.openepg.ysettings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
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
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 左侧栏独立入口“线路切换”：只显示当前正在播放的节目实际可用的线路，
 * 选择后写入单频道线路记忆并立即重载当前频道，不等待整库同步、不影响其他频道。
 */
public class LineSwitchEPG extends SkyOpenEPGPlusApp {
    private static final String API_BASE = "http://127.0.0.1:21088";
    private static final String APP_KEY = "com.tianci.tv.openepg.caigoh:sky.iptvlines";
    private static final int PANEL_WIDTH = 1040;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private LinearLayout root;
    private LineListView list;
    private LineAdapter adapter;
    private TextView subtitle;
    private TextView footer;
    private Bitmap iconSel;
    private Bitmap iconUnsel;
    private Bitmap iconLose;

    private final List<LineInfo> lines = new ArrayList<LineInfo>();
    private boolean started;
    private boolean inFullScene;
    private boolean polling;
    private boolean building;
    private boolean applying;
    private boolean loadedOnce;

    private String channelId = "";
    private String channelName = "";
    private String quality = "hd";
    private int effectiveLine = -1;
    private String statusText = "正在读取当前节目的可用线路…";

    public LineSwitchEPG(com.tianci.tv.framework.epg.open.app.SkyOpenEPGContext context) {
        super(context);
    }

    @Override
    public String getName() {
        return "线路切换";
    }

    @Override
    public String getAppKey() {
        return APP_KEY;
    }

    @Override
    public boolean enable(Source source) {
        return source != null && source.getSourceNameEnum() == Source.SOURCE_NAME_ENUM.IPLIVE;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureUi();
    }

    private void ensureUi() {
        if (root != null || building) return;
        building = true;
        try {
            final Context ctx = mContext.apk.apkContext;
            BackDismissLayout backRoot = new BackDismissLayout(ctx);
            backRoot.setBackHandler(new BackDismissLayout.BackHandler() {
                @Override
                public boolean onBack() {
                    if (!inFullScene) return false;
                    closeOverlay();
                    return true;
                }
            });
            root = backRoot;
            root.setOrientation(LinearLayout.VERTICAL);
            root.setLayoutParams(new ViewGroup.LayoutParams(
                PANEL_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT));
            root.setBackgroundColor(0xF20A1722);

            LinearLayout header = new LinearLayout(ctx);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0xFF00A5EC, 0xFF0077B8});
            header.setBackgroundDrawable(gd);
            TextView title = new TextView(ctx);
            title.setText("线路切换");
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 50f);
            title.setPadding(0, 0, 0, 0);
            title.setGravity(Gravity.CENTER);
            header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));

            subtitle = new TextView(ctx);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f);
            subtitle.setTextColor(0xFFD8F2FF);
            subtitle.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
            subtitle.setPadding(24, 0, 40, 0);
            subtitle.setSingleLine(true);
            header.addView(subtitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
            root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 132));

            list = new LineListView(ctx);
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
            adapter = new LineAdapter(ctx);
            list.setAdapter(adapter);
            list.setCallbacks(new LineCallbacks() {
                @Override
                public void onActivate(int position) {
                    if (!applying && position >= 0 && position < lines.size()) {
                        applyLine(lines.get(position));
                    }
                }
                @Override
                public void onBack() {
                    closeOverlay();
                }
            });
            root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

            footer = new TextView(ctx);
            footer.setTextSize(TypedValue.COMPLEX_UNIT_PX, 20f);
            footer.setTextColor(0xFFB8D8E8);
            footer.setPadding(36, 0, 36, 0);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setBackgroundColor(0x99040D14);
            footer.setSingleLine(true);
            footer.setText(statusText);
            root.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 64));

            rebuildRows(false);
        } finally {
            building = false;
        }
    }

    private void rebuildRows(boolean preserveSelection) {
        int keepPos = list != null ? list.getSelectedPos() : -1;
        int keepIndex = (preserveSelection && keepPos >= 0 && keepPos < lines.size())
            ? lines.get(keepPos).index : -1;
        if (lines.isEmpty()) {
            LineInfo placeholder = new LineInfo();
            placeholder.index = -1;
            placeholder.host = channelId.length() == 0 ? "当前没有检测到正在播放的 IPTV 节目" : "当前节目没有可切换的线路";
            lines.add(placeholder);
        }
        int activePos = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).index == effectiveLine) {
                activePos = i;
                break;
            }
        }
        int wantPos = activePos >= 0 ? activePos : 0;
        if (keepIndex >= 0) {
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).index == keepIndex) {
                    wantPos = i;
                    break;
                }
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (list != null) list.setSelectedPos(wantPos);
        if (subtitle != null) {
            String name = channelName == null || channelName.length() == 0 ? "当前节目" : channelName;
            int count = 0;
            for (LineInfo info : lines) if (info.index >= 0) count++;
            subtitle.setText(name + " · 可用线路 " + count);
        }
        if (footer != null) footer.setText(statusText);
    }

    @Override
    public View getContentView() {
        ensureUi();
        return root;
    }

    @Override
    public void onStart() {
        super.onStart();
        started = true;
        loadChannelLines(false);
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
        // 不再全屏：保留左侧栏，线路列表显示在右侧面板中
        inFullScene = true;
        started = true;
        loadChannelLines(false);
        startPolling();
        if (list != null) {
            list.setFocusable(true);
            list.setFocusableInTouchMode(true);
            list.setSelectedPos(preferredPos());
            list.requestFocus();
        }
    }

    private int preferredPos() {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).index == effectiveLine) return i;
        }
        return 0;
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
            list.setSelectedPos(preferredPos());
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
        if (!inFullScene) return;
        inFullScene = false;
        leaveFullScene();
        finish(this);
        // 用宿主注册的 app 引用关闭 OpenEPG（不依赖静态 Activity 字段）
        if (OpenEPGActivity.activity != null) {
            OpenEPGActivity.activity.finish();
        }
    }

    // ---------- 切换当前节目的线路 ----------

    private void applyLine(final LineInfo target) {
        if (target.index < 0) {
            setStatus("当前节目没有可用线路");
            return;
        }
        if (target.index == effectiveLine) {
            setStatus("当前正在使用线路 " + (target.index + 1));
            return;
        }
        if (channelId == null || channelId.length() == 0) {
            setStatus("未取到当前频道，请先返回播放再打开");
            return;
        }
        applying = true;
        final int prevEffective = effectiveLine;
        final String currentId = channelId;
        final String currentName = channelName;
        setStatus("正在切换为线路 " + (target.index + 1) + "（" + target.label + "）…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                boolean savedNewLine = false;
                try {
                    JSONObject body = new JSONObject();
                    body.put("channel_id", currentId);
                    body.put("line", target.index);
                    body.put("quality", quality);
                    // 只保存单频道线路；重载由插件直接重切当前频道，不再让服务端发 CH+/CH-。
                    body.put("apply", false);
                    JSONObject res = new JSONObject(httpPost("/api/native/channel_line", body.toString()));
                    if (!res.optBoolean("ok", false)) {
                        throw new IllegalStateException(res.optString("error", "切换失败"));
                    }
                    savedNewLine = true;
                    if (!ChannelListNativeApi.reloadCurrentChannel(mContext, currentId, currentName)) {
                        throw new IllegalStateException("系统未接受当前频道重载");
                    }
                    final int newLine = target.index;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            effectiveLine = newLine;
                            applying = false;
                            refreshHeaderOnly();
                            adapter.notifyDataSetChanged();
                            setStatus("已切换为线路 " + (newLine + 1) + "，正在重载当前频道…");
                            // 与频道列表切台一致：原生 switchChannel 已接受，稍后收起浮层露出播放画面。
                            main.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    closeOverlay();
                                }
                            }, 300L);
                        }
                    });
                } catch (final Exception e) {
                    if (savedNewLine && prevEffective >= 0) {
                        try {
                            JSONObject revert = new JSONObject();
                            revert.put("channel_id", currentId);
                            revert.put("line", prevEffective);
                            revert.put("quality", quality);
                            revert.put("apply", false);
                            httpPost("/api/native/channel_line", revert.toString());
                        } catch (Exception ignored) {
                        }
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            applying = false;
                            effectiveLine = prevEffective;
                            refreshHeaderOnly();
                            adapter.notifyDataSetChanged();
                            String msg = e.getMessage();
                            setStatus("切换失败：" + (msg == null ? "电视本机服务不可达" : msg));
                        }
                    });
                }
            }
        });
    }

    private void refreshHeaderOnly() {
        if (subtitle != null) {
            String name = channelName == null || channelName.length() == 0 ? "当前节目" : channelName;
            int count = 0;
            for (LineInfo info : lines) if (info.index >= 0) count++;
            subtitle.setText(name + " · 可用线路 " + count);
        }
    }

    // ---------- 读取当前节目可用线路 ----------

    private void startPolling() {
        if (polling) return;
        polling = true;
        main.postDelayed(pollTask, 3000);
    }

    private void stopPolling() {
        polling = false;
        main.removeCallbacks(pollTask);
    }

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling || !started) return;
            if (!applying) loadChannelLines(true);
            main.postDelayed(this, 3500);
        }
    };

    private void loadChannelLines(final boolean quiet) {
        if (!quiet && !loadedOnce) setStatus("正在读取当前节目的可用线路…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONObject j = new JSONObject(httpGet("/api/native/channel_lines"));
                    final String cid = j.optString("channel_id", "");
                    final String cname = j.optString("channel_name", "");
                    final String q = j.optString("quality", "hd");
                    final int eff = j.optInt("effective_line", -1);
                    JSONArray arr = j.optJSONArray("lines");
                    final List<LineInfo> parsed = new ArrayList<LineInfo>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            LineInfo info = new LineInfo();
                            info.index = o.optInt("index", -1);
                            info.label = o.optString("label", "");
                            info.host = o.optString("host", "");
                            info.active = o.optBoolean("active", false);
                            if (info.index >= 0) parsed.add(info);
                        }
                    }
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (applying) return;
                            boolean channelChanged = !cid.equals(channelId);
                            boolean listChanged = parsed.size() != countRealLines() || channelChanged;
                            if (!listChanged) {
                                for (int i = 0; i < parsed.size(); i++) {
                                    LineInfo a = parsed.get(i);
                                    LineInfo b = null;
                                    int k = 0;
                                    for (LineInfo x : lines) {
                                        if (x.index >= 0) {
                                            if (k == i) { b = x; break; }
                                            k++;
                                        }
                                    }
                                    if (b == null || a.index != b.index || !a.label.equals(b.label)
                                        || !a.host.equals(b.host)) {
                                        listChanged = true;
                                        break;
                                    }
                                }
                            }
                            channelId = cid;
                            channelName = cname;
                            quality = q;
                            effectiveLine = eff;
                            if (channelChanged || listChanged) {
                                List<LineInfo> old = new ArrayList<LineInfo>(lines);
                                int keepSel = list != null ? list.getSelectedPos() : 0;
                                int keepIndex = keepSel >= 0 && keepSel < old.size() ? old.get(keepSel).index : -1;
                                lines.clear();
                                lines.addAll(parsed);
                                int want = -1;
                                for (int i = 0; i < lines.size(); i++) {
                                    if (lines.get(i).index == keepIndex) { want = i; break; }
                                }
                                if (want < 0) {
                                    for (int i = 0; i < lines.size(); i++) {
                                        if (lines.get(i).index == effectiveLine) { want = i; break; }
                                    }
                                }
                                if (want < 0) want = 0;
                                rebuildRows(false);
                                if (list != null) list.setSelectedPos(want);
                                if (!quiet) setStatus(parsed.isEmpty() ? "当前节目没有可切换的线路" : "选择线路后按确定键立即切换");
                            } else {
                                refreshHeaderOnly();
                                adapter.notifyDataSetChanged();
                                if (!quiet) setStatus("选择线路后按确定键立即切换");
                            }
                            loadedOnce = true;
                        }
                    });
                } catch (final Exception e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!quiet) {
                                lines.clear();
                                LineInfo info = new LineInfo();
                                info.index = -1;
                                info.host = "未检测到正在播放的 IPTV 频道";
                                lines.add(info);
                                effectiveLine = -1;
                                rebuildRows(false);
                                setStatus("无法读取当前节目：请确认正在通过本机代理播放 IPTV");
                            }
                        }
                    });
                }
            }
        });
    }

    private int countRealLines() {
        int n = 0;
        for (LineInfo info : lines) if (info.index >= 0) n++;
        return n;
    }

    private void setStatus(String text) {
        statusText = text;
        if (footer != null) footer.setText(text == null ? "" : text);
    }

    private String httpGet(String path) throws Exception {
        return request("GET", path, null);
    }

    private String httpPost(String path, String body) throws Exception {
        return request("POST", path, body == null ? "" : body);
    }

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
            try {
                err = new JSONObject(text).optString("error", err);
            } catch (Exception ignored) {
            }
            throw new IllegalStateException(err);
        }
        return text;
    }

    // ---------- 左侧栏图标（和其他几项统一：41x41 圆形描边 + 内部线性符号） ----------

    private Bitmap makeIcon(int color, int alpha) {
        Bitmap bm = Bitmap.createBitmap(41, 41, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.1f);
        c.drawCircle(20.5f, 20.5f, 18.3f, p);
        p.setStrokeWidth(1.9f);
        c.drawLine(11.5f, 15.5f, 29.5f, 15.5f, p);
        c.drawLine(29.5f, 15.5f, 25.0f, 11.5f, p);
        c.drawLine(29.5f, 15.5f, 25.0f, 19.5f, p);
        c.drawLine(29.5f, 25.5f, 11.5f, 25.5f, p);
        c.drawLine(11.5f, 25.5f, 16.0f, 21.5f, p);
        c.drawLine(11.5f, 25.5f, 16.0f, 29.5f, p);
        return bm;
    }

    @Override
    public Bitmap getIconSel() {
        if (iconSel == null) iconSel = makeIcon(Color.WHITE, 255);
        return iconSel;
    }

    @Override
    public Bitmap getIconUnsel() {
        if (iconUnsel == null) iconUnsel = makeIcon(Color.WHITE, 153);
        return iconUnsel;
    }

    @Override
    public Bitmap getIconlosefoucs() {
        if (iconLose == null) iconLose = makeIcon(0xFF59759C, 255);
        return iconLose;
    }

    // ---------- 行模型与列表控件 ----------

    private static class LineInfo {
        int index;
        String label = "";
        String host = "";
        boolean active;
    }

    private class LineAdapter extends BaseAdapter {
        private final Context ctx;
        private int selected = 0;

        LineAdapter(Context ctx) {
            this.ctx = ctx;
        }

        void setSelected(int pos) {
            if (pos != selected) {
                selected = pos;
                notifyDataSetChanged();
            }
        }

        @Override
        public int getCount() {
            return lines.size();
        }

        @Override
        public Object getItem(int position) {
            return lines.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LineInfo info = lines.get(position);
            boolean selectable = info.index >= 0;
            boolean sel = position == selected && selectable;
            boolean current = selectable && info.index == effectiveLine;

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(42, 0, 36, 0);
            row.setBackgroundColor(sel ? 0xDD0C86C8 : 0x55040C12);

            LinearLayout left = new LinearLayout(ctx);
            left.setOrientation(LinearLayout.VERTICAL);
            left.setGravity(Gravity.CENTER_VERTICAL);

            if (!selectable) {
                TextView empty = new TextView(ctx);
                empty.setText(info.host);
                empty.setTextSize(TypedValue.COMPLEX_UNIT_PX, 27f);
                empty.setTextColor(0xFF9DB9CC);
                empty.setSingleLine(true);
                left.addView(empty, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                LinearLayout nameRow = new LinearLayout(ctx);
                nameRow.setOrientation(LinearLayout.HORIZONTAL);
                nameRow.setGravity(Gravity.CENTER_VERTICAL);
                TextView name = new TextView(ctx);
                name.setText("线路 " + (info.index + 1));
                name.setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f);
                name.setTextColor(sel ? Color.WHITE : 0xFFE8F4FA);
                name.setSingleLine(true);
                nameRow.addView(name, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                if (info.label != null && info.label.length() > 0) {
                    TextView kind = new TextView(ctx);
                    kind.setText("  " + info.label);
                    kind.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f);
                    kind.setTextColor(sel ? Color.WHITE : 0xFF8FDFFF);
                    kind.setSingleLine(true);
                    nameRow.addView(kind, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                left.addView(nameRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView detail = new TextView(ctx);
                detail.setText(info.host == null || info.host.length() == 0 ? "" : info.host);
                detail.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f);
                detail.setTextColor(sel ? 0xFFD8F2FF : 0xFF8FAFC2);
                detail.setSingleLine(true);
                left.addView(detail, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }

            row.addView(left, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));

            TextView right = new TextView(ctx);
            if (selectable) {
                if (current) {
                    right.setText("当前使用");
                    right.setTextColor(sel ? Color.WHITE : 0xFF8FDFFF);
                } else if (sel) {
                    right.setText("按确定键切换");
                    right.setTextColor(Color.WHITE);
                } else {
                    right.setText("");
                }
                right.setTextSize(TypedValue.COMPLEX_UNIT_PX, 25f);
                right.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
                right.setSingleLine(true);
                row.addView(right, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }

            row.setLayoutParams(new AbsListView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 104));
            return row;
        }
    }

    private interface LineCallbacks {
        void onActivate(int position);
        void onBack();
    }

    private class LineListView extends ListView {
        private LineCallbacks callbacks;
        private int selectedPos = 0;

        LineListView(Context context) {
            super(context);
        }

        void setCallbacks(LineCallbacks callbacks) {
            this.callbacks = callbacks;
        }

        void setSelectedPos(int pos) {
            if (lines.isEmpty()) {
                selectedPos = 0;
                return;
            }
            if (pos < 0) pos = 0;
            if (pos >= lines.size()) pos = lines.size() - 1;
            selectedPos = pos;
            adapter.setSelected(pos);
            setSelection(pos);
        }

        int getSelectedPos() {
            return selectedPos;
        }

        private boolean move(int delta) {
            int next = selectedPos + delta;
            while (next >= 0 && next < lines.size() && lines.get(next).index < 0) {
                next += delta;
            }
            if (next < 0 || next >= lines.size()) return true;
            setSelectedPos(next);
            return true;
        }

        @Override
        public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (callbacks == null || lines.isEmpty()) {
                return super.onKeyDown(keyCode, event);
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return move(1);
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                return move(-1);
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                callbacks.onActivate(selectedPos);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_BACK) {
                callbacks.onBack();
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }
    }
}
