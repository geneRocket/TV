package com.fongmi.android.tv.player.engine;

import java.util.function.BiConsumer;

/** Maps the shared playback buffer setting to mpv's demuxer cache. */
final class MpvCacheSettings {
    private MpvCacheSettings() { }

    static void apply(int bytes, BiConsumer<String, String> set) {
        set.accept("cache", "yes");
        set.accept("cache-on-disk", "no");
        set.accept("demuxer-max-bytes", Integer.toString(bytes));
        set.accept("demuxer-max-back-bytes", "0");
        set.accept("cache-secs", "50");
    }
}
