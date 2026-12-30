package com.tianci.tv.openepg.ysettings;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.tianci.tv.define.object.Source;
import com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * 左侧栏“频道列表”页面：运行时替换原生 xw 的频道列表，保留同样的侧栏位置、图标和标题，
 * 但数据完全来自软路由 IPTV-API 的 /api/channels（包含真实分组与频道排序），
 * 选中频道后调用宿主 SkyTvSystemApi.switchChannel 切台。
 */
public class ChannelListEPG extends SkyOpenEPGPlusApp {
    private static final String TAG = "OpenEPGPlugin";
    private static final int COLUMN_WIDTH = 370;
    private static final int PANEL_WIDTH = 740;
    private static final int HEADER_HEIGHT = 141;
    private static final int ROW_HEIGHT = 106;
    private static final int BG_BODY = 0xFF1D1D20;
    private static final int BG_HEADER = 0xFF3598DC;
    private static final int BG_SELECTED = 0xE6111518;
    private static final int ACCENT_BLUE = 0xFF389FE0;
    private static final int TEXT_NORMAL = 0xFF9AA6AE;
    private static final int TEXT_BRIGHT = 0xFFD6E2EA;
    private static final int TEXT_CHANNEL = 0xFFB8C4CC;
    private static final int DIVIDER = 0x33FFFFFF;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private LinearLayout root;
    private ChannelListCategoryView catList;
    private ChannelListChannelView chList;
    private CategoryAdapter catAdapter;
    private ChannelAdapter chAdapter;

    private ChannelListData data;
    private List<ChannelListData.ChannelItem> currentChannels = new ArrayList<ChannelListData.ChannelItem>();
    private int selectedCat;
    private int selectedCh;
    private boolean started;
    private boolean inFullScene;
    private boolean loading;
    private boolean switching;
    private long lastLoadAt;
    private Object hostLauncher;
    private Object originalApp;

    public ChannelListEPG(com.tianci.tv.framework.epg.open.app.SkyOpenEPGContext context) {
        super(context);
    }

    @Override
    public String getName() {
        return "频道列表";
    }

    @Override
    public String getAppKey() {
        return "";
    }

    @Override
    public boolean enableShowTitle() {
        return false;
    }

    @Override
    public boolean enable(Source source) {
        return source != null && source.getSourceNameEnum() == Source.SOURCE_NAME_ENUM.IPLIVE;
    }

    @Override
    public Bitmap getIconSel() {
        return ChannelListIcons.selected();
    }

    @Override
    public Bitmap getIconUnsel() {
        return ChannelListIcons.unselected();
    }

    @Override
    public Bitmap getIconlosefoucs() {
        return ChannelListIcons.loseFocus();
    }

    void attachHost(Object launcher, Object original) {
        hostLauncher = launcher;
        originalApp = original;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureUi();
    }

