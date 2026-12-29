package com.fongmi.android.tv.player.vod;

/**
 * Keep the requested position authoritative until a new route really advances. A route that
 * cannot reach it (no seeking, early keyframe, shorter cut) is accepted after enough playback.
 */
final class VodResumeGuard {
    private long target, previous = -1, originalDuration;
    private boolean adjust;
    private int advanced;
    // Confirmation runs once per second, so this is about half a minute of real playback.
    private static final int ACCEPT_AFTER = 30;

    void start(long position, long duration, boolean changed) {
        target = position;
        previous = -1;
        advanced = 0;
        originalDuration = duration;
        adjust = changed && duration > 0 && position > 0;
    }

    long adjust(long duration) {
        if (!adjust || duration <= 0) return -1;
        adjust = false;
        long difference = Math.abs(duration - originalDuration);
        if (difference <= 5000 || difference > originalDuration / 10) return -1;
        long estimate = difference <= 30000 ? target : Math.round((double) target * duration / originalDuration);
        if (estimate <= 2000) return -1;
        target = estimate - 2000;
        return target;
    }

    boolean pending() { return target > 0; }

    long protect(long value) { return pending() ? target : value; }

    boolean confirm(long position) {
        if (!pending()) return false;
        if (previous >= 0 && position > previous
                && (previous >= Math.max(0, target - 2000) || ++advanced >= ACCEPT_AFTER)) {
            start(0, 0, false);
            return true;
        }
        previous = position;
        return false;
    }
}
