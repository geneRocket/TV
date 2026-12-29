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
    private Runnable pending;
    private PlaybackPhase phase;
    private boolean ready;
    private long position = -1;
    private long buffered = -1;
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
        phase = null;
        ready = advancing = false;
        position = buffered = -1;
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
        boolean rebuffer = ready && next == PlaybackPhase.BUFFERING;
        reset();
        if (!rebuffer && next != PlaybackPhase.READY) return;
        ready = true;
        phase = next;
        pending = new Runnable() {
            @Override public void run() {
                if (pending != this) return;
                if (rebuffer || stalled(snapshot.get())) {
                    reset();
                    timeout.run();
                } else scheduler.post(this, 2000);
            }
        };
        scheduler.post(pending, rebuffer ? 8000 : 2000);
    }

    public boolean advancing() {
        return advancing;
    }

    private boolean stalled(EngineSnapshot value) {
        long current = value.getPosition();
        long buffer = value.getBufferedPosition();
        // Some live streams expose only a moving buffer, with no playback clock.
        boolean bufferOnly = current == 0 && position == 0 && buffered >= 0 && buffer > buffered;
        advancing = value.isPlaying() && position >= 0 && (current > position || bufferOnly);
        if (advancing) stationary = 0;
        else if (position >= 0) stationary++;
        position = current;
        buffered = buffer;
        // Allow longer for an initial zero clock, but never wait indefinitely in READY.
        return stationary >= (current == 0 && value.isPlaying() ? 10 : 6);
    }
}
