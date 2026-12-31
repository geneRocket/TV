package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.engine.NativeHandoffPlayer;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.repository.HistoryStorage;
import com.fongmi.android.tv.repository.MemoryPersistence;
import com.fongmi.android.tv.repository.PersistenceScope;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Queue;

import static org.junit.Assert.*;

public class ExoPlaybackHistoryTest {
    private static final String KEY = "site@@@series@@@1";
    private final MemoryPersistence db = new MemoryPersistence();
    private final Queue<Runnable> writes = new ArrayDeque<>();
    private long now = 10000;
    private boolean enabled = true;

    private HistoryRepository open() {
        HistoryStorage storage = new HistoryStorage(() -> db.history, key -> {}, () -> {},
                writes::add, writes::add, () -> now, value -> value);
        return new HistoryRepository(storage, () -> PersistenceScope.single(1));
    }

    private History stored() {
        while (!writes.isEmpty()) writes.remove().run();
        return open().find(KEY);
    }

    private final class Page extends VodPlaybackFlowTest.Fixture {
        ExoTestPlayer exo = new ExoTestPlayer();
        final HistoryRepository repo = open();
        final History history;
        final VodHistorySession progress;

        Page() {
            session.replace(new DefaultPlayerSession(exo.engine));
            History loaded = repo.find(KEY);
            history = loaded == null ? MemoryPersistence.entry(1, "series", 0) : loaded;
            VodHistoryController controller = new VodHistoryController(new VodHistoryController.Persistence() {
                @Override public boolean enabled() { return enabled; }
                @Override public void save(History snapshot, boolean async) {
                    if (async) repo.saveAsync(snapshot);
                    else repo.save(snapshot);
                }
            }, () -> now);
            progress = new VodHistorySession(coordinator, flow, controller, () -> history, () -> exo.engine.getChapters());
            flow.observe(state -> {
                VodEpisode item = state.getEpisode();
                if (item != null && state.getPhase() == VodPlaybackPhase.READY) {
                    progress.sync(state, Flag.create(item.getFlag()), Episode.create(item.getName(), item.getResolverUrl()));
                }
            });
            coordinator.setEpisodes(Arrays.asList(new VodEpisode("one", "site", "main", "第1集", "url1"),
                    new VodEpisode("two", "site", "main", "第2集", "url2")));
            int index = "url2".equals(history.getEpisodeUrl()) ? 1 : 0;
            coordinator.setResumePosition(index == 0 ? "one" : "two",
                    VodHistoryPolicy.resumePosition(history.getPosition(), history.getDuration(), history.getEnding()),
                    history.getDuration());
            flow.playEpisode(index, StartPolicy.RESUME_SAVED);
            resolve();
        }

        void tick(long position) {
            exo.position = position;
            progress.tick(now += 4000);
        }

        NativeHandoffPlayer nativePlayer;
        @Override public void selectPlayer(int type) {
            if (type == PlayerType.EXO) nextPlayer();
            else {
                nativePlayer = new NativeHandoffPlayer(type);
                session.replace(new DefaultPlayerSession(nativePlayer));
            }
        }

        @Override public void nextPlayer() {
            exo = new ExoTestPlayer();
            session.replace(new DefaultPlayerSession(exo.engine));
        }

        void switchRoute() {
            coordinator.setEpisodes(Collections.singletonList(new VodEpisode("alt", "site", "backup", "第1集", "alt1")));
            flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
            resolve();
        }

        void seek(long position) { flow.dispatch(PlaybackInput.seek(position)); }
    }

    private Page watched() {
        Page page = new Page();
        page.exo.ready(0);
        page.tick(42000);
        assertEquals(42000, stored().getPosition());
        return page;
    }

    @Test public void firstFrameResumePersistsMovingProgressAcrossReopen() {
        watched();
        Page page = new Page();
        assertEquals(42000, page.exo.start);
        page.exo.firstFrame(0);
        assertEquals(42000, page.exo.position);
        page.tick(42000);
        assertFalse(page.progress.canCommit());
        page.tick(43500);
        assertTrue(page.progress.canCommit());
        assertEquals(43500, stored().getPosition());
        assertEquals(43500, new Page().exo.start);
    }

    @Test public void stalledResumeCannotOverwriteKnownPosition() {
        watched();
        Page page = new Page();
        page.exo.ready(0);
        page.tick(1000);
        page.tick(2000);
        page.progress.save();
        assertFalse(page.progress.canCommit());
        assertEquals(42000, stored().getPosition());
    }

    @Test public void explicitSeekToZeroReplacesProtectedResumePoint() {
        watched();
        Page page = new Page();
        page.exo.ready(42000);
        page.seek(0);
        page.progress.save();
        assertEquals(0, stored().getPosition());
        assertEquals(0, new Page().exo.start);
    }

