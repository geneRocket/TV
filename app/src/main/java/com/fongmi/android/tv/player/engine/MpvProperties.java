package com.fongmi.android.tv.player.engine;

/** Thread-safe values delivered by mpv's asynchronous property observer. */
final class MpvProperties {
    static final long TIME_UNSET = -9223372036854775807L;
    volatile long position, duration = TIME_UNSET, buffered;
    volatile int width, height;
    volatile boolean buffering, started;

    void reset(long start) {
        position = Math.max(0, start);
        buffered = position;
        duration = TIME_UNSET;
        width = height = 0;
        buffering = false;
        started = false;
    }

    void seek(long target) {
        position = Math.max(0, target);
        buffered = position;
    }

    EnginePhase phase(boolean playWhenReady) {
        if (!playWhenReady) return EnginePhase.PAUSED;
        return !started || buffering ? EnginePhase.BUFFERING : EnginePhase.READY;
    }

    void setDouble(String name, double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) return;
        long millis = (long) (seconds * 1000);
        switch (name) {
            case "time-pos": position = millis; break;
            case "duration": duration = millis; break;
            case "demuxer-cache-time": buffered = millis; break;
        }
    }

    void setLong(String name, long value) {
        int size = (int) Math.min(Integer.MAX_VALUE, Math.max(0, value));
        if ("width".equals(name)) width = size;
        else if ("height".equals(name)) height = size;
    }
}
