package com.fongmi.android.tv.player;

import com.fongmi.android.tv.bean.Result;
import com.github.catvod.utils.Json;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.google.gson.JsonParser;
import okhttp3.Headers;

import static org.junit.Assert.assertEquals;

public class ParseJobTest {
    @Test public void cancelledCandidatesLeaveOtherJobsQueuedAndRejectLateSubmissions() throws Exception {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        CountDownLatch gate = new CountDownLatch(1);
        try {
            pool.submit(() -> { gate.await(); return null; });
            ParseJob.Candidates cancelled = new ParseJob.Candidates(pool);
            for (int i = 0; i < 500; i++) cancelled.submit(() -> {});
            java.util.concurrent.Future<Integer> other = pool.submit(() -> 42);
            cancelled.close();
            cancelled.close();
            org.junit.Assert.assertFalse(cancelled.submit(() -> {}));
            assertEquals(1, pool.getQueue().size());
            gate.countDown();
            assertEquals(Integer.valueOf(42), other.get(5, TimeUnit.SECONDS));
        } finally {
            gate.countDown();
            pool.shutdownNow();
            org.junit.Assert.assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void partialSpiderHeadersKeepSiteDefaultsAndInlineValuesWin() {
        Result result = new Result() {
            @Override public String getPlayUrl() { return "https://media.example/video@Headers={\"x-token\":\"inline\"}"; }
        };
        result.setHeader(Json.toObject(Map.of("cookie", "session=1", "user-agent", "spider")));
        result.applyHeaderDefaults(Json.toObject(Map.of("User-Agent", "site", "Referer", "site-ref", "X-Token", "site")));
        Headers headers = Headers.of(result.getHeaders());
        assertEquals("spider", headers.get("User-Agent"));
        assertEquals("site-ref", headers.get("Referer"));
        assertEquals("session=1", headers.get("Cookie"));
        assertEquals("inline", headers.get("X-Token"));
        assertEquals(4, headers.size());
    }

    @Test public void parallelRequestsShareBrowserDefaultsButNotSiteCredentials() {
        Map<String, String> common = Map.of("User-Agent", "browser", "Referer", "site",
                "Cookie", "private", "Authorization", "secret", "X-Token", "secret");
        Headers headers = Headers.of(ParseJob.parallelRequestHeaders(common,
                Map.of("referer", "winner", "cookie", "parser")));
        assertEquals("browser", headers.get("User-Agent"));
        assertEquals("winner", headers.get("Referer"));
        assertEquals("parser", headers.get("Cookie"));
        assertEquals(3, headers.size());
    }

    @Test public void parallelParserUsesOnlyWinningHeadersAndExplicitResponseOverrides() {
        Map<String, String> common = Map.of("User-Agent", "common", "X-Source", "source");
        String parser = "https://parser.example/api";
        String media = "https://parser.example/content";
        Map<String, String> first = ParseJob.candidateHeaders(common, Map.of("Cookie", "first"), parser, media);
        Map<String, String> second = ParseJob.candidateHeaders(common,
                Map.of("Cookie", "second", "user-agent", "winner", "Referer", "default"), parser, media);
        Headers headers = Headers.of(ParseJob.responseHeaders(JsonParser.parseString(
                "{\"header\":{\"referer\":\"resolved\"}}").getAsJsonObject(), second));
        assertEquals("second", headers.get("Cookie"));
        assertEquals("winner", headers.get("User-Agent"));
        assertEquals("source", headers.get("X-Source"));
        assertEquals("resolved", headers.get("Referer"));
        assertEquals("first", first.get("Cookie"));
        assertEquals("common", common.get("User-Agent"));
    }

    @Test public void paddedParserCredentialsAreRemovedBeforeCrossOriginPlayback() {
        Map<String, String> defaults = ParseJob.candidateHeaders(Map.of(" Cookie ", "private"),
                Map.of("authorization ", "token", " Proxy-Authorization", "proxy", " ua ", "browser"),
                "https://parser.example/", "https://cdn.example/video");
        assertEquals(Map.of("User-Agent", "browser"), defaults);
    }

    @Test public void parserRequestKeepsUnicodeRefererAndTrimsHeaderNamesBeforeMerging() {
        Map<String, String> request = ParseJob.mergeHeaders(Map.of("Cookie", "old"),
                Map.of(" cookie ", "new", "Referer", "https://example.org/影片\r\n", "bad name", "skip"));
        Headers headers = PlaybackHeaders.toHeaders(request);
        assertEquals(2, headers.size());
        assertEquals("new", headers.get("Cookie"));
        assertEquals("https://example.org/影片", headers.get("Referer"));
    }

    @Test public void parserCredentialsCannotBecomeCrossOriginMediaDefaults() {
        Map<String, String> defaults = ParseJob.candidateHeaders(Map.of("Cookie", "site"),
                Map.of("authorization", "parser"), "https://parser.example/", "https://cdn.example/a");
        assertEquals(0, defaults.size());
        Headers response = Headers.of(ParseJob.responseHeaders(JsonParser.parseString(
                "{\"ua\":\"video\",\"header\":{\"Cookie\":\"media\"}}").getAsJsonObject(), defaults));
        assertEquals("media", response.get("Cookie"));
        assertEquals("video", response.get("User-Agent"));
    }

    @Test public void parsedAuthorizationReplacesDefaultsWithDifferentCaseOnTheWire() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("Authorization", "Bearer default");
        configured.put("X-Token", "default-token");
        Map<String, String> source = new LinkedHashMap<>();
        source.put("authorization", "Bearer resolved");
        source.put("x-token", "resolved-token");
        Headers headers = Headers.of(ParseJob.mergeHeaders(configured, source));
        assertEquals(1, headers.values("Authorization").size());
        assertEquals("Bearer resolved", headers.get("Authorization"));
        assertEquals(1, headers.values("X-Token").size());
        assertEquals("resolved-token", headers.get("X-Token"));
        assertEquals("Bearer default", configured.get("Authorization"));
    }

    @Test public void nestedResponseHeadersOverrideRootAndConfiguredHeadersIgnoringCase() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("Authorization", "Bearer default");
        configured.put("X-Retained", "default-value");
        Headers headers = Headers.of(ParseJob.responseHeaders(JsonParser.parseString(
                "{\"header\":{\"authorization\":\"Bearer root\"},"
                + "\"data\":{\"header\":{\"AUTHORIZATION\":\"Bearer nested\"}}}").getAsJsonObject(), configured));
        assertEquals(1, headers.values("Authorization").size());
        assertEquals("Bearer nested", headers.get("Authorization"));
        assertEquals("default-value", headers.get("X-Retained"));
    }

