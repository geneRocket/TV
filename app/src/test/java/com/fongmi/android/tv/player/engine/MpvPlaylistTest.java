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
}
