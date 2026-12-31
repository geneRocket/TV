package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;

import org.junit.Test;

public class MyOkhttpDataSourceTest {

    @Test
    public void onlyFilteredPlaylistsDropTheRange() {
        assertEquals("bytes=0-", MyOkhttpDataSource.buildRangeRequestHeader(0, C.LENGTH_UNSET));
        String segment = "https://cdn.test/1.ts";
        assertFalse(MyOkhttpDataSource.needsWholePlaylist(0, C.LENGTH_UNSET, true, false, segment));
        assertTrue(MyOkhttpDataSource.needsWholePlaylist(0, C.LENGTH_UNSET, true, true, "https://cdn.test/play?id=1"));
        assertTrue(MyOkhttpDataSource.needsWholePlaylist(0, C.LENGTH_UNSET, true, false, "https://cdn.test/a.m3u8"));
        assertFalse(MyOkhttpDataSource.needsWholePlaylist(0, C.LENGTH_UNSET, false, true, "https://cdn.test/a.m3u8"));
        assertFalse(MyOkhttpDataSource.needsWholePlaylist(10, C.LENGTH_UNSET, true, true, "https://cdn.test/a.m3u8"));
        assertTrue(MyOkhttpDataSource.isWholeRange("bytes 0-99/100"));
        assertFalse(MyOkhttpDataSource.isWholeRange("bytes 0-49/100"));
        assertFalse(MyOkhttpDataSource.isWholeRange("bytes 0-99/*"));
    }

    @Test
    public void partialRequestsKeepTheirRange() {
        assertEquals("bytes=10-", MyOkhttpDataSource.buildRangeRequestHeader(10, C.LENGTH_UNSET));
        assertEquals("bytes=0-99", MyOkhttpDataSource.buildRangeRequestHeader(0, 100));
        assertEquals("bytes=10-14", MyOkhttpDataSource.buildRangeRequestHeader(10, 5));
    }

    @Test public void requestHeadersHaveCaseInsensitivePrecedenceAndNoDuplicateRanges() {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url("https://cdn.example/video");
        MyOkhttpDataSource.applyHeaders(builder,
                java.util.Map.of("Range", "bytes=0-", "User-Agent", "default", "Accept-Encoding", "gzip"),
                java.util.Map.of("user-agent", "source"), java.util.Map.of("USER-AGENT", "request"),
                "player", "bytes=400-", false);
        okhttp3.Request request = builder.build();
        assertEquals(java.util.List.of("request"), request.headers("User-Agent"));
        assertEquals(java.util.List.of("bytes=400-"), request.headers("Range"));
        assertEquals(java.util.List.of("identity"), request.headers("Accept-Encoding"));
    }

    @Test public void wholePlaylistIgnoresStaleRangeAndLetsOkHttpDecodeGzip() {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url("https://cdn.test/a.m3u8");
        MyOkhttpDataSource.applyHeaders(builder, java.util.Map.of("range", "bytes=0-"),
                java.util.Map.of(), java.util.Map.of("Accept-Encoding", "br"), null, null, true);
        assertNull(builder.build().header("Range"));
        assertNull(builder.build().header("Accept-Encoding"));
    }

    @Test public void uncheckedSourceHeadersDoNotFailTheRequest() {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url("https://cdn.test/a.m3u8");
        MyOkhttpDataSource.applyHeaders(builder,
                java.util.Map.of("Referer", "https://site.test/播放\r\n", "Bad Name", "x", " Origin ", "https://site.test"),
                java.util.Map.of(), java.util.Map.of(), null, null, true);
        okhttp3.Request request = builder.build();
        assertEquals("https://site.test/播放", request.header("Referer"));
        assertEquals("https://site.test", request.header("Origin"));
        assertNull(request.header("Bad Name"));
    }

    @Test public void paddedHeadersCannotOverrideSeekRangeOrDuplicateCredentials() {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url("https://cdn.test/movie");
        MyOkhttpDataSource.applyHeaders(builder, java.util.Map.of(" Cookie ", "old", " Range ", "bytes=0-"),
                java.util.Map.of("Cookie", "site"), java.util.Map.of("cookie ", "current", " Accept-Encoding ", "gzip"),
                "player", "bytes=500-", false);
        okhttp3.Request result = builder.build();
        assertEquals(java.util.List.of("bytes=500-"), result.headers("Range"));
        assertEquals(java.util.List.of("current"), result.headers("Cookie"));
        assertEquals(java.util.List.of("identity"), result.headers("Accept-Encoding"));
    }

    @Test public void missingHeaderValuesPreserveFallbacks() {
        okhttp3.Request.Builder builder = new okhttp3.Request.Builder().url("https://cdn.test/movie");
        java.util.Map<String, String> partial = new java.util.HashMap<>();
        partial.put(null, "ignored");
        partial.put("Referer", null);
        MyOkhttpDataSource.applyHeaders(builder, java.util.Map.of("Referer", "https://site.test"),
                partial, java.util.Map.of(), "player", null, true);
        assertEquals("https://site.test", builder.build().header("Referer"));
    }

    @Test public void ignoredRangeSkipsExactlyOnceEvenAcrossShortReads() throws Exception {
        byte[] media = new byte[10000];
        new java.util.Random(7).nextBytes(media);
        for (int code : new int[]{200, 206}) {
            int start = code == 206 ? 6201 : 0;
            java.io.InputStream stream = new java.io.ByteArrayInputStream(media, start, media.length - start) {
                @Override public int read(byte[] b, int off, int len) { return super.read(b, off, Math.min(47, len)); }
            };
            java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
            MyOkhttpDataSource.discardPrefix(stream, MyOkhttpDataSource.skipOffset(code, 6201), count::addAndGet);
            assertEquals(6201 - start, count.get());
            org.junit.Assert.assertArrayEquals(java.util.Arrays.copyOfRange(media, 6201, media.length), stream.readAllBytes());
        }
    }

    @Test public void ignoredRangeBeyondEndFailsInsteadOfPlayingFromZero() {
        org.junit.Assert.assertThrows(java.io.EOFException.class, () -> MyOkhttpDataSource.discardPrefix(
                new java.io.ByteArrayInputStream(new byte[17]), 18, ignored -> {}));
    }

    @Test public void ignoredRangeCannotSpinOnZeroByteReads() {
        java.io.InputStream stalled = new java.io.ByteArrayInputStream(new byte[1]) {
            @Override public int read(byte[] buffer, int offset, int length) { return 0; }
        };
        org.junit.Assert.assertThrows(java.io.IOException.class, () ->
                MyOkhttpDataSource.discardPrefix(stalled, 1, ignored -> org.junit.Assert.fail()));
    }
}
