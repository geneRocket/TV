package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.session.Subscription;
import com.fongmi.android.tv.utils.TaskScheduler;

import com.fongmi.android.tv.utils.SerialExecutor;
import com.fongmi.android.tv.utils.ThreadPools;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Serializes VOD inputs and owns the ordering between intent, session attachment and prepare. */
public final class VodPlaybackFlow implements PlaybackInput.Handler, AutoCloseable {
    public interface Port {
        boolean isCurrent();
        default boolean offline() { return false; }
        default boolean isEmpty() { return false; }
        float speed();
        boolean selectSubtitle(Sub subtitle);
        /** Must attach a compatible delegate before returning; must not prepare it. */
        void attachSubtitleSession();
        void selectPlayer(int player);
        void toggleDecode(boolean persist);
        void nextPlayer();
        void seekPresentation(long position);
        void navigated(boolean next, boolean moved);
        default boolean reversePlayback() { return false; }
        default void resetLineAttempts() {}
        default void clearForNewEpisode() {}
        void finish();
        default void saveBeforeStop() {}
        default void onAutoSkip(boolean opening, long positionMs) {}
        default void recordError(ErrorEvent event, Throwable cause) {}
        default boolean errorAlreadyReported(Throwable error) { return false; }
    }

    private final VodPlaybackCoordinator coordinator;
    private final Port port;
    private final Set<VodPlaybackObserver> observers = new LinkedHashSet<>();
    private final SerialExecutor delivery;
    private final Subscription subscription;
    private volatile VodPlaybackState state;
    private VodRecoveryFlow recovery;
    private VodSourceSearch sources;
    private final VodSourceSwitchState sourceSwitch = new VodSourceSwitchState();
    private volatile boolean closed;
    private boolean loop;
    private Runnable handoff = () -> {};
    private long endedGeneration = -1;
    private Runnable saveCompletion = () -> {};
    private long markerGeneration = -1;
    private long skippedEndingStart;
    private final VodPlaybackIntent intent = new VodPlaybackIntent();
    private final PlaybackWatchdog watchdog = new PlaybackWatchdog();
    private final VodHistoryCommitGate historyGate = new VodHistoryCommitGate();

    public VodPlaybackFlow(VodPlaybackCoordinator coordinator, Port port) {
        this(coordinator, port, Runnable::run);
    }

    public VodPlaybackFlow(VodPlaybackCoordinator coordinator, Port port, Executor delivery) {
        if (coordinator == null || port == null) throw new IllegalArgumentException("coordinator and port required");
        this.coordinator = coordinator;
        this.port = port;
        this.delivery = new SerialExecutor(delivery, error -> ThreadPools.log(error, "VOD input failed."));
        state = coordinator.state();
        subscription = coordinator.observe(value -> {
            long generation = coordinator.generation();
            historyGate.onState(value);
            enqueue(() -> {
                if (generation != coordinator.generation()) return;
                state = value;
                if (value.getPhase() != VodPlaybackPhase.READY && value.getPhase() != VodPlaybackPhase.BUFFERING) watchdog.reset();
                if (recovery != null) recovery.onPhase(value.getPhase(), watchdog.warming());
                // A real handoff calls startPlayback() before resolving. A different request
                // (e.g. next episode) supersedes a still-pending detail lookup.
                if (value.getPhase() == VodPlaybackPhase.RESOLVING && sourceSwitch.isLoading()) {
                    intent.clear();
                    if (recovery != null) recovery.cancelSourceSwitch();
                    sourceSwitch.clear();
                }
                // A READY callback from the still-playing source cannot complete a pending detail fetch.
                if (value.getPhase() == VodPlaybackPhase.READY && !sourceSwitch.isLoading()) {
                    if (sources != null && value.getEpisode() != null) sources.playbackReady(value.getEpisode().getSiteKey());
                    sourceSwitch.clear();
                }
                for (VodPlaybackObserver observer : new LinkedHashSet<>(observers)) {
                    if (closed || generation != coordinator.generation()) break;
                    try { observer.onVodPlaybackState(value); }
                    catch (RuntimeException error) { ThreadPools.log(error, "VOD observer failed."); }
                }
                if (value.getPhase() == VodPlaybackPhase.ERROR && generation == coordinator.generation()
                        && !port.errorAlreadyReported(value.getError())) {
                    ErrorEvent event = toErrorEvent(value.getError());
                    port.recordError(event, value.getError());
                    onError(event);
                }
                if (value.getPhase() == VodPlaybackPhase.ENDED && generation != endedGeneration) {
                    endedGeneration = generation;
                    enqueueOwned(() -> {
                        if (generation != coordinator.generation() || coordinator.state().getPhase() != VodPlaybackPhase.ENDED
                                || !coordinator.wantsPlayback() || markerGeneration == generation) return;
                        finishEpisode();
                    });
                }
            });
        });
    }

