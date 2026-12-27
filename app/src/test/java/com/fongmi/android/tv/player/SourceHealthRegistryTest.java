package com.fongmi.android.tv.player;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SourceHealthRegistryTest {

    @Test public void cooldownExpiresBeforeTheFailureHistory() {
        long[] now = {1};
        SourceHealthRegistry health = new SourceHealthRegistry(() -> now[0]);
        String key = SourceHealthRegistry.flagKey("site", "line");
        for (int i = 0; i < 3; i++) health.recordFailure(key);
        assertEquals(600_000L, health.flagCooldownMs("site", "line"));
        now[0] += 599_999L;
        assertEquals(1L, health.flagCooldownMs("site", "line"));
        now[0]++;
        assertEquals(0L, health.flagCooldownMs("site", "line"));
        assertEquals(3, health.failures(key));
        now[0] += 3_000_001L;
        assertEquals(0, health.failures(key));
        assertEquals(0, health.trackedCount());
    }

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
    public void flagHealthTracksIndependentlyOfSiteSearchScore() {
        SourceHealthRegistry registry = SourceHealthRegistry.get();
        registry.recordSuccess("siteA", 80);
        registry.recordFlagSuccess("siteA", "playedFlag", 2_500);
        assertTrue(registry.flagScoreRank("siteA", "playedFlag") < registry.flagScoreRank("siteA", "untestedFlag"));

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
    public void tcpHandshakeDoesNotClearPlaybackCircuit() throws Exception {
        SourceHealthRegistry health = new SourceHealthRegistry();
        try (java.net.ServerSocket server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            String url = "rtmp://127.0.0.1:" + server.getLocalPort() + "/missing";
            for (int i = 0; i < 3; i++) health.recordFailure(url);
            assertTrue(health.probeUrl(url, null, 1000) >= 0);
            assertTrue(health.isCircuitOpen(url));
            assertEquals(3, health.failures(url));
        }
    }

    @Test
    public void probeFailuresLowerRankButCannotTripPlaybackCircuit() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        String url = "bad uri";
        for (int i = 0; i < 3; i++) health.probeUrl(url, null, 100);
        assertTrue(health.scoreRank(url) > health.scoreRank("untested"));
        assertTrue(!health.isCircuitOpen(url));
    }

    @Test
    public void lateProbeCannotUndoPlaybackOrRepopulateClearedRegistry() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        health.probe("a", false, () -> {
            health.recordSuccess("a", 800);
            return -1L;
        });
        assertEquals(0, health.failures("a"));
        health.probe("a", false, () -> {
            health.recordFailure("a");
            return 5L;
        });
        assertEquals(800, health.latencyMs("a"));
        assertEquals(1, health.failures("a"));
        health.probe("a", false, () -> {
            health.clear();
            return 5L;
        });
        assertEquals(0, health.trackedCount());
    }

    @Test
    public void selectionPrefersPlaybackMeasurementsOverHandshakes() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        health.probe("slow", false, () -> 10L);
        health.recordSuccess("slow", 3000);
        health.recordSuccess("fast", 1500);
        health.probe("slow", false, () -> 10L);
        assertEquals(3000, health.latencyMs("slow"));
        assertEquals(1, health.bestIndex(Arrays.asList("slow", "fast"), 0));
    }

    @Test
    public void probeOnlyLinesRankBetweenPlayedAndUnknownOnes() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        health.probe("probed", false, () -> 10L);
        health.recordSuccess("played", 3000);
        assertTrue(health.scoreRank("played") < health.scoreRank("probed"));
        assertTrue(health.scoreRank("probed") < health.scoreRank("untested"));
        assertEquals(1, health.bestIndex(Arrays.asList("probed", "played"), 0));
    }

    @Test
    public void successfulProbeRemovesOnlyTheProbePenalty() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        health.probe("a", false, () -> -1L);
        health.probe("a", false, () -> 90L);
        assertEquals(0, health.failures("a"));
        assertEquals(90, health.latencyMs("a"));
        health.recordFailure("a");
        health.probe("a", false, () -> -1L);
        health.recordFailure("a");
        assertEquals(2, health.failures("a"));
        assertTrue(!health.isCircuitOpen("a"));
    }

    @Test public void bufferingCannotPromoteUnknownOrProbeOnlySources() {
        SourceHealthRegistry health = SourceHealthRegistry.get();
        health.clear();
        health.recordSuccess("played", 9000);
        health.probe("probe", false, () -> 10);
        long rank = health.scoreRank("probe");
        health.recordBufferPenalty("probe");
        health.recordBufferPenalty("unknown");
        assertTrue(health.scoreRank("probe") > rank);
        assertTrue(health.scoreRank("unknown") > health.scoreRank("played"));
        assertEquals(-1L, health.latencyMs("unknown"));
    }

    @Test public void probeRequiresTheFirstByteButDoesNotConsumeIt() throws Exception {
        for (int code : new int[]{200, 204, 206}) {
            try (okhttp3.Response response = response(code, "")) {
                assertEquals(-1L, SourceHealthRegistry.probeResponse(response, System.nanoTime()));
            }
        }
        try (okhttp3.Response response = response(206, "x")) {
            assertTrue(SourceHealthRegistry.probeResponse(response, System.nanoTime()) >= 0);
            assertEquals("x", response.body().string());
        }
    }

    private okhttp3.Response response(int code, String content) {
        return new okhttp3.Response.Builder()
                .request(new okhttp3.Request.Builder().url("https://example.com/stream").build())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("test")
                .body(okhttp3.ResponseBody.create(content, null)).build();
    }
}
