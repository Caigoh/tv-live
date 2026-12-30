package com.tianci.tv.framework.epg.open.app;

import android.graphics.Bitmap;
import android.view.KeyEvent;
import com.tianci.tv.define.object.Source;

public abstract class SkyOpenEPGPlusApp extends SkyOpenEPGPlusAppScene {
    public SkyOpenEPGPlusApp(SkyOpenEPGContext context) { super(context); }
    public abstract Bitmap getIconSel();
    public abstract Bitmap getIconUnsel();
    public abstract Bitmap getIconlosefoucs();
    public void onCreate() {}
    public void onStart() {}
    public void onStop() {}
    public void onResume() {}
    public void onPause() {}
    public void requestFocus() {}
    public void showFullAppScene(SkyOpenEPGPlusAppScene scene) {}
    public void hideFullAppScene(SkyOpenEPGPlusAppScene scene) {}
    public void finish(SkyOpenEPGPlusApp app) {}
    public boolean onKeyDown(int keyCode, KeyEvent event) { return false; }
    public boolean enable(Source source) { return true; }
    public String getAppKey() { return ""; }
}