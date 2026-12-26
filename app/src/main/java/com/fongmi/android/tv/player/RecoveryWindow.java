package com.fongmi.android.tv.player;

import com.fongmi.android.tv.utils.TaskScheduler;

/** Tracks VOD recovery phases (stability window and cancellation barrier) without a 45s deadline. Main-thread owned. */
public final class RecoveryWindow {
    public enum Phase { IDLE, RECOVERING, STABILIZING, RECOVERED, CANCELLED }
    private final TaskScheduler scheduler;
    private final Runnable recovered;
    private Phase phase = Phase.IDLE;
    private final Runnable stable = () -> {
        if (phase == Phase.STABILIZING) finishRecovery();
    };

    public RecoveryWindow(TaskScheduler scheduler, Runnable ignored) {
        this(scheduler, ignored, () -> {});
    }

    public RecoveryWindow(TaskScheduler scheduler, Runnable ignored, Runnable recovered) {
        this.recovered = recovered;
        this.scheduler = scheduler;
    }

    public boolean begin() {
        scheduler.remove(stable);
        if (phase == Phase.CANCELLED) return false;
        phase = Phase.RECOVERING;
        return true;
    }

    public void ready() {
        if (!isActive() || phase == Phase.STABILIZING) return;
        phase = Phase.STABILIZING;
        scheduler.post(stable, 5_000);
    }

    public void unstable() {
        scheduler.remove(stable);
        if (phase == Phase.STABILIZING) phase = Phase.RECOVERED;
    }
    public Phase getPhase() { return phase; }
    public boolean isActive() {
        return phase == Phase.RECOVERING || phase == Phase.STABILIZING || phase == Phase.RECOVERED;
    }
    /** A retained retry budget must not intercept Back once playback has succeeded. */
    public boolean isRecovering() { return phase == Phase.RECOVERING; }

    public void cancel() {
        scheduler.remove(stable);
        phase = Phase.CANCELLED;
    }

    public void reset() { cancel(); phase = Phase.IDLE; }

    private void finishRecovery() {
        reset();
        recovered.run();
    }
}