    @Test public void pausedExitFlushesLatestSeekBeforeThrottleExpires() {
        Page page = watched();
        page.seek(65000);
        page.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        assertEquals(VodPlaybackPhase.PAUSED, page.flow.state().getPhase());
        page.progress.save();
        assertEquals(65000, stored().getPosition());
    }

    @Test public void bufferingExitKeepsDurationAndLatestProgress() {
        Page page = watched();
        page.exo.position = 47000;
        page.exo.duration = -1;
        page.exo.buffering();
        page.progress.save();
        History row = stored();
        assertEquals(47000, row.getPosition());
        assertEquals(100000, row.getDuration());
    }

    @Test public void queuedWritesExposeLatestSnapshotWithoutSharingMutableHistory() {
        Page page = new Page();
        page.exo.ready(0);
        page.tick(7000);
        page.tick(15000);
        page.tick(23000);
        assertFalse(writes.isEmpty());
        page.history.setPosition(1);
        assertEquals(23000, page.repo.find(KEY).getPosition());
        assertNull(open().find(KEY));
        assertEquals(23000, stored().getPosition());
    }

    @Test public void pendingNextEpisodeCannotTakeOverBeforeReady() {
        Page page = watched();
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.progress.save();
        assertEquals("url1", stored().getEpisodeUrl());
        page.exo.ready(0);
        page.tick(12000);
        History row = stored();
        assertEquals("url2", row.getEpisodeUrl());
        assertEquals("第2集", row.getVodRemarks());
        assertEquals(12000, row.getPosition());
        assertEquals(12000, new Page().exo.start);
    }

    @Test public void skippedCreditsPersistCompletionAndRestartAtZero() {
        Page page = watched();
        page.history.setEnding(10000);
        page.tick(90500);
        page.progress.save();
        assertEquals(100000, stored().getPosition());
        assertEquals(0, new Page().exo.start);
    }

    @Test public void incognitoSessionCannotReplaceExistingRow() {
        watched();
        enabled = false;
        Page page = new Page();
        page.exo.ready(42000);
        page.seek(62000);
        page.tick(63000);
        page.progress.save();
        assertTrue(writes.isEmpty());
        assertEquals(42000, stored().getPosition());
    }

    @Test public void failedHandoffKeepsPreviousPlayableRouteAndPosition() {
        Page page = watched();
        page.switchRoute();
        assertEquals(42000, page.exo.start);
        page.exo.position = 0;
        page.exo.fail();
        page.progress.save();
        assertEquals(VodPlaybackPhase.ERROR, page.flow.state().getPhase());
        History row = stored();
        assertEquals("url1", row.getEpisodeUrl());
        assertEquals("main", row.getVodFlag());
        assertEquals(42000, row.getPosition());
    }

    @Test public void confirmedHandoffCommitsRouteAndProgressTogether() {
        Page page = watched();
        page.switchRoute();
        page.exo.ready(42000);
        page.tick(42000);
        assertEquals("url1", stored().getEpisodeUrl());
        page.tick(43500);
        History row = stored();
        assertEquals("alt1", row.getEpisodeUrl());
        assertEquals("backup", row.getVodFlag());
        assertEquals(43500, row.getPosition());
    }

    @Test public void manualSeekAfterHandoffCommitsThePlayingRoute() {
        Page page = watched();
        page.switchRoute();
        page.exo.ready(42000);
        page.seek(25000);
        page.progress.save();
        History row = stored();
        assertEquals("alt1", row.getEpisodeUrl());
        assertEquals(25000, row.getPosition());
    }

    @Test public void errorBeforeFirstFrameDoesNotCreateHistory() {
        Page page = new Page();
        page.exo.fail();
        page.progress.save();
        assertNull(stored());
    }

    @Test public void repeatedLifecycleSavesInSameTickKeepLastSeek() {
        Page page = watched();
        for (long target : new long[]{65000, 0, 9000}) {
            page.seek(target);
            page.progress.save();
            assertEquals(target, stored().getPosition());
        }
    }

    @Test public void suspensionRetainsCheckpointAfterNativePositionResets() {
        Page page = watched();
        page.exo.position = 48000;
        page.coordinator.suspend();
        page.exo.position = 0;
        page.progress.save();
        assertEquals(48000, stored().getPosition());
    }

    @Test public void engineReplacementIgnoresLateCallbacksEvenWithReusedSessionId() {
        Page page = watched();
        ExoTestPlayer old = page.exo;
        page.seek(52000);
        page.flow.nextPlayer();
        page.resolve();
        assertEquals(52000, page.exo.start);
        page.exo.ready(52000);
        page.tick(54000);
        old.ready(0);
        old.fail();
        page.progress.save();
        assertEquals(VodPlaybackPhase.READY, page.flow.state().getPhase());
        assertEquals(54000, stored().getPosition());
    }

    @Test public void failedEngineReplacementDoesNotCommitUnplayedSeek() {
        Page page = watched();
        page.flow.nextPlayer();
        page.resolve();
        page.seek(70000);
        page.exo.fail();
        page.progress.save();
        assertEquals(42000, stored().getPosition());
    }

