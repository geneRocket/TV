package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.EngineEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineRequest;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveHandle;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.player.session.SwitchablePlayerSession;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class VodPlaybackFlowTest {
    @Test public void resumingInsideCreditsDoesNotImmediatelySkipThem() {
        Fixture f = new Fixture();
        f.coordinator.setResumePosition("one", 90_000, 100_000);
        f.coordinator.play(0, StartPolicy.RESUME_SAVED);
        f.resolve();
        f.engine.emit(EnginePhase.READY, 90_000);
        f.coordinator.confirmResume(100_000);
        f.engine.emit(EnginePhase.READY, 91_000);
        f.coordinator.confirmResume(100_000);
        f.flow.onPosition(91_000, 100_000, 0, 15_000);
        assertTrue(f.flow.skipDisabled(false));
        assertFalse(f.flow.skippedEnding());
        f.flow.setSkipDisabled(false, false);
        f.flow.onPosition(92_000, 100_000, 0, 15_000);
        assertTrue(f.flow.skippedEnding());
        f.flow.dispatch(PlaybackInput.seek(40_000));
        assertFalse(f.flow.skippedEnding());
        assertFalse(f.flow.skipDisabled(false));
    }

    @Test public void episodeExceptionSurvivesReloadAndClearsOnNextEpisode() {
        Fixture f = new Fixture();
        f.start();
        f.flow.setSkipDisabled(true, true);
        f.flow.reload();
        f.resolve();
        assertTrue(f.flow.skipDisabled(true));
        f.coordinator.setEpisodes(java.util.Arrays.asList(
                new VodEpisode("one", "site", "flag", "one", "one"),
                new VodEpisode("two", "site", "flag", "two", "two")));
        assertTrue(f.coordinator.next());
        assertFalse(f.flow.skipDisabled(true));
    }

    @Test public void newPlaybackSupersedesPendingDetailWithoutLeakingPositionIntent() {
        Fixture f = new Fixture();
        f.start();
        f.flow.sourceSwitch().search("1", null);
        f.flow.sourceSwitch().startLoading();
        f.flow.intent().keepCurrentPositionOnNextPlay();
        f.coordinator.replay();
        assertFalse(f.flow.sourceSwitch().isActive());
        assertFalse(f.flow.intent().hasKeepCurrentPositionOnNextPlay());
    }

    @Test public void oldReadyCannotFinishPendingSourceSelection() {
        Fixture f = new Fixture();
        f.start();
        f.flow.sourceSwitch().search("1", null);
        f.flow.sourceSwitch().startLoading();
        f.engine.emit(EnginePhase.READY, 42_000);
        assertTrue(f.flow.sourceSwitch().isLoading());
        f.flow.sourceSwitch().startPlayback();
        f.engine.emit(EnginePhase.READY, 44_000);
        assertFalse(f.flow.sourceSwitch().isActive());
    }

    @Test public void markerExceptionOnlyAppliesToCurrentPlayback() {
        Fixture f = new Fixture();
        f.start();
        f.flow.setSkipDisabled(false, true);
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        assertTrue(f.order.isEmpty());
        assertFalse(f.flow.skipDisabled(true));
        f.flow.setSkipDisabled(false, false);
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        assertEquals(Collections.singletonList("next"), f.order);
    }

    @Test public void backDuringSourceSwitchOnReadyStreamDoesNotStopPlayback() {
        Fixture f = new Fixture();
        java.util.List<String> calls = new ArrayList<>();
        VodRecoveryFlow.Port recoveryPort = (VodRecoveryFlow.Port) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{VodRecoveryFlow.Port.class}, (proxy, method, args) -> {
            calls.add(method.getName());
            if (method.getName().equals("playerType")) return 2;
            if (method.getName().equals("mayRecover")) return true;
            if (method.getReturnType() == boolean.class) return false;
            return null;
        });
        f.flow.installRecovery(recoveryPort, new com.fongmi.android.tv.utils.TaskScheduler() {
            @Override public void post(Runnable task, long delay) {}
            @Override public void remove(Runnable task) {}
        });
        f.start();
        f.flow.sourceSwitch().search("EP1", null);
        assertTrue(f.flow.cancelPendingSwitch());
        assertEquals(VodPlaybackPhase.READY, f.coordinator.state().getPhase());
        assertTrue(calls.contains("cancelSourceWork"));
        assertFalse(calls.contains("cancelled"));
    }

    @Test public void coordinatorTimeoutAndParseFailureMapToTypedErrors() {
        assertEquals(com.fongmi.android.tv.event.ErrorEvent.Type.TIMEOUT,
                VodPlaybackFlow.toErrorEvent(new java.util.concurrent.TimeoutException("Playback timed out")).getType());
        assertEquals(com.fongmi.android.tv.event.ErrorEvent.Type.PARSE,
                VodPlaybackFlow.toErrorEvent(new com.fongmi.android.tv.player.resolver.VodPlaybackResolver.ParseFailureException("playback parse failed")).getType());
        assertEquals(com.fongmi.android.tv.event.ErrorEvent.Type.PARSE,
                VodPlaybackFlow.toErrorEvent(new DefaultPlaybackItemFactory.BlockedMediaException("Blocked media URL")).getType());
        assertEquals(com.fongmi.android.tv.event.ErrorEvent.Type.EXTRACT,
                VodPlaybackFlow.toErrorEvent(new IllegalStateException("spider boom")).getType());
    }

    @Test public void revokedPagesCannotRestartPlaybackThroughNonTransportEntryPoints() {
        Fixture f = new Fixture(); f.start();
        long request = f.coordinator.generation();
        f.current = false;
        f.flow.reload();
        f.flow.reload("hls");
        f.flow.nextPlayer();
        f.flow.playEpisode(0, StartPolicy.FRESH);
        assertEquals(request, f.coordinator.generation());
        assertFalse(f.replace);
    }
    @Test public void historyQualificationUsesBusinessStateWithoutWaitingForUiDelivery() {
        List<Runnable> delivery = new ArrayList<>();
        Fixture f = new Fixture(delivery::add);
        f.start();
        assertTrue(f.flow.canCommitHistory());
        f.coordinator.play(0, StartPolicy.FRESH);
        assertFalse(f.flow.canCommitHistory());
        while (!delivery.isEmpty()) delivery.remove(0).run();
        assertFalse(f.flow.canCommitHistory());
    }
    @Test public void castReleaseAndReturnKeepsProgressWithoutARecentStateCallback() {
        for (boolean paused : new boolean[]{false, true}) {
            Fixture f = new Fixture();
            f.start();
            f.engine.emit(EnginePhase.READY, 0);
            if (paused) f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
            // Playback advances between callbacks; cast can release the old owner
            // before its Activity gets another pause/stop callback.
            f.engine.snapshot = new EngineSnapshot(f.engine.request.getSessionId(),
                    paused ? EnginePhase.PAUSED : EnginePhase.READY, 480_000, 900_000,
                    480_000, !paused, 1.75f, 0, 0);
            f.delegate.release();
            f.flow.setPlaybackAllowed(false);
            f.replace = true;
            f.attachSubtitleSession();
            f.flow.setPlaybackAllowed(true);
            f.flow.reload();
            f.resolve();

            assertEquals(480_000, f.engine.request.getStartPosition());
            assertEquals(!paused, f.engine.request.isPlayWhenReady());
        }
    }

    @Test public void pausedSubtitleSwitchAttachesBeforePrepareAndRestoresControls() {
        Fixture f = new Fixture();
        f.start();
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        Engine old = f.engine;
        f.replace = true;

        f.flow.dispatch(PlaybackInput.subtitle(new Sub()));

        assertEquals(VodPlaybackPhase.RESOLVING, f.coordinator.state().getPhase());
        assertFalse(f.coordinator.wantsPlayback());
        assertNull(f.engine.request);
        f.resolve();
        assertFalse(f.engine.request.isPlayWhenReady());
        assertEquals(40_000, f.engine.request.getStartPosition());
        assertEquals(1.75f, f.engine.speed, 0);
        assertEquals(VodPlaybackPhase.PAUSED, f.coordinator.state().getPhase());
        old.emit(EnginePhase.READY, 999_000);
        assertEquals(40_000, f.coordinator.currentPosition());
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PLAY));
        assertEquals(VodPlaybackPhase.READY, f.coordinator.state().getPhase());
    }

    @Test public void manualIntroReplaySurvivesSubtitleReloadButNotFreshReplay() {
        Fixture f = new Fixture();
        f.start();
        f.coordinator.setOpening(30_000);
        f.flow.dispatch(PlaybackInput.seek(12_000));
        f.engine.emit(EnginePhase.READY, 12_000);
        f.flow.dispatch(PlaybackInput.subtitle(new Sub()));
        f.resolve();
        assertEquals(12_000, f.engine.request.getStartPosition());
        assertTrue(f.coordinator.isOpeningSuppressed());
        assertTrue(f.coordinator.replay());
        f.resolve();
        assertEquals(30_000, f.engine.request.getStartPosition());
        assertFalse(f.coordinator.isOpeningSuppressed());
    }

    @Test public void playingSubtitleReloadKeepsPositionAndSpeed() {
        Fixture f = new Fixture();
        f.start();
        f.flow.dispatch(PlaybackInput.subtitle(new Sub()));
        f.resolve();
        assertTrue(f.engine.request.isPlayWhenReady());
        assertEquals(40_000, f.engine.request.getStartPosition());
        assertEquals(1.75f, f.engine.speed, 0);
    }

    @Test public void manualEngineAndDecodeChangesUseTheSamePausedPrepareProtocol() {
        for (PlaybackInput input : java.util.Arrays.asList(PlaybackInput.player(2), PlaybackInput.decode(true), PlaybackInput.decode(false))) {
            Fixture f = new Fixture();
            f.start();
            f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
            f.flow.dispatch(input);
            assertEquals(VodPlaybackPhase.RESOLVING, f.flow.state().getPhase());
            f.resolve();
            assertFalse(f.engine.request.isPlayWhenReady());
            assertEquals(40_000, f.engine.request.getStartPosition());
            assertEquals(1.75f, f.engine.speed, 0);
        }
    }

    @Test public void automaticDecodeKeepsBudgetWhileManualDecodeBeginsANewOne() {
        Fixture f = new Fixture();
        java.util.Map<Runnable, Long> tasks = new java.util.LinkedHashMap<>();
        VodRecoveryFlow.Port recoveryPort = (VodRecoveryFlow.Port) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{VodRecoveryFlow.Port.class}, (proxy, method, args) -> {
            if (method.getName().equals("playerType")) return 2;
            if (method.getName().equals("mayRecover")) return true;
            if (method.getName().equals("toggleDecode")) f.flow.dispatch(PlaybackInput.decode(false));
            if (method.getReturnType() == boolean.class) return false;
            return null;
        });
        f.flow.installRecovery(recoveryPort, new com.fongmi.android.tv.utils.TaskScheduler() {
            @Override public void post(Runnable task, long delay) { tasks.put(task, delay); }
            @Override public void remove(Runnable task) { tasks.remove(task); }
        });
        f.start();
        f.flow.onError(new com.fongmi.android.tv.event.ErrorEvent(com.fongmi.android.tv.event.ErrorEvent.Type.URL, 1, 4001));
        assertTrue(f.flow.recovery().isRecovering());
        assertTrue(tasks.isEmpty());
        f.flow.dispatch(PlaybackInput.decode(true));
        assertFalse(f.flow.recovery().isActive());
        assertTrue(tasks.isEmpty());
    }

    @Test public void seekDuringResolveAndBackgroundRetainsUserPause() {
        Fixture f = new Fixture();
        f.coordinator.play(0, StartPolicy.FRESH);
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        f.coordinator.setPlaybackAllowed(false);
        f.flow.dispatch(PlaybackInput.seek(50_000));
        f.resolve();
        assertEquals(50_000, f.engine.request.getStartPosition());
        assertFalse(f.engine.request.isPlayWhenReady());
        f.coordinator.setPlaybackAllowed(true);
        assertFalse(f.coordinator.wantsPlayback());
        assertEquals(0, f.engine.plays);
    }

    @Test public void togglesQueuedDuringBufferingPauseThenResumeInOrder() {
        List<Runnable> delivery = new ArrayList<>();
        List<Boolean> playback = new ArrayList<>();
        Fixture f = new Fixture(delivery::add);
        f.start();
        f.engine.emit(EnginePhase.BUFFERING, 40_000);

        f.flow.togglePlayback(playback::add, null);
        f.flow.togglePlayback(playback::add, null);
        while (!delivery.isEmpty()) delivery.remove(0).run();

        assertEquals(java.util.Arrays.asList(false, true), playback);
        assertTrue(f.coordinator.wantsPlayback());
        assertEquals(1, f.engine.plays);
    }

    @Test public void togglingWhileResolvingAnEmptyPlayerPreservesThePendingRequest() {
        Fixture f = new Fixture();
        f.empty = true;
        f.coordinator.play(0, StartPolicy.FRESH);
        long generation = f.coordinator.generation();

        f.flow.togglePlayback(playing -> assertFalse(playing), () -> fail("refreshed active request"));
        f.resolve();

        assertEquals(generation, f.coordinator.generation());
        assertFalse(f.engine.request.isPlayWhenReady());
    }

    @Test public void togglingAnIdleEmptyPlayerRefreshesWhenRequested() {
        Fixture f = new Fixture();
        f.empty = true;
        List<String> actions = new ArrayList<>();

        f.flow.togglePlayback(playing -> fail("toggled empty playback"), () -> actions.add("refresh"));

        assertEquals(Collections.singletonList("refresh"), actions);
    }

    @Test public void reentrantInputsAreQueuedAndStaleOwnerCannotControlPlayback() {
        Fixture f = new Fixture();
        f.reentrant = true;
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.NEXT));
        assertEquals(java.util.Arrays.asList("next-start", "next-end", "previous"), f.order);
        f.current = false;
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.NEXT));
        assertEquals(3, f.order.size());
        f.flow.close();
        f.current = true;
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PLAY));
        assertEquals(VodPlaybackPhase.RELEASED, f.coordinator.state().getPhase());
        assertEquals(VodPlaybackPhase.RELEASED, f.flow.state().getPhase());
    }

    @Test public void endedAdvancesOnceAndLoopReplaysWithoutPageSideEffects() {
        Fixture f = new Fixture();
        f.coordinator.setEpisodes(java.util.Arrays.asList(new VodEpisode("one", "site", "flag", "one", "one"),
                new VodEpisode("two", "site", "flag", "two", "two")));
        f.start();
        Engine old = f.engine;
        old.emit(EnginePhase.ENDED, 100_000);
        old.emit(EnginePhase.ENDED, 100_000);
        assertEquals("two", f.flow.state().getEpisode().getIdentity());
        assertEquals(VodPlaybackPhase.RESOLVING, f.flow.state().getPhase());
        assertEquals(Collections.singletonList("next"), f.order);

        Fixture loop = new Fixture();
        loop.flow.setLoop(true);
        loop.start();
        loop.engine.emit(EnginePhase.ENDED, 100_000);
        assertTrue(loop.order.isEmpty());
        assertEquals("one", loop.flow.state().getEpisode().getIdentity());
        assertEquals(VodPlaybackPhase.RESOLVING, loop.flow.state().getPhase());
        loop.resolve();
        assertEquals(0, loop.engine.request.getStartPosition());
    }

    @Test public void pausedOutroDoesNotAdvanceAndRepeatedTicksCannotAdvanceTwice() {
        Fixture f = new Fixture();
        f.start();
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        assertTrue(f.order.isEmpty());
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PLAY));
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        assertEquals(Collections.singletonList("next"), f.order);
    }

    @Test public void staleOwnerCannotSkipSeekOrAdvanceAfterHandoff() {
        Fixture f = new Fixture();
        f.start();
        f.current = false;
        f.flow.onPosition(1000, 100000, 10000, 0);
        f.flow.undoOpeningSkip(f.flow.requestGeneration());
        assertEquals(40000, f.coordinator.state().getPosition());
        f.flow.onPosition(99000, 100000, 0, 5000);
        f.engine.emit(EnginePhase.ENDED, 100000);
        assertTrue(f.order.isEmpty());
    }

    @Test public void pausedEndDoesNotNavigateOrRestartLoop() {
        for (boolean loop : new boolean[]{true, false}) {
            Fixture f = new Fixture();
            f.start();
            f.flow.setLoop(loop);
            long generation = f.coordinator.generation();
            f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
            f.engine.emit(EnginePhase.ENDED, 100000);
            assertEquals(generation, f.coordinator.generation());
            assertTrue(f.order.isEmpty());
            assertFalse(f.coordinator.wantsPlayback());
        }
    }

    @Test public void markersLongerThanShortEpisodeDoNotSkipIt() {
        Fixture f = new Fixture();
        f.start();
        f.engine.emit(EnginePhase.READY, 1000);
        f.flow.onPosition(1000, 10000, 10000, 0);
        assertEquals(1000, f.coordinator.state().getPosition());
        f.flow.onPosition(1000, 10000, 0, 15000);
        assertTrue(f.order.isEmpty());
    }

    @Test public void outroAndNaturalEndDoNotNotifyLastEpisodeTwice() {
        Fixture f = new Fixture();
        f.start();
        f.flow.onPosition(99000, 100000, 0, 5000);
        f.engine.emit(EnginePhase.ENDED, 100000);
        assertEquals(Collections.singletonList("next"), f.order);
    }

    @Test public void delayedStatesCannotReenterNewFilmAndCloseRejectsRequestTickets() {
        List<Runnable> delivery = new ArrayList<>();
        Fixture f = new Fixture(delivery::add);
        f.coordinator.setEpisodes(java.util.Arrays.asList(new VodEpisode("one", "site", "flag", "one", "one"),
                new VodEpisode("two", "site", "flag", "two", "two")));
        List<String> episodes = new ArrayList<>();
        f.flow.observe(state -> { if (state.getEpisode() != null) episodes.add(state.getEpisode().getIdentity()); });
        f.coordinator.play(0, StartPolicy.FRESH);
        long old = f.flow.requestGeneration();
        f.coordinator.play(1, StartPolicy.FRESH);
        while (!delivery.isEmpty()) delivery.remove(0).run();
        assertEquals(Collections.singletonList("two"), episodes);
        assertFalse(f.flow.acceptsRequest(old));
        f.flow.resetFilm();
        while (!delivery.isEmpty()) delivery.remove(0).run();
        assertEquals(VodPlaybackPhase.IDLE, f.flow.state().getPhase());
        f.flow.close();
        assertFalse(f.flow.acceptsRequest(f.flow.requestGeneration()));
    }

    @Test public void episodeChangesResetLineAttemptsButRetryAndBoundaryDoNot() {
        Fixture f = new Fixture();
        f.coordinator.setEpisodes(java.util.Arrays.asList(new VodEpisode("one", "site", "flag", "one", "one"),
                new VodEpisode("two", "site", "flag", "two", "two")));
        f.start();
        f.flow.reload();
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PREVIOUS));
        assertEquals(0, f.lineResets);
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.NEXT));
        assertEquals(1, f.lineResets);
        f.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PREVIOUS));
        assertEquals(2, f.lineResets);
        f.flow.playEpisode(1, StartPolicy.RESUME_SAVED);
        assertEquals(3, f.lineResets);
        f.flow.playEpisode(1, StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals(3, f.lineResets);
    }

    @Test public void firstSelectionAlsoProtectsTheHistoryFallback() {
        Fixture f = new Fixture();
        f.coordinator.setResumePosition("one", 80000, 100000);
        f.flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
        f.resolve();
        f.engine.emit(EnginePhase.READY, 0);
        assertFalse(f.flow.canCommitHistory());
        assertEquals(80000, f.coordinator.currentPosition());
    }

    @Test public void actualProgressStillMovesWhileHistoryIsProtectedUntilManualSeek() {
        Fixture f = new Fixture();
        f.coordinator.setResumePosition("one", 80000, 100000);
        f.flow.playEpisode(0, StartPolicy.RESUME_SAVED);
        f.resolve();
        for (int second = 0; second < 45; second++) {
            f.engine.emit(EnginePhase.READY, second * 1000L);
            assertFalse(f.coordinator.confirmResume(100000));
            assertFalse(f.flow.canCommitHistory());
            VodPlaybackCheckpoint snapshot = f.coordinator.checkpoint();
            assertEquals(80000, snapshot.getPosition());
            assertEquals(second * 1000L, f.coordinator.observed(snapshot).getPosition());
        }
        f.flow.dispatch(PlaybackInput.seek(20000));
        f.engine.emit(EnginePhase.READY, 20000);
        assertTrue(f.flow.canCommitHistory());
        assertEquals(20000, f.coordinator.currentPosition());
    }

    static class Fixture implements VodPlaybackFlow.Port {
        int lineResets;
        @Override public void resetLineAttempts() { lineResets++; }
        Engine engine = new Engine();
        DefaultPlayerSession delegate = new DefaultPlayerSession(engine.proxy);
        final SwitchablePlayerSession session = new SwitchablePlayerSession(delegate);
        String resolvedUrl = "https://example.com/video.mp4";
        PlaybackResolver.Callback callback;
        long requestId;
        boolean current = true, replace, reentrant, empty;
        final List<String> order = new ArrayList<>();
        final VodPlaybackCoordinator coordinator = new VodPlaybackCoordinator((request, callback) -> {
            this.callback = callback;
            requestId = request.getRequestId();
            return new ResolveHandle() {
                @Override public long getRequestId() { return request.getRequestId(); }
                @Override public void cancel() {}
            };
        }, (episode, result, position) -> new PlaybackItem(episode.getIdentity(), resolvedUrl,
                Collections.emptyMap(), null, null, Collections.emptyList(), position, false), session);
        final VodPlaybackFlow flow;

        Fixture() { this(Runnable::run); }
        Fixture(java.util.concurrent.Executor delivery) {
            flow = new VodPlaybackFlow(coordinator, this, delivery);
            coordinator.setEpisodes(Collections.singletonList(new VodEpisode("one", "site", "flag", "one", "one")));
        }
        void start() { coordinator.play(0, StartPolicy.FRESH); resolve(); engine.emit(EnginePhase.READY, 40_000); }
        void resolve() { callback.onResolved(new ResolveResult(requestId, Result.empty())); }
        @Override public boolean isCurrent() { return current; }
        @Override public boolean isEmpty() { return empty; }
        @Override public float speed() { return 1.75f; }
        @Override public boolean selectSubtitle(Sub subtitle) { return true; }
        @Override public void attachSubtitleSession() {
            if (!replace) return;
            delegate.release();
            engine = new Engine();
            delegate = new DefaultPlayerSession(engine.proxy);
            session.replace(delegate);
        }
        @Override public void seekPresentation(long position) {}
        @Override public void selectPlayer(int player) { replace = true; attachSubtitleSession(); }
        @Override public void toggleDecode(boolean persist) { replace = true; attachSubtitleSession(); }
        @Override public void nextPlayer() { replace = true; attachSubtitleSession(); }
        @Override public void navigated(boolean next, boolean moved) {
            if (!reentrant) order.add(next ? "next" : "previous");
            else if (next) {
                order.add("next-start");
                flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PREVIOUS));
                order.add("next-end");
            } else order.add("previous");
        }
        @Override public void finish() {}
    }

    static class Engine {
        EngineRequest request;
        PlayerEngine.Listener listener;
        EngineSnapshot snapshot = EngineSnapshot.EMPTY;
        float speed;
        int plays;
        final PlayerEngine proxy = (PlayerEngine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PlayerEngine.class}, (object, method, args) -> {
            switch (method.getName()) {
                case "replaceMedia":
                case "prepare":
                    request = (EngineRequest) args[0];
                    listener = (PlayerEngine.Listener) args[1];
                    snapshot = new EngineSnapshot(request.getSessionId(), EnginePhase.PREPARING, request.getStartPosition(), -1,
                            request.getStartPosition(), false, 1.75f, 0, 0);
                    break;
                case "play": plays++; emit(EnginePhase.READY, snapshot.getPosition()); break;
                case "pause": if (request != null) emit(EnginePhase.PAUSED, snapshot.getPosition()); break;
                case "snapshot": return snapshot;
                case "setSpeed": speed = (Float) args[0]; break;
            }
            return null;
        });
        void emit(EnginePhase phase, long position) {
            snapshot = new EngineSnapshot(request.getSessionId(), phase, position, 100_000, position, phase == EnginePhase.READY, 1.75f, 0, 0);
            listener.onEngineEvent(EngineEvent.state(request.getSessionId(), phase, position, 100_000));
        }
    }

    @Test public void waitForTimelineBeforeApplyingSeriesMarkers() {
        Fixture f = new Fixture();
        f.start();
        f.engine.emit(EnginePhase.READY, 1000);
        f.flow.onPosition(1000, -1, 60_000, 0);
        f.flow.onPosition(1000, 80_000, 60_000, 0);
        assertEquals(1000, f.coordinator.state().getPosition());
        f.flow.onPosition(30_000, 80_000, 0, 60_000);
        assertTrue(f.order.isEmpty());
    }

    @Test public void outroHonorsSingleEpisodeLoop() {
        Fixture f = new Fixture();
        f.flow.setLoop(true);
        f.start();
        f.flow.onPosition(99_000, 100_000, 0, 5_000);
        assertTrue(f.order.isEmpty());
        assertEquals(VodPlaybackPhase.RESOLVING, f.flow.state().getPhase());
        f.resolve();
        assertEquals(0, f.engine.request.getStartPosition());
    }

    @Test public void expiredUndoDoesNotRewindTheNewPlayback() {
        Fixture f = new Fixture();
        f.start();
        long previous = f.flow.requestGeneration();
        f.coordinator.replay();
        f.resolve();
        f.engine.emit(EnginePhase.READY, 12_000);
        f.flow.undoOpeningSkip(previous);
        assertFalse(f.coordinator.isOpeningSuppressed());
        f.flow.undoOpeningSkip(f.flow.requestGeneration());
        assertTrue(f.coordinator.isOpeningSuppressed());
    }
}
