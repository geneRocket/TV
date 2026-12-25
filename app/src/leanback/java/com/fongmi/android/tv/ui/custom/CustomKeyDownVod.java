package com.fongmi.android.tv.ui.custom;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import androidx.annotation.NonNull;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Util;

public class CustomKeyDownVod extends GestureDetector.SimpleOnGestureListener {

    private final GestureDetector detector;
    private final AudioManager manager;
    private final Listener listener;
    private final Activity activity;
    private final View videoView;
    private boolean changeBright;
    private boolean changeVolume;
    private boolean changeSpeed;
    private boolean touch;
    private boolean full;
    private float bright;
    private float volume;
    private final com.fongmi.android.tv.player.RemoteSeekAccumulator seek = new com.fongmi.android.tv.player.RemoteSeekAccumulator();
    private boolean seeking;
    private final Runnable seekRunnable;

    public static CustomKeyDownVod create(Activity activity, View videoView) {
        return new CustomKeyDownVod(activity, videoView);
    }

    private CustomKeyDownVod(Activity activity, View videoView) {
        this.manager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        this.detector = new GestureDetector(activity, this);
        this.listener = (Listener) activity;
        this.videoView = videoView;
        this.activity = activity;
        this.seekRunnable = () -> {
            listener.onSeekTo(seek.value());
            resetTime();
        };
    }

    public boolean onTouchEvent(MotionEvent e) {
        if (!full) return false;
        if (e.getAction() == MotionEvent.ACTION_CANCEL) {
            release();
            return detector.onTouchEvent(e);
        }
        if (e.getAction() == MotionEvent.ACTION_UP) {
            if (changeBright) {
                listener.onBrightEnd();
                changeBright = false;
            }
            if (changeVolume) {
                listener.onVolumeEnd();
                changeVolume = false;
            }
        }
        return detector.onTouchEvent(e);
    }

    public void setFull(boolean full) {
        this.full = full;
    }

    public boolean hasEvent(KeyEvent event) {
        return KeyUtil.isEnterKey(event) || KeyUtil.isUpKey(event) || KeyUtil.isDownKey(event) || KeyUtil.isLeftKey(event) || KeyUtil.isRightKey(event);
    }

    public boolean onKeyDown(KeyEvent event) {
        check(event);
        return true;
    }

    private void check(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isLeftKey(event)) {
            App.removeCallbacks(seekRunnable);
            seeking = true;
            listener.onSeeking(seek.step(false, event.getRepeatCount(), Constant.INTERVAL_SEEK));
        } else if (event.getAction() == KeyEvent.ACTION_DOWN && KeyUtil.isRightKey(event)) {
            App.removeCallbacks(seekRunnable);
            seeking = true;
            listener.onSeeking(seek.step(true, event.getRepeatCount(), Constant.INTERVAL_SEEK));
        } else if (event.getAction() == KeyEvent.ACTION_UP && (KeyUtil.isLeftKey(event) || KeyUtil.isRightKey(event))) {
            if (!seeking) return;
            App.removeCallbacks(seekRunnable);
            App.post(seekRunnable, 250);
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isUpKey(event)) {
            if (changeSpeed) listener.onSpeedEnd();
            else if (!event.isCanceled()) listener.onKeyUp();
            changeSpeed = false;
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isDownKey(event)) {
            if (!event.isCanceled()) listener.onKeyDown();
        } else if (event.getAction() == KeyEvent.ACTION_UP && KeyUtil.isEnterKey(event)) {
            if (!event.isCanceled()) listener.onKeyCenter();
        } else if (event.isLongPress() && KeyUtil.isUpKey(event)) {
            if (!changeSpeed) {
                listener.onSpeedUp();
                changeSpeed = true;
            }
        }
    }

    @Override
    public boolean onDown(@NonNull MotionEvent e) {
        if (!full) return false;
        volume = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
        bright = Util.getBrightness(activity);
        changeBright = false;
        changeVolume = false;
        touch = true;
        return true;
    }

    @Override
    public boolean onScroll(@NonNull MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
        if (!full || e1 == null) return false;
        float deltaY = e1.getY() - e2.getY();
        if (touch) checkFunc(distanceX, distanceY, e2);
        if (changeBright) setBright(deltaY);
        if (changeVolume) setVolume(deltaY);
        return true;
    }

    @Override
    public boolean onDoubleTap(@NonNull MotionEvent e) {
        listener.onDoubleTap();
        return true;
    }

    @Override
    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
        listener.onSingleTap();
        return true;
    }

    public static int getDelta(int holdSecond, boolean isMoveAdd) {
        int delta = (int) (Math.min(6, Math.max(1, Math.sqrt(holdSecond))) * holdSecond * Constant.INTERVAL_SEEK);
        return isMoveAdd ? delta : -delta;
    }

    public void resetTime() {
        seeking = false;
        seek.reset();
    }

    public void release() {
        Util.cancelGesture(detector);
        App.removeCallbacks(seekRunnable);
        if (changeSpeed) listener.onSpeedEnd();
        if (changeBright) listener.onBrightEnd();
        if (changeVolume) listener.onVolumeEnd();
        changeSpeed = false;
        changeBright = false;
        changeVolume = false;
        touch = false;
        resetTime();
    }

    private void checkFunc(float distanceX, float distanceY, MotionEvent e2) {
        if (Math.abs(distanceX) < Math.abs(distanceY)) checkSide(e2);
        touch = false;
    }

    private void checkSide(MotionEvent e2) {
        int half = ResUtil.getScreenWidthNav() / 2;
        if (e2.getX() > half) changeVolume = true;
        else changeBright = true;
    }

    private void setBright(float deltaY) {
        int height = videoView.getMeasuredHeight();
        if (height <= 0) return;
        if (bright == -1.0f) bright = 0.5f;
        float brightness = deltaY * 2 / height + bright;
        if (brightness < 0) brightness = 0f;
        if (brightness > 1.0f) brightness = 1.0f;
        WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
        attributes.screenBrightness = brightness;
        activity.getWindow().setAttributes(attributes);
        listener.onBright((int) (brightness * 100));
    }

    private void setVolume(float deltaY) {
        int height = videoView.getMeasuredHeight();
        if (height <= 0) return;
        int maxVolume = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        float deltaV = deltaY * 2 / height * maxVolume;
        float index = volume + deltaV;
        if (index > maxVolume) index = maxVolume;
        if (index < 0) index = 0;
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, (int) index, 0);
        listener.onVolume((int) (index / maxVolume * 100));
    }

    public interface Listener {

        void onBright(int progress);

        void onBrightEnd();

        void onVolume(int progress);

        void onVolumeEnd();

        void onSeeking(int time);

        void onSeekTo(int time);

        void onSpeedUp();

        void onSpeedEnd();

        void onKeyUp();

        void onKeyDown();

        void onKeyCenter();

        void onSingleTap();

        void onDoubleTap();
    }
}
