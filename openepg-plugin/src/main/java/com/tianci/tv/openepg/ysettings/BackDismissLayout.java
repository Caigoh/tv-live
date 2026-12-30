package com.tianci.tv.openepg.ysettings;

import android.content.Context;
import android.view.KeyEvent;
import android.widget.LinearLayout;

/**
 * 浮层页面根容器：在 dispatchKeyEvent 阶段统一拦截 BACK 键。
 * 列表或子控件持有焦点时按键事件仍会经过根容器，避免各页面 BACK 失效。
 */
public class BackDismissLayout extends LinearLayout {
    public interface BackHandler {
        /** 返回 true 表示已处理并关闭页面。 */
        boolean onBack();
    }

    private BackHandler handler;
    private boolean backHandled;

    public BackDismissLayout(Context context) {
        super(context);
    }

    public void setBackHandler(BackHandler handler) {
        this.handler = handler;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (handler != null && handler.onBack()) {
                    backHandled = true;
                    return true;
                }
            } else if (event.getAction() == KeyEvent.ACTION_UP && backHandled) {
                backHandled = false;
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
