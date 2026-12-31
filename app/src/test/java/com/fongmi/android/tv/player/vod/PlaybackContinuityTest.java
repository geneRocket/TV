package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import org.junit.Test;
import java.util.Collections;
import static org.junit.Assert.*;

public class PlaybackContinuityTest {
    @Test public void returningToOriginalSiteRejectsItsFirstResolution() {
        VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
        f.start();
        PlaybackResolver.Callback[] old = new PlaybackResolver.Callback[3];
        long[] ids = new long[3];
        String[] sites = {"a","b","c","a"};
        for (int i = 0; i < sites.length; i++) {
            String site = sites[i];
            f.coordinator.setEpisodes(Collections.singletonList(new VodEpisode(site, site, "line", "one", site)));
            f.flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
            if (i < 3) {
                old[i] = f.callback;
                ids[i] = f.requestId;
            }
        }
        f.flow.dispatch(PlaybackInput.seek(56000));
        for (int i = 2; i >= 0; i--) old[i].onResolved(new ResolveResult(ids[i], Result.empty()));
        assertEquals(VodPlaybackPhase.RESOLVING, f.flow.state().getPhase());
        f.resolve();
        assertEquals(56000, f.engine.request.getStartPosition());
        assertEquals("a", f.flow.state().getEpisode().getSiteKey());
    }

    @Test public void refreshDuringPlaybackDoesNotReplayOrLosePosition() {
        VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
        f.start();
        long id = f.requestId;
        f.coordinator.setEpisodes(Collections.emptyList());
        f.engine.emit(EnginePhase.READY, 48000);
        f.coordinator.setEpisodes(Collections.singletonList(new VodEpisode("one","site","flag","one","one")));
        assertEquals(id, f.requestId);
        assertEquals(48000, f.coordinator.currentPosition());
        assertEquals(0, f.coordinator.state().getEpisodeIndex());
    }

    @Test public void tenMinutesPausedDoNotTriggerRecovery() {
        PlaybackWatchdog watchdog = new PlaybackWatchdog();
        for (int second = 0; second <= 600; second++) {
            assertEquals(PlaybackWatchdog.Action.NONE, watchdog.sample(second * 1000L,
                    new VodPlaybackCheckpoint(null, 15000, 100000, 1, false), false));
        }
        assertEquals(PlaybackWatchdog.Action.NONE, watchdog.sample(601000,
                new VodPlaybackCheckpoint(null, 15000, 100000, 1, true), false));
    }

    @Test public void closingWhileResolvingOrBufferingRejectsLateEvents() {
        for (boolean buffering : new boolean[]{true,false}) {
            VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
            f.start();
            f.flow.reload();
            if (buffering) {
                f.resolve();
                f.engine.emit(EnginePhase.BUFFERING, 40000);
            }
            f.flow.close();
            f.resolve();
            f.engine.emit(EnginePhase.READY, 0);
            f.engine.emit(EnginePhase.ENDED, 100000);
            assertEquals(VodPlaybackPhase.RELEASED, f.flow.state().getPhase());
            assertTrue(f.order.isEmpty());
        }
    }

    @Test public void expiredAddressReloadUsesNewResolutionAndLastPosition() {
        VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
        f.start();
        long previous = f.requestId;
        f.engine.emit(EnginePhase.READY, 58000);
        f.engine.listener.onEngineEvent(com.fongmi.android.tv.player.engine.EngineEvent.error(
                f.engine.request.getSessionId(), new java.io.IOException("expired"), 58000, 100000));
        assertEquals(VodPlaybackPhase.ERROR, f.flow.state().getPhase());
        f.flow.reload();
        assertNotEquals(previous, f.requestId);
        f.resolvedUrl = "https://example.test/new.m3u8";
        f.resolve();
        assertEquals(f.resolvedUrl, f.engine.request.getUrl());
        assertEquals(58000, f.engine.request.getStartPosition());
    }

    @Test public void repeatedFastForwardAndRewindDuringResolutionUsesFinalTarget() {
        VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
        f.start();
        f.flow.reload();
        for (long position : new long[]{54000, 80000, 31000, 0, 62000, 3500}) {
            f.flow.dispatch(PlaybackInput.seek(position));
        }
        f.resolve();
        assertEquals(3500, f.engine.request.getStartPosition());
    }

    @Test public void noFirstFrameWithMovingClockTriggersOneRecovery() {
        PlaybackWatchdog watchdog = new PlaybackWatchdog();
        int recoveries = 0;
        for (int i = 0; i < 30; i++) {
            PlaybackWatchdog.Action action = watchdog.sample(i * 1000L,
                    new VodPlaybackCheckpoint(null, i * 1000L, 100000, 1f, true, 0), false);
            if (action == PlaybackWatchdog.Action.RECOVER) recoveries++;
        }
        assertEquals(1, recoveries);
    }

    @Test public void framesResumingBeforeTimeoutCancelStandby() {
        PlaybackWatchdog watchdog = new PlaybackWatchdog();
        boolean prepared = false, resumed = false;
        for (int i = 0; i < 30; i++) {
            long frames = i < 8 ? 24 : 24L * i;
            PlaybackWatchdog.Action action = watchdog.sample(i * 1000L,
                    new VodPlaybackCheckpoint(null, i * 1000L, 100000, 1f, true, frames), false);
            if (action == PlaybackWatchdog.Action.PREPARE) prepared = true;
            if (action == PlaybackWatchdog.Action.RESUMED) resumed = prepared;
            assertNotEquals(PlaybackWatchdog.Action.RECOVER, action);
        }
        assertTrue(resumed);
        assertFalse(watchdog.warming());
    }
}
