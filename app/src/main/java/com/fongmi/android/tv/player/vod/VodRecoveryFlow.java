package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.PlaybackRecovery;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.RecoveryWindow;
import com.fongmi.android.tv.utils.TaskScheduler;

/** Shared recovery policy; platform ports perform effects and never decide retry ordering. */
public final class VodRecoveryFlow implements AutoCloseable {
    public interface Port {
        boolean mayRecover();
        int playerType();
        default boolean allowPlayerSwitch() { return true; }
        void started();
        void capturePosition();
        void cancelSourceWork();
        void cancelled();
        void retry();
        void toggleDecode();
        void reloadExo(ErrorEvent error);
        void switchPlayer(ErrorEvent error);
        void stopWithError(ErrorEvent error, boolean advancing);
        default void showError(ErrorEvent error) {}
        boolean mayChangeSource();
        boolean usesParse();
        boolean selectNextParse();
        void resetParse();
        boolean selectNextFlag();
        void recoverSource();
        boolean hasRecoveryWork();
        boolean isSourceSwitching();
        void continueSourceSwitch();
    }

    private static final long STABLE_RESET_MS = 30_000L;

    private final VodPlaybackCoordinator coordinator;
    private final Port port;
    private final java.util.function.LongSupplier clock;
    private final RecoveryWindow window = new RecoveryWindow();
    private final PlaybackRecovery policy = new PlaybackRecovery();
    private boolean closed;
    private boolean parallelParseAttempted;
    private long readyAtMs = -1L;
    // The last READY stretch was long enough that a later failure starts a new incident.
    private boolean stablePlayback;

    /** Super parse already dispatches the web and JSON parsers for this line. */
    public int nextParseIndex(int current, int count, java.util.function.IntUnaryOperator typeAt) {
        if (current < 0 || current >= count) return -1;
        if (typeAt.applyAsInt(current) == 4) parallelParseAttempted = true;
        for (int i = current + 1; i < count; i++) {
            int type = typeAt.applyAsInt(i);
            if (!parallelParseAttempted || (type != 0 && type != 1 && type != 4)) return i;
        }
        return -1;
    }

    public VodRecoveryFlow(VodPlaybackCoordinator coordinator, Port port, TaskScheduler scheduler) {
        this(coordinator, port, scheduler, () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    VodRecoveryFlow(VodPlaybackCoordinator coordinator, Port port, TaskScheduler scheduler,
                    java.util.function.LongSupplier clock) {
        this.coordinator = coordinator;
        this.port = port;
        this.clock = clock == null ? () -> java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) : clock;
    }

    public boolean isRecovering() { return !closed && window.isRecovering(); }
    public boolean isActive() { return !closed && window.isActive(); }
    public RecoveryWindow.Phase phase() { return window.getPhase(); }

    public void onPhase(VodPlaybackPhase phase) {
        if (closed) return;
        if (phase == VodPlaybackPhase.READY) {
            window.ready();
            if (readyAtMs < 0) readyAtMs = clock.getAsLong();
        } else if (phase == VodPlaybackPhase.BUFFERING
                || phase == VodPlaybackPhase.ERROR
                || phase == VodPlaybackPhase.STOPPED
                || phase == VodPlaybackPhase.RESOLVING
                || phase == VodPlaybackPhase.IDLE
                || phase == VodPlaybackPhase.RELEASED) {
            // ERROR is published before recover() runs, so remember the stretch here.
            endReadyStretch();
            if (phase == VodPlaybackPhase.RESOLVING) {
                // Cancellation only blocks late errors of the old attempt, never a new one.
                if (window.getPhase() == RecoveryWindow.Phase.CANCELLED) reset();
                else if (stablePlayback) resetBudget();
            }
        }
    }

    private void endReadyStretch() {
        if (readyAtMs >= 0 && clock.getAsLong() - readyAtMs >= STABLE_RESET_MS) stablePlayback = true;
        readyAtMs = -1L;
    }

    private void resetBudget() {
        policy.reset();
        parallelParseAttempted = false;
        stablePlayback = false;
    }

    public void recover(ErrorEvent error) {
        if (closed || error == null || !port.mayRecover()) return;
        boolean active = window.isActive();
        if (!window.begin()) return;
        endReadyStretch();
        boolean interrupted = stablePlayback;
        if (interrupted) resetBudget();
        if (!active) port.started();
        // A stall in a line that had been playing well is usually transient: reload it once.
        if (interrupted && error.isTimeout()) {
            port.retry();
            return;
        }
        switch (policy.next(error, port.playerType() == PlayerType.EXO, port.playerType(), true, port.allowPlayerSwitch())) {
            case RETRY: port.retry(); break;
            case TOGGLE_DECODE: port.toggleDecode(); break;
            case RELOAD_EXO: port.reloadExo(error); break;
            case SWITCH_PLAYER: port.switchPlayer(error); break;
            case ADVANCE:
                port.stopWithError(error, true);
                if (!advance()) {
                    window.cancel();
                    port.showError(error);
                }
                break;
        }
    }

    private boolean advance() {
        // Parsers and lines stay within the current site, so the source setting does not gate them.
        if (port.usesParse()) {
            if (port.selectNextParse()) return true;
            port.resetParse();
        }
        parallelParseAttempted = false;
        if (port.selectNextFlag()) return true;
        if (!port.mayChangeSource()) {
            if (port.isSourceSwitching()) port.cancelSourceWork();
            return false;
        }
        port.recoverSource();
        if (port.hasRecoveryWork()) return true;
        if (port.isSourceSwitching()) {
            port.continueSourceSwitch();
            return port.hasRecoveryWork();
        }
        return false;
    }

    /** Stops pending source discovery/switching without interrupting an active playback session. */
    public void cancelSourceSwitch() {
        if (closed) return;
        port.cancelSourceWork();
    }

    public void takeControl() {
        if (closed) return;
        if (window.isRecovering()) {
            port.capturePosition();
            port.cancelSourceWork();
            coordinator.stop();
        }
        reset();
    }

    public void reset() {
        if (closed) return;
        window.reset();
        resetBudget();
        readyAtMs = -1L;
    }

    public void cancel() {
        if (closed) return;
        window.cancel();
        readyAtMs = -1L;
        parallelParseAttempted = false;
        stablePlayback = false;
        port.cancelSourceWork();
        coordinator.stop();
        port.cancelled();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        readyAtMs = -1L;
        parallelParseAttempted = false;
        window.cancel();
    }
}
