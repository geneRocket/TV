package com.fongmi.android.tv.player.engine;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MpvHttpBridgeTest {

    @Test
    public void stripsAuthAndRefererForCrossOriginSubtitles() {
        assertFalse(MpvHttpBridge.shouldForwardHeader("Authorization", false, true));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Cookie", false, true));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Referer", false, true));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Origin", false, true));
        assertTrue(MpvHttpBridge.shouldForwardHeader("User-Agent", false, true));
    }

    @Test
    public void allowsHeadersForSameOriginSubtitlesAndMedia() {
        assertTrue(MpvHttpBridge.shouldForwardHeader("Authorization", true, true));
        assertTrue(MpvHttpBridge.shouldForwardHeader("Cookie", true, true));
        assertTrue(MpvHttpBridge.shouldForwardHeader("Referer", true, true));
        assertTrue(MpvHttpBridge.shouldForwardHeader("Referer", false, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Authorization", false, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Host", true, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Range", true, false));
    }
}
