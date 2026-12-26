package com.fongmi.android.tv.player;

/** Tracks VOD recovery state and blocks late errors after cancellation. Main-thread owned. */
public final class RecoveryWindow {
    public enum Phase { IDLE, RECOVERING, CANCELLED }
    private Phase phase = Phase.IDLE;

    public RecoveryWindow() {}

    public boolean begin() {
        if (phase == Phase.CANCELLED) return false;
        phase = Phase.RECOVERING;
        return true;
    }

    public void ready() {
        if (phase == Phase.RECOVERING) phase = Phase.IDLE;
    }

    public Phase getPhase() { return phase; }
    public boolean isActive() { return phase == Phase.RECOVERING; }
    public boolean isRecovering() { return phase == Phase.RECOVERING; }

    public void cancel() {
        phase = Phase.CANCELLED;
    }

    public void reset() {
        phase = Phase.IDLE;
    }
}
