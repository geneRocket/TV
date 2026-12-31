package com.fongmi.android.tv.player.engine;

import fi.iki.elonen.NanoHTTPD;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.function.Function;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.*;

/** Actual loopback requests through the native players' HTTP bridge. */
public class PlaybackHttpIntegrationTest {
    private final OkHttpClient client = new OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build();
    private static class Server extends NanoHTTPD {
        volatile Function<IHTTPSession, Response> handler;
        Server() throws IOException { super("127.0.0.1", 0); start(3000, true); }
        @Override public Response serve(IHTTPSession request) { return handler.apply(request); }
        String url() { return "http://127.0.0.1:" + getListeningPort(); }
    }
    private Server origin, cdn;
    private MpvHttpBridge bridge;
    private String base;
    private final AtomicInteger requests = new AtomicInteger();

    @Before public void start() throws IOException {
        origin = new Server();
        cdn = new Server();
        base = origin.url();
        bridge = new MpvHttpBridge(base + "/start", Map.of("Authorization", "Bearer local", "Cookie", "sid=test"));
    }

    @After public void stop() {
        if (bridge != null) bridge.stop();
        if (origin != null) origin.stop();
        if (cdn != null) cdn.stop();
        client.connectionPool().evictAll();
        client.dispatcher().executorService().shutdownNow();
    }

    private NanoHTTPD.Response reply(int code, String body, String... headers) {
        NanoHTTPD.Response result = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.lookup(code),
                body.startsWith("#EXTM3U") ? "application/vnd.apple.mpegurl" : "video/mp2t", body);
        for (int i = 0; i < headers.length; i += 2) result.addHeader(headers[i], headers[i+1]);
        return result;
    }

    private Response get(String url, String range) throws IOException {
        Request.Builder request = new Request.Builder().url(url);
        if (range != null) request.header("Range", range);
        return client.newCall(request.build()).execute();
    }

    @Test public void redirectPlaylistAndRetryExpiredSegmentWithRange() throws Exception {
        origin.handler = exchange -> {
            if (exchange.getUri().equals("/start")) return reply(302, "", "Location", "/hls/master.m3u8");
            if (exchange.getUri().equals("/hls/master.m3u8")) {
                return reply(200, "#EXTM3U\n#EXTINF:4,\nclip.ts?part=1\n#EXT-X-ENDLIST\n");
            }
            Map<String, String> headers = exchange.getHeaders();
            if (!exchange.getUri().equals("/hls/clip.ts")) return reply(404, "missing");
            if (!"sid=test".equals(headers.get("cookie")) || !"Bearer local".equals(headers.get("authorization"))
                    || !"part=1".equals(exchange.getQueryParameterString())) return reply(401, "auth");
            if (requests.incrementAndGet() == 1) return reply(403, "expired");
            if (!"bytes=3-6".equals(headers.get("range"))) return reply(400, "range");
            return reply(206, "3456", "Content-Range", "bytes 3-6/10");
        };
        String clip;
        try (Response response = get(bridge.wrap(base + "/start"), null)) {
            assertEquals(200, response.code());
            clip = response.body().string().split("\n")[2].trim();
            assertTrue(clip.startsWith("http://127.0.0.1:" + bridge.getListeningPort() + "/"));
        }
        try (Response expired = get(clip, "bytes=3-6")) { assertEquals(403, expired.code()); }
        try (Response retry = get(clip, "bytes=3-6")) {
            assertEquals(206, retry.code());
            assertEquals("bytes 3-6/10", retry.header("Content-Range"));
            assertEquals("3456", retry.body().string());
        }
        assertEquals(2, requests.get());
    }

    @Test public void redirectToDifferentPortDoesNotForwardCredentials() throws Exception {
        AtomicReference<String> credentials = new AtomicReference<>();
        origin.handler = exchange -> reply(302, "", "Location", cdn.url() + "/video");
        cdn.handler = exchange -> {
            for (String key : new String[]{"cookie", "authorization"}) {
                if (exchange.getHeaders().containsKey(key)) credentials.set(key);
            }
            return reply(200, "video");
        };
        try (Response response = get(bridge.wrap(base + "/redirect"), null)) {
            assertEquals("video", response.body().string());
            assertNull(credentials.get());
        }
    }

    @Test public void redirectCycleStopsAndNextRequestStillWorks() throws Exception {
        origin.handler = exchange -> {
            if (exchange.getUri().equals("/ok")) return reply(200, "ok");
            requests.incrementAndGet();
            return reply(302, "", "Location", "/loop");
        };
        try (Response response = get(bridge.wrap(base + "/loop"), null)) {
            assertFalse(response.isSuccessful());
            assertTrue(requests.get() > 0 && requests.get() <= 21);
        }
        try (Response response = get(bridge.wrap(base + "/ok"), null)) {
            assertEquals("ok", response.body().string());
        }
    }
}
