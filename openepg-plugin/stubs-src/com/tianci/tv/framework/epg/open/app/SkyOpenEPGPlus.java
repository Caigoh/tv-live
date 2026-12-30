package com.tianci.tv.framework.epg.open.app;

import java.util.List;

public abstract class SkyOpenEPGPlus {
    public SkyOpenEPGContext context;
    public void init(SkyOpenEPGContext context) { this.context = context; }
    public abstract List<SkyOpenEPGPlusApp> getAppList();
}