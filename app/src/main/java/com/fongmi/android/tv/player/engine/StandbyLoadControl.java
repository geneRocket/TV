package com.fongmi.android.tv.player.engine;

import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;

/** Limit a paused candidate until the first play. Never reduce the foreground player's buffer. */
final class StandbyLoadControl implements LoadControl {
    private final LoadControl normal;
    private boolean promoted;

    StandbyLoadControl(LoadControl normal) { this.normal = normal; }

    @Override public boolean shouldContinueLoading(Parameters p) {
        promoted |= p.playWhenReady;
        if (!promoted && p.bufferedDurationUs >= 5_000_000 && normal.shouldStartPlayback(p)) return false;
        return normal.shouldContinueLoading(p);
    }

    @Override public boolean shouldStartPlayback(Parameters p) { return normal.shouldStartPlayback(p); }
    @Override public void onPrepared(PlayerId id) { normal.onPrepared(id); }
    @Override public void onStopped(PlayerId id) { normal.onStopped(id); }
    @Override public void onReleased(PlayerId id) { normal.onReleased(id); }
    @Override public Allocator getAllocator(PlayerId id) { return normal.getAllocator(id); }
    @Override public long getBackBufferDurationUs(PlayerId id) { return normal.getBackBufferDurationUs(id); }
    @Override public boolean retainBackBufferFromKeyframe(PlayerId id) { return normal.retainBackBufferFromKeyframe(id); }
    @Override public void onTracksSelected(Parameters p, TrackGroupArray groups, ExoTrackSelection[] selections) {
        normal.onTracksSelected(p, groups, selections);
    }
}
