package com.fongmi.android.tv.player.vod;

/** A moving stream may still be far behind the saved point. Only arrival or a user seek releases it. */
final class VodResumeGuard {
    private long target, previous = -1, originalDuration;
    private boolean adjust;

    void start(long position, long duration, boolean changed) {
        target = position;
        previous = -1;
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
        if (previous >= Math.max(0, target - 2000) && position > previous) {
            start(0, 0, false);
            return true;
        }
        previous = position;
        return false;
    }
}
