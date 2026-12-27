package com.fongmi.android.tv.player.vod;

/** Only a successfully started route may replace persisted playback progress. */
public final class VodHistoryCommitGate {
    private volatile VodEpisode committed;

    public void reset() { committed = null; }

    public void onState(VodPlaybackState state) {
        // Reloading the same resolver URL starts a new attempt too.
        if (state.getPhase() == VodPlaybackPhase.RESOLVING) reset();
        if (state.getPhase() == VodPlaybackPhase.READY) committed = state.getEpisode();
    }

    public boolean canCommit(VodPlaybackState state) {
        return VodHistoryPolicy.canCommit(committed, state);
    }
}
