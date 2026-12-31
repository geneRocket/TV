package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.engine.EngineEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineRequest;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.PlayerEngine;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveFailure;
import com.fongmi.android.tv.player.resolver.ResolveHandle;
import com.fongmi.android.tv.player.resolver.ResolveRequest;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.player.session.PlaybackItem;

import org.junit.Test;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

public class VodPlaybackCoordinatorTest {
    @Test public void sourceHandoffKeepsRenderingUntilResolvedAndSamplesLatestPosition() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long old = engine.request.getSessionId();
        engine.emit(EngineEvent.state(old, EnginePhase.READY, 20_000, 500_000));
        int stops = engine.stops;
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("other", "new", "line", "第1集", "new-url")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals(stops, engine.stops);
        engine.emit(EngineEvent.state(old, EnginePhase.READY, 24_000, 500_000));
        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
        assertEquals(24_000, coordinator.checkpoint().getPosition());
        resolver.resolve(resolver.lastRequestId);
        assertEquals(stops + 1, engine.stops);
        assertEquals("new-url", engine.request.getUrl());
        assertEquals(24_000, engine.request.getStartPosition());
    }

    @Test public void failedHandoffRetriesFromLastRenderedPositionOrExplicitSeek() {
        for (boolean timeout : new boolean[]{false, true}) {
            for (boolean seek : new boolean[]{false, true}) {
                ManualResolver resolver = new ManualResolver();
                FakeEngine engine = new FakeEngine();
                VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
                ManualScheduler scheduler = new ManualScheduler();
                coordinator.configureTimeout(scheduler, 10_000);
                coordinator.play(0, StartPolicy.FRESH);
                resolver.resolve(resolver.lastRequestId);
                long old = engine.request.getSessionId();
                engine.emit(EngineEvent.state(old, EnginePhase.READY, 20_000, 500_000));
                coordinator.setEpisodes(Collections.singletonList(new VodEpisode("b", "b", "line", "1", "url-b")));
                coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
                long failed = resolver.lastRequestId;
                if (seek) coordinator.seekTo(5000);
                engine.emit(EngineEvent.state(old, EnginePhase.READY, 28_000, 500_000));
                if (timeout) scheduler.task.run();
                else resolver.callbacks.get(failed).onFailure(new ResolveFailure(failed, new IllegalStateException()));
                long expected = seek ? 5000 : 28_000;
                assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
                assertEquals(expected, coordinator.state().getPosition());
                coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
                resolver.resolve(failed);
                resolver.resolve(resolver.lastRequestId);
                assertEquals(expected, engine.request.getStartPosition());
                coordinator.close();
            }
        }
    }

    @Test public void releaseDuringHandoffCapturesFinalProgressAndRejectsLateResolution() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        VodPlaybackCoordinator coordinator = new VodPlaybackCoordinator(resolver,
                (episode, result, position) -> new PlaybackItem(episode.getIdentity(), episode.getResolverUrl(),
                        Collections.emptyMap(), null, null, Collections.emptyList(), position, false), session);
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("a", "a", "line", "1", "url-a")));
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long old = engine.request.getSessionId();
        engine.emit(EngineEvent.state(old, EnginePhase.READY, 20_000, 500_000));
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("b", "b", "line", "1", "url-b")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        engine.snapshot = new EngineSnapshot(old, EnginePhase.READY, 32_000, 500_000, 0, true, 1, 0, 0);
        session.release();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(VodPlaybackPhase.SUSPENDED, coordinator.state().getPhase());
        assertEquals(32_000, coordinator.checkpoint().getPosition());
        assertEquals("url-a", engine.request.getUrl());
    }

    @Test public void repeatingPendingRouteRetainsOldVideoAndExplicitSeek() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 20_000, 500_000));
        int stops = engine.stops;
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("b", "b", "line", "1", "url-b")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        long stale = resolver.lastRequestId;
        coordinator.seekTo(5000);
        assertEquals(5000, coordinator.checkpoint().getPosition());
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        resolver.resolve(stale);
        assertEquals(stops, engine.stops);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(stops + 1, engine.stops);
        assertEquals(5000, engine.request.getStartPosition());
    }

    @Test public void pausedHandoffRespectsSeekAndSupersededResolver() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 20_000, 500_000));
        int stops = engine.stops;
        coordinator.setEpisodes(Arrays.asList(new VodEpisode("a", "a", "line", "1", "url-a"),
                new VodEpisode("b", "b", "line", "1", "url-b")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        long first = resolver.lastRequestId;
        coordinator.play(1, StartPolicy.KEEP_CURRENT_POSITION);
        coordinator.pause();
        coordinator.seekTo(5000);
        resolver.resolve(first);
        assertEquals(stops, engine.stops);
        resolver.resolve(resolver.lastRequestId);
        assertEquals("url-b", engine.request.getUrl());
        assertEquals(5000, engine.request.getStartPosition());
        assertFalse(engine.request.isPlayWhenReady());
    }

    @Test public void currentMediaUrlOnlyMatchesPreparedAttempt() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);

        coordinator.play(0, StartPolicy.FRESH);
        org.junit.Assert.assertNull(coordinator.currentMediaUrl());
        resolver.resolve(resolver.lastRequestId);
        assertEquals("episode-1", coordinator.currentMediaUrl());

        // A PREPARING timeout stops the engine, yet still attributes the hang to episode-1.
        scheduler.task.run();
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
        assertEquals("episode-1", coordinator.currentMediaUrl());

        // Moving to episode-2 clears attribution while resolving so episode-1 is never blamed.
        coordinator.play(1, StartPolicy.FRESH);
        org.junit.Assert.assertNull(coordinator.currentMediaUrl());
    }

    @Test public void pausingDuringResolveKeepsTheOriginalDeadline() {
        ManualResolver resolver = new ManualResolver();
        VodPlaybackCoordinator coordinator = coordinator(resolver, new FakeEngine());
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        Runnable resolveTimeout = scheduler.task;

        coordinator.pause();
        assertNotNull(resolveTimeout);
        assertSame(resolveTimeout, scheduler.task);
        resolveTimeout.run();
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test public void reloadingWhilePausedStillSchedulesAResolveDeadline() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 100, 100_000));
        coordinator.pause();

        assertTrue(coordinator.reload());

        assertFalse(coordinator.wantsPlayback());
        assertNotNull(scheduler.task);
        scheduler.task.run();
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test public void bufferingObserversSeePauseAndResumeWithoutAnEngineEvent() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.BUFFERING, 100, 100_000));
        ArrayList<Boolean> intents = new ArrayList<>();
        coordinator.observe(state -> {
            assertEquals(VodPlaybackPhase.BUFFERING, state.getPhase());
            intents.add(coordinator.wantsPlayback());
        });

        coordinator.pause();
        coordinator.play();

        assertEquals(Arrays.asList(true, false, true), intents);
    }

    @Test public void pausingBufferingCancelsTimeoutUntilPlaybackResumes() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long id = engine.request.getSessionId();
        engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 100, 100_000));
        Runnable oldTimeout = scheduler.task;

        coordinator.pause();
        oldTimeout.run();

        assertEquals(VodPlaybackPhase.BUFFERING, coordinator.state().getPhase());
        org.junit.Assert.assertNull(scheduler.task);
        engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 100, 100_000));
        org.junit.Assert.assertNull(scheduler.task);
        coordinator.play();
        assertNotNull(scheduler.task);
        scheduler.task.run();
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }


    @Test public void wrapperReleasePublishesSuspendedWithLatestProgressAndPauseIntent() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        com.fongmi.android.tv.player.session.SwitchablePlayerSession session =
                new com.fongmi.android.tv.player.session.SwitchablePlayerSession(new DefaultPlayerSession(engine));
        VodPlaybackCoordinator coordinator = new VodPlaybackCoordinator(resolver,
                (episode, result, position) -> new PlaybackItem(episode.getIdentity(), episode.getResolverUrl(),
                        Collections.emptyMap(), null, null, Collections.emptyList(), position, false), session);
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("episode-1", "site", "flag", "第1集", "episode-1")));
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long id = engine.request.getSessionId();
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 500, 90000));
        coordinator.pause();
        engine.snapshot = new EngineSnapshot(id, EnginePhase.PAUSED, 35000, 90000, 40000, false, 1.5f, 0, 0);
        session.release();
        engine.failSnapshot = true;
        assertEquals(VodPlaybackPhase.SUSPENDED, coordinator.state().getPhase());
        assertEquals(35000, coordinator.checkpoint().getPosition());
        assertEquals(90000, coordinator.checkpoint().getDuration());
        assertEquals(1.5f, coordinator.checkpoint().getSpeed(), 0);
        assertFalse(coordinator.checkpoint().wantsPlayback());
        assertEquals(EnginePhase.RELEASED, session.snapshot().getPhase());
        assertEquals(35000, session.snapshot().getPosition());
    }

    @Test
    public void lifecycleGateDoesNotCommandExternallyReleasedDelegate() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession delegate = new DefaultPlayerSession(engine);
        com.fongmi.android.tv.player.session.SwitchablePlayerSession session =
                new com.fongmi.android.tv.player.session.SwitchablePlayerSession(delegate);
        VodPlaybackCoordinator coordinator = new VodPlaybackCoordinator(resolver,
                (episode, result, position) -> new PlaybackItem(episode.getIdentity(), episode.getResolverUrl(), Collections.emptyMap(), null, null, Collections.emptyList(), position, false), session);
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("episode-1", "site", "flag", "第1集", "episode-1")));
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.setPlaybackAllowed(false);
        int pauses = engine.pauses;
        delegate.release();

        coordinator.setPlaybackAllowed(true);
        coordinator.play();
        coordinator.pause();
        coordinator.setPlaybackAllowed(false);
        assertEquals(0, engine.plays);
        assertEquals(pauses, engine.pauses);

        FakeEngine replacement = new FakeEngine();
        session.replace(new DefaultPlayerSession(replacement));
        coordinator.play();
        coordinator.setPlaybackAllowed(true);
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);
        assertTrue(replacement.request.isPlayWhenReady());
        assertEquals(VodPlaybackPhase.PREPARING, coordinator.state().getPhase());
        coordinator.close();
    }


    @Test
    public void lateResolveFromPreviousEpisodeIsIgnored() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);

        coordinator.play(0, StartPolicy.FRESH);
        long old = resolver.lastRequestId;
        coordinator.play(1, StartPolicy.FRESH);
        long current = resolver.lastRequestId;

        resolver.resolve(old);
        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
        assertEquals("episode-2", coordinator.state().getEpisode().getIdentity());

        resolver.resolve(current);
        assertEquals("episode-2", engine.request.getUrl());
    }

    @Test
    public void brokenObserverDoesNotInterruptPlaybackOrOtherObservers() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        java.util.List<VodPlaybackPhase> phases = new ArrayList<>();
        coordinator.observe(state -> { if (state.getPhase() != VodPlaybackPhase.IDLE) throw new IllegalStateException("broken UI"); });
        coordinator.observe(state -> phases.add(state.getPhase()));

        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);

        assertEquals(3, phases.size());
        assertEquals(VodPlaybackPhase.PREPARING, phases.get(2));
        assertEquals("episode-1", engine.request.getUrl());
    }

    @Test
    public void synchronousResolverFailureBecomesErrorState() {
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator((request, callback) -> {
            throw new IllegalStateException("resolver unavailable");
        }, engine);

        coordinator.play(0, StartPolicy.FRESH);

        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
        assertEquals("resolver unavailable", coordinator.state().getError().getMessage());
    }

    @Test
    public void nullResolveCallbackValueBecomesErrorState() {
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator((request, callback) -> {
            callback.onResolved(null);
            return new ResolveHandle() {
                @Override public long getRequestId() { return request.getRequestId(); }
                @Override public void cancel() {}
            };
        }, engine);

        coordinator.play(0, StartPolicy.FRESH);

        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test
    public void closePublishesTerminalState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        java.util.List<VodPlaybackPhase> phases = new ArrayList<>();
        coordinator.observe(state -> phases.add(state.getPhase()));

        coordinator.close();

        assertEquals(VodPlaybackPhase.RELEASED, coordinator.state().getPhase());
        assertEquals(VodPlaybackPhase.RELEASED, phases.get(phases.size() - 1));
    }

    @Test
    public void nextEpisodeStartsAtOpeningInsteadOfPreviousEpisodeProgress() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setOpening(60_000);

        coordinator.setResumePosition("episode-1", 600_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 600_000, 1_000_000));
        assertTrue(coordinator.next());
        resolver.resolve(resolver.lastRequestId);

        assertEquals("episode-2", engine.request.getUrl());
        assertEquals(60_000, engine.request.getStartPosition());
    }

    @Test
    public void historyPositionResumesOnlyItsMatchingEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-2", 480_000);

        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());

        coordinator.play(1, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(480_000, engine.request.getStartPosition());
    }

    @Test
    public void boundaryDoesNotWrapToAnotherEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(1, StartPolicy.FRESH);
        assertFalse(coordinator.next());
    }

    @Test
    public void stopWhileResolvingPublishesStoppedAndRejectsLateResult() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        long request = resolver.lastRequestId;

        coordinator.stop();
        resolver.resolve(request);

        assertEquals(VodPlaybackPhase.STOPPED, coordinator.state().getPhase());
        assertTrue(engine.request == null);
    }

    @Test
    public void reloadWithoutCurrentEpisodeDoesNotPublishLoadingState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);

        assertFalse(coordinator.reload());
        assertEquals(VodPlaybackPhase.IDLE, coordinator.state().getPhase());
        assertEquals(0, resolver.lastRequestId);
    }

    @Test
    public void reloadWithCurrentEpisodePublishesResolvingState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);

        assertTrue(coordinator.reload());

        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
        assertEquals("episode-1", coordinator.state().getEpisode().getIdentity());
    }

    @Test
    public void replayWithoutCurrentEpisodeDoesNotPublishLoadingState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);

        assertFalse(coordinator.replay());
        assertEquals(VodPlaybackPhase.IDLE, coordinator.state().getPhase());
        assertEquals(0, resolver.lastRequestId);
    }

    @Test
    public void oldSessionTerminalEventDoesNotReplaceResolvingState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long oldSession = engine.request.getSessionId();
        engine.emit(EngineEvent.state(oldSession, EnginePhase.READY, 120_000, 900_000));

        coordinator.reload();
        engine.emit(EngineEvent.state(oldSession, EnginePhase.STOPPED, 120_000, 900_000));

        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
    }

    @Test
    public void updatedResumePositionSurvivesPlayerReplacement() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 321_000, 900_000));

        coordinator.preservePosition("episode-1", 321_000);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.STOPPED, 0, -1));
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);

        assertEquals(321_000, engine.request.getStartPosition());
    }

    @Test
    public void keepCurrentPositionDoesNotJumpForwardToOlderHistory() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 600_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 120_000, 900_000));

        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);

        assertEquals(120_000, engine.request.getStartPosition());
    }

    @Test
    public void onlyRebufferingAfterReadyCanHoldSource() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long id = engine.request.getSessionId();
        engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 0, 900_000));
        assertFalse(coordinator.hasWorkingSource());
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 2000, 900_000));
        engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 3000, 900_000));
        assertTrue(coordinator.hasWorkingSource());
    }

    @Test
    public void keepCurrentPositionFallsBackToSavedHistoryBeforePlaybackStarts() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 2_718_382);

        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        resolver.resolve(resolver.lastRequestId);

        assertEquals(2_718_382, engine.request.getStartPosition());
    }

    @Test
    public void keepCurrentPositionUsesPreservedPositionAcrossRouteIdentityChange() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 321_000, 900_000));

        coordinator.preservePosition("site\u001fflag-a\u001f第1集", 321_000);
        coordinator.setEpisodes(Arrays.asList(
                new VodEpisode("site\u001fflag-b\u001f第1集", "site", "flag-b", "第1集", "episode-1-route-b"),
                new VodEpisode("site\u001fflag-b\u001f第2集", "site", "flag-b", "第2集", "episode-2-route-b")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        resolver.resolve(resolver.lastRequestId);

        assertEquals(321_000, engine.request.getStartPosition());
    }

    @Test
    public void crossSiteSwitchKeepsProgressAfterStopAndTargetHistoryBinding() {
        for (long position : new long[]{0, 321_000}) {
            ManualResolver resolver = new ManualResolver();
            FakeEngine engine = new FakeEngine();
            VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
            coordinator.play(0, StartPolicy.FRESH);
            resolver.resolve(resolver.lastRequestId);
            engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, position, 900_000));

            // Both pages stop the old delegate and empty the catalog before loading new details.
            coordinator.preservePosition("episode-1", position);
            coordinator.stop();
            coordinator.setEpisodes(Collections.emptyList());
            coordinator.setEpisodes(Collections.singletonList(
                    new VodEpisode("other-site-episode", "other-site", "other-route", "第1集", "other-url")));
            coordinator.setResumePosition("other-site-episode", 600_000);
            coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
            resolver.resolve(resolver.lastRequestId);

            assertEquals(position, engine.request.getStartPosition());
        }
    }

    @Test
    public void failedSourceResolutionDoesNotLoseProgressForFollowingSource() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 321_000, 900_000));

        coordinator.stop();
        coordinator.setEpisodes(Collections.singletonList(
                new VodEpisode("failed-source", "site-b", "route-b", "第1集", "failed-url")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        long failedRequest = resolver.lastRequestId;
        resolver.callbacks.get(failedRequest).onFailure(new ResolveFailure(failedRequest, new IllegalStateException("unavailable")));
        assertEquals(321_000, coordinator.currentPosition());

        coordinator.stop();
        coordinator.setEpisodes(Collections.emptyList());
        coordinator.setEpisodes(Collections.singletonList(
                new VodEpisode("working-source", "site-c", "route-c", "第1集", "working-url")));
        coordinator.setResumePosition("working-source", 600_000);
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        resolver.resolve(resolver.lastRequestId);

        assertEquals(321_000, engine.request.getStartPosition());
    }

    @Test
    public void zeroReadyAfterSourceSwitchCannotOverwriteProgressAndStallRejectsLateReady() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 321000, 900000));
        coordinator.stop();
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("second", "site2", "flag2", "1", "url2")));
        coordinator.play(0, StartPolicy.KEEP_CURRENT_POSITION);
        resolver.resolve(resolver.lastRequestId);
        long session = engine.request.getSessionId();
        engine.emit(EngineEvent.state(session, EnginePhase.READY, 0, 900000));
        assertTrue(coordinator.awaitingResume());
        assertFalse(coordinator.confirmResume(900000));
        assertEquals(321000, coordinator.currentPosition());
        coordinator.stalled();
        engine.emit(EngineEvent.state(session, EnginePhase.READY, 1000, 900000));
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
        assertEquals(321000, coordinator.currentPosition());
    }

    @Test
    public void resumePositionIsDeliveredToEngineRequest() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 42_680);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);

        assertEquals(42_680, engine.request.getStartPosition());
    }

    @Test
    public void currentPositionUsesCoordinatorStateAndMatchingEngineSnapshot() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 42_680);
        coordinator.play(0, StartPolicy.RESUME_SAVED);

        assertEquals(42_680, coordinator.currentPosition());

        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 43_000, 7_174_333));

        assertEquals(43_000, coordinator.currentPosition());
    }

    @Test
    public void currentPositionUsesFreshEngineSnapshotBeforeStateEventArrives() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);

        engine.snapshot = new EngineSnapshot(engine.request.getSessionId(), EnginePhase.READY, 88_000, 900_000, 120_000, true, 1.0f, 1920, 1080);

        assertEquals(88_000, coordinator.currentPosition());
    }

    @Test
    public void stopRetainsLatestSnapshotForReload() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 40_000, 900_000));
        engine.snapshot = new EngineSnapshot(engine.request.getSessionId(), EnginePhase.READY, 88_000, 900_000, 120_000, true, 1.0f, 1920, 1080);

        coordinator.stop();
        assertEquals(88_000, coordinator.state().getPosition());
        assertEquals(88_000, coordinator.currentPosition());
        coordinator.reload();
        assertEquals(88_000, coordinator.state().getPosition());
    }

    @Test
    public void stopStillCompletesWhenSnapshotFails() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 40_000, 900_000));
        engine.failSnapshot = true;

        coordinator.stop();
        assertEquals(VodPlaybackPhase.STOPPED, coordinator.state().getPhase());
        assertEquals(40_000, coordinator.state().getPosition());
    }

    @Test
    public void stopIgnoresForeignSessionSnapshot() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 40_000, 900_000));
        engine.snapshot = new EngineSnapshot(engine.request.getSessionId() + 1, EnginePhase.READY, 88_000, 900_000, 120_000, true, 1.0f, 1920, 1080);

        coordinator.stop();
        assertEquals(40_000, coordinator.currentPosition());
    }

    @Test
    public void currentPositionIgnoresSnapshotFromDifferentSession() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 42_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);

        engine.snapshot = new EngineSnapshot(engine.request.getSessionId() + 1, EnginePhase.READY, 88_000, 900_000, 120_000, true, 1.0f, 1920, 1080);

        assertEquals(42_000, coordinator.currentPosition());
    }

    @Test
    public void mismatchedResolveHandleBecomesError() {
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator((request, callback) -> new ResolveHandle() {
            @Override public long getRequestId() { return request.getRequestId() + 1; }
            @Override public void cancel() {}
        }, engine);

        coordinator.play(0, StartPolicy.FRESH);

        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test
    public void synchronousResolveDoesNotCancelCompletedHandle() {
        FakeEngine engine = new FakeEngine();
        AtomicBoolean cancelled = new AtomicBoolean();
        VodPlaybackCoordinator coordinator = coordinator((request, callback) -> {
            callback.onResolved(new ResolveResult(request.getRequestId(), Result.empty()));
            return new ResolveHandle() {
                @Override public long getRequestId() { return request.getRequestId(); }
                @Override public void cancel() { cancelled.set(true); }
            };
        }, engine);

        coordinator.play(0, StartPolicy.FRESH);

        assertFalse(cancelled.get());
        assertEquals(VodPlaybackPhase.PREPARING, coordinator.state().getPhase());
    }

    @Test
    public void cancellationCallbackCannotPreparePreviousRequest() {
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator((request, callback) -> new ResolveHandle() {
            @Override public long getRequestId() { return request.getRequestId(); }
            @Override public void cancel() {
                callback.onResolved(new ResolveResult(request.getRequestId(), Result.empty()));
            }
        }, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.play(1, StartPolicy.FRESH);
        assertTrue(engine.request == null);
        coordinator.stop();
        assertTrue(engine.request == null);
        assertEquals(VodPlaybackPhase.STOPPED, coordinator.state().getPhase());
    }

    @Test
    public void duplicateResolverCompletionCannotRestartPlayback() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        long request = resolver.lastRequestId;
        resolver.resolve(request);
        long session = engine.request.getSessionId();
        resolver.resolve(request);
        resolver.callbacks.get(request).onFailure(new ResolveFailure(request, new IllegalStateException("late")));
        assertEquals(session, engine.request.getSessionId());
        assertEquals(VodPlaybackPhase.PREPARING, coordinator.state().getPhase());
    }

    @Test
    public void resolvingObserverCanStopBeforeResolverStarts() {
        ManualResolver resolver = new ManualResolver();
        VodPlaybackCoordinator coordinator = coordinator(resolver, new FakeEngine());
        coordinator.observe(state -> {
            if (state.getPhase() == VodPlaybackPhase.RESOLVING) coordinator.stop();
        });
        coordinator.play(0, StartPolicy.FRESH);
        assertEquals(0, resolver.lastRequestId);
        assertEquals(VodPlaybackPhase.STOPPED, coordinator.state().getPhase());
    }

    @Test
    public void reloadUsesFreshSnapshotAndPreservesZero() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 600_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        engine.snapshot = new EngineSnapshot(engine.request.getSessionId(), EnginePhase.READY, 88_000, 900_000, 0, true, 1, 0, 0);
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(88_000, engine.request.getStartPosition());
        engine.snapshot = new EngineSnapshot(engine.request.getSessionId(), EnginePhase.READY, 0, 900_000, 0, true, 1, 0, 0);
        assertEquals(0, coordinator.currentPosition());
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());
    }

    @Test
    public void explicitPreservedZeroDoesNotFallBackToHistory() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 600_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        coordinator.preservePosition("episode-1", 0);
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());
    }

    @Test
    public void oldPreparingEventCannotEndNewResolve() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        long old = engine.request.getSessionId();
        coordinator.reload();
        engine.emit(EngineEvent.state(old, EnginePhase.PREPARING, 0, -1));
        engine.emit(EngineEvent.state(old, EnginePhase.ENDED, 100, 100));
        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
    }

    @Test
    public void prepareStartsWithItsOwnTimeoutAfterResolve() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        Runnable deadline = scheduler.task;
        resolver.resolve(resolver.lastRequestId);
        Runnable playbackDeadline = scheduler.task;
        deadline.run();
        assertEquals(VodPlaybackPhase.PREPARING, coordinator.state().getPhase());
        int stopsBeforeTimeout = engine.stops;
        playbackDeadline.run();
        assertEquals(stopsBeforeTimeout + 1, engine.stops);
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 0, 100));
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test
    public void oldTimeoutCannotCancelNewEpisode() {
        ManualResolver resolver = new ManualResolver();
        VodPlaybackCoordinator coordinator = coordinator(resolver, new FakeEngine());
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        Runnable old = scheduler.task;
        coordinator.play(1, StartPolicy.FRESH);
        old.run();
        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
        assertEquals("episode-2", coordinator.state().getEpisode().getIdentity());
    }

    @Test
    public void routeReloadRestoresSpeedAndPauseButNewEpisodeDoesNot() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.preserveControls(true, 1.5f);
        coordinator.reload();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(1.5f, engine.speed, 0.01f);
        assertEquals(1, engine.pauses);
        coordinator.preserveControls(true, 2);
        coordinator.play(1, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(1, engine.pauses);
    }

    @Test
    public void expiredStartupTimerCannotCancelLaterBuffering() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        Runnable startup = scheduler.task;
        resolver.resolve(resolver.lastRequestId);
        long id = engine.request.getSessionId();
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 100, 100_000));
        engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 100, 100_000));
        Runnable buffering = scheduler.task;
        startup.run();
        assertEquals(VodPlaybackPhase.BUFFERING, coordinator.state().getPhase());
        buffering.run();
        assertEquals(VodPlaybackPhase.ERROR, coordinator.state().getPhase());
    }

    @Test
    public void reorderedListKeepsCurrentEpisodeForReload() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 42_000, 100_000));
        coordinator.setEpisodes(Arrays.asList(episode(2), episode(1)));
        assertEquals(1, coordinator.state().getEpisodeIndex());
        assertTrue(coordinator.reload());
        resolver.resolve(resolver.lastRequestId);
        assertEquals("episode-1", engine.request.getUrl());
        assertEquals(42_000, engine.request.getStartPosition());
    }

    @Test
    public void reorderWhileResolvingDoesNotRestoreCapturedOldIndex() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.setEpisodes(Arrays.asList(episode(2), episode(1)));
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 0, 100_000));
        assertEquals(1, coordinator.state().getEpisodeIndex());
        assertFalse(coordinator.next());
        assertTrue(coordinator.previous());
        assertEquals("episode-2", coordinator.state().getEpisode().getIdentity());
    }

    @Test
    public void removedEpisodeDoesNotNavigateOrReloadAnotherEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(1, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.setEpisodes(Collections.singletonList(episode(1)));
        assertEquals(-1, coordinator.state().getEpisodeIndex());
        assertFalse(coordinator.next());
        assertFalse(coordinator.previous());
        assertFalse(coordinator.reload());
        assertFalse(coordinator.replay());
        coordinator.play(0, StartPolicy.FRESH);
        assertEquals("episode-1", coordinator.state().getEpisode().getIdentity());
    }

    @Test
    public void reorderDoesNotRepublishPlaybackTransitions() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.ENDED, 100_000, 100_000));
        java.util.List<VodPlaybackPhase> notifications = new ArrayList<>();
        coordinator.observe(state -> notifications.add(state.getPhase()));
        notifications.clear();
        coordinator.setEpisodes(Arrays.asList(episode(2), episode(1)));
        assertTrue(notifications.isEmpty());
        assertEquals(VodPlaybackPhase.ENDED, coordinator.state().getPhase());
    }

    @Test
    public void readyStateAndListRefreshDoNotScheduleSpeculativeWork() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 85_000, 100_000));
        org.junit.Assert.assertNull(scheduler.task);
        long request = resolver.lastRequestId;
        coordinator.setEpisodes(Arrays.asList(episode(2), episode(1), episode(3)));
        org.junit.Assert.assertNull(scheduler.task);
        assertEquals(request, resolver.lastRequestId);
    }

    @Test
    public void duplicateLabelsKeepTheirMatchingRouteAfterReorder() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        VodEpisode first = new VodEpisode("same-label", "site", "flag", "正片", "cut-1");
        VodEpisode second = new VodEpisode("same-label", "site", "flag", "正片", "cut-2");
        coordinator.setEpisodes(Arrays.asList(first, second));
        coordinator.play(1, StartPolicy.FRESH);
        assertEquals(1, coordinator.state().getEpisodeIndex());
        coordinator.setEpisodes(Arrays.asList(second, first));
        assertEquals(0, coordinator.state().getEpisodeIndex());
        assertTrue(coordinator.reload());
        resolver.resolve(resolver.lastRequestId);
        assertEquals("cut-2", engine.request.getUrl());
    }

    @Test
    public void uniqueEpisodeCanReloadItsRefreshedAddress() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.setEpisodes(Collections.singletonList(new VodEpisode("episode-1", "site", "flag", "第1集", "fresh-url")));
        assertTrue(coordinator.reload());
        resolver.resolve(resolver.lastRequestId);
        assertEquals("fresh-url", engine.request.getUrl());
    }

    private static VodEpisode episode(int number) {
        return new VodEpisode("episode-" + number, "site", "flag", "第" + number + "集", "episode-" + number);
    }

    @Test
    public void seekDoesNotTogglePlaybackDuringBufferingOrPause() {
        for (EnginePhase phase : Arrays.asList(EnginePhase.READY, EnginePhase.BUFFERING, EnginePhase.PAUSED)) {
            ManualResolver resolver = new ManualResolver();
            FakeEngine engine = new FakeEngine();
            VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
            coordinator.play(0, StartPolicy.FRESH);
            resolver.resolve(resolver.lastRequestId);
            engine.emit(EngineEvent.state(engine.request.getSessionId(), phase, 20_000, 100_000));
            VodPlaybackPhase before = coordinator.state().getPhase();

            coordinator.seekTo(30_000);
            coordinator.seekTo(40_000);

            assertEquals(before, coordinator.state().getPhase());
            assertEquals(40_000, engine.seekPosition);
            assertEquals(0, engine.plays);
            assertEquals(0, engine.pauses);
        }
    }

    @Test
    public void seekWhileResolvingIsAppliedToPreparedItemWithoutSeekingStoppedEngine() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.pause();

        coordinator.seekTo(30_000);
        coordinator.seekTo(40_000);

        assertEquals(0, engine.seekPosition);
        assertEquals(40_000, coordinator.state().getPosition());
        resolver.resolve(resolver.lastRequestId);
        assertEquals(40_000, engine.request.getStartPosition());
        assertFalse(engine.request.isPlayWhenReady());
    }

    @Test
    public void seekWithoutAnAcceptedSessionDoesNotCommandOldEngine() {
        for (boolean stopped : new boolean[]{false, true}) {
            ManualResolver resolver = new ManualResolver();
            FakeEngine engine = new FakeEngine();
            VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
            if (stopped) {
                coordinator.play(0, StartPolicy.FRESH);
                resolver.resolve(resolver.lastRequestId);
                coordinator.stop();
            }

            coordinator.seekTo(30_000);

            assertEquals(0, engine.seekPosition);
        }
    }

    @Test
    public void pendingSeekKeepsDeadlineAndCannotLeakIntoAnotherEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        ManualScheduler scheduler = new ManualScheduler();
        coordinator.configureTimeout(scheduler, 10_000);
        coordinator.play(0, StartPolicy.FRESH);
        long oldRequest = resolver.lastRequestId;
        Runnable deadline = scheduler.task;

        coordinator.seekTo(40_000);
        assertSame(deadline, scheduler.task);
        coordinator.play(1, StartPolicy.FRESH);
        resolver.resolve(oldRequest);
        assertEquals(VodPlaybackPhase.RESOLVING, coordinator.state().getPhase());
        resolver.resolve(resolver.lastRequestId);

        assertEquals("episode-2", engine.request.getUrl());
        assertEquals(0, engine.request.getStartPosition());
    }

    @Test
    public void inactiveAndResolvingStatesRejectEveryOldEnginePhase() {
        for (VodPlaybackPhase phase : Arrays.asList(VodPlaybackPhase.IDLE, VodPlaybackPhase.RESOLVING,
                VodPlaybackPhase.STOPPED, VodPlaybackPhase.RELEASED)) {
            for (EnginePhase event : EnginePhase.values()) {
                ManualResolver resolver = new ManualResolver();
                FakeEngine engine = new FakeEngine();
                VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
                coordinator.play(0, StartPolicy.FRESH);
                resolver.resolve(resolver.lastRequestId);
                long oldSession = engine.request.getSessionId();
                switch (phase) {
                    case IDLE: coordinator.reset(); break;
                    case RESOLVING: coordinator.reload(); break;
                    case STOPPED: coordinator.stop(); break;
                    case RELEASED: coordinator.close(); break;
                    default: throw new AssertionError(phase);
                }

                engine.emit(EngineEvent.state(oldSession, event, 99_000, 100_000));

                assertEquals(phase + " / stale " + event, phase, coordinator.state().getPhase());
                coordinator.close();
            }
        }
    }

    private enum Command { SELECT, NEXT, PREVIOUS, RELOAD, REPLAY, PLAY, PAUSE, SEEK, BACKGROUND, FOREGROUND, SUSPEND, STOP, RESET, CLOSE }

    @Test
    public void everyPhaseHandlesEveryUserAndLifecycleCommand() {
        for (VodPlaybackPhase phase : VodPlaybackPhase.values()) {
            for (Command command : Command.values()) {
                ManualResolver resolver = new ManualResolver();
                FakeEngine engine = new FakeEngine();
                VodPlaybackCoordinator coordinator = inPhase(phase, resolver, engine, command == Command.PREVIOUS ? 1 : 0);
                String context = phase + " / " + command;
                int plays = engine.plays, pauses = engine.pauses, stops = engine.stops;
                try {
                    switch (command) {
                        case SELECT: coordinator.play(1, StartPolicy.RESUME_SAVED); break;
                        case NEXT: coordinator.next(); break;
                        case PREVIOUS: coordinator.previous(); break;
                        case RELOAD: coordinator.reload(); break;
                        case REPLAY: coordinator.replay(); break;
                        case PLAY: coordinator.play(); break;
                        case PAUSE: coordinator.pause(); break;
                        case SEEK: coordinator.seekTo(12_000); break;
                        case BACKGROUND: coordinator.setPlaybackAllowed(false); break;
                        case FOREGROUND: coordinator.setPlaybackAllowed(true); break;
                        case SUSPEND: coordinator.suspend(); break;
                        case STOP: coordinator.stop(); break;
                        case RESET: coordinator.reset(); break;
                        case CLOSE: coordinator.close(); break;
                    }
                } catch (IllegalStateException closed) {
                    if (phase != VodPlaybackPhase.RELEASED) throw closed;
                }
                VodPlaybackPhase expected = phase;
                if (phase != VodPlaybackPhase.RELEASED) {
                    switch (command) {
                        case SELECT: expected = VodPlaybackPhase.RESOLVING; break;
                        case NEXT: case PREVIOUS: case RELOAD: case REPLAY:
                            if (phase != VodPlaybackPhase.IDLE) expected = VodPlaybackPhase.RESOLVING;
                            break;
                        case PLAY:
                            if (phase == VodPlaybackPhase.ENDED) expected = VodPlaybackPhase.RESOLVING;
                            break;
                        case STOP: expected = VodPlaybackPhase.STOPPED; break;
                        case SUSPEND: expected = VodPlaybackPhase.SUSPENDED; break;
                        case RESET: expected = VodPlaybackPhase.IDLE; break;
                        case CLOSE: expected = VodPlaybackPhase.RELEASED; break;
                        default: break;
                    }
                } else {
                    assertEquals(context, plays, engine.plays);
                    assertEquals(context, pauses, engine.pauses);
                    assertEquals(context, stops, engine.stops);
                }
                assertEquals(context, expected, coordinator.state().getPhase());
                coordinator.close();
            }
        }
    }

    private VodPlaybackCoordinator inPhase(VodPlaybackPhase phase, ManualResolver resolver, FakeEngine engine, int index) {
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        if (phase == VodPlaybackPhase.IDLE) return coordinator;
        coordinator.play(index, StartPolicy.FRESH);
        if (phase == VodPlaybackPhase.RESOLVING) return coordinator;
        resolver.resolve(resolver.lastRequestId);
        if (phase == VodPlaybackPhase.STOPPED) coordinator.stop();
        else if (phase == VodPlaybackPhase.SUSPENDED) coordinator.suspend();
        else if (phase == VodPlaybackPhase.RELEASED) coordinator.close();
        else engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.valueOf(phase.name()), 20_000, 100_000));
        assertEquals(phase, coordinator.state().getPhase());
        return coordinator;
    }

    private static class ManualScheduler implements com.fongmi.android.tv.utils.TaskScheduler {
        Runnable task;
        public void post(Runnable task, long delay) { this.task = task; }
        public void remove(Runnable task) { if (this.task == task) this.task = null; }
    }

    private VodPlaybackCoordinator coordinator(ManualResolver resolver, FakeEngine engine) {
        return coordinator((PlaybackResolver) resolver, engine);
    }

    private VodPlaybackCoordinator coordinator(PlaybackResolver resolver, FakeEngine engine) {
        VodPlaybackCoordinator coordinator = new VodPlaybackCoordinator(resolver,
                (episode, result, position) -> new PlaybackItem(episode.getIdentity(), episode.getResolverUrl(), Collections.emptyMap(), null, null, Collections.emptyList(), position, false),
                new DefaultPlayerSession(engine));
        coordinator.setEpisodes(Arrays.asList(
                new VodEpisode("episode-1", "site", "flag", "第1集", "episode-1"),
                new VodEpisode("episode-2", "site", "flag", "第2集", "episode-2")));
        return coordinator;
    }

    private static final class ManualResolver implements PlaybackResolver {

        private final Map<Long, Callback> callbacks = new LinkedHashMap<>();
        private long lastRequestId;

        @Override
        public ResolveHandle resolve(ResolveRequest request, Callback callback) {
            lastRequestId = request.getRequestId();
            callbacks.put(lastRequestId, callback);
            return new ResolveHandle() {
                @Override public long getRequestId() { return request.getRequestId(); }
                @Override public void cancel() {}
            };
        }

        void resolve(long requestId) {
            callbacks.get(requestId).onResolved(new ResolveResult(requestId, Result.empty()));
        }
    }

    private static final class FakeEngine implements PlayerEngine {

        private EngineRequest request;
        private boolean failSnapshot;
        private float speed;
        private int pauses;
        private int plays;
        private int stops;
        private long seekPosition;
        private Listener listener;
        private EngineSnapshot snapshot = EngineSnapshot.EMPTY;

        @Override public void prepare(EngineRequest request, Listener listener) { this.request = request; this.listener = listener; }
        void emit(EngineEvent event) {
            snapshot = new EngineSnapshot(event.getSessionId(), event.getPhase(), event.getPosition(), event.getDuration(), 0, event.getPhase() == EnginePhase.READY, 1.0f, 0, 0);
            listener.onEngineEvent(event);
        }
        @Override public void play() { plays++; }
        @Override public void pause() { pauses++; }
        @Override public void seekTo(long position) { seekPosition = position; }
        @Override public void stop() { stops++; }
        @Override public void setSpeed(float speed) { this.speed = speed; }
        @Override public void setTrack(Track track) {}
        @Override public EngineSnapshot snapshot() {
            if (failSnapshot) throw new IllegalStateException("engine unavailable");
            return snapshot;
        }
        @Override public void release() {}
    }
    @Test
    public void refreshAfterChangingEpisodeDoesNotUsePreviousEpisodeProgress() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 100_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 900_000, 1_800_000));
        coordinator.play(1, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 300_000, 1_800_000));
        coordinator.play(1, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(300_000, engine.request.getStartPosition());
    }
    @Test
    public void refreshPreservesExplicitZeroAndReplayStillStartsAtOpening() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setResumePosition("episode-1", 100_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 0, 1_800_000));
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());
        coordinator.setOpening(30_000);
        coordinator.replay();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(30_000, engine.request.getStartPosition());
    }
    @Test
    public void pauseDuringResolvePreparesWithoutAutoplay() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.pause();
        resolver.resolve(resolver.lastRequestId);
        assertFalse(engine.request.isPlayWhenReady());
        assertEquals(0, engine.plays);
        coordinator.play();
        assertEquals(1, engine.plays);
    }
    @Test
    public void playDuringResolveOverridesEarlierPause() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.pause();
        coordinator.play();
        resolver.resolve(resolver.lastRequestId);
        assertTrue(engine.request.isPlayWhenReady());
    }
    @Test
    public void backgroundGateSurvivesLateResolveAndAutomaticRetry() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        coordinator.setPlaybackAllowed(false);
        resolver.resolve(resolver.lastRequestId);
        assertFalse(engine.request.isPlayWhenReady());
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertFalse(engine.request.isPlayWhenReady());
        coordinator.play();
        assertEquals(0, engine.plays);
        coordinator.setPlaybackAllowed(true);
        assertEquals(1, engine.plays);
    }
    @Test
    public void refreshRetainsPauseAndSpeedWithoutCallerSnapshot() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.snapshot = new EngineSnapshot(engine.request.getSessionId(), EnginePhase.PAUSED, 200_000, 900_000, 0, false, 1.5f, 0, 0);
        coordinator.pause();
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(200_000, engine.request.getStartPosition());
        assertFalse(engine.request.isPlayWhenReady());
        assertEquals(1.5f, engine.speed, 0);
    }
    @Test
    public void openingChangesApplyToNextEpisodeAndCanBeClearedBeforeReplay() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setOpening(90_000);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.setOpening(30_000);
        coordinator.next();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(30_000, engine.request.getStartPosition());
        coordinator.setOpening(0);
        coordinator.replay();
        resolver.resolve(resolver.lastRequestId);
        assertEquals(0, engine.request.getStartPosition());
    }

    @Test public void changingFilmClearsStoppedProgressAndEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 900_000, 1_800_000));
        coordinator.reset();
        org.junit.Assert.assertNull(coordinator.state().getEpisode());
        assertEquals(0, coordinator.currentPosition());
        coordinator.setEpisodes(Collections.singletonList(episode(1)));
        coordinator.setResumePosition("episode-1", 120_000);
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(120_000, engine.request.getStartPosition());
    }

    @Test public void playAfterLastEpisodeEndsResolvesReplayAtOpening() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.setOpening(30_000);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.ENDED, 900_000, 900_000));
        long oldRequest = resolver.lastRequestId;
        coordinator.play();
        assertTrue(resolver.lastRequestId > oldRequest);
        resolver.resolve(resolver.lastRequestId);
        assertEquals(30_000, engine.request.getStartPosition());
    }

    @Test public void manualPauseDuringReloadOverridesCapturedPlayingState() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.reload();
        coordinator.pause();
        resolver.resolve(resolver.lastRequestId);
        assertFalse(engine.request.isPlayWhenReady());
        coordinator.setPlaybackAllowed(false);
        coordinator.setPlaybackAllowed(true);
        assertEquals(0, engine.plays);
    }


    @Test public void recoveryFormatSurvivesSameRouteRetryAndClearsForNextEpisode() {
        ManualResolver resolver = new ManualResolver();
        FakeEngine engine = new FakeEngine();
        VodPlaybackCoordinator coordinator = coordinator(resolver, engine);
        coordinator.play(0, StartPolicy.FRESH);
        resolver.resolve(resolver.lastRequestId);
        coordinator.reload("video/mp2t");
        resolver.resolve(resolver.lastRequestId);
        assertEquals("video/mp2t", engine.request.getFormat());
        coordinator.play(0, StartPolicy.RESUME_SAVED);
        resolver.resolve(resolver.lastRequestId);
        assertEquals("video/mp2t", engine.request.getFormat());
        coordinator.next();
        resolver.resolve(resolver.lastRequestId);
        org.junit.Assert.assertNull(engine.request.getFormat());
    }

}
