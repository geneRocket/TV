package com.fongmi.android.tv.player;

import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.live.LiveStallMonitor;
import com.fongmi.android.tv.player.session.PlaybackPhase;
import com.fongmi.android.tv.player.session.PlaybackState;
import com.fongmi.android.tv.player.session.PlaybackObserver;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.EnginePhase;

import com.fongmi.android.tv.utils.SerialExecutor;
import com.fongmi.android.tv.utils.TaskScheduler;
import com.fongmi.android.tv.utils.ThreadPools;
import java.util.concurrent.Executor;

/** Shared transport, lifecycle and recovery ownership for live TV and the DLNA renderer. */
public final class DirectPlaybackFlow implements PlaybackInput.Handler, AutoCloseable {
    public interface Engine {
        boolean isCurrent();
        int getPlayer();
        void executeInput(PlaybackInput input);
        Subscription observe(PlaybackObserver observer);
        default EngineSnapshot snapshot() { return EngineSnapshot.EMPTY; }
    }

    public interface Port {
        void render(PlaybackState state);
        void navigate(boolean next);
        void finish();
        void selectPlayer(int player);
        void decode(boolean persist);
        boolean hasPlayableItem();
        void retry();
        void reloadExo(ErrorEvent error);
        void switchPlayer();
        void advance(ErrorEvent error);
        void error(ErrorEvent error);
        void ended();
        default boolean monitorLive() { return false; }
        default void stablePlayback() {}
        default void userPlayback(boolean playing) {}
        default boolean allowPlayerSwitch() { return true; }
    }

    private final Engine engine;
    private final Port port;
    private final SerialExecutor delivery;
    private final Subscription subscription;
    private final PlaybackRecovery recovery = new PlaybackRecovery();
    private volatile boolean closed;
    private volatile boolean wantsPlayback = true;
    private volatile boolean allowed = true;
    private boolean recovering;
    private final TaskScheduler stabilityScheduler;
    private Runnable stable;
    private final LiveStallMonitor monitor;
    private boolean foreground = true;
    private volatile long generation;
    private long endedSession = -1;
    private volatile PlaybackState state = PlaybackState.IDLE;
    private EngineSnapshot checkpoint = EngineSnapshot.EMPTY;

    public DirectPlaybackFlow(Engine engine, Port port, Executor delivery) {
        this(engine, port, delivery, null);
    }

    public DirectPlaybackFlow(Engine engine, Port port, Executor delivery, TaskScheduler stabilityScheduler) {
        this.stabilityScheduler = stabilityScheduler;
        this.engine = engine;
        this.port = port;
        this.delivery = new SerialExecutor(delivery, error -> ThreadPools.log(error, "Direct playback input failed."));
        monitor = stabilityScheduler == null ? null : new LiveStallMonitor(stabilityScheduler, engine::snapshot, () -> {
            if (canMonitor()) onError(new ErrorEvent(ErrorEvent.Type.TIMEOUT, 1, -1));
        });
        subscription = engine.observe(value -> {
            long expected = generation;
            enqueue(() -> {
                if (expected != generation) return;
                state = value;
                if (value.getPhase() == PlaybackPhase.READY) {
                    awaitStablePlayback();
                    endedSession = -1;
                } else cancelStability();
                updateMonitor();
                port.render(value);
                if (value.getPhase() == PlaybackPhase.ENDED && value.getSessionId() != endedSession) {
                    enqueue(() -> {
                        if (expected != generation || state != value || value.getSessionId() == endedSession) return;
                        endedSession = value.getSessionId();
                        wantsPlayback = false;
                        port.ended();
                    });
                }
            });
        });
    }

    private boolean canMonitor() {
        return foreground && playWhenReady(true) && engine.isCurrent() && port.monitorLive();
    }

    private void updateMonitor() {
        if (monitor == null) return;
        if (canMonitor()) monitor.update(state.getPhase());
        else if (state.getPhase() == PlaybackPhase.PAUSED || state.getPhase() == PlaybackPhase.READY
                || state.getPhase() == PlaybackPhase.BUFFERING) monitor.suspend();
        else monitor.reset();
    }

    public void setForeground(boolean value) {
        foreground = value;
        updateMonitor();
    }

    private void awaitStablePlayback() {
        if (stabilityScheduler == null) {
            recovery.reset();
            return;
        }
        if (stable != null) return;
        stable = new Runnable() {
            @Override public void run() {
                if (stable != this) return;
                stable = null;
                if (closed || !engine.isCurrent() || state.getPhase() != PlaybackPhase.READY) return;
                if (port.monitorLive()) {
                    if (!canMonitor()) return;
                    if (!monitor.advancing()) {
                        awaitStablePlayback();
                        return;
                    }
                }
                recovery.reset();
                port.stablePlayback();
            }
        };
        stabilityScheduler.post(stable, 5_000);
    }

