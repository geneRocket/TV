package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import java.util.List;

/** Shared VOD flag health tracking, buffering-penalty debounce, and circuit-aware flag selection. */
public final class VodHealthTracker {

    private static final long SEEK_GRACE_MS = 3_000L;
    private static final int BUFFER_PENALTY_THRESHOLD = 3;

    private final SourceHealthRegistry health;
    private long flagStartMs;
    private long lastSeekMs;
    private boolean hasPlayedReady;
    private int bufferCount;

    public VodHealthTracker() {
        this(SourceHealthRegistry.get());
    }

    public VodHealthTracker(SourceHealthRegistry health) {
        this.health = health == null ? SourceHealthRegistry.get() : health;
    }

    public void onPreparing() {
        onPreparing(System.currentTimeMillis());
    }

    public void onPreparing(long now) {
        flagStartMs = now;
        hasPlayedReady = false;
        bufferCount = 0;
        lastSeekMs = 0L;
    }

    public void onSeek() {
        onSeek(System.currentTimeMillis());
    }

    public void onSeek(long now) {
        lastSeekMs = now;
        bufferCount = 0;
    }

    public boolean onBuffering(String siteKey, String flagName, String url) {
        return onBuffering(siteKey, flagName, url, System.currentTimeMillis());
    }

    public boolean onBuffering(String siteKey, String flagName, String url, long now) {
        if (!hasPlayedReady || now - lastSeekMs < SEEK_GRACE_MS) return false;
        if (++bufferCount < BUFFER_PENALTY_THRESHOLD) return false;
        bufferCount = 0;
        if (flagName != null && !flagName.isEmpty()) {
            health.recordFlagBufferPenalty(siteKey, flagName, url);
        }
        return true;
    }

    public void onReady(String siteKey, String flagName, String url) {
        onReady(siteKey, flagName, url, System.currentTimeMillis());
    }

    public void onReady(String siteKey, String flagName, String url, long now) {
        hasPlayedReady = true;
        bufferCount = 0;
        if (flagStartMs > 0) {
            if (flagName != null && !flagName.isEmpty()) {
                health.recordFlagSuccess(siteKey, flagName, now - flagStartMs, url);
            }
            flagStartMs = 0L;
        }
    }

    public void onFailure(String siteKey, String flagName, String url, List<Flag> allFlags) {
        if (flagName != null && !flagName.isEmpty()) {
            health.recordFlagFailure(siteKey, flagName, url);
        }
        if (flagName == null || flagName.isEmpty() || !health.hasHealthyFlag(siteKey, allFlags)) {
            health.recordFailure(siteKey);
        }
        reset();
    }

    public void reset() {
        flagStartMs = 0L;
        lastSeekMs = 0L;
        hasPlayedReady = false;
        bufferCount = 0;
    }

    public boolean isFlagCircuitOpen(String siteKey, Flag flag) {
        return flag != null && health.isFlagCircuitOpen(siteKey, flag.getFlag());
    }

    public boolean isFlagCircuitOpen(String siteKey, String flagName) {
        return health.isFlagCircuitOpen(siteKey, flagName);
    }

    public List<Flag> sortFlags(String siteKey, List<Flag> flags) {
        return health.sortFlags(siteKey, flags);
    }

    public Flag bestPlayableFlag(String siteKey, List<Flag> flags) {
        if (flags == null || flags.isEmpty()) return null;
        Flag best = null;
        long bestRank = Long.MAX_VALUE;
        for (Flag flag : flags) {
            if (flag == null || flag.getEpisodes().isEmpty()) continue;
            long rank = health.flagScoreRank(siteKey, flag.getFlag());
            if (best == null || rank < bestRank) {
                best = flag;
                bestRank = rank;
            }
        }
        return best;
    }
}
