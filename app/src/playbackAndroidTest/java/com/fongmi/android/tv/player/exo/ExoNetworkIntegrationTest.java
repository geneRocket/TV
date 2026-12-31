package com.fongmi.android.tv.player.exo;

import android.app.Application;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.OkHttpClient;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class ExoNetworkIntegrationTest {
    private final AtomicInteger requests = new AtomicInteger();
    private final CountDownLatch accepted = new CountDownLatch(1);
    private final CountDownLatch unblock = new CountDownLatch(1);
    private final OkHttpClient http = new OkHttpClient.Builder().retryOnConnectionFailure(false)
            .readTimeout(1, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS).build();
    private final MyOkhttpDataSource source = new MyOkhttpDataSource.Factory(http).createDataSource();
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
