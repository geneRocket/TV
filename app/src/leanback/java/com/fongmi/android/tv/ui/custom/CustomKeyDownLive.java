package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;

public class CustomKeyDownLive extends GestureDetector.SimpleOnGestureListener {

    private static final int DISTANCE = 100;
    private static final int VELOCITY = 10;

    private final GestureDetector detector;
    private final StringBuilder text;
    private final Listener listener;
    private int holdTime;
    private boolean isMoveAdd;
    private boolean menuTriggered;

    private final Runnable runnable = new Runnable() {
        @Override
        public void run() {
            if (text.length() == 0) return;
            String number = text.toString();
            text.setLength(0);
            listener.onFind(number);
        }
    };

    public static CustomKeyDownLive create(Context context) {
        return new CustomKeyDownLive(context);
    }

    private CustomKeyDownLive(Context context) {
        this.text = new StringBuilder();
        this.listener = (Listener) context;
        this.detector = new GestureDetector(context, this);
    }

    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_DOWN) cancelNumber();
        return detector.onTouchEvent(e);
    }

    public boolean hasEvent(KeyEvent event) {
        return KeyUtil.isEnterKey(event) || KeyUtil.isUpKey(event) || KeyUtil.isDownKey(event) || KeyUtil.isLeftKey(event) || KeyUtil.isRightKey(event) || KeyUtil.isDigitKey(event) || KeyUtil.isMenuKey(event)
                || (text.length() > 0 && KeyUtil.isBackKey(event));
    }

    public void onKeyDown(KeyEvent event) {
        if (listener.dispatch(true)) check(event);
    }

    private void check(KeyEvent event) {
        if (text.length() > 0 && !KeyUtil.isDigitKey(event)) {
            if (KeyUtil.isEnterKey(event) || KeyUtil.isBackKey(event)) {
                App.removeCallbacks(runnable);
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    if (KeyUtil.isEnterKey(event) && !event.isCanceled()) runnable.run();
                    else cancelNumber();
                }
                return;
            }
            cancelNumber();
        }
        // Opening the menu can route the previous key-up to the controls.
        if (KeyUtil.isEnterKey(event) && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            menuTriggered = false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isLeftKey(event)) {
            listener.onSeeking(subTime());
        } else if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isRightKey(event)) {
            listener.onSeeking(addTime());
        } else if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isUpKey(event)) {
            if (Setting.isInvert()) listener.onKeyDown();
            else listener.onKeyUp();
        } else if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isDownKey(event)) {
            if (Setting.isInvert()) listener.onKeyUp();
            else listener.onKeyDown();
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isLeftKey(event)) {
            int delta = holdTime;
            holdTime = 0;
            listener.onKeyLeft(delta);
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isRightKey(event)) {
            int delta = holdTime;
            holdTime = 0;
            listener.onKeyRight(delta);
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isDigitKey(event)) {
            if (!event.isCanceled()) onKeyDown(event.getKeyCode());
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isEnterKey(event)) {
            if (!menuTriggered && !event.isCanceled()) listener.onKeyCenter();
            menuTriggered = false;
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isMenuKey(event)) {
            if (!event.isCanceled()) listener.onMenu();
        } else if (event.isLongPress() && KeyUtil.isEnterKey(event)) {
            if (!menuTriggered) {
                menuTriggered = true;
                listener.onMenu();
            }
        }
    }

    private void cancelNumber() {
        if (text.length() == 0) return;
        App.removeCallbacks(runnable);
        text.setLength(0);
        listener.onShow("");
    }

    private void onKeyDown(int keyCode) {
        if (text.length() >= 4) return;
        text.append(getNumber(keyCode));
        listener.onShow(text.toString());
        App.removeCallbacks(runnable);
        App.post(runnable, 2000);
    }

    @Override
    public boolean onDoubleTap(@NonNull MotionEvent e) {
        if (listener.dispatch(false)) listener.onDoubleTap();
        return true;
    }

    @Override
    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
        if (!listener.dispatch(false)) return true;
        int half = ResUtil.getScreenWidthNav() / 2;
        if (e.getX() > half) listener.onDoubleTap();
        else listener.onSingleTap();
        return true;
    }

    @Override
    public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
        if (listener.dispatch(true)) checkFunc(e1, e2, velocityX, velocityY);
        return true;
    }

    private void checkFunc(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
        if (e1.getX() - e2.getX() > DISTANCE && Math.abs(velocityX) > VELOCITY) {
            listener.onKeyLeft(Constant.INTERVAL_SEEK * 3);
        } else if (e2.getX() - e1.getX() > DISTANCE && Math.abs(velocityX) > VELOCITY) {
            listener.onKeyRight(Constant.INTERVAL_SEEK * 3);
        } else if (e1.getY() - e2.getY() > DISTANCE && Math.abs(velocityY) > VELOCITY) {
            if (Setting.isInvert()) listener.onKeyDown();
            else listener.onKeyUp();
        } else if (e2.getY() - e1.getY() > DISTANCE && Math.abs(velocityY) > VELOCITY) {
            if (Setting.isInvert()) listener.onKeyUp();
            else listener.onKeyDown();
        }
    }

    private int getNumber(int keyCode) {
        return keyCode >= 144 ? keyCode - 144 : keyCode - 7;
    }

    private int addTime() {
        if (!isMoveAdd) holdTime = 0;
        isMoveAdd = true;
        return holdTime = holdTime + Constant.INTERVAL_SEEK;
    }

    private int subTime() {
        if (isMoveAdd) holdTime = 0;
        isMoveAdd = false;
        return holdTime = holdTime - Constant.INTERVAL_SEEK;
    }

    public void resetTime() {
        holdTime = 0;
    }

    public void release() {
        Util.cancelGesture(detector);
        App.removeCallbacks(runnable);
        text.setLength(0);
        menuTriggered = false;
        resetTime();
    }

    public interface Listener {

        boolean dispatch(boolean check);

        void onShow(String number);

        void onFind(String number);

        void onSeeking(int time);

        void onKeyUp();

        void onKeyDown();

        void onKeyLeft(int time);

        void onKeyRight(int time);

        void onKeyCenter();

        void onMenu();

        void onSingleTap();

        void onDoubleTap();
    }
}
