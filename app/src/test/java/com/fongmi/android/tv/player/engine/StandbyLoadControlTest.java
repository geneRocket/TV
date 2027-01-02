package com.fongmi.android.tv.player.engine;

import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.upstream.Allocator;

import org.junit.Test;
import static org.junit.Assert.*;

public class StandbyLoadControlTest {
    private boolean ready = true;
    private final StandbyLoadControl control = new StandbyLoadControl(new LoadControl() {
        @Override public Allocator getAllocator(PlayerId id) { throw new AssertionError(); }
        @Override public boolean shouldStartPlayback(Parameters p) { return ready; }
        @Override public boolean shouldContinueLoading(Parameters p) { return true; }
    });

    private boolean load(int seconds, boolean play) {
        return control.shouldContinueLoading(new LoadControl.Parameters(null, null, null, 0, seconds * 1000000L,
                1f, play, false, -1, -1));
    }

    @Test public void onlyCapsTheInitialSilentBuffer() {
        assertTrue(load(4, false));
        assertFalse(load(5, false));
        assertTrue(load(5, true));
        assertTrue(load(6, false));
    }

    @Test public void neverStopsLoadingBeforePlaybackCanStart() {
        ready = false;
        assertTrue(load(6, false));
        ready = true;
        assertFalse(load(6, false));
    }
}
