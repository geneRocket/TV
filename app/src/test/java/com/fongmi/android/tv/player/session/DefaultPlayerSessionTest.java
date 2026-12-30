package com.fongmi.android.tv.player.session;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.engine.EngineEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.EngineRequest;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.PlayerEngine;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class DefaultPlayerSessionTest {
    @Test public void replacementKeepsOutputAndRejectsLateOldFrames() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long old = session.prepare(item("old", 100));
        engine.listener.onEngineEvent(EngineEvent.state(old, EnginePhase.READY, 500, 3000));
        long current = session.replaceMedia(item("new", 600));
        assertEquals(1, engine.replacements);
        assertEquals(0, engine.stops);
        engine.listener.onEngineEvent(EngineEvent.state(old, EnginePhase.ENDED, 3000, 3000));
        assertEquals(PlaybackPhase.PREPARING, session.state().getPhase());
        engine.listener.onEngineEvent(EngineEvent.state(current, EnginePhase.READY, 600, 3000));
        assertEquals(PlaybackPhase.READY, session.state().getPhase());
        assertEquals(current, session.state().getSessionId());
    }


    @Test
    public void preparePublishesStateAndForwardsImmutableRequest() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        List<PlaybackPhase> phases = new ArrayList<>();
        session.observe(state -> phases.add(state.getPhase()));

        long id = session.prepare(item("episode-1", 120_000));

        assertEquals(1, id);
        assertEquals(id, engine.request.getSessionId());
        assertEquals(120_000, engine.request.getStartPosition());
        assertEquals(PlaybackPhase.PREPARING, session.state().getPhase());
        assertEquals(List.of(PlaybackPhase.IDLE, PlaybackPhase.PREPARING), phases);
    }

    @Test
    public void staleEngineEventsCannotMutateCurrentSession() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long old = session.prepare(item("episode-1", 0));
        long current = session.prepare(item("episode-2", 0));

        engine.emit(EngineEvent.state(old, EnginePhase.ENDED, 900_000, 900_000));
        assertEquals(current, session.state().getSessionId());
        assertEquals(PlaybackPhase.PREPARING, session.state().getPhase());

        engine.emit(EngineEvent.state(current, EnginePhase.READY, 0, 1_000_000));
        assertEquals(PlaybackPhase.READY, session.state().getPhase());
    }

    @Test
    public void seekUpdatesAuthoritativePositionWithoutWaitingForEngineCallback() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 0));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 120_000, 900_000));

        session.seekTo(480_000);

        assertEquals(480_000, engine.seekPosition);
        assertEquals(480_000, session.state().getPosition());
        assertEquals(PlaybackPhase.READY, session.state().getPhase());
    }

    @Test
    public void releaseIsTerminal() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        session.prepare(item("episode-1", 0));
        session.release();

        assertEquals(PlaybackPhase.RELEASED, session.state().getPhase());
        assertEquals(1, engine.releaseCount);
    }

    @Test public void releaseCapturesProgressBeforeEngineClearsIt() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 0));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 0, -1));
        engine.snapshot = new EngineSnapshot(id, EnginePhase.READY, 480_000,
                900_000, 480_000, true, 1, 0, 0);

        session.release();
        session.release();

        assertEquals(480_000, session.state().getPosition());
        assertEquals(900_000, session.state().getDuration());
        assertEquals(1, engine.releaseCount);
    }

    @Test public void releaseDoesNotUseAnotherRequestOrStoppedEngineProgress() {
        for (boolean stopped : new boolean[]{false, true}) {
            FakeEngine engine = new FakeEngine();
            DefaultPlayerSession session = new DefaultPlayerSession(engine);
            long id = session.prepare(item("episode-1", 120_000));
            engine.emit(EngineEvent.state(id, EnginePhase.READY, 120_000, 900_000));
            if (stopped) session.stop();
            engine.snapshot = new EngineSnapshot(stopped ? id : id + 1,
                    EnginePhase.READY, 0, 0, 0, false, 1, 0, 0);

            session.release();

            assertEquals(120_000, session.state().getPosition());
            assertEquals(900_000, session.state().getDuration());
        }
    }

    @Test public void releaseWithUnavailableSnapshotRetainsLastKnownProgress() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 120_000));
        engine.snapshotError = new IllegalStateException("engine unavailable");

        session.release();

        assertEquals(PlaybackPhase.RELEASED, session.state().getPhase());
        assertEquals(id, session.state().getSessionId());
        assertEquals(120_000, session.state().getPosition());
        assertEquals(1, engine.releaseCount);
    }

    @Test public void releasedSnapshotsRemainReadableWithoutCallingTheDestroyedEngine() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 0));
        engine.snapshot = new EngineSnapshot(id, EnginePhase.READY, 480_000, 900_000, 500_000, true, 2, 1920, 1080);
        session.release();
        engine.snapshotError = new IllegalStateException("native player destroyed");

        EngineSnapshot snapshot = session.snapshot();
        assertEquals(480_000, snapshot.getPosition());
        assertEquals(900_000, snapshot.getDuration());
        assertEquals(2, snapshot.getSpeed(), 0);
        assertEquals(EnginePhase.RELEASED, snapshot.getPhase());
        org.junit.Assert.assertFalse(snapshot.isPlaying());
    }

    @Test public void explicitSeekBackToZeroIsNotReplacedWithOlderPositiveProgress() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 480_000));
        engine.snapshot = new EngineSnapshot(id, EnginePhase.PAUSED, 0, 900_000, 0, false, 1, 0, 0);
        session.release();
        assertEquals(0, session.state().getPosition());
        assertEquals(0, session.snapshot().getPosition());
    }

    @Test public void releaseFailureStillKeepsTheCapturedProgressAndRejectsLateEvents() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 0));
        engine.snapshot = new EngineSnapshot(id, EnginePhase.READY, 480_000, 900_000, 480_000, true, 2, 0, 0);
        engine.releaseError = new IllegalStateException("release failed");
        session.release();
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 0, 900_000));
        assertEquals(PlaybackPhase.RELEASED, session.state().getPhase());
        assertEquals(480_000, session.state().getPosition());
    }

    @Test
    public void prepareFailurePublishesErrorInsteadOfLeavingPreparing() {
        FakeEngine engine = new FakeEngine();
        engine.prepareError = new IllegalStateException("prepare failed");
        DefaultPlayerSession session = new DefaultPlayerSession(engine);

        try {
            session.prepare(item("episode-1", 0));
            fail("Expected prepare failure");
        } catch (IllegalStateException expected) {
            assertEquals("prepare failed", expected.getMessage());
        }

        assertEquals(PlaybackPhase.ERROR, session.state().getPhase());
        assertEquals("prepare failed", session.state().getError().getMessage());
    }

    @Test
    public void engineStopEventIsNotPublishedTwice() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        List<PlaybackPhase> phases = new ArrayList<>();
        session.observe(state -> phases.add(state.getPhase()));
        long id = session.prepare(item("episode-1", 0));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 10, 100));
        engine.emitStop = true;

        session.stop();

        assertEquals(1, phases.stream().filter(phase -> phase == PlaybackPhase.STOPPED).count());
    }

    @Test
    public void stopFailureStillPublishesStopped() {
        FakeEngine engine = new FakeEngine();
        engine.stopError = new IllegalStateException("already idle");
        DefaultPlayerSession session = new DefaultPlayerSession(engine);

        session.stop();

        assertEquals(PlaybackPhase.STOPPED, session.state().getPhase());
    }

    @Test
    public void releaseFailureStillPublishesTerminalState() {
        FakeEngine engine = new FakeEngine();
        engine.releaseError = new IllegalStateException("release failed");
        DefaultPlayerSession session = new DefaultPlayerSession(engine);

        session.release();

        assertEquals(PlaybackPhase.RELEASED, session.state().getPhase());
    }

    @Test
    public void playbackItemDropsNullSubtitlesAtBoundary() {
        PlaybackItem item = new PlaybackItem("episode-1", "https://example.com/video.m3u8", Collections.emptyMap(),
                "m3u8", null, Arrays.asList(null, null), 0, false);

        assertEquals(Collections.emptyList(), item.getSubtitles());
    }

    @Test
    public void stoppedSessionIgnoresLateEngineEvents() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long id = session.prepare(item("episode-1", 0));
        session.stop();
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 10, 100));
        engine.emit(EngineEvent.state(id, EnginePhase.ENDED, 100, 100));
        assertEquals(PlaybackPhase.STOPPED, session.state().getPhase());
    }

    @Test
    public void observerReleasePreventsPreparingReleasedEngine() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        session.observe(state -> {
            if (state.getPhase() == PlaybackPhase.PREPARING) session.release();
        });
        List<PlaybackPhase> phases = new ArrayList<>();
        session.observe(state -> phases.add(state.getPhase()));
        session.prepare(item("episode-1", 0));
        assertEquals(null, engine.request);
        assertEquals(List.of(PlaybackPhase.IDLE, PlaybackPhase.RELEASED), phases);
    }

    @Test
    public void observerSwitchDoesNotPrepareOldItemAfterNewItem() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        session.observe(state -> {
            if (state.getItem() != null && state.getItem().getIdentity().equals("episode-1")) {
                session.prepare(item("episode-2", 0));
            }
        });
        session.prepare(item("episode-1", 0));
        assertEquals(session.state().getSessionId(), engine.request.getSessionId());
        assertEquals("episode-2", session.state().getItem().getIdentity());
    }

    @Test
    public void preparePreservesTheDefaultLiveStartPosition() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        long liveDefault = androidx.media3.common.C.TIME_UNSET;
        PlaybackItem existing = item("live", liveDefault);
        session.prepare(existing);

        assertEquals(liveDefault, engine.request.getStartPosition());
    }

    @Test public void terminalEventWinsUntilANewPrepare() {
        for (EnginePhase terminal : Arrays.asList(EnginePhase.ERROR, EnginePhase.ENDED, EnginePhase.STOPPED)) {
            FakeEngine engine = new FakeEngine();
            DefaultPlayerSession session = new DefaultPlayerSession(engine);
            long id = session.prepare(item("first", 0));
            Throwable error = new IllegalStateException("fatal");
            engine.emit(terminal == EnginePhase.ERROR ? EngineEvent.error(id, error, 70, 100)
                    : EngineEvent.state(id, terminal, 70, 100));
            PlaybackState last = session.state();
            engine.emit(EngineEvent.state(id, EnginePhase.BUFFERING, 0, -1));
            engine.emit(EngineEvent.state(id, EnginePhase.READY, 0, -1));
            engine.emit(EngineEvent.error(id, new IllegalStateException("late"), 0, -1));
            session.seekTo(20);
            assertEquals(last, session.state());
            assertEquals(0, engine.seekPosition);
            long next = session.prepare(item("second", 0));
            engine.emit(EngineEvent.state(next, EnginePhase.READY, 10, 100));
            assertEquals(PlaybackPhase.READY, session.state().getPhase());
            assertEquals("second", session.state().getItem().getIdentity());
        }
    }

    @Test public void terminalCallbackCanStartAnotherSessionImmediately() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        session.observe(state -> {
            if (state.getPhase() == PlaybackPhase.ENDED) session.prepare(item("second", 0));
        });
        long first = session.prepare(item("first", 0));
        engine.emit(EngineEvent.state(first, EnginePhase.ENDED, 100, 100));
        engine.emit(EngineEvent.state(first, EnginePhase.READY, 0, 100));
        engine.emit(EngineEvent.state(engine.request.getSessionId(), EnginePhase.READY, 5, 90));
        assertEquals("second", session.state().getItem().getIdentity());
        assertEquals(5, session.state().getPosition());
    }

    @Test public void identicalReadyIsDeliveredOnceButNewPositionStillPublishes() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        List<Long> ready = new ArrayList<>();
        session.observe(state -> {
            if (state.getPhase() == PlaybackPhase.READY) ready.add(state.getPosition());
        });
        long id = session.prepare(item("first", 0));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 5, 100));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 5, 100));
        engine.emit(EngineEvent.state(id, EnginePhase.READY, 9, 100));
        assertEquals(Arrays.asList(5L, 9L), ready);
    }

    private PlaybackItem item(String identity, long position) {
        return new PlaybackItem(identity, "https://example.com/video.m3u8", Collections.emptyMap(), "m3u8", null, Collections.emptyList(), position, false);
    }

    private static final class FakeEngine implements PlayerEngine {

        private EngineRequest request;
        private Listener listener;
        private int releaseCount;
        private long seekPosition;
        private RuntimeException prepareError;
        private RuntimeException releaseError;
        private RuntimeException stopError;
        private boolean emitStop;
        private EngineSnapshot snapshot = EngineSnapshot.EMPTY;
        private RuntimeException snapshotError;

        @Override
        public void prepare(EngineRequest request, Listener listener) {
            this.request = request;
            this.listener = listener;
            if (prepareError != null) throw prepareError;
        }

        void emit(EngineEvent event) {
            listener.onEngineEvent(event);
        }

        @Override public void play() {}
        @Override public void pause() {}
        @Override public void seekTo(long position) { seekPosition = position; }
        private int replacements, stops;
        @Override public void replaceMedia(EngineRequest request, Listener listener) {
            replacements++;
            prepare(request, listener);
        }
        @Override public void stop() {
            stops++;
            if (stopError != null) throw stopError;
            if (emitStop) listener.onEngineEvent(EngineEvent.state(request.getSessionId(), EnginePhase.STOPPED, 0, -1));
        }
        @Override public void setSpeed(float speed) {}
        @Override public void setTrack(Track track) {}
        @Override public EngineSnapshot snapshot() { if (snapshotError != null) throw snapshotError; return snapshot; }
        @Override public void release() { releaseCount++; snapshot = EngineSnapshot.EMPTY; if (releaseError != null) throw releaseError; }
    }

    @Test public void pausedPrepareDoesNotRequestAutoplayFromTheEngine() {
        FakeEngine engine = new FakeEngine();
        DefaultPlayerSession session = new DefaultPlayerSession(engine);
        session.prepare(item("episode-1", 120_000).withPlayWhenReady(false));
        org.junit.Assert.assertFalse(engine.request.isPlayWhenReady());
        assertEquals(120_000, engine.request.getStartPosition());
    }

}
