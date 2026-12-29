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
        position = -1;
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

    private boolean stalled(EngineSnapshot value) {
        long current = value.getPosition();
        if (!value.isPlaying() || current == 0) {
            advancing = false;
            stationary = 0;
        } else if (current != position) {
            if (position >= 0 && current > position) advancing = true;
            stationary = 0;
        } else if (advancing && ++stationary >= 6) return true;
        position = current;
        return false;
    }
}