    @Test public void adjustedResumeWaitsForMovementOnNewTimeline() {
        watched();
        Page page = new Page();
        page.exo.duration = 108000;
        page.exo.ready(42000);
        page.tick(42000);
        assertEquals(40000, page.exo.position);
        page.tick(40000);
        page.progress.save();
        assertEquals(100000, stored().getDuration());
        page.tick(41000);
        History resumed = stored();
        assertEquals(41000, resumed.getPosition());
        assertEquals(108000, resumed.getDuration());
    }

    @Test public void pausedAndPlayingRoundTripAcrossExoMpvIjkPreservesControls() {
        for (boolean paused : new boolean[]{false, true}) {
            Page page = watched();
            page.session.setSpeed(page.speed());
            if (paused) page.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
            for (int type : new int[]{PlayerType.MPV, PlayerType.IJK, PlayerType.EXO}) {
                page.flow.dispatch(PlaybackInput.player(type));
                page.resolve();
                if (type == PlayerType.EXO) page.exo.ready(page.exo.start);
                assertEquals(42000, page.session.snapshot().getPosition());
                assertEquals(page.speed(), page.session.snapshot().getSpeed(), 0);
                assertEquals(!paused, page.coordinator.wantsPlayback());
                assertEquals(paused ? VodPlaybackPhase.PAUSED : VodPlaybackPhase.READY, page.flow.state().getPhase());
            }
            page.progress.save();
            assertEquals(42000, stored().getPosition());
            page.flow.close();
        }
    }

    @Test public void subtitleReloadAndAudioTrackSelectionKeepProgress() {
        Page page = watched();
        page.flow.dispatch(PlaybackInput.subtitle(new Sub()));
        page.resolve();
        assertEquals(42000, page.exo.start);
        page.exo.ready(42000);
        page.flow.dispatch(PlaybackInput.player(PlayerType.IJK));
        page.resolve();
        Track track = new Track(androidx.media3.common.C.TRACK_TYPE_AUDIO, "国语");
        page.session.setTrack(track);
        assertSame(track, page.nativePlayer.selected);
        assertEquals(42000, page.session.snapshot().getPosition());
        assertEquals(VodPlaybackPhase.READY, page.flow.state().getPhase());
    }

    @Test public void togglingIncognitoMidPlaybackResumesWritingOnlyAfterOptIn() {
        Page page = watched();
        enabled = false;
        page.tick(54000);
        page.progress.save();
        assertEquals(42000, stored().getPosition());
        enabled = true;
        page.tick(63000);
        assertEquals(63000, stored().getPosition());
    }

    @Test public void editedMarkersApplyOnNextTick() {
        Page page = new Page();
        page.exo.ready(1000);
        page.history.setOpening(15000);
        page.tick(2000);
        assertEquals(15000, page.exo.position);
        page.history.setEnding(12000);
        page.tick(89000);
        assertEquals(100000, stored().getPosition());
    }

    @Test public void highSpeedSurvivesRebufferPauseAndRouteChange() {
        Page page = watched();
        page.session.setSpeed(3f);
        page.exo.buffering();
        page.exo.ready(46000);
        page.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        page.switchRoute();
        page.exo.ready(page.exo.start);
        assertEquals(46000, page.exo.start);
        assertEquals(3f, page.exo.speed, 0);
        assertEquals(VodPlaybackPhase.PAUSED, page.flow.state().getPhase());
    }

    @Test public void unknownDurationBecomesKnownWithoutRestarting() {
        Page page = new Page();
        page.exo.duration = -1;
        page.exo.ready(0);
        page.tick(16000);
        assertEquals(16000, stored().getPosition());
        page.exo.duration = 160000;
        page.tick(22000);
        History row = stored();
        assertEquals(22000, row.getPosition());
        assertEquals(160000, row.getDuration());
    }

    @Test public void leavingBeforeWriterDrainsPersistsLastCheckpoint() {
        Page page = watched();
        page.seek(74000);
        page.progress.save();
        assertFalse(writes.isEmpty());
        page.flow.close();
        page.exo.firstFrame(0);
        assertEquals(74000, stored().getPosition());
        assertEquals(74000, new Page().exo.start);
    }

    @Test public void diagnosticsConfirmHandoffOnlyAfterResumeAndMovingClock() {
        PlaybackMetrics.clear();
        try {
            Page page = new Page();
            page.exo.firstFrame(0);
            page.tick(1000);
            page.tick(2000);
            page.switchRoute();
            page.exo.ready(2000);
            page.tick(2000);
            assertTrue(PlaybackMetrics.report().contains("换源成功 —"));
            page.tick(3100);
            page.tick(4300);
            assertTrue(PlaybackMetrics.report(), PlaybackMetrics.report().contains("换源成功 1/1"));
            assertTrue(PlaybackMetrics.report().contains("点播起播成功 2/2"));
            page.flow.close();
        } finally { PlaybackMetrics.clear(); }
    }
}
