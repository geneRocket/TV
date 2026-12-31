package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.player.MediaChapter;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.EnginePhase;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class VodMarkerScenarioTest {

    private static class Page extends VodPlaybackFlowTest.Fixture {
        final History history = new History();
        final List<Long> saved = new ArrayList<>();
        final List<Long> seeks = new ArrayList<>();
        final VodHistorySession progress;
        boolean reverse;
        long now;

        Page(MediaChapter... chapters) {
            history.setKey("site$$$one");
            VodHistoryController controller = new VodHistoryController(new VodHistoryController.Persistence() {
                @Override public boolean enabled() { return true; }
                @Override public void save(History snapshot, boolean async) { saved.add(snapshot.getPosition()); }
            }, () -> now);
            progress = new VodHistorySession(coordinator, flow, controller, () -> history, () -> Arrays.asList(chapters));
            start();
        }

        @Override public void seekPresentation(long position) { seeks.add(position); }
        @Override public boolean reversePlayback() { return reverse; }

        void tick(long position) {
            engine.emit(EnginePhase.READY, position);
            progress.tick(now += 4000);
        }

        void switchSource() {
            coordinator.setEpisodes(Collections.singletonList(new VodEpisode("alt", "other", "line", "one", "new")));
            flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
            resolve();
        }

        void addEpisode() {
            coordinator.setEpisodes(Arrays.asList(coordinator.state().getEpisode(),
                    new VodEpisode("two", "site", "flag", "two", "two")));
        }
    }

    @Test public void coldOpenThenRecapAndIntroUseOneSeek() {
        Page page = new Page(new MediaChapter("前情", 5000, 10000), new MediaChapter("OP", 10000, 18000));
        page.tick(4999);
        assertTrue(page.seeks.isEmpty());
        page.tick(5000);
        page.tick(18000);
        assertEquals(Collections.singletonList(18000L), page.seeks);
    }

    @Test public void manualMarkersOverrideLongerChapters() {
        Page page = new Page(new MediaChapter("OP", 0, 20000), new MediaChapter("ED", 80000, 100000));
        page.history.setOpening(8000);
        page.history.setEnding(5000);
        page.tick(1000);
        page.tick(85000);
        assertEquals(Collections.singletonList(8000L), page.seeks);
        assertTrue(page.order.isEmpty());
        page.tick(95000);
        assertEquals(Collections.singletonList("next"), page.order);
    }

    @Test public void shortExtraUsesChaptersWithoutOverwritingSeriesMarkers() {
        Page page = new Page(new MediaChapter("片頭", 0, 8000), new MediaChapter("片尾", 92000, 100000));
        page.history.setOpening(60000);
        page.history.setEnding(70000);
        page.tick(500);
        assertEquals(Collections.singletonList(8000L), page.seeks);
        page.tick(92000);
        assertTrue(page.flow.skippedEnding());
        assertEquals(60000, page.history.getOpening());
        assertEquals(70000, page.history.getEnding());
    }

    @Test public void creditsAndPreviewSaveCompletionBeforeNextEpisode() {
        Page page = new Page(new MediaChapter("ED", 85000, 95000), new MediaChapter("下集预告", 95000, 100000));
        page.addEpisode();
        page.tick(84999);
        assertTrue(page.order.isEmpty());
        page.tick(85000);
        assertEquals(Long.valueOf(100000), page.saved.get(page.saved.size() - 1));
        assertEquals(1, page.flow.state().getEpisodeIndex());
        assertFalse(page.flow.skippedEnding());
    }

    @Test public void lastEpisodeRepeatedTicksDoNotUndoCompletionOrNavigateTwice() {
        Page page = new Page();
        page.history.setEnding(5000);
        page.tick(95000);
        page.tick(96000);
        page.progress.save();
        assertEquals(Collections.singletonList("next"), page.order);
        assertEquals(Long.valueOf(100000), page.saved.get(page.saved.size() - 1));
    }

    @Test public void reverseOrderAdvancesToLowerIndex() {
        Page page = new Page();
        page.addEpisode();
        page.reverse = true;
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.history.setEnding(5000);
        page.tick(96000);
        assertEquals(0, page.flow.state().getEpisodeIndex());
        assertEquals(Collections.singletonList("next"), page.order);
    }

    @Test public void undoSurvivesSourceChangeButReplayRestoresSkipping() {
        Page page = new Page();
        page.history.setOpening(10000);
        page.tick(1000);
        page.flow.undoOpeningSkip(page.flow.requestGeneration());
        page.tick(2000);
        assertEquals(Arrays.asList(10000L, 0L), page.seeks);
        page.switchSource();
        assertTrue(page.coordinator.isOpeningSuppressed());
        page.coordinator.replay();
        page.resolve();
        page.tick(1000);
        assertEquals(Arrays.asList(10000L, 0L, 10000L), page.seeks);
    }

    @Test public void disabledOpeningDoesNotClampReloadPosition() {
        Page page = new Page();
        page.coordinator.setOpening(10000);
        page.flow.setSkipDisabled(true, true);
        page.tick(3000);
        page.coordinator.reload();
        page.resolve();
        assertEquals(3000, page.engine.request.getStartPosition());
    }

    @Test public void deliberateSeekIntoCreditsAllowsWatchingUntilReenabled() {
        Page page = new Page(new MediaChapter("Credits", 90000, 100000));
        page.flow.dispatch(PlaybackInput.seek(92000));
        page.tick(93000);
        assertTrue(page.order.isEmpty());
        assertTrue(page.flow.skipDisabled(false));
        page.flow.setSkipDisabled(false, false);
        page.tick(94000);
        assertEquals(Collections.singletonList("next"), page.order);
    }

    @Test public void seekJustBeforeCreditsStillAdvancesNaturally() {
        Page page = new Page();
        page.history.setEnding(10000);
        page.flow.dispatch(PlaybackInput.seek(89999));
        page.tick(90000);
        assertEquals(Collections.singletonList("next"), page.order);
    }

    @Test public void temporaryDisableExpiresOnEpisodeChange() {
        Page page = new Page();
        page.addEpisode();
        page.history.setEnding(5000);
        page.flow.setSkipDisabled(false, true);
        page.tick(96000);
        assertTrue(page.order.isEmpty());
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.tick(96000);
        assertEquals(Collections.singletonList("next"), page.order);
    }

    @Test public void bufferingDoesNotSkipUntilReady() {
        Page page = new Page();
        page.history.setOpening(12000);
        page.engine.emit(EnginePhase.BUFFERING, 2000);
        page.progress.tick(1000);
        assertTrue(page.seeks.isEmpty());
        page.tick(2500);
        assertEquals(Collections.singletonList(12000L), page.seeks);
    }

    @Test public void rewindingLastEpisodeRestoresActualHistoryPosition() {
        Page page = new Page();
        page.history.setEnding(5000);
        page.tick(96000);
        assertTrue(page.flow.skippedEnding());
        page.flow.dispatch(PlaybackInput.seek(60000));
        page.tick(61000);
        assertFalse(page.flow.skippedEnding());
        assertEquals(Long.valueOf(61000), page.saved.get(page.saved.size() - 1));
    }

    @Test public void latestSeekWinsBeforeNextProgressSample() {
        Page page = new Page();
        page.history.setEnding(5000);
        page.flow.dispatch(PlaybackInput.seek(97000));
        page.flow.dispatch(PlaybackInput.seek(80000));
        page.tick(81000);
        page.tick(95000);
        assertEquals(Collections.singletonList("next"), page.order);
    }
}
