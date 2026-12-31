package com.fongmi.android.tv.player.vod;

import java.util.ArrayDeque;

/** One sample per UI clock tick. Only contiguous, intentional playback counts. */
final class PlaybackWatchdog {
    enum Action { NONE, PREPARE, RECOVER, FREQUENT_BUFFERING, RESUMED, STABLE }

    static final long PATIENT_BUFFERING_MS = 60_000;
    private static final long BUFFER_WINDOW_MS = 60_000;
    private static final long PROGRESS_WINDOW_MS = 3_000;
    private static final int MIN_BURSTS = 3;

    private static final class Sample {
        final long time, position;
        Sample(long time, long position) {
            this.time = time;
            this.position = position;
        }
    }

    private static final class Burst {
        final long start;
        long end;
        Burst(long start) { this.start = end = start; }
    }

    private final ArrayDeque<Sample> progress = new ArrayDeque<>();
    private final ArrayDeque<Burst> bursts = new ArrayDeque<>();
    private long last = -1, movingSince, stalledSince, position;
    private long frames = -1;
    private float speed;
    private boolean buffering, warming, fired, stable;

    void reset() {
        last = frames = -1;
        progress.clear();
        bursts.clear();
        buffering = warming = fired = stable = false;
    }

    boolean warming() { return warming; }

    Action sample(long now, VodPlaybackCheckpoint snapshot, boolean waiting) {
        return sample(now, snapshot, waiting, false);
    }

    Action sample(long now, VodPlaybackCheckpoint snapshot, boolean waiting, boolean patient) {
        long current = snapshot.getPosition();
        long duration = snapshot.getDuration();
        boolean wasWarming = warming;
        if (!snapshot.wantsPlayback() || (!waiting && duration > 0 && current >= duration - 2000)) {
            reset();
            return wasWarming ? Action.RESUMED : Action.NONE;
        }
        if (last < 0 || now < last || now - last > 3500 || speed != snapshot.getSpeed()
                || current < position || current - position > 2000 + (now - last) * snapshot.getSpeed() * 2) {
            reset();
            speed = snapshot.getSpeed();
            movingSince = stalledSince = last = now;
            position = current;
        }

        long buffered = updateBuffering(now, waiting);
        boolean frequent = bursts.size() >= MIN_BURSTS && buffered >= 15_000;
        // The audio clock can advance while visible video is frozen. Hidden surfaces
        // and engines without frame counters report -1 and still use the clock.
        long rendered = snapshot.getRenderedFrames();
        boolean frozenVideo = rendered >= 0 && rendered == frames;
        frames = rendered;
        boolean moving = effectiveProgress(now, current) && !frozenVideo;
        if (waiting || buffering || now - stalledSince > 2500) {
            movingSince = now;
            stable = false;
        }
        last = now;
        position = current;
        buffering = waiting;
        if (wasWarming && !warming) return Action.RESUMED;

        // READY alone is not evidence of recovery. Some engines alternate states while frozen.
        if (!waiting && moving) {
            stalledSince = now;
            if (warming && (!frequent || now - movingSince >= 10_000)) {
                warming = fired = false;
                return Action.RESUMED;
            }
            if (!stable && now - movingSince >= 15_000) {
                stable = true;
                return Action.STABLE;
            }
            return Action.NONE;
        }

        long elapsed = now - stalledSince;
        long timeout = waiting ? (patient ? PATIENT_BUFFERING_MS : 15_000) : 10_000;
        // Short bursts only interrupt the current line while it is buffering and a backup exists.
        if (!fired && waiting && !patient && frequent && buffered >= 20_000) {
            fired = true;
            return Action.FREQUENT_BUFFERING;
        }
        if (!fired && elapsed >= timeout) {
            fired = true;
            return Action.RECOVER;
        }
        if (!warming && (elapsed >= (waiting ? 8000 : 5000) || (waiting && frequent))) {
            warming = true;
            return Action.PREPARE;
        }
        return Action.NONE;
    }

    private boolean effectiveProgress(long now, long current) {
        // Allow coarse position updates, but reject a trickle below 25% of the requested speed.
        while (progress.size() > 1 && progress.getFirst().time < now - PROGRESS_WINDOW_MS) progress.removeFirst();
        Sample start = progress.peekFirst();
        progress.addLast(new Sample(now, current));
        return current > position && start != null && current - start.position >= (now - start.time) * speed * 0.25;
    }

    private long updateBuffering(long now, boolean waiting) {
        // Attribute the interval to the previous state, clipping the oldest burst at the window edge.
        if (buffering) bursts.getLast().end = now;
        if (waiting && !buffering) bursts.addLast(new Burst(now));
        long cutoff = now - BUFFER_WINDOW_MS;
        while (!bursts.isEmpty() && bursts.getFirst().end <= cutoff) bursts.removeFirst();
        long total = 0;
        for (Burst burst : bursts) total += burst.end - Math.max(cutoff, burst.start);
        return total;
    }
}
