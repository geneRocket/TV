package com.fongmi.android.tv.player;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SourceHealthRegistryTest {

    @Before
    public void setUp() {
        SourceHealthRegistry.get().clear();
    }

    @Test
    public void ranksFastHealthySourcesAheadOfUntestedAndBrokenOnes() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordFailure("broken");
        registry.recordSuccess("slow", 450);
        registry.recordSuccess("fast", 45);

        assertTrue(registry.scoreRank("fast") < registry.scoreRank("slow"));
        assertTrue(registry.scoreRank("slow") < registry.scoreRank("untested"));
        assertTrue(registry.scoreRank("untested") < registry.scoreRank("broken"));
    }

    @Test
    public void bestIndexSelectsFastestHealthyLine() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        List<String> lines = Arrays.asList("http://line1", "http://line2", "http://line3");
        registry.recordFailure("http://line1");
        registry.recordSuccess("http://line2", 300);
        registry.recordSuccess("http://line3", 60);

        assertEquals(2, registry.bestIndex(lines, 0));
    }

    @Test
    public void recordingSuccessClearsPreviousFailures() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordFailure("siteA");
        registry.recordFailure("siteA");
        assertEquals(2, registry.failures("siteA"));

        registry.recordSuccess("siteA", 80);
        assertEquals(0, registry.failures("siteA"));
        assertEquals(80, registry.latencyMs("siteA"));
    }

    @Test
    public void clearFailuresPreservesMeasuredLatency() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordSuccess("http://lineA", 120);
        registry.recordFailure("http://lineA");
        assertEquals(1, registry.failures("http://lineA"));

        registry.clearFailures("http://lineA");
        assertEquals(0, registry.failures("http://lineA"));
        assertEquals(120, registry.latencyMs("http://lineA"));
    }

    @Test
    public void circuitOpensAfterRepeatedFailuresAndSkipsBrokenLine() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        List<String> lines = Arrays.asList("http://broken", "http://untested", "http://fast");
        registry.recordFailure("http://broken");
        registry.recordFailure("http://broken");
        assertTrue(!registry.isCircuitOpen("http://broken"));

        registry.recordFailure("http://broken");
        assertTrue(registry.isCircuitOpen("http://broken"));
        assertTrue(registry.scoreRank("http://broken") > registry.scoreRank("http://untested"));

        registry.recordSuccess("http://fast", 50);
        assertEquals(2, registry.bestIndex(lines, 0));

        registry.clearFailures("http://broken");
        assertTrue(!registry.isCircuitOpen("http://broken"));
    }

    @Test
    public void latencyBucketingPreventsMinorJitterReordering() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordSuccess("siteA", 80);
        registry.recordSuccess("siteB", 190);
        registry.recordSuccess("siteC", 320);

        assertEquals(registry.scoreRank("siteA"), registry.scoreRank("siteB"));
        assertTrue(registry.scoreRank("siteB") < registry.scoreRank("siteC"));
    }

    @Test
    public void flagHealthTracksIndependentlyAndFallsBackToSiteScore() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordSuccess("siteA", 80);
        assertEquals(registry.scoreRank("siteA"), registry.flagScoreRank("siteA", "untestedFlag"));

        registry.recordFlagFailure("siteA", "badFlag");
        assertTrue(registry.flagScoreRank("siteA", "badFlag") > registry.flagScoreRank("siteA", "goodFlag"));
        assertEquals(0, registry.failures("siteA"));
    }

    @Test
    public void sortFlagsPlacesHealthyLinesFirstAndPreservesTieOrder() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        com.fongmi.android.tv.bean.Flag bad = com.fongmi.android.tv.bean.Flag.create("bad");
        com.fongmi.android.tv.bean.Flag untested = com.fongmi.android.tv.bean.Flag.create("untested");
        com.fongmi.android.tv.bean.Flag fast = com.fongmi.android.tv.bean.Flag.create("fast");
        registry.recordFlagFailure("siteA", "bad");
        registry.recordFlagSuccess("siteA", "fast", 50);

        List<com.fongmi.android.tv.bean.Flag> sorted = registry.sortFlags("siteA", Arrays.asList(bad, untested, fast));
        assertEquals("fast", sorted.get(0).getFlag());
        assertEquals("untested", sorted.get(1).getFlag());
        assertEquals("bad", sorted.get(2).getFlag());
    }

    @Test
    public void recordSuccessUsesEmaSmoothing() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordSuccess("siteEma", 100);
        assertEquals(100L, registry.latencyMs("siteEma"));

        registry.recordSuccess("siteEma", 1100);
        // 0.7 * 100 + 0.3 * 1100 = 400
        assertEquals(400L, registry.latencyMs("siteEma"));
    }

    @Test
    public void bufferPenaltyIncreasesLatencyWithoutOpeningCircuit() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordFlagSuccess("siteBuf", "line1", 100, "https://cdn-buf.example/a.m3u8");
        long before = registry.flagScoreRank("siteBuf", "line1");

        registry.recordFlagBufferPenalty("siteBuf", "line1", "https://cdn-buf.example/a.m3u8");
        assertTrue(registry.flagScoreRank("siteBuf", "line1") > before);
        assertEquals(0, registry.failures(SourceHealthRegistry.flagKey("siteBuf", "line1")));
        assertTrue(!registry.isFlagCircuitOpen("siteBuf", "line1"));
    }

    @Test
    public void hostHealthPropagatesToFlagCircuitAndSiteFeedbackClearsFailures() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        assertEquals("host:cdn.example.com", SourceHealthRegistry.hostKey("https://CDN.Example.com:8443/live/test.m3u8"));
        assertEquals("", SourceHealthRegistry.hostKey("not a valid url"));

        registry.recordFailure("siteHost");
        registry.recordFlagSuccess("siteHost", "f1", 100, "https://cdn.example.com/a.m3u8");
        assertEquals(0, registry.failures("siteHost"));

        registry.recordFlagFailure("otherSite", "f2", "https://cdn.example.com/b.m3u8");
        registry.recordFlagFailure("otherSite", "f2", "https://cdn.example.com/b.m3u8");
        registry.recordFlagFailure("otherSite", "f2", "https://cdn.example.com/b.m3u8");
        assertTrue(registry.isFlagCircuitOpen("siteHost", "f1"));
    }

    @Test
    public void hostKeyIgnoresLoopbackAndBestIndexConsidersHostHealth() {
        assertEquals("", SourceHealthRegistry.hostKey("http://127.0.0.1:9978/proxy?url=a"));
        assertEquals("", SourceHealthRegistry.hostKey("http://localhost:8080/live.m3u8"));
        assertEquals("", SourceHealthRegistry.hostKey("http://[::1]:8080/live.m3u8"));
        assertEquals("", SourceHealthRegistry.hostKey("http://0.0.0.0:8080/live.m3u8"));

        SourceHealthRegistry registry = SourceHealthRegistry.get();
        String badHostUrl = "https://bad-cdn.example/ch1.m3u8";
        String goodHostUrl = "https://good-cdn.example/ch1.m3u8";
        registry.recordSuccess(badHostUrl, 50);
        registry.recordFailure(SourceHealthRegistry.hostKey("https://bad-cdn.example/other.m3u8"));
        registry.recordFailure(SourceHealthRegistry.hostKey("https://bad-cdn.example/other.m3u8"));
        registry.recordFailure(SourceHealthRegistry.hostKey("https://bad-cdn.example/other.m3u8"));

        assertEquals(1, registry.bestIndex(Arrays.asList(badHostUrl, goodHostUrl), 0));
    }

    @Test
    public void bestIndexSkipsNullAndEmptyCandidates() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        String slowUrl = "https://slow-cdn.example/ch1.m3u8";
        registry.recordSuccess(slowUrl, 6000);

        assertEquals(0, registry.bestIndex(Arrays.asList(slowUrl, "", null), 0));
        assertEquals(2, registry.bestIndex(Arrays.asList("", null, slowUrl), 0));
    }

    @Test
    public void defaultTcpProbePortAllowsOnlyTcpStreamingSchemes() {
        assertEquals(554, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtsp://example.com/live")));
        assertEquals(8554, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtsp://example.com:8554/live")));
        assertEquals(322, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtsps://example.com/live")));
        assertEquals(1935, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtmp://example.com/live")));
        assertEquals(443, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtmps://example.com/live")));
        assertEquals(-1, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("udp://239.0.0.1:1234")));
        assertEquals(-1, SourceHealthRegistry.defaultTcpProbePort(java.net.URI.create("rtp://239.0.0.1:1234")));
    }

    @Test
    public void countsAndEvictsBeyondMaxEntries() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.clear();
        registry.recordFailure("open1");
        registry.recordFailure("open1");
        registry.recordFailure("open1");
        registry.recordSuccess("ok1", 120);
        assertEquals(2, registry.trackedCount());
        assertEquals(1, registry.circuitOpenCount());

        for (int i = 0; i < SourceHealthRegistry.MAX_ENTRIES + 40; i++) {
            registry.recordSuccess("cap-" + i, 100);
        }
        assertTrue(registry.trackedCount() <= SourceHealthRegistry.MAX_ENTRIES);
        registry.clear();
        assertEquals(0, registry.trackedCount());
    }

    @Test
    public void exportsAndImportsSnapshotSafely() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.clear();
        long now = System.currentTimeMillis();
        registry.recordFlagSuccess("snapSite", "f1", 250, "https://snap-cdn.example/a.m3u8");
        registry.recordFailure("snapBad");
        registry.recordFailure("snapBad");
        registry.recordFailure("snapBad");

        String json = registry.exportSnapshotJson(now);
        registry.clear();
        assertEquals(0, registry.trackedCount());

        registry.importSnapshotJson(json, now);
        assertEquals(250L, registry.latencyMs(SourceHealthRegistry.flagKey("snapSite", "f1")));
        assertTrue(registry.isCircuitOpen("snapBad"));

        // Corrupt JSON must not crash or disturb existing entries.
        registry.importSnapshotJson("{not-valid", now);
        assertTrue(registry.isCircuitOpen("snapBad"));

        // Expired entries are skipped on import.
        registry.clear();
        registry.importSnapshotJson(json, now + 2 * 60 * 60_000L);
        assertEquals(0, registry.trackedCount());
    }
}
