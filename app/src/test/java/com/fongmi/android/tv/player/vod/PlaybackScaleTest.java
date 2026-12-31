package com.fongmi.android.tv.player.vod;

import org.junit.Test;

public class PlaybackScaleTest {
    @Test public void hundredThousandPlaybackActions() {
        PlaybackRandomTest scenario = new PlaybackRandomTest();
        for (long seed : new long[]{51, 1978, 2026, 0xbad}) scenario.exercise(seed, 25_000);
    }
}
