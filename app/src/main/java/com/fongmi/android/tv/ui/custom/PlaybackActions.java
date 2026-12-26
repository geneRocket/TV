package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import com.fongmi.android.tv.R;

/** Switch rows without overriding per-stream track visibility or rebinding buttons. */
public final class PlaybackActions extends LinearLayout {
    private LinearLayout primary, media, advanced, current;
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
        current = primary = findViewById(R.id.primaryActions);
        media = findViewById(R.id.mediaActions);
        advanced = findViewById(R.id.advancedActions);
        findViewById(R.id.openMedia).setOnClickListener(v -> show(media, null));
        findViewById(R.id.openAdvanced).setOnClickListener(v -> show(advanced, null));
        findViewById(R.id.closeMedia).setOnClickListener(v -> back());
        findViewById(R.id.closeAdvanced).setOnClickListener(v -> back());
    }

    public boolean back() {
        if (current == primary) return false;
        if (current == advanced) show(media, findViewById(R.id.openAdvanced));
        else show(primary, findViewById(R.id.openMedia));
        return true;
    }

    private void show(LinearLayout row, View preferred) {
        selectRow(row);
        if (!isInTouchMode()) focusAction(preferred);
        if (onNavigate != null) onNavigate.run();
    }

    private void selectRow(LinearLayout row) {
        current.setVisibility(GONE);
        current = row;
        row.setVisibility(VISIBLE);
        if (getParent() instanceof HorizontalScrollView) ((HorizontalScrollView) getParent()).scrollTo(0, 0);
    }

    public void focusAction(View preferred) {
        if (preferred != null && preferred.getParent() == current && available(preferred) && preferred.requestFocus()) return;
        // Submenus start with Back. Land on the first available setting instead.
        for (int i = current == primary ? 0 : 1; i < current.getChildCount(); i++) {
            View button = current.getChildAt(i);
            if (available(button) && button.requestFocus()) return;
        }
    }

    private boolean available(View button) {
        return button.getVisibility() == VISIBLE && button.isEnabled() && button.isFocusable();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE && current != null && current != primary) {
            selectRow(primary);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            int start = current.indexOfChild(current.findFocus());
            int count = current.getChildCount();
            int step = (code == KeyEvent.KEYCODE_DPAD_RIGHT) != (getLayoutDirection() == LAYOUT_DIRECTION_RTL) ? 1 : -1;
            for (int i = 1; start >= 0 && i <= count; i++) {
                View target = current.getChildAt((start + step * i + count) % count);
                if (available(target) && target.requestFocus()) return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
