package com.fongmi.android.tv.player.engine;

import java.util.function.BiConsumer;

/** Maps the shared playback buffer setting to mpv's demuxer cache. */
final class MpvCacheSettings {
    private static final int MAX_BACK_BUFFER_BYTES = 20 * 1024 * 1024;

    private MpvCacheSettings() { }

    static int backBytes(int bytes) {
        return Math.min(Math.max(bytes, 0) / 4, MAX_BACK_BUFFER_BYTES);
    }

    static void apply(int bytes, BiConsumer<String, String> set) {
        set.accept("cache", "yes");
        set.accept("cache-on-disk", "no");
        set.accept("demuxer-max-bytes", Integer.toString(bytes));
        set.accept("demuxer-max-back-bytes", Integer.toString(backBytes(bytes)));
        set.accept("cache-secs", "50");
    }
}
