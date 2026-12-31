package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.utils.TaskScheduler;

import java.util.function.Supplier;

/** Initial preparation has its own timeout. Only monitor streams that reached READY. */
public final class LiveStallMonitor {
    private final TaskScheduler scheduler;
    private final Supplier<EngineSnapshot> snapshot;
    private final Runnable timeout;
    private Runnable pending, bufferDeadline;
    private PlaybackPhase phase;
    private boolean ready;
    private long position = -1;
    private long frames = -1;
    private boolean advancing;
    private int stationary;

    public LiveStallMonitor(TaskScheduler scheduler, Supplier<EngineSnapshot> snapshot, Runnable timeout) {
        this.scheduler = scheduler;
        this.snapshot = snapshot;
        this.timeout = timeout;
    }

    public void reset() {
        if (pending != null) scheduler.remove(pending);
        pending = null;
        clearBufferDeadline();
        phase = null;
        ready = advancing = false;
        position = frames = -1;
        stationary = 0;
    }

    public void suspend() {
        boolean wasReady = ready;
        reset();
        ready = wasReady;
    }

    public void update(PlaybackPhase next) {
        if (next == PlaybackPhase.PAUSED) {
            suspend();
            return;
        }
        if (phase == next) return;
        if (next != PlaybackPhase.READY && !(ready && next == PlaybackPhase.BUFFERING)) {
            reset();
            return;
        }
        ready = true;
        phase = next;
        advancing = false;
        // Keep one sampling cadence across READY/BUFFERING. Neither event proves frame progress.
        if (pending == null) {
            pending = new Runnable() {
                @Override public void run() {
                    if (pending != this) return;
                    if (stalled(snapshot.get())) recover();
                    else scheduler.post(this, 2000);
                }
            };
            scheduler.post(pending, 2000);
        }
        clearBufferDeadline();
        if (next == PlaybackPhase.BUFFERING) {
            bufferDeadline = new Runnable() {
                @Override public void run() {
                    if (bufferDeadline == this) recover();
                }
            };
            scheduler.post(bufferDeadline, 8000);
        }
    }

    private void clearBufferDeadline() {
        if (bufferDeadline != null) scheduler.remove(bufferDeadline);
        bufferDeadline = null;
    }

    private void recover() {
        reset();
        timeout.run();
    }

    public boolean advancing() {
        return advancing;
    }

    private boolean stalled(EngineSnapshot value) {
        long current = value.getPosition();
        // Download progress alone cannot prove that the decoder is playing.
        long rendered = value.getRenderedFrames();
        boolean clocklessOutput = current == 0 && position == 0 && frames >= 0 && rendered > frames;
        // An audio clock can keep ticking after the video renderer freezes.
        boolean frozenVideo = value.getVideoWidth() > 0 && value.getVideoHeight() > 0
                && rendered >= 0 && rendered == frames;
        boolean moved = position >= 0 && !frozenVideo && (current > position || clocklessOutput);
        advancing = phase == PlaybackPhase.READY && value.isPlaying() && moved;
        frames = rendered;
        // A tick can land in a short rebuffer after genuine playback between samples.
        if (advancing || (phase == PlaybackPhase.BUFFERING && moved)) stationary = 0;
        else if (position >= 0) stationary++;
        position = current;
        // Allow longer for an initial zero clock, but never wait indefinitely in READY.
        return stationary >= (current == 0 && value.isPlaying() ? 10 : 6);
    }
}
