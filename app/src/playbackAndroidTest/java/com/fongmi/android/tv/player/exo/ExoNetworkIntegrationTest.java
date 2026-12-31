package com.fongmi.android.tv.player.exo;

import android.app.Application;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.MimeTypes;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.OkHttpClient;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class ExoNetworkIntegrationTest {
    private static final String LONG_BODY = "binary-" + String.join("", java.util.Collections.nCopies(1000, "0123456789"));
    private static final String PLAYLIST = "#EXTM3U\n#EXTINF:6,\nvideo.ts\n#EXT-X-ENDLIST\n";
    private final AtomicInteger requests = new AtomicInteger();
    private final CountDownLatch accepted = new CountDownLatch(1);
    private final CountDownLatch unblock = new CountDownLatch(1);
    private final OkHttpClient http = new OkHttpClient.Builder().retryOnConnectionFailure(false)
            .readTimeout(1, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS).build();
    private final MyOkhttpDataSource source = new MyOkhttpDataSource.Factory(http).createDataSource();
    private volatile String redirectTarget;
    private final NanoHTTPD server = new NanoHTTPD("127.0.0.1", 0) {
        @Override public Response serve(IHTTPSession session) {
            requests.incrementAndGet();
            if (session.getUri().equals("/slow")) {
                accepted.countDown();
                try { unblock.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (session.getUri().equals("/expired")) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "expired");
            if (session.getUri().equals("/missing")) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "missing");
            if (!"sid=test".equals(session.getHeaders().get("cookie"))) {
                return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "auth");
            }
            if (session.getUri().equals("/truncated")) {
                if ("bytes=6-".equals(session.getHeaders().get("range"))) {
                    Response resumed = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "video/mp2t", "6789");
                    resumed.addHeader("Content-Range", "bytes 6-9/10");
                    return resumed;
                }
                Response partial = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "video/mp2t",
                        new ByteArrayInputStream(new byte[]{'4', '5'}), 6);
                partial.addHeader("Content-Range", "bytes 4-9/10");
                partial.closeConnection(true);
                return partial;
            }
            if (session.getUri().equals("/external")) {
                Response redirect = newFixedLengthResponse(Response.Status.REDIRECT, MIME_PLAINTEXT, "");
                redirect.addHeader("Location", redirectTarget);
                return redirect;
            }
            if (session.getUri().equals("/movie.m3u8")) {
                return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", LONG_BODY);
            }
            if (session.getUri().equals("/html")) {
                return newFixedLengthResponse(Response.Status.OK, "video/mp4", "<!DOCTYPE html><html>login</html>");
            }
            if (session.getUri().equals("/retry") && requests.get() == 1) {
                return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT, "busy");
            }
            if (session.getUri().equals("/playlist") || session.getUri().equals("/retry")) {
                return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", PLAYLIST);
            }
            if (session.getUri().equals("/redirect")) {
                Response redirect = newFixedLengthResponse(Response.Status.REDIRECT, MIME_PLAINTEXT, "");
                redirect.addHeader("Location", "/range");
                return redirect;
            }
            if (session.getUri().equals("/outside")) {
                Response end = newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "");
                end.addHeader("Content-Range", "bytes */10");
                return end;
            }
            if (session.getUri().equals("/range") && "bytes=4-".equals(session.getHeaders().get("range"))) {
                Response range = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "video/mp2t", "456789");
                range.addHeader("Content-Range", "bytes 4-9/10");
                return range;
            }
            return newFixedLengthResponse(Response.Status.OK, "video/mp2t", "0123456789");
        }
    };

    @Before public void start() throws Exception {
        server.start(3000, true);
        source.setRequestProperty("Cookie", "sid=test");
    }

    @After public void close() {
        unblock.countDown();
        source.close();
        server.stop();
        http.connectionPool().evictAll();
        http.dispatcher().executorService().shutdownNow();
    }

    private DataSpec spec(String path) {
        return new DataSpec.Builder().setUri(Uri.parse("http://127.0.0.1:" + server.getListeningPort() + path))
                .setPosition(4).build();
    }

    private void read(String path) throws Exception {
        try {
            assertEquals(6, source.open(spec(path)));
            if (path.equals("/redirect")) {
                assertEquals("/range", source.getUri().getPath());
                assertEquals(206, source.getResponseCode());
            }
            byte[] buffer = new byte[4];
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            int count;
            while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) bytes.write(buffer, 0, count);
            assertEquals("456789", bytes.toString("UTF-8"));
        } finally { source.close(); }
    }

    @Test public void seekReadsSameBytesWithAndWithoutRangeSupport() throws Exception {
        read("/range");
        read("/ignores-range");
        assertEquals(2, requests.get());
    }

    @Test public void sameOriginRedirectPreservesCookieAndSeekRange() throws Exception {
        read("/redirect");
        assertEquals(2, requests.get());
        assertNull(source.getUri());
        assertEquals(-1, source.getResponseCode());
    }

    @Test public void rangeAtExactEndReturnsEofAndNextOpenStartsClean() throws Exception {
        DataSpec end = spec("/outside").buildUpon().setPosition(10).build();
        assertEquals(0, source.open(end));
        assertEquals(416, source.getResponseCode());
        assertEquals(C.RESULT_END_OF_INPUT, source.read(new byte[1], 0, 1));
        source.close();
        read("/range");
    }

    @Test public void seekPastEndDistinguishesRejectedAndIgnoredRange() throws Exception {
        DataSpec rejected = spec("/outside").buildUpon().setPosition(11).build();
        HttpDataSource.InvalidResponseCodeException failure = assertThrows(
                HttpDataSource.InvalidResponseCodeException.class, () -> source.open(rejected));
        assertEquals(416, failure.responseCode);
        assertTrue(androidx.media3.datasource.DataSourceException.isCausedByPositionOutOfRange(failure));
        source.close();
        DataSpec ignored = spec("/ignores-range").buildUpon().setPosition(11).build();
        HttpDataSource.HttpDataSourceException error = assertThrows(
                HttpDataSource.HttpDataSourceException.class, () -> source.open(ignored));
        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, error.reason);
        source.close();
        read("/range");
    }

    @Test public void boundedReadStopsAtRequestedLengthWhenServerIgnoresRange() throws Exception {
        DataSpec bounded = spec("/ignores-range").buildUpon().setLength(3).build();
        assertEquals(3, source.open(bounded));
        byte[] buffer = new byte[10];
        int offset = 0;
        int count;
        while ((count = source.read(buffer, offset, buffer.length - offset)) != C.RESULT_END_OF_INPUT) {
            assertTrue(count > 0);
            offset += count;
        }
        assertEquals("456", new String(buffer, 0, offset, "UTF-8"));
        source.close();
        read("/range");
    }

    @Test public void requestSpecificCookieFailureDoesNotPoisonNextSegment() throws Exception {
        DataSpec bad = spec("/range").buildUpon().setHttpRequestHeaders(
                java.util.Collections.singletonMap(" cookie ", "stale")).build();
        HttpDataSource.InvalidResponseCodeException failure = assertThrows(
                HttpDataSource.InvalidResponseCodeException.class, () -> source.open(bad));
        assertEquals(401, failure.responseCode);
        source.close();
        read("/range");
    }

    @Test public void truncatedSegmentReportsReadFailureAndNextRequestWorks() throws Exception {
        assertEquals(6, source.open(spec("/truncated")));
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        HttpDataSource.HttpDataSourceException error = assertThrows(
                HttpDataSource.HttpDataSourceException.class, () -> {
                    byte[] buffer = new byte[6];
                    int count;
                    while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
                        received.write(buffer, 0, count);
                    }
                });
        assertEquals(HttpDataSource.HttpDataSourceException.TYPE_READ, error.type);
        assertEquals("45", received.toString("UTF-8"));
        source.close();
        DataSpec resume = spec("/truncated").buildUpon().setPosition(4 + received.size()).build();
        assertEquals("456789", received.toString("UTF-8") + body(source, resume));
        assertEquals(2, requests.get());
    }

    @Test public void sameOriginRedirectKeepsPlaybackAuthorization() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        OkHttpClient observed = http.newBuilder().addNetworkInterceptor(chain -> {
            if (chain.request().url().encodedPath().equals("/range")) {
                authorization.set(chain.request().header("Authorization"));
            }
            return chain.proceed(chain.request());
        }).build();
        assertEquals("456789", body(authenticatedPlayer(observed), spec("/redirect")));
        assertEquals("Bearer local", authorization.get());
        assertEquals(2, requests.get());
    }

    @Test public void crossPortRedirectKeepsInterfaceCookieAndSeekRange() throws Exception {
        AtomicReference<Map<String, String>> received = new AtomicReference<>();
        NanoHTTPD cdn = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession session) {
                received.set(session.getHeaders());
                if (!"sid=test".equals(session.getHeaders().get("cookie"))) {
                    return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "cookie required");
                }
                Response result = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "video/mp2t", "456789");
                result.addHeader("Content-Range", "bytes 4-9/10");
                return result;
            }
        };
        cdn.start(3000, true);
        try {
            redirectTarget = "http://127.0.0.1:" + cdn.getListeningPort() + "/segment";
            DataSource player = authenticatedPlayer(http);
            assertEquals("456789", body(player, spec("/external")));
            assertEquals("bytes=4-", received.get().get("range"));
            assertEquals("sid=test", received.get().get("cookie"));
            assertNull(received.get().get("authorization"));
            assertEquals("456789", body(player, spec("/redirect")));
        } finally { cdn.stop(); }
    }

    @Test public void redirectedPlaybackUsesDestinationSpecificCookie() throws Exception {
        NanoHTTPD cdn = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession session) {
                if (!"cdn=allowed".equals(session.getHeaders().get("cookie"))) {
                    return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "auth");
                }
                return newFixedLengthResponse(Response.Status.OK, "video/mp2t", "0123456789");
            }
        };
        cdn.start(3000, true);
        try {
            redirectTarget = "http://127.0.0.1:" + cdn.getListeningPort() + "/segment";
            OkHttpClient withRules = http.newBuilder().addNetworkInterceptor(chain -> {
                okhttp3.Request request = chain.request();
                if (request.url().port() == cdn.getListeningPort()) {
                    request = request.newBuilder().header("Cookie", "cdn=allowed").build();
                }
                return chain.proceed(request);
            }).build();
            assertEquals("456789", body(authenticatedPlayer(withRules), spec("/external")));
        } finally { cdn.stop(); }
    }

    private MyOkhttpDataSource authenticatedPlayer(OkHttpClient base) {
        MyOkhttpDataSource player = new MyOkhttpDataSource.Factory(MediaSourceFactory.playerClient(base)).createDataSource();
        player.setRequestProperty("Cookie", "sid=test");
        player.setRequestProperty("Authorization", "Bearer local");
        return player;
    }

    @Test public void expiredAndMissingSegmentsAllowFreshRequest() throws Exception {
        for (String path : new String[]{"/expired", "/missing"}) {
            HttpDataSource.InvalidResponseCodeException error = assertThrows(
                    HttpDataSource.InvalidResponseCodeException.class, () -> source.open(spec(path)));
            assertEquals(path.equals("/expired") ? 403 : 404, error.responseCode);
            source.close();
        }
        read("/range");
        assertEquals(3, requests.get());
    }

    @Test public void timeoutDoesNotBlockNextSegment() throws Exception {
        HttpDataSource.HttpDataSourceException error = assertThrows(
                HttpDataSource.HttpDataSourceException.class, () -> source.open(spec("/slow")));
        assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, error.reason);
        source.close();
        unblock.countDown();
        read("/range");
        assertEquals(2, requests.get());
    }

    private DetectingMediaSource.Probe probe(String path) {
        return new DetectingMediaSource.Probe(spec(path).uri, source);
    }

    private DataSource reader(DetectingMediaSource.Probe probe) {
        MyOkhttpDataSource normal = new MyOkhttpDataSource.Factory(http).createDataSource();
        normal.setRequestProperty("Cookie", "sid=test");
        return new DetectingMediaSource.FirstRead(probe, normal);
    }

    private String body(DataSource reader, DataSpec request) throws Exception {
        try {
            reader.open(request);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[7];
            int count;
            while ((count = reader.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) {
                assertTrue(count > 0);
                bytes.write(buffer, 0, count);
            }
            return bytes.toString("UTF-8");
        } finally {
            reader.close();
        }
    }

    @Test public void extensionlessPlaylistReplaysPrefixOnceWithoutSecondDownload() throws Exception {
        DetectingMediaSource.Probe probe = probe("/playlist");
        probe.load();
        assertEquals(MimeTypes.APPLICATION_M3U8, probe.mime);
        DataSource reader = reader(probe);
        assertEquals(PLAYLIST, body(reader, new DataSpec(probe.uri)));
        assertEquals(1, requests.get());
        assertEquals(PLAYLIST, body(reader, new DataSpec(probe.uri)));
        assertEquals(2, requests.get());
    }

    @Test public void misleadingPlaylistSuffixReplaysPrefixThenRemainingProgressiveStream() throws Exception {
        DetectingMediaSource.Probe probe = probe("/movie.m3u8");
        probe.load();
        assertEquals(MediaPrefix.PROGRESSIVE, probe.mime);
        assertEquals(LONG_BODY, body(reader(probe), new DataSpec(probe.uri)));
        assertEquals(1, requests.get());
    }

    @Test public void differentAddressAndSeekCannotReadOldProbeBytes() throws Exception {
        DetectingMediaSource.Probe probe = probe("/playlist");
        probe.load();
        try {
            DataSource reader = reader(probe);
            assertEquals("0123456789", body(reader, new DataSpec(spec("/other").uri)));
            assertEquals(PLAYLIST.substring(4), body(reader, spec("/playlist")));
            assertEquals(3, requests.get());
        } finally { probe.discard(); }
        assertNull(source.getUri());
    }

    @Test public void newRequestCredentialsCannotReuseEarlierAuthenticatedProbe() throws Exception {
        DetectingMediaSource.Probe probe = probe("/playlist");
        probe.load();
        try {
            DataSpec changed = new DataSpec.Builder().setUri(probe.uri).setHttpRequestHeaders(
                    java.util.Collections.singletonMap("Cookie", "expired")).build();
            HttpDataSource.InvalidResponseCodeException error = assertThrows(
                    HttpDataSource.InvalidResponseCodeException.class, () -> body(reader(probe), changed));
            assertEquals(401, error.responseCode);
            assertEquals(2, requests.get());
            assertNull(source.getUri());
            assertFalse(probe.take(new DataSpec(probe.uri)));
        } finally { probe.discard(); }
    }

    @Test public void htmlMasqueradingAsVideoIsRejectedAndReleasesConnection() throws Exception {
        DetectingMediaSource.Probe probe = probe("/html");
        assertThrows(HttpDataSource.InvalidContentTypeException.class, probe::load);
        assertFalse(probe.take(new DataSpec(probe.uri)));
        assertNull(source.getUri());
        read("/range");
    }

    @Test public void retryAfterServiceUnavailableUsesFreshProbeAndReplaysWholePlaylist() throws Exception {
        DetectingMediaSource.Probe probe = probe("/retry");
        HttpDataSource.InvalidResponseCodeException error = assertThrows(
                HttpDataSource.InvalidResponseCodeException.class, probe::load);
        assertEquals(503, error.responseCode);
        assertFalse(probe.take(new DataSpec(probe.uri)));
        probe.load();
        assertEquals(MimeTypes.APPLICATION_M3U8, probe.mime);
        assertEquals(PLAYLIST, body(reader(probe), new DataSpec(probe.uri)));
        assertEquals(2, requests.get());
    }

    @Test public void cancelledProbeReleasesBlockedConnectionBeforeTimeout() throws Exception {
        OkHttpClient slow = http.newBuilder().readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build();
        MyOkhttpDataSource probeSource = new MyOkhttpDataSource.Factory(slow).createDataSource();
        DetectingMediaSource.Probe probe = new DetectingMediaSource.Probe(spec("/slow").uri, probeSource);
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> result = worker.submit(() -> { probe.load(); return null; });
            assertTrue(accepted.await(3, TimeUnit.SECONDS));
            probe.cancelLoad();
            java.util.concurrent.ExecutionException failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> result.get(2, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof java.io.IOException);
            assertFalse(probe.take(new DataSpec(spec("/slow").uri)));
        } finally {
            unblock.countDown();
            probe.discard();
            worker.shutdownNow();
        }
        read("/range");
    }
}