    @Test public void topLevelUserAgentStillOverridesNestedHeaderMetadata() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("User-Agent", "DefaultAgent");
        Headers headers = Headers.of(ParseJob.responseHeaders(JsonParser.parseString(
                "{\"header\":{\"user-agent\":\"RootAgent\"},"
                + "\"data\":{\"header\":{\"User-Agent\":\"NestedAgent\"}},"
                + "\"USER-AGENT\":\"FinalAgent\"}").getAsJsonObject(), configured));
        assertEquals(1, headers.values("User-Agent").size());
        assertEquals("FinalAgent", headers.get("User-Agent"));
    }

    @Test
    public void inlineHeadersOverrideParserDefaultsWithoutMutatingThem() {
        Map<String, String> configured = new LinkedHashMap<>();
        configured.put("referer", "https://parser.example/");
        configured.put("User-Agent", "Parser/1.0");
        Map<String, String> source = new LinkedHashMap<>();
        source.put("Referer", "https://source.example/");
        source.put("cookie", "token=abc");

        Map<String, String> merged = ParseJob.mergeHeaders(configured, source);

        assertEquals(3, merged.size());
        assertEquals("https://source.example/", merged.get("Referer"));
        assertEquals("token=abc", merged.get("Cookie"));
        assertEquals("Parser/1.0", merged.get("User-Agent"));
        assertEquals("https://parser.example/", configured.get("referer"));
    }


    @Test public void throwingCallbackStillStopsJobAndRejectsLateDelivery() {
        ParseJob job = new ParseJob(new com.fongmi.android.tv.impl.ParseCallback() {
            @Override public void onParseSuccess(Map<String, String> headers, String url, String from) {}
            @Override public void onParseError() { throw new IllegalStateException("page closed"); }
        });
        org.junit.Assert.assertThrows(IllegalStateException.class,
                () -> job.deliver(com.fongmi.android.tv.impl.ParseCallback::onParseError));
        job.deliver(callback -> org.junit.Assert.fail("released job delivered twice"));
    }
}
