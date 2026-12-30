package com.tianci.tv.framework.epg.open.app;

import android.graphics.Bitmap;
import android.view.KeyEvent;
import android.view.View;
import com.tianci.tv.define.object.Source;

public abstract class SkyOpenEPGPlusAppScene {
    public SkyOpenEPGContext mContext;
    public SkyOpenEPGPlusAppScene(SkyOpenEPGContext context) { this.mContext = context; }
    public abstract View getContentView();
    public abstract String getName();
    public boolean enableShowTitle() { return true; }
}

abstract class Placeholder {}