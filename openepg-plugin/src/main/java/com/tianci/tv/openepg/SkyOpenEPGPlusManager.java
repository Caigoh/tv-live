package com.tianci.tv.openepg;

import com.tianci.tv.framework.epg.open.app.SkyOpenEPGContext;
import com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlus;
import com.tianci.tv.framework.epg.open.app.SkyOpenEPGPlusApp;
import com.tianci.tv.openepg.ysettings.ChannelListInjector;
import com.tianci.tv.openepg.ysettings.IptvSettingsEPG;
import com.tianci.tv.openepg.ysettings.LineSwitchEPG;
import java.util.ArrayList;
import java.util.List;

/** 直播助手（OpenEPG）插件入口：给左侧栏新增“线路切换”和“直播设置”应用（直播源由软路由 IPTV-API 管理，不放电视端）。 */
public class SkyOpenEPGPlusManager extends SkyOpenEPGPlus {
    private List<SkyOpenEPGPlusApp> appList;

    @Override
    public void init(SkyOpenEPGContext context) {
        super.init(context);
        // 启动时把原生“频道列表”槽位替换成读取 IPTV-API 的版本；
        // 注入完成后（或超时）再由 DefaultEntryHelper 应用 TV 本地默认焦点配置。
        ChannelListInjector.start(context);
    }

    @Override
    public List<SkyOpenEPGPlusApp> getAppList() {
        if (appList == null) {
            appList = new ArrayList<SkyOpenEPGPlusApp>();
            appList.add(new LineSwitchEPG(context));
            appList.add(new IptvSettingsEPG(context));
        }
        return appList;
    }
}