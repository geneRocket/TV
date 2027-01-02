package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.player.session.PlaybackItem;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodPreloadPolicyTest {
    private final VodPreloadPolicy policy = new VodPreloadPolicy();

    @Test public void waitsForContinuousPlaybackAndEnoughBufferOnlyOncePerEpisode() {
        assertFalse(policy.shouldStart(1, 0, 30000, 100000, 45000, true));
        assertFalse(policy.shouldStart(1, 14000, 44000, 59000, 59000, false));
        assertFalse(policy.shouldStart(1, 15000, 45000, 100000, 65000, true));
        assertFalse(policy.shouldStart(1, 30000, 60000, 100000, 64000, true));
        assertTrue(policy.shouldStart(1, 31000, 61000, 100000, 72000, true));
        assertFalse(policy.shouldStart(1, 32000, 62000, 100000, 74000, true));
        assertFalse(policy.shouldStart(2, 33000, 1000, 60000, 18000, true));
        assertTrue(policy.shouldStart(2, 48000, 16000, 60000, 30000, true));
    }

    @Test public void skipsUnknownLengthLongRemainingAndImminentEnd() {
        assertFalse(policy.shouldStart(1, 0, 0, 0, 0, true));
        assertFalse(policy.shouldStart(1, 20000, 20000, -1, 40000, true));
        assertFalse(policy.shouldStart(1, 21000, 21000, 200000, 40000, true));
        assertFalse(policy.shouldStart(1, 22000, 22000, 23000, 23000, true));
    }

    @Test public void onlyRemoteHttpVodIsEligible() {
        for (String url : new String[]{"rtsp://camera", "file:///test", "http://localhost/x", "http://127.0.0.1/proxy", "magnet:?xt=test"}) {
            assertFalse(VodPreloadPolicy.supports(item(url, false)));
        }
        assertFalse(VodPreloadPolicy.supports(item("https://media.example/live", true)));
        assertTrue(VodPreloadPolicy.supports(item("https://media.example/movie", false)));
    }

    private PlaybackItem item(String url, boolean live) {
        return new PlaybackItem("id", url, null, null, null, null, 0, live);
    }
}
