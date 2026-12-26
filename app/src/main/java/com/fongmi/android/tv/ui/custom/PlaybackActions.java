package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;

import com.fongmi.android.tv.R;

import java.util.ArrayList;
import java.util.List;

/** Flat horizontal playback action strip: no nested submenus or Back hops. */
public final class PlaybackActions extends LinearLayout {
    private LinearLayout primary, media, advanced;
    private Runnable onNavigate;

    public void setOnNavigate(Runnable listener) {
        onNavigate = listener;
    }

    public PlaybackActions(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onFinishInflate() {
        super.onFinishInflate();
        primary = findViewById(R.id.primaryActions);
        media = findViewById(R.id.mediaActions);
        advanced = findViewById(R.id.advancedActions);
        setOrientation(HORIZONTAL);
        for (int id : new int[]{R.id.openMedia, R.id.openAdvanced, R.id.closeMedia, R.id.closeAdvanced}) {
            View toggle = findViewById(id);
            if (toggle != null) toggle.setVisibility(GONE);
        }
        if (primary != null) primary.setVisibility(VISIBLE);
        if (media != null) media.setVisibility(VISIBLE);
        if (advanced != null) advanced.setVisibility(VISIBLE);
    }

    public boolean back() {
        return false;
    }

    public void focusAction(View preferred) {
        if (preferred != null && available(preferred) && preferred.requestFocus()) return;
        for (View button : collectButtons()) {
            if (available(button) && button.requestFocus()) return;
        }
    }

    private List<View> collectButtons() {
        List<View> buttons = new ArrayList<>();
        for (LinearLayout group : new LinearLayout[]{primary, media, advanced}) {
            if (group == null) continue;
            for (int i = 0; i < group.getChildCount(); i++) buttons.add(group.getChildAt(i));
        }
        return buttons;
    }

    private boolean available(View button) {
        return button.getVisibility() == VISIBLE && button.isEnabled() && button.isFocusable();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            List<View> buttons = collectButtons();
            View focused = findFocus();
            int start = buttons.indexOf(focused);
            int count = buttons.size();
            int step = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != (getLayoutDirection() == LAYOUT_DIRECTION_RTL) ? 1 : -1;
            for (int i = 1; start >= 0 && i <= count; i++) {
                View target = buttons.get((start + step * i + count) % count);
                if (available(target) && target.requestFocus()) {
                    if (onNavigate != null) onNavigate.run();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