    public void installRecovery(VodRecoveryFlow.Port port, TaskScheduler scheduler) {
        if (recovery != null) throw new IllegalStateException("recovery already installed");
        recovery = new VodRecoveryFlow(coordinator, port, scheduler);
        recovery.networkStatus(this.port::offline);
        coordinator.patientBuffering(() -> !recovery.hasAlternative());
        recovery.onPhase(state.getPhase());
    }

    public VodRecoveryFlow recovery() {
        if (recovery == null) throw new IllegalStateException("recovery not installed");
        return recovery;
    }

    public VodPlaybackState state() { return state; }
    public long requestGeneration() { return coordinator.generation(); }
    public boolean acceptsRequest(long generation) { return !closed && port.isCurrent() && generation == coordinator.generation(); }
    public VodPlaybackIntent intent() { return intent; }
    public boolean hasWorkingSource() { return coordinator.hasWorkingSource(); }
    public boolean canCommitHistory() { return !coordinator.awaitingResume() && historyGate.canCommit(coordinator.state()); }
    public void resetHistoryGate() { historyGate.reset(); }
    public void setLoop(boolean loop) { this.loop = loop; }
    void setSaveCompletion(Runnable save) { saveCompletion = save; }

    boolean skippedEnding() { return markerGeneration == coordinator.generation(); }

    public void setHandoff(Runnable handoff) { this.handoff = handoff == null ? () -> {} : handoff; }

    @Override public void onOwnershipLost() {
        enqueue(() -> {
            if (coordinator.state().getPhase() == VodPlaybackPhase.SUSPENDED) return;
            coordinator.suspend();
            if (recovery != null) recovery.reset();
            if (sources != null) sources.stop();
            sourceSwitch.clear();
            handoff.run();
        });
    }

    /** Capture before releasing a delegate; zero is an explicit, valid position. */
    public void preservePosition(long position) {
        VodPlaybackState current = coordinator.state();
        if (current.getEpisode() == null) return;
        coordinator.preserveControls(!coordinator.wantsPlayback(), port.speed());
        coordinator.preservePosition(current.getEpisode().getIdentity(), position);
    }

