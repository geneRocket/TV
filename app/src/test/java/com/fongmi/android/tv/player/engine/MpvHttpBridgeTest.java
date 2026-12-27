package com.fongmi.android.tv.player.engine;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.assertEquals;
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
        assertTrue(MpvHttpBridge.shouldForwardHeader("X-Token", false, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Cookie", false, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Authorization", false, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Host", true, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Range", true, false));
    }

    @Test public void keepsRelativeDashAndNonHttpSourcesNative() {
        assertTrue(MpvHttpBridge.supports("https://cdn.test/live.m3u8", null));
        assertFalse(MpvHttpBridge.supports("https://cdn.test/live.MPD?token=1", null));
        assertFalse(MpvHttpBridge.supports("https://cdn.test/live", "application/dash+xml"));
        assertFalse(MpvHttpBridge.supports("rtsp://cdn.test/live", null));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Accept-Encoding", true, false));
        assertFalse(MpvHttpBridge.shouldForwardHeader("Content-Length", true, false));
    }

    @Test public void stopCancelsBlockedUpstreamAndKeepsSegmentRange() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (ServerSocket server = new ServerSocket(0, 1, local)) {
            server.setSoTimeout(5000);
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/a.ts?key=abc";
            MpvHttpBridge bridge = new MpvHttpBridge(url, Map.of("Range", "bytes=0-"));
            URI uri = URI.create(bridge.wrap(url));
            try (Socket player = new Socket(local, uri.getPort())) {
                assertTrue(uri.getPath().endsWith(".ts"));
                String request = "GET " + uri.getPath() + " HTTP/1.1\r\nHost: 127.0.0.1\r\nRange: bytes=10-\r\n\r\n";
                player.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                try (Socket upstream = server.accept()) {
                    upstream.setSoTimeout(5000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            upstream.getInputStream(), StandardCharsets.US_ASCII));
                    assertEquals("GET /a.ts?key=abc HTTP/1.1", reader.readLine());
                    boolean range = false;
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) {
                        if (line.equalsIgnoreCase("Range: bytes=10-")) range = true;
                    }
                    assertTrue(range);
                    bridge.stop();
                    assertEquals(-1, reader.read());
                }
            } finally {
                bridge.stop();
            }
        }
    }
}
