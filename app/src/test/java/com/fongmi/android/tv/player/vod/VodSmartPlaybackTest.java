package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.utils.SearchSorter;
import org.junit.Test;

import java.util.Arrays;

import static com.fongmi.android.tv.player.vod.PlaybackWatchdog.Action.*;
import static org.junit.Assert.*;

public class VodSmartPlaybackTest {
    private final PlaybackWatchdog monitor = new PlaybackWatchdog();

    private VodPlaybackCheckpoint snapshot(long position, boolean play, float speed) {
        return new VodPlaybackCheckpoint(null, position, 900000, speed, play);
    }

    @Test public void frozenReadyPreparesBeforeRecoveringOnce() {
        for (int i = 0; i <= 16; i++) {
            assertEquals(i == 5 ? PREPARE : i == 10 ? RECOVER : NONE,
                    monitor.sample(i * 1000L, snapshot(35000, true, 1), false));
        }
    }

    @Test public void bufferingHasLongerGraceAndProgressCancelsStandby() {
        for (int i = 0; i <= 15; i++) {
            assertEquals(i == 8 ? PREPARE : i == 15 ? RECOVER : NONE,
                    monitor.sample(i * 1000L, snapshot(35000, true, 1), true));
        }
        assertEquals(RESUMED, monitor.sample(16000, snapshot(36000, true, 1), false));
    }

    @Test public void bufferingWaitsLongerWithoutAnAlternative() {
        for (int i = 0; i <= 60; i++) {
            assertEquals(i == 8 ? PREPARE : i == 60 ? RECOVER : NONE,
                    monitor.sample(i * 1000L, snapshot(35000, true, 1), true, true));
        }
    }

    @Test public void pauseCallbackGapSpeedAndSeekBreakTheStallWindow() {
        for (int i = 0; i <= 16; i++) {
            assertEquals(NONE, monitor.sample(i * 1000L, snapshot(i < 12 ? 30000 : 15000, i != 4, i < 8 ? 1 : 3), false));
        }
        assertEquals(NONE, monitor.sample(90000, snapshot(15000, true, 3), false));
    }

    @Test public void stableNeedsMovingPlayback() {
        for (int i = 0; i <= 20; i++) {
            assertEquals(i == 15 ? STABLE : NONE, monitor.sample(i * 1000L, snapshot(i * 1000L, true, 1), false));
        }
    }

    @Test public void resumeNeedsMovementAtTheRequestedPosition() {
        VodResumeGuard guard = new VodResumeGuard();
        guard.start(450000, 900000, true);
        assertEquals(-1, guard.adjust(901000));
        assertEquals(450000, guard.protect(0));
        assertFalse(guard.confirm(0));
        assertFalse(guard.confirm(1000));
        assertFalse(guard.confirm(0));
        assertFalse(guard.confirm(450500));
        assertTrue(guard.confirm(451000));
        assertEquals(451000, guard.protect(451000));
    }

    @Test public void plausibleDurationChangeIsAdjustedOnce() {
        VodResumeGuard guard = new VodResumeGuard();
        guard.start(450000, 900000, true);
        assertEquals(468000, guard.adjust(940000));
        assertEquals(-1, guard.adjust(940000));
        guard.start(450000, 900000, true);
        assertEquals(-1, guard.adjust(100000));
        assertEquals(450000, guard.protect(0));
    }

    @Test public void playbackOutweighsSearchLatencyAndDoesNotLeakAcrossSites() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        registry.recordSuccess("a", 10);
        registry.recordSuccess("b", 1000);
        registry.recordPlayback("a", "line", 100, 8000, 1080, 2, false);
        registry.recordPlayback("b", "line", 1000, 0, 720, 3, false);
        assertTrue(registry.playbackRank("b") < registry.playbackRank("a"));
        assertEquals(3, registry.preferredPlayer("b", 2));
        assertEquals(2, registry.preferredPlayer("a", 2));
        registry.recordPlayback("b", "line", 0, 0, 0, -1, true);
        assertEquals(2, registry.preferredPlayer("b", 2));
    }

    private Vod film(String site, String title, String year) {
        Vod vod = new Vod() {
            @Override public String getSiteKey() { return site; }
        };
        vod.setVodId("123");
        vod.setVodName(title);
        vod.setVodYear(year);
        return vod;
    }

    @Test public void provenPlaybackWinsWithinAGroupEvenIfSpellingRanksLower() {
        Vod first = film("group-new", "剧名 第二季", "2024");
        Vod smooth = film("group-smooth", "剧名 S02", "2024");
        SourceHealthRegistry.get().recordPlayback("group-smooth", "line", 700, 0, 1080, 2, false);
        assertSame(smooth, VodAggregationService.collapse(Arrays.asList(first, smooth)).get(0));
    }

    @Test public void combinedSearchPreservesRankAndSeparatesRemakesAndSeasons() {
        Vod best = film("best", "测试剧 第二季", "2024");
        Vod same = film("other", "测试剧 S02", "2024");
        Vod earlier = film("third", "测试剧第1季", "2024");
        Vod remake = film("fourth", "测试剧第2季", "2025");
        assertTrue(SearchSorter.matchesTitle(best.getVodName(), same.getVodName()));
        assertEquals(Arrays.asList(best, earlier, remake), VodAggregationService.collapse(Arrays.asList(best, same, earlier, remake)));
        assertEquals(2, VodAggregationService.collapse(Arrays.asList(film("a", "电影", ""), film("b", "电影", ""))).size());
    }

    @Test public void aMovingRouteBehindTheTargetCannotOverwriteHistory() {
        VodResumeGuard guard = new VodResumeGuard();
        guard.start(600000, 0, false);
        for (int second = 0; second < 120; second++) assertFalse(guard.confirm(second * 1000L));
        assertEquals(600000, guard.protect(120000));
        assertFalse(guard.confirm(599000));
        assertTrue(guard.confirm(600000));
        assertFalse(guard.pending());
    }
}
