package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class VodHealthTrackerTest {

    @Test
    public void bufferingPenaltyDebouncesAndRespectsSeekGracePeriod() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        String site = "vod-health-site";
        String flag = "line-buf";
        String url = "https://buf-tracker.example/v.m3u8";
        VodHealthTracker tracker = new VodHealthTracker(registry);

        tracker.onPreparing(1_000L);
        assertFalse(tracker.onBuffering(site, flag, url, 2_000L));
        tracker.onReady(site, flag, url, 1_200L);
        long before = registry.flagScoreRank(site, flag);

        tracker.onSeek(2_000L);
        assertFalse(tracker.onBuffering(site, flag, url, 3_000L));
        assertFalse(tracker.onBuffering(site, flag, url, 4_000L));
        assertFalse(tracker.onBuffering(site, flag, url, 4_500L));

        tracker.onReady(site, flag, url, 5_000L);
        assertFalse(tracker.onBuffering(site, flag, url, 6_000L));
        tracker.onReady(site, flag, url, 6_100L);
        assertFalse(tracker.onBuffering(site, flag, url, 6_500L));
        tracker.onReady(site, flag, url, 6_600L);
        assertTrue(tracker.onBuffering(site, flag, url, 7_000L));
        assertTrue(registry.flagScoreRank(site, flag) > before);
    }

    @Test
    public void duplicateCallbacksDoNotCountAsIndependentStalls() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(registry);
        tracker.onPreparing(100L);
        tracker.onReady("site", "line", null, 200L);
        for (int i = 0; i < 10; i++) {
            assertFalse(tracker.onBuffering("site", "line", null, 4_000L + i * 1_000L));
        }
        assertEquals(100L, registry.latencyMs(SourceHealthRegistry.flagKey("site", "line")));
    }

    @Test
    public void slidingWindowDropsOnlyOldStallsAndChargesOncePerThree() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(registry);
        tracker.onPreparing(100L);
        tracker.onReady("site", "line", null, 200L);
        for (long time : new long[]{4_000L, 55_000L, 65_000L}) {
            assertFalse(tracker.onBuffering("site", "line", null, time));
            tracker.onReady("site", "line", null, time + 100L);
        }
        assertTrue(tracker.onBuffering("site", "line", null, 70_000L));
        tracker.onReady("site", "line", null, 70_100L);
        assertFalse(tracker.onBuffering("site", "line", null, 71_000L));
        assertEquals(1_600L, registry.latencyMs(SourceHealthRegistry.flagKey("site", "line")));
        assertFalse(registry.isFlagCircuitOpen("site", "line"));
    }

    @Test
    public void seekAndNewPreparationDiscardEarlierStalls() {
        VodHealthTracker tracker = new VodHealthTracker(new SourceHealthRegistry());
        tracker.onPreparing(100L);
        tracker.onReady("site", "line", null, 200L);
        for (long time : new long[]{4_000L, 5_000L, 10_000L, 11_000L, 13_000L}) {
            if (time == 10_000L) tracker.onSeek(6_000L);
            if (time == 13_000L) {
                tracker.onPreparing(12_000L);
                tracker.onReady("site", "other", null, 12_100L);
            }
            String flag = time == 13_000L ? "other" : "line";
            assertFalse(tracker.onBuffering("site", flag, null, time));
            tracker.onReady("site", flag, null, time + 100L);
        }
    }

    @Test
    public void failureResetsStateAndRecordsSiteFailureWhenNoHealthyFlag() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        String site = "vod-health-fail-site";
        VodHealthTracker tracker = new VodHealthTracker(registry);
        int initialFailures = registry.failures(site);

        tracker.onPreparing(100L);
        tracker.onReady(site, "only", "https://fail-tracker.example/v.m3u8", 200L);
        tracker.onFailure(site, "only", "https://fail-tracker.example/v.m3u8", Collections.<Flag>emptyList());

        assertEquals(initialFailures + 1, registry.failures(site));
        assertFalse(tracker.onBuffering(site, "only", "https://fail-tracker.example/v.m3u8", 10_000L));
    }

    @Test
    public void stallPenaltyBelongsToOneSiteAndLineEvenWithoutPreparing() {
        VodHealthTracker tracker = new VodHealthTracker(new SourceHealthRegistry());
        String[] sites = {"a", "a", "b", "b", "b", "b", "b"};
        String[] flags = {"one", "one", "one", "one", "two", "two", "two"};
        for (int i = 0; i < sites.length; i++) {
            tracker.onReady(sites[i], flags[i], null, i * 1000L);
            boolean charged = tracker.onBuffering(sites[i], flags[i], null, i * 1000L + 500);
            if (i == 6) assertTrue(charged);
            else assertFalse(charged);
        }
    }

    @Test
    public void lateBufferingFromPreviousLineDoesNotConsumeCurrentReady() {
        VodHealthTracker tracker = new VodHealthTracker(new SourceHealthRegistry());
        for (int i = 0; i < 3; i++) {
            tracker.onReady("site", "current", null, i * 1000L);
            assertFalse(tracker.onBuffering("site", "old", null, i * 1000L + 100));
            boolean charged = tracker.onBuffering("site", "current", null, i * 1000L + 500);
            if (i == 2) assertTrue(charged);
            else assertFalse(charged);
        }
    }

    @Test
    public void parseAndFlagErrorsDoNotPenalizeLineHostOrSite() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(registry);
        String url = "https://shared-cdn.example/video.m3u8";
        tracker.onReady("site", "line", url, 100L);
        for (int i = 0; i < 3; i++) {
            tracker.onFailure(com.fongmi.android.tv.event.ErrorEvent.parse(), "site", "line", url, Collections.emptyList());
            tracker.onFailure(com.fongmi.android.tv.event.ErrorEvent.flag(), "site", "line", url, Collections.emptyList());
        }
        assertEquals(0, registry.failures("site"));
        assertFalse(registry.isFlagCircuitOpen("site", "line"));
        assertFalse(registry.isCircuitOpen(SourceHealthRegistry.hostKey(url)));
    }

    @Test
    public void badHttpStatusPenalizesLineWithoutOpeningSharedHostCircuit() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(registry);
        String url = "https://shared-cdn.example/missing.m3u8";
        tracker.onReady("other", "good", url, 100L);
        com.fongmi.android.tv.event.ErrorEvent http404 = com.fongmi.android.tv.event.ErrorEvent.url(0,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS);
        for (int i = 0; i < 3; i++) {
            tracker.onFailure(http404, "site", "bad", url, Collections.emptyList());
        }
        assertTrue(registry.isFlagCircuitOpen("site", "bad"));
        assertFalse(registry.isCircuitOpen(SourceHealthRegistry.hostKey(url)));
        assertFalse(registry.isFlagCircuitOpen("other", "good"));
    }

    @Test
    public void emptyUrlFailureDoesNotPenalizeLineOrPreviouslyKnownHost() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(registry);
        String url = "https://known-cdn.example/v.m3u8";
        tracker.onReady("site", "line", url, 100L);
        tracker.onFailure(com.fongmi.android.tv.event.ErrorEvent.timeout(), "site", "line", "", Collections.emptyList());
        assertEquals(0, registry.failures(SourceHealthRegistry.flagKey("site", "line")));
        assertEquals(0, registry.failures(SourceHealthRegistry.hostKey(url)));
    }

    @Test
    public void decoderFailureDoesNotBlameLineSiteOrHost() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        VodHealthTracker tracker = new VodHealthTracker(health);
        String url = "https://shared.example/movie";
        tracker.onFailure(com.fongmi.android.tv.event.ErrorEvent.url(0,
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED),
                "site", "line", url, Collections.emptyList());
        assertEquals(0, health.failures(SourceHealthRegistry.flagKey("site", "line")));
        assertEquals(0, health.failures("site"));
        assertEquals(0, health.failures(SourceHealthRegistry.hostKey(url)));
    }
}