    void monitor(VodPlaybackCheckpoint snapshot) {
        monitor(snapshot, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    void monitor(VodPlaybackCheckpoint snapshot, long now) {
        if (closed || recovery == null || !port.isCurrent() || !coordinator.monitoringAllowed()
                || coordinator.state().getEpisode() != snapshot.getEpisode()) {
            watchdog.reset();
            return;
        }
        boolean waiting = coordinator.state().getPhase() == VodPlaybackPhase.BUFFERING;
        PlaybackWatchdog.Action action = watchdog.sample(now,
                coordinator.observed(snapshot), waiting, waiting && !recovery.hasAlternative());
        if (action == PlaybackWatchdog.Action.RECOVER || action == PlaybackWatchdog.Action.FREQUENT_BUFFERING) {
            if (recovery.mayRecover()) {
                recovery.onSample(action);
                coordinator.stalled();
            } else watchdog.reset();
        } else recovery.onSample(action);
    }

    public boolean skipDisabled(boolean opening) { return coordinator.skipDisabled(opening); }

    public void setSkipDisabled(boolean opening, boolean disabled) {
        coordinator.setSkipDisabled(opening, disabled);
    }

    public void onPosition(long position, long duration, long opening, long ending) {
        long generation = coordinator.generation();
        enqueueOwned(() -> {
            if (generation != coordinator.generation() || !canCommitHistory()
                    || state.getPhase() != VodPlaybackPhase.READY || coordinator.state().getPhase() != VodPlaybackPhase.READY
                    || !coordinator.wantsPlayback()) return;
            if (duration <= 0) return;
            coordinator.respectResumedCredits(duration, ending);
            if (!skipDisabled(true) && opening > 0 && opening <= duration / 2 && position > 0 && position < opening && !coordinator.isOpeningSuppressed()) {
                port.seekPresentation(opening);
                coordinator.seekTo(opening);
                port.onAutoSkip(true, opening);
            } else if (!skipDisabled(false) && ending > 0 && ending <= duration / 2 && position >= duration - ending && generation != markerGeneration) {
                markerGeneration = generation;
                skippedEndingStart = duration - ending;
                saveCompletion.run();
                port.onAutoSkip(false, duration - ending);
                finishEpisode();
            }
        });
    }

    public void undoOpeningSkip(long generation) {
        enqueueOwned(() -> {
            if (generation != coordinator.generation()) return;
            port.seekPresentation(0);
            coordinator.seekByUser(0);
        });
    }

    public void playEpisode(int index, StartPolicy policy) {
        enqueueOwned(() -> {
            StartPolicy normalized = coordinator.normalizeStartPolicy(index, policy);
            if (normalized != StartPolicy.KEEP_CURRENT_POSITION) {
                if (recovery != null) recovery.reset();
                port.resetLineAttempts();
                port.clearForNewEpisode();
            }
            coordinator.play(index, normalized);
        });
    }

    public void reload() { enqueueOwned(coordinator::reload); }
    /** Stops the current attempt without closing the page (detail changes or terminal errors). */
    public void stop() { enqueue(coordinator::stop); }
    public void reload(String format) { enqueueOwned(() -> coordinator.reload(format)); }

    public void nextPlayer() {
        enqueueOwned(() -> {
            preservePosition(coordinator.currentPosition());
            port.nextPlayer();
            coordinator.reload();
        });
    }

    public void resetFilm() {
        enqueue(() -> {
            if (recovery != null) recovery.reset();
            if (sources != null) sources.stop();
            sourceSwitch.clear();
            intent.clear();
            historyGate.reset();
            coordinator.reset();
        });
    }

    public void acceptSourceResult(com.fongmi.android.tv.bean.Result result) {
        enqueueOwned(() -> { if (sources != null) sources.accept(result); });
    }

    public void installSources(VodSourceSearch.Port port) {
        if (sources != null) throw new IllegalStateException("sources already installed");
        sources = new VodSourceSearch(port, this::enqueue);
    }

    public VodSourceSearch sources() {
        if (sources == null) throw new IllegalStateException("sources not installed");
        return sources;
    }

    /** Back stops discovery without interrupting a still-playing source. */
    public boolean cancelPendingSwitch() {
        if (closed) return false;
        if (recovery != null && recovery.isRecovering()) {
            recovery.cancel();
            return true;
        }
        if (sourceSwitch.isActive()) {
            intent.clear();
            VodPlaybackPhase phase = coordinator.state().getPhase();
            boolean stillPlaying = phase == VodPlaybackPhase.READY || phase == VodPlaybackPhase.PAUSED
                    || phase == VodPlaybackPhase.PREPARING || phase == VodPlaybackPhase.BUFFERING;
            if (recovery != null && !stillPlaying) recovery.cancel();
            else if (recovery != null) recovery.cancelSourceSwitch();
            else sourceSwitch.clear();
            if (sources != null) sources.finish();
            return true;
        }
        return sources != null && sources.cancelAutoSelection();
    }

    static ErrorEvent toErrorEvent(Throwable error) {
        if (error == null || error instanceof java.util.concurrent.TimeoutException) return ErrorEvent.timeout();
        if (error instanceof com.fongmi.android.tv.player.resolver.VodPlaybackResolver.ParseFailureException
                || error instanceof DefaultPlaybackItemFactory.BlockedMediaException) return ErrorEvent.parse();
        return ErrorEvent.extract(error.getMessage());
    }

    public VodSourceSwitchState sourceSwitch() { return sourceSwitch; }

    public Subscription observe(VodPlaybackObserver observer) {
        if (closed) throw new IllegalStateException("flow is closed");
        observers.add(observer);
        observer.onVodPlaybackState(state);
        return () -> observers.remove(observer);
    }

    public void onError(ErrorEvent error) {
        long generation = coordinator.generation();
        enqueueOwned(() -> {
            if (generation == coordinator.generation() && recovery != null) {
                recovery.recover(error);
            }
        });
    }

    public void setPlaybackAllowed(boolean allowed) { enqueue(() -> coordinator.setPlaybackAllowed(allowed)); }

    /** Toggles intent in input order, optionally refreshing when there is no active attempt or media. */
    public void togglePlayback(Consumer<Boolean> onToggled, Runnable refreshEmpty) {
        enqueueOwned(() -> {
            VodPlaybackPhase phase = coordinator.state().getPhase();
            boolean active = phase.isLoading() || phase == VodPlaybackPhase.READY;
            if (!active && refreshEmpty != null && port.isEmpty()) {
                refreshEmpty.run();
                return;
            }
            boolean play = !active || !coordinator.wantsPlayback();
            if (play) coordinator.play();
            else coordinator.pause();
            onToggled.accept(play);
        });
    }

    @Override public void dispatch(PlaybackInput input) {
        if (closed || !port.isCurrent() || input == null) return;
        enqueue(() -> handle(input));
    }

    private void enqueue(Runnable input) {
        delivery.execute(() -> { if (!closed) input.run(); });
    }

    private void enqueueOwned(Runnable input) {
        enqueue(() -> { if (port.isCurrent()) input.run(); });
    }

    private void handle(PlaybackInput input) {
        if (!port.isCurrent()) return;
        switch (input.getType()) {
            case PLAY: coordinator.play(); break;
            case PAUSE: coordinator.pause(); break;
            case SEEK:
                // On the last episode there may be no next item to advance to.
                if (skippedEnding()) {
                    markerGeneration = -1;
                    if (input.getPosition() >= skippedEndingStart) setSkipDisabled(false, true);
                }
                watchdog.reset();
                if (recovery != null) recovery.onSample(PlaybackWatchdog.Action.RESUMED);
                port.seekPresentation(input.getPosition());
                coordinator.seekByUser(input.getPosition());
                break;
            case NEXT: navigate(true); break;
            case PREVIOUS: navigate(false); break;
            case STOP: port.saveBeforeStop(); coordinator.stop(); port.finish(); break;
            case SUBTITLE: subtitle(input.getSubtitle()); break;
            case PLAYER:
                if (recovery != null) recovery.takeControl();
                preservePosition(coordinator.currentPosition());
                port.selectPlayer(input.getPlayer());
                coordinator.reload();
                break;
            case DECODE:
                if (input.isPersistent() && recovery != null) recovery.takeControl();
                preservePosition(coordinator.currentPosition());
                port.toggleDecode(input.isPersistent());
                coordinator.reload();
                break;
        }
    }

    private void finishEpisode() {
        if (!loop) {
            navigate(true);
            return;
        }
        if (recovery != null) recovery.takeControl();
        port.resetLineAttempts();
        coordinator.replay();
    }

    private void navigate(boolean next) {
        if (recovery != null) recovery.takeControl();
        boolean forward = next != port.reversePlayback();
        boolean moved = forward ? coordinator.next() : coordinator.previous();
        if (moved) port.resetLineAttempts();
        port.navigated(next, moved);
    }

    private void subtitle(Sub subtitle) {
        if (!port.selectSubtitle(subtitle)) return;
        VodPlaybackState before = coordinator.state();
        if (before.getEpisode() != null) {
            coordinator.preserveControls(!coordinator.wantsPlayback(), port.speed());
            coordinator.preservePosition(before.getEpisode().getIdentity(), coordinator.currentPosition());
        }
        port.attachSubtitleSession();
        coordinator.reload();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        subscription.cancel();
        if (recovery != null) recovery.close();
        if (sources != null) sources.close();
        sourceSwitch.clear();
        delivery.close();
        observers.clear();
        coordinator.close();
        state = coordinator.state();
    }
}
