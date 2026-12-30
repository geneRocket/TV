package com.fongmi.android.tv.player.vod;

/** The sole policy deciding when playback may replace a persisted resume point. */
public final class VodHistoryPolicy {
    private static final long FINISHED_TAIL_MS = 5_000L;

    private VodHistoryPolicy() {}

    /** While the coordinator has no episode, prefer the live player over a stale saved position. */
    public static long fallbackPosition(long playerPosition, long savedPosition) {
        return playerPosition > 0 ? playerPosition : Math.max(0, savedPosition);
    }

    /** A finished video starts over; resuming at its end would end or skip it immediately. */
    public static long resumePosition(long position, long duration, long ending) {
        return isFinished(position, duration, ending) ? 0 : Math.max(0, position);
    }

    public static boolean isFinished(long position, long duration, long ending) {
        if (duration <= 0 || position <= 0) return false;
        // Keep the five-second grace period from swallowing most of a short clip.
        long grace = Math.min(FINISHED_TAIL_MS, duration / 20);
        long tail = ending > 0 && ending <= duration / 2 ? Math.max(ending, grace) : grace;
        return position >= duration - tail;
    }
    public static boolean acceptsPhase(VodPlaybackPhase phase) {
        return phase == VodPlaybackPhase.READY || phase == VodPlaybackPhase.PAUSED
                || phase == VodPlaybackPhase.BUFFERING || phase == VodPlaybackPhase.ENDED
                || phase == VodPlaybackPhase.SUSPENDED;
    }
    public static boolean canCommit(VodEpisode proven, VodPlaybackState current) {
        VodEpisode episode = current.getEpisode();
        return proven != null && episode != null && acceptsPhase(current.getPhase())
                && proven.getIdentity().equals(episode.getIdentity())
                && proven.getResolverUrl().equals(episode.getResolverUrl());
    }
}
