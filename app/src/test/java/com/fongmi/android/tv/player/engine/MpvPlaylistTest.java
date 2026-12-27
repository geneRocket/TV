package com.fongmi.android.tv.player.engine;

import org.junit.Test;
import static org.junit.Assert.*;

public class MpvPlaylistTest {
    @Test public void rewritesSegmentsKeysAndNestedPlaylistsAgainstFinalUrl() {
        String input = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"../key\"\n#EXT-X-STREAM-INF:BANDWIDTH=10\nchild.m3u8\n#EXTINF:5,\nseg.ts\n";
        String output = MpvPlaylist.rewrite(input, "https://example.com/live/master.m3u8", u -> "local/" + u);
        assertTrue(output.contains("URI=\"local/https://example.com/key\""));
        assertTrue(output.contains("local/https://example.com/live/child.m3u8"));
        assertTrue(output.contains("local/https://example.com/live/seg.ts"));
    }

    @Test public void queryOnlySegmentsKeepThePlaylistPathInBothModes() throws Exception {
        String input = "#EXTM3U\n?segment=1&sig=a%2Fb\n";
        String base = "https://example.com/dir%20name/list.m3u8?old=1#fragment";
        String expected = "#EXTM3U\nlocal/https://example.com/dir%20name/list.m3u8?segment=1&sig=a%2Fb\n";
        assertEquals(expected, MpvPlaylist.rewrite(input, base, url -> "local/" + url));
        try (java.io.InputStream stream = MpvPlaylist.rewriteStream(new java.io.ByteArrayInputStream(
                input.getBytes(java.nio.charset.StandardCharsets.UTF_8)), base, url -> "local/" + url)) {
            assertEquals(expected, new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
