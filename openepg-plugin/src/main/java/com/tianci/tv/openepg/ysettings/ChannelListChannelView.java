package com.tianci.tv.openepg.ysettings;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.widget.ListView;

/** 频道列表：上下选台、左回分类、确定切台。 */
final class ChannelListChannelView extends ListView {
    interface Events {
        void onChannelSelected(int pos);
        void onActivate(int pos);
        void onLeft();
        void onBack();
        void onListFocusChanged();
    }

    private static final int ROW_HEIGHT = 106;
    private Events events;
    private int selectedPos;
    private int itemCount;

    ChannelListChannelView(Context context) {
        super(context);
        setSelector(new ColorDrawable(Color.TRANSPARENT));
        setDivider(null);
        setDividerHeight(0);
        setVerticalScrollBarEnabled(false);
        setCacheColorHint(Color.TRANSPARENT);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setItemsCanFocus(false);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        setPadding(0, 40, 0, 0);
    }

    void setEvents(Events events) {
        this.events = events;
    }

    void setItemCount(int count) {
        itemCount = Math.max(0, count);
    }

    void setSelectedPos(int pos, boolean ensureVisible) {
        if (itemCount <= 0) {
            selectedPos = 0;
            return;
        }
        if (pos < 0) pos = 0;
        if (pos >= itemCount) pos = itemCount - 1;
        selectedPos = pos;
        if (events != null) events.onChannelSelected(pos);
        if (ensureVisible) ensureVisible(pos);
    }

    void resetToTop() {
        setSelectionFromTop(0, 0);
    }

    private void ensureVisible(int pos) {
        if (getChildCount() == 0) {
            setSelection(pos);
            return;
        }
        int first = getFirstVisiblePosition();
        int last = getLastVisiblePosition();
        if (pos >= first && pos <= last) return;
        if (pos < first) {
            setSelectionFromTop(pos, 0);
        } else {
            int offset = getHeight() - getPaddingTop() - getPaddingBottom() - ROW_HEIGHT;
            if (offset < 0) offset = 0;
            setSelectionFromTop(pos, offset);
        }
    }

    private void move(int delta) {
        if (itemCount <= 0) return;
        int next = selectedPos + delta;
        if (next < 0 || next >= itemCount) return;
        setSelectedPos(next, true);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            move(1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            move(-1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (events != null) events.onLeft();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (events != null) events.onActivate(selectedPos);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (events != null) events.onBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (events != null) events.onListFocusChanged();
    }
}
