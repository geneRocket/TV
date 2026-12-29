package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Shared VOD flag health tracking, buffering-penalty debounce, and circuit-aware flag selection. */
public final class VodHealthTracker {

    private static final long SEEK_GRACE_MS = 3_000L;
    private static final long STALL_WINDOW_MS = 60_000L;
    private static final int BUFFER_PENALTY_THRESHOLD = 3;

    private final SourceHealthRegistry health;
    private final ArrayDeque<Long> stalls = new ArrayDeque<>(BUFFER_PENALTY_THRESHOLD);
    private Long flagStartMs;
    private Long lastSeekMs;
    private boolean readyForStall;
    private long startup, buffered, bufferingSince = -1;
    private String readySite;
    private String readyFlag;

    private static long nowMs() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    public VodHealthTracker() {
        this(SourceHealthRegistry.get());
    }

    public VodHealthTracker(SourceHealthRegistry health) {
        this.health = health == null ? SourceHealthRegistry.get() : health;
    }

    public void onPreparing() {
        onPreparing(nowMs());
    }

    public void onPreparing(long now) {
        reset();
        flagStartMs = now;
    }

    public void onPaused() {
        bufferingSince = -1;
        readyForStall = false;
    }

    public void onSeek() {
        onSeek(nowMs());
    }

    public void onSeek(long now) {
        lastSeekMs = now;
        bufferingSince = -1;
        stalls.clear();
    }

    public boolean onBuffering(String siteKey, String flagName, String url) {
        return onBuffering(siteKey, flagName, url, nowMs());
    }

    public boolean onBuffering(String siteKey, String flagName, String url, long now) {
        // Count one READY -> BUFFERING transition, even if the engine repeats callbacks.
        if (!readyForStall || !sameLine(siteKey, flagName)) return false;
        readyForStall = false;
        if (lastSeekMs != null && now - lastSeekMs < SEEK_GRACE_MS) return false;
        if (flagName == null || flagName.isEmpty()) return false;
        while (!stalls.isEmpty() && now - stalls.peekFirst() > STALL_WINDOW_MS) stalls.removeFirst();
        stalls.addLast(now);
        bufferingSince = now;
        if (stalls.size() < BUFFER_PENALTY_THRESHOLD) return false;
        stalls.clear();
        health.recordFlagBufferPenalty(siteKey, flagName, url);
        return true;
    }

    public void onReady(String siteKey, String flagName, String url) {
        onReady(siteKey, flagName, url, nowMs());
    }

    public void onReady(String siteKey, String flagName, String url, long now) {
        if (!sameLine(siteKey, flagName)) {
            stalls.clear();
            readySite = siteKey;
            readyFlag = flagName;
        }
        if (bufferingSince >= 0) buffered += Math.max(0, now - bufferingSince);
        bufferingSince = -1;
        readyForStall = true;
        if (flagStartMs != null) {
            if (flagName != null && !flagName.isEmpty()) {
                startup = now - flagStartMs;
                health.recordFlagSuccess(siteKey, flagName, startup, url);
            }
            flagStartMs = null;
        }
    }

    public void onStable(int height, int player) {
        if (readyForStall) health.recordPlayback(readySite, readyFlag, startup, buffered, height, player, false);
        buffered = 0;
    }

    public void onFailure(String siteKey, String flagName, String url, List<Flag> allFlags) {
        onFailure(null, siteKey, flagName, url, allFlags);
    }

    public void onFailure(com.fongmi.android.tv.event.ErrorEvent event, String siteKey, String flagName, String url, List<Flag> allFlags) {
        if (event != null && (event.isDecode() || event.getType() == com.fongmi.android.tv.event.ErrorEvent.Type.PARSE
                || event.getType() == com.fongmi.android.tv.event.ErrorEvent.Type.FLAG)) {
            reset();
            return;
        }
        health.recordPlayback(siteKey, flagName, 0, 0, 0, -1, true);
        boolean hasUrl = url != null && !url.trim().isEmpty();
        boolean badHttp = event != null && event.getCode() == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS;
        if (flagName != null && !flagName.isEmpty() && (hasUrl || event == null)) {
            // A 404/403 on one episode does not mean the shared CDN host is down.
            health.recordFlagFailure(siteKey, flagName, badHttp ? null : url);
        }
        if (flagName == null || flagName.isEmpty() || !health.hasHealthyFlag(siteKey, allFlags)) {
            health.recordFailure(siteKey);
        }
        reset();
    }

    private boolean sameLine(String siteKey, String flagName) {
        return Objects.equals(readySite, siteKey) && Objects.equals(readyFlag, flagName);
    }

    public void reset() {
        readySite = null;
        readyFlag = null;
        startup = buffered = 0;
        bufferingSince = -1;
        flagStartMs = null;
        lastSeekMs = null;
        readyForStall = false;
        stalls.clear();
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
