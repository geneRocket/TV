package com.fongmi.android.tv.player;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SourceHealthRegistryTest {

    @Test
    public void probesFollowNetworkPolicyAndBoundTheWholeCall() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        okhttp3.OkHttpClient first = new okhttp3.OkHttpClient();
        okhttp3.OkHttpClient probe = health.probeClient(first, 750);
        assertTrue(probe == health.probeClient(first, 750));
        assertEquals(750, probe.callTimeoutMillis());
        assertEquals(750, probe.connectTimeoutMillis());
        assertEquals(750, probe.readTimeoutMillis());
        okhttp3.Dns replacement = host -> java.util.Collections.singletonList(java.net.InetAddress.getLoopbackAddress());
        okhttp3.OkHttpClient second = first.newBuilder().dns(replacement).build();
        okhttp3.OkHttpClient changed = health.probeClient(second, 750);
        assertTrue(changed != probe);
        assertTrue(changed.dns() == replacement);
        assertEquals(1200, health.probeClient(second, 1200).callTimeoutMillis());
    }

    @Test
    public void duplicateLinesAndOverlappingQueuesCannotTripACircuitInOneBatch() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        List<Runnable> queue = new java.util.ArrayList<>();
        // A malformed URI fails locally without contacting a server.
        String bad = "bad uri";
        List<String> lines = Arrays.asList(bad, bad, bad, null, "");
        health.probeAll(lines, null, 500, queue::add);
        assertEquals(1, queue.size());
        health.probeAll(lines, null, 500, queue::add);
        queue.forEach(Runnable::run);
        assertEquals(1, health.failures(bad));
        queue.clear();
        health.probeAll(lines, null, 500, queue::add);
        assertTrue(queue.isEmpty());
    }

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
    public void successfulLocalProxyDetachesOnlyTheRecoveredLineFromTheFailedHost() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        String cdn = "https://old-cdn.example/movie.m3u8";
        registry.recordFlagSuccess("site", "changed", 100, cdn);
        registry.recordFlagSuccess("site", "unchanged", 100, cdn);
        for (int i = 0; i < 3; i++) registry.recordFlagFailure("other", "line", cdn);
        assertTrue(registry.isFlagCircuitOpen("site", "changed"));

        registry.recordFlagSuccess("site", "changed", 100, "http://127.0.0.1:9978/proxy");
        assertTrue(!registry.isFlagCircuitOpen("site", "changed"));
        assertTrue(registry.isFlagCircuitOpen("site", "unchanged"));
        assertTrue(registry.flagScoreRank("site", "changed") < registry.flagScoreRank("site", "unchanged"));
    }

    @Test
    public void localFailureCountsAgainstTheLineWithoutInheritingAnOldCircuit() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        String old = "https://old.example/video";
        registry.recordFlagSuccess("site", "line", 120, old);
        for (int i = 0; i < 3; i++) registry.recordFlagFailure("other", "line", old);
        registry.recordFlagFailure("site", "line", "http://localhost:9978/proxy");
        assertEquals(1, registry.failures(SourceHealthRegistry.flagKey("site", "line")));
        assertTrue(!registry.isFlagCircuitOpen("site", "line"));
        assertTrue(registry.isCircuitOpen(SourceHealthRegistry.hostKey(old)));
    }

    @Test
    public void missingUrlDoesNotForgetKnownHostAndNewCdnReplacesIt() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        String old = "https://old.example/1";
        registry.recordFlagSuccess("site", "line", 100, old);
        registry.recordFlagSuccess("site", "line", 120);
        for (int i = 0; i < 3; i++) registry.recordFlagFailure("other", "line", old);
        assertTrue(registry.isFlagCircuitOpen("site", "line"));
        String next = "https://new.example/2";
        registry.recordFlagSuccess("site", "line", 100, next);
        assertTrue(!registry.isFlagCircuitOpen("site", "line"));
        for (int i = 0; i < 3; i++) registry.recordFlagFailure("other", "line", next);
        assertTrue(registry.isFlagCircuitOpen("site", "line"));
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
    public void expiredMeasurementsStopRankingWithoutRestartOrCachePressure() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        long then = System.currentTimeMillis() - 3_700_000L;
        registry.importSnapshotJson("[{\"k\":\"site#line\",\"p\":" + then + ",\"l\":9000,\"f\":3},"
                + "{\"k\":\"host:old.example\",\"p\":" + then + ",\"l\":8500}]", then);
        registry.recordSuccess("site", 250);
        assertEquals(registry.scoreRank("site"), registry.flagScoreRank("site", "line"));
        assertEquals(-1L, registry.latencyMs("site#line"));
        assertEquals(0, registry.failures("site#line"));
        registry.recordSuccess("https://old.example/a", 100);
        assertEquals(1, registry.bestIndex(Arrays.asList("unknown", "https://old.example/a"), 0));
        assertEquals(2, registry.trackedCount());
    }

    @Test
    public void firstMeasurementAfterExpiryDoesNotReviveFailuresOrBlendOldLatency() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        long then = System.currentTimeMillis() - 3_700_000L;
        registry.importSnapshotJson("[{\"k\":\"fast\",\"p\":" + then + ",\"l\":8800},"
                + "{\"k\":\"retry\",\"p\":" + then + ",\"f\":2}]", then);
        registry.recordSuccess("fast", 120);
        registry.recordFailure("retry");
        assertEquals(120L, registry.latencyMs("fast"));
        assertEquals(1, registry.failures("retry"));
        assertTrue(!registry.isCircuitOpen("retry"));
    }

    @Test
    public void lateStartupRestoreCannotUndoALiveRecovery() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        long now = System.currentTimeMillis();
        registry.recordFlagSuccess("site", "line", 110, "https://fresh.example/video");
        registry.importSnapshotJson("[{\"k\":\"site#line\",\"l\":8500,\"f\":3,\"fa\":" + (now - 50)
                + ",\"p\":" + (now - 50) + "}]", now);
        assertEquals(110L, registry.latencyMs("site#line"));
        assertEquals(0, registry.failures("site#line"));
    }

    @Test
    public void corruptRecordCannotHideLaterLinesOrRestoreImpossibleMeasurements() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        long now = System.currentTimeMillis();
        registry.importSnapshotJson("[{\"k\":\"bad\",\"p\":\"invalid\"},"
                + "{\"k\":\"future\",\"p\":" + (now + 1000) + ",\"l\":1},"
                + "{\"k\":\"expired\",\"p\":5000000,\"l\":1},"
                + "{\"k\":\"valid\",\"p\":" + (now - 1) + ",\"l\":175}]", now);
        assertEquals(175L, registry.latencyMs("valid"));
        assertEquals(1, registry.trackedCount());
    }

    @Test
    public void newestSavedMeasurementWinsRegardlessOfOrder() {
        SourceHealthRegistry registry = new SourceHealthRegistry();
        long now = System.currentTimeMillis();
        String fresh = "{\"k\":\"line\",\"p\":" + (now - 10) + ",\"l\":175}";
        String stale = "{\"k\":\"line\",\"p\":" + (now - 500) + ",\"l\":8800}";
        registry.importSnapshotJson("[" + fresh + "," + stale + "]", now);
        assertEquals(175L, registry.latencyMs("line"));
        registry.clear();
        registry.importSnapshotJson("[" + stale + "," + fresh + "]", now);
        assertEquals(175L, registry.latencyMs("line"));
    }

    @Test
    public void exportsAndImportsSnapshotSafely() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.clear();
        registry.recordFlagSuccess("snapSite", "f1", 250, "https://snap-cdn.example/a.m3u8");
        registry.recordFailure("snapBad");
        registry.recordFailure("snapBad");
        registry.recordFailure("snapBad");

        long now = System.currentTimeMillis();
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
