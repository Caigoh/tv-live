package com.tianci.tv.openepg.ysettings;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

/** 频道列表侧栏图标：与其他项一致的 41x41 圆形描边 + 列表符号。 */
final class ChannelListIcons {
    private static Bitmap sel;
    private static Bitmap unsel;
    private static Bitmap lose;

    private ChannelListIcons() {}

    static Bitmap selected() {
        if (sel == null) sel = make(Color.WHITE, 255);
        return sel;
    }

    static Bitmap unselected() {
        if (unsel == null) unsel = make(Color.WHITE, 153);
        return unsel;
    }

    static Bitmap loseFocus() {
        if (lose == null) lose = make(0xFF59759C, 255);
        return lose;
    }

    private static Bitmap make(int color, int alpha) {
        Bitmap bm = Bitmap.createBitmap(41, 41, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.1f);
        c.drawCircle(20.5f, 20.5f, 18.3f, p);
        p.setStrokeWidth(1.5f);
        for (int i = 0; i < 3; i++) {
            float y = 13.2f + i * 7.2f;
            c.drawCircle(12.8f, y, 1.15f, p);
            c.drawLine(17.2f, y, 29.3f, y, p);
        }
        return bm;
    }
}