    private void cancelStability() {
        if (stable != null) stabilityScheduler.remove(stable);
        stable = null;
    }

    public boolean isRecovering() { return recovering; }
    public PlaybackState state() { return state; }
    public boolean isClosed() { return closed; }
    public long generation() { return generation; }
    public boolean accepts(long token) { return !closed && engine.isCurrent() && token == generation; }
    public boolean isBuffering() { return state.getPhase() == PlaybackPhase.PREPARING || state.getPhase() == PlaybackPhase.BUFFERING; }
    @Override public boolean playWhenReady(boolean requested) { return requested && wantsPlayback && allowed && !closed; }

    /** A user-selected channel/program/cast URI is a new source; retries keep the current budget. */
    public void beginSource() {
        cancelStability();
        if (monitor != null) monitor.reset();
        generation++;
        if (!recovering) recovery.reset();
        endedSession = -1;
        wantsPlayback = true;
    }

    public void setPlaybackAllowed(boolean value) {
        enqueue(() -> {
            allowed = value;
            updateMonitor();
            engine.executeInput(PlaybackInput.action(value && wantsPlayback ? PlaybackInput.Type.PLAY : PlaybackInput.Type.PAUSE));
        });
    }

    @Override public void onOwnershipLost() {
        // Ownership has already moved. Do not use the current-owner input queue.
        if (closed) return;
        allowed = false;
        cancelStability();
        if (monitor != null) monitor.reset();
        generation++;
        delivery.clear();
        recovery.reset();
        try { checkpoint = engine.snapshot(); }
        catch (RuntimeException ignored) {
            checkpoint = new EngineSnapshot(state.getSessionId(), EnginePhase.PAUSED, state.getPosition(),
                    state.getDuration(), state.getPosition(), false, 1, 0, 0);
        }
    }

    public EngineSnapshot checkpoint() { return checkpoint; }

    public void restoreAfterHandoff(Runnable prepare) {
        enqueue(() -> {
            allowed = true;
            prepare.run();
        });
    }

    @Override public void dispatch(PlaybackInput input) {
        if (input == null) return;
        enqueue(() -> {
            switch (input.getType()) {
                case PLAY:
                case PAUSE:
                    wantsPlayback = input.getType() == PlaybackInput.Type.PLAY;
                    engine.executeInput(PlaybackInput.action(wantsPlayback && allowed ? PlaybackInput.Type.PLAY : PlaybackInput.Type.PAUSE));
                    updateMonitor();
                    port.userPlayback(wantsPlayback);
                    break;
                case SEEK:
                case SUBTITLE: engine.executeInput(input); break;
                case NEXT: port.navigate(true); break;
                case PREVIOUS: port.navigate(false); break;
                case STOP:
                    wantsPlayback = false;
                    engine.executeInput(input);
                    port.finish();
                    break;
                case PLAYER:
                    recovery.reset();
                    port.selectPlayer(input.getPlayer());
                    break;
                case DECODE:
                    if (input.isPersistent()) recovery.reset();
                    port.decode(input.isPersistent());
                    break;
            }
        });
    }

    /** Async alternate-source lookup must preserve the automatic channel traversal budget. */
    public void continueRecovery(long expected, Runnable action) {
        enqueue(() -> {
            if (!accepts(expected) || !wantsPlayback) return;
            recovering = true;
            try { action.run(); }
            finally { recovering = false; }
        });
    }

    public void onError(ErrorEvent error) {
        long expected = generation;
        enqueue(() -> {
            if (expected != generation || error == null) return;
            cancelStability();
            if (monitor != null) monitor.reset();
            recovering = true;
            try {
                switch (recovery.next(error, engine.getPlayer() == PlayerType.EXO, engine.getPlayer(), port.hasPlayableItem(), port.allowPlayerSwitch())) {
                    case RETRY: port.retry(); break;
                    case TOGGLE_DECODE: port.decode(false); break;
                    case RELOAD_EXO: port.reloadExo(error); break;
                    case SWITCH_PLAYER: port.switchPlayer(); break;
                    case ADVANCE: port.advance(error); break;
                }
            } finally { recovering = false; }
        });
    }

    private void enqueue(Runnable task) {
        delivery.execute(() -> {
            if (closed || !engine.isCurrent()) return;
            task.run();
        });
    }

    @Override public void close() {
        closed = true;
        cancelStability();
        if (monitor != null) monitor.reset();
        generation++;
        subscription.cancel();
        delivery.close();
    }
}