    private void ensureUi() {
        if (root != null) return;
        final Context ctx = mContext.apk.apkContext;
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutParams(new ViewGroup.LayoutParams(PANEL_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setBackgroundColor(BG_BODY);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.addView(headerCell(ctx, "分类列表"), new LinearLayout.LayoutParams(COLUMN_WIDTH, HEADER_HEIGHT));
        header.addView(headerCell(ctx, "频道列表"), new LinearLayout.LayoutParams(COLUMN_WIDTH, HEADER_HEIGHT));
        root.addView(header, new LinearLayout.LayoutParams(PANEL_WIDTH, HEADER_HEIGHT));

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setBackgroundColor(BG_BODY);

        data = new ChannelListData();
        data.groups.add(new ChannelListData.GroupItem(ChannelListData.ALL_GROUP));

        catAdapter = new CategoryAdapter(ctx);
        chAdapter = new ChannelAdapter(ctx);
        catList = new ChannelListCategoryView(ctx);
        chList = new ChannelListChannelView(ctx);
        catList.setAdapter(catAdapter);
        chList.setAdapter(chAdapter);
        catList.setEvents(new ChannelListCategoryView.Events() {
            @Override
            public void onCategorySelected(int pos) {
                catAdapter.setSelectedPos(pos);
                if (pos == selectedCat) return;
                selectedCat = pos;
                selectedCh = 0;
                rebuildChannelList(true);
            }

            @Override
            public void onEnterChannels() {
                if (inFullScene) focusChannels();
            }

            @Override
            public void onBack() {
                backToSidebar();
            }

            @Override
            public void onListFocusChanged() {
                refreshHighlights();
            }
        });
        chList.setEvents(new ChannelListChannelView.Events() {
            @Override
            public void onChannelSelected(int pos) {
                selectedCh = pos;
                chAdapter.setSelectedPos(pos);
            }

            @Override
            public void onActivate(int pos) {
                activateChannel(pos);
            }

            @Override
            public void onLeft() {
                if (inFullScene) focusCategories();
            }

            @Override
            public void onBack() {
                backToSidebar();
            }

            @Override
            public void onListFocusChanged() {
                refreshHighlights();
            }
        });
        body.addView(catList, new LinearLayout.LayoutParams(COLUMN_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(chList, new LinearLayout.LayoutParams(COLUMN_WIDTH, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(body, new LinearLayout.LayoutParams(PANEL_WIDTH, 0, 1.0f));
        rebuildChannelList(true);
    }

    private TextView headerCell(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 60f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setBackgroundColor(BG_HEADER);
        return tv;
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
        ensureUi();
        loadData(false);
    }

    @Override
    public void onResume() {
        super.onResume();
        started = true;
        inFullScene = true;
        ensureUi();
        loadData(false);
        setListsFocusable(true);
        focusCategories();
    }

    @Override
    public void requestFocus() {
        super.requestFocus();
        if (inFullScene) focusCategories();
    }

    @Override
    public void onPause() {
        super.onPause();
        inFullScene = false;
        setListsFocusable(false);
        if (catList != null) catList.clearFocus();
        if (chList != null) chList.clearFocus();
        refreshHighlights();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && inFullScene) {
            backToSidebar();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void setListsFocusable(boolean focusable) {
        if (catList != null) {
            catList.setFocusable(focusable);
            catList.setFocusableInTouchMode(focusable);
        }
        if (chList != null) {
            chList.setFocusable(focusable);
            chList.setFocusableInTouchMode(focusable);
        }
    }

    private void focusCategories() {
        if (catList == null || !inFullScene) return;
        catList.setFocusable(true);
        catList.setFocusableInTouchMode(true);
        catList.setSelectedPos(selectedCat, true);
        catList.requestFocus();
        refreshHighlights();
    }

    private void focusChannels() {
        if (chList == null || !inFullScene || currentChannels.isEmpty()) return;
        chList.setFocusable(true);
        chList.setFocusableInTouchMode(true);
        chList.setSelectedPos(selectedCh, true);
        chList.requestFocus();
        refreshHighlights();
    }

    private void backToSidebar() {
        if (!inFullScene) return;
        inFullScene = false;
        setListsFocusable(false);
        if (catList != null) catList.clearFocus();
        if (chList != null) chList.clearFocus();
        refreshHighlights();
        boolean focused = ChannelListNativeApi.focusSidebarApp(hostLauncher, this);
        if (!focused) focused = ChannelListNativeApi.focusSidebarApp(hostLauncher, originalApp);
        if (!focused) {
            try {
                finish(this);
            } catch (Throwable ignored) {
            }
        }
    }

    private void refreshHighlights() {
        if (catAdapter != null) catAdapter.notifyDataSetChanged();
        if (chAdapter != null) chAdapter.notifyDataSetChanged();
    }

    // ---------- 数据加载（来自软路由 IPTV-API） ----------

    private void loadData(boolean force) {
        if (loading) return;
        long now = System.currentTimeMillis();
        boolean hasRealData = data != null && data.groups.size() > 1;
        if (!force && hasRealData && now - lastLoadAt < 30000L) return;
        loading = true;
        if (!hasRealData) chAdapter.setPlaceholder("正在加载频道…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final ChannelListData loaded = ChannelListData.load();
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            lastLoadAt = System.currentTimeMillis();
                            applyData(loaded);
                        }
                    });
                } catch (final Throwable t) {
                    Log.w(TAG, "channel list load failed", t);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            loading = false;
                            boolean has = data != null && data.groups.size() > 1;
                            if (!has) chAdapter.setPlaceholder("读取频道列表失败，按返回重试");
                            Log.w(TAG, "channel list load failed: " + t);
                        }
                    });
                }
            }
        });
    }

    private void applyData(ChannelListData loaded) {
        String keepCat = data != null && selectedCat < data.groups.size()
                ? data.groups.get(selectedCat).name : ChannelListData.ALL_GROUP;
        String keepCh = currentChannels != null && selectedCh >= 0 && selectedCh < currentChannels.size()
                ? currentChannels.get(selectedCh).name : "";
        data = loaded;
        int catPos = 0;
        for (int i = 0; i < data.groups.size(); i++) {
            if (data.groups.get(i).name.equals(keepCat)) {
                catPos = i;
                break;
            }
        }
        selectedCat = catPos;
        List<ChannelListData.ChannelItem> list = data.channelsFor(selectedCat);
        int chPos = 0;
        if (keepCh.length() > 0) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).name.equals(keepCh)) {
                    chPos = i;
                    break;
                }
            }
        }
        selectedCh = chPos;
        if (catList != null) catList.setSelectedPos(selectedCat, true);
        rebuildChannelList(true);
        if (inFullScene) focusCategories();
    }

    private void rebuildChannelList(boolean resetScroll) {
        currentChannels = data.channelsFor(selectedCat);
        if (selectedCh < 0) selectedCh = 0;
        if (selectedCh >= currentChannels.size()) selectedCh = Math.max(0, currentChannels.size() - 1);
        if (chAdapter != null) {
            chAdapter.setChannels(currentChannels);
            chAdapter.setSelectedPos(selectedCh);
        }
        if (chList != null) {
            chList.setItemCount(currentChannels.size());
            if (resetScroll) chList.resetToTop();
            chList.setSelectedPos(selectedCh, !resetScroll);
        }
        if (catAdapter != null) catAdapter.notifyDataSetChanged();
    }

    private void activateChannel(int pos) {
        if (switching) return;
        if (pos < 0 || pos >= currentChannels.size()) return;
        final ChannelListData.ChannelItem requested = currentChannels.get(pos);
        final ChannelListData dataSnapshot = data;
        final Object listener = ChannelListNativeApi.listenerOf(mContext);
        switching = true;
        chAdapter.setSwitchingPos(pos);
        toast("正在切换到 " + requested.name + "…");
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    ChannelListData.ChannelItem target = requested;
                    JSONObject resolvedPlan = null;
                    try {
                        resolvedPlan = ChannelListNativeApi.resolveChannel(requested.id);
                    } catch (Throwable ignored) {
                    }
                    final JSONObject plan = resolvedPlan;
                    String action = plan == null ? "play" : plan.optString("action", "play");
                    if ("block".equals(action)) {
                        final String reason = plan.optString("reason", "该频道暂不支持播放");
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                switching = false;
                                chAdapter.setSwitchingPos(-1);
                                toast("无法播放：" + reason);
                            }
                        });
                        return;
                    }
                    if ("redirect".equals(action)) {
                        ChannelListData.ChannelItem alt = dataSnapshot == null ? null
                                : dataSnapshot.findById(plan.optString("to_id", ""));
                        if (alt == null && dataSnapshot != null) {
                            alt = dataSnapshot.findByName(plan.optString("to_name", ""));
                        }
                        if (alt == null) {
                            final String reason = "未找到兼容的普通频道，已阻止播放 " + requested.name;
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    switching = false;
                                    chAdapter.setSwitchingPos(-1);
                                    toast("无法播放：" + reason);
                                }
                            });
                            return;
                        }
                        target = alt;
                        final String altName = alt.name;
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                toast("老电视不支持 4K/8K，已改用 " + altName);
                            }
                        });
                    }
                    final ChannelListData.ChannelItem effective = target;
                    // 先让本机服务把目标频道预热到首片（或缓冲）就绪，再切台，避免原生无信号提示。
                    ChannelListNativeApi.prewarm(effective.id);
                    final boolean ok = ChannelListNativeApi.switchChannelByItem(listener, effective);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            switching = false;
                            chAdapter.setSwitchingPos(-1);
                            if (ok) {
                                toast("正在播放 " + effective.name);
                                main.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        ChannelListNativeApi.finishOpenEpg();
                                    }
                                }, 300L);
                            } else {
                                toast("切换失败：系统未接受频道 " + effective.name);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    Log.w(TAG, "switch channel failed: " + requested.name, t);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            switching = false;
                            chAdapter.setSwitchingPos(-1);
                            toast("切换失败：" + shortMessage(t));
                        }
                    });
                }
            }
        });
    }

    private static String shortMessage(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.length() == 0) m = t.getClass().getSimpleName();
        return m;
    }

    private void toast(String text) {
        try {
            Toast.makeText(mContext.apk.apkContext, text, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private class CategoryAdapter extends BaseAdapter {
        private final Context ctx;
        private int selected;

        CategoryAdapter(Context ctx) {
            this.ctx = ctx;
        }

        void setSelectedPos(int pos) {
            if (pos != selected) {
                selected = pos;
                notifyDataSetChanged();
            }
        }

        @Override
        public int getCount() {
            return data == null ? 0 : data.groups.size();
        }

        @Override
        public Object getItem(int position) {
            return data.groups.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            boolean focused = catList != null && catList.isFocused();
            boolean sel = position == selected;
            LinearLayout outer = new LinearLayout(ctx);
            outer.setOrientation(LinearLayout.VERTICAL);
            outer.setBackgroundColor(sel && focused ? BG_SELECTED : Color.TRANSPARENT);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            View accent = new View(ctx);
            accent.setBackgroundColor(sel && focused ? ACCENT_BLUE : Color.TRANSPARENT);
            row.addView(accent, new LinearLayout.LayoutParams(4, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView tv = new TextView(ctx);
            tv.setText(data.groups.get(position).name);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 38f);
            tv.setTextColor(sel ? (focused ? Color.WHITE : TEXT_BRIGHT) : TEXT_NORMAL);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(24, 0, 14, 0);
            tv.setIncludeFontPadding(false);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
            outer.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT - 2));

            View line = new View(ctx);
            line.setBackgroundColor(DIVIDER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = 28;
            lp.rightMargin = 28;
            outer.addView(line, lp);
            outer.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT));
            return outer;
        }
    }

    private class ChannelAdapter extends BaseAdapter {
        private final Context ctx;
        private List<ChannelListData.ChannelItem> channels = new ArrayList<ChannelListData.ChannelItem>();
        private int selected;
        private int switchingPos = -1;
        private String placeholder = "正在加载频道…";

        ChannelAdapter(Context ctx) {
            this.ctx = ctx;
        }

        void setChannels(List<ChannelListData.ChannelItem> list) {
            channels = list == null ? new ArrayList<ChannelListData.ChannelItem>() : list;
            switchingPos = -1;
            notifyDataSetChanged();
        }

        void setPlaceholder(String text) {
            placeholder = text;
            notifyDataSetChanged();
        }

        void setSelectedPos(int pos) {
            if (pos != selected) {
                selected = pos;
                notifyDataSetChanged();
            }
        }

        void setSwitchingPos(int pos) {
            switchingPos = pos;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return channels.isEmpty() ? 1 : channels.size();
        }

        @Override
        public Object getItem(int position) {
            return channels.isEmpty() ? null : channels.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            boolean focused = chList != null && chList.isFocused();
            LinearLayout outer = new LinearLayout(ctx);
            outer.setOrientation(LinearLayout.VERTICAL);
            if (channels.isEmpty()) {
                TextView tv = new TextView(ctx);
                tv.setText(placeholder);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f);
                tv.setTextColor(TEXT_NORMAL);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(30, 0, 18, 0);
                tv.setSingleLine(true);
                outer.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT));
                outer.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT));
                return outer;
            }
            ChannelListData.ChannelItem item = channels.get(position);
            boolean sel = position == selected;
            outer.setBackgroundColor(sel && focused ? BG_SELECTED : Color.TRANSPARENT);

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            View accent = new View(ctx);
            accent.setBackgroundColor(sel && focused ? ACCENT_BLUE : Color.TRANSPARENT);
            row.addView(accent, new LinearLayout.LayoutParams(4, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView tv = new TextView(ctx);
            String text = String.format("%02d %s", position + 1, item.name);
            if (position == switchingPos) text = text + "  切换中…";
            tv.setText(text);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 36f);
            tv.setTextColor(sel && focused ? Color.WHITE : TEXT_CHANNEL);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPadding(26, 0, 14, 0);
            tv.setIncludeFontPadding(false);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));
            outer.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT - 2));

            View line = new View(ctx);
            line.setBackgroundColor(DIVIDER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            lp.leftMargin = 28;
            lp.rightMargin = 28;
            outer.addView(line, lp);
            outer.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ROW_HEIGHT));
            return outer;
        }
    }
}
