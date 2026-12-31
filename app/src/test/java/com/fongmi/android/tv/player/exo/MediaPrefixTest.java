package com.fongmi.android.tv.player.exo;

import androidx.media3.common.MimeTypes;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.Assert.*;

public class MediaPrefixTest {
    private void verify(String expected, byte[] bytes, String header, int chunk) throws IOException {
        ByteArrayInputStream input = new ByteArrayInputStream(bytes);
        MediaPrefix prefix = new MediaPrefix((buffer, offset, length) ->
                input.read(buffer, offset, Math.min(chunk, length)));
        assertEquals(expected, prefix.sniff(header));
        assertTrue(bytes.length - input.available() <= 4096);
        ByteArrayOutputStream replay = new ByteArrayOutputStream();
        byte[] buffer = new byte[37];
        int count;
        while ((count = prefix.read(buffer, 2, 29)) != -1) replay.write(buffer, 2, count);
        assertArrayEquals(bytes, replay.toByteArray());
    }

    @Test public void hlsWithBomAndMisleadingTypeSurvivesOneByteReads() throws IOException {
        verify(MimeTypes.APPLICATION_M3U8, "\uFEFF#EXTM3U\n#EXT-X-VERSION:3\n".getBytes(StandardCharsets.UTF_8),
                "video/mp4", 1);
    }

    @Test public void fragmentedXmlUsesRootElement() throws IOException {
        verify(MimeTypes.APPLICATION_MPD, "<?xml version=\"1.0\"?>\n<!-- test -->\n<MPD xmlns=\"dash\">"
                .getBytes(StandardCharsets.UTF_8), "text/plain", 1);
        verify(MimeTypes.APPLICATION_SS, "<SmoothStreamingMedia MajorVersion=\"2\">"
                .getBytes(StandardCharsets.UTF_8), "text/xml", 3);
    }

    @Test public void progressiveStreamIgnoresMisleadingPlaylistHeader() throws IOException {
        byte[] body = new byte[65536];
        new Random(123).nextBytes(body);
        body[0] = 0;
        verify(MediaPrefix.PROGRESSIVE, body, MimeTypes.APPLICATION_M3U8, 8192);
    }

    @Test public void binaryLiveStreamDoesNotWaitForFullProbe() throws IOException {
        MediaPrefix prefix = new MediaPrefix((buffer, offset, length) -> {
            if (offset != 0) throw new AssertionError("waiting for the next packet");
            buffer[0] = 0x47;
            return 1;
        });
        assertEquals(MediaPrefix.PROGRESSIVE, prefix.sniff(""));
    }

    @Test public void longPreambleStaysBoundedAndUsesManifestType() throws IOException {
        verify(MimeTypes.APPLICATION_MPD, ("<!--" + "x".repeat(5000) + "--><MPD/>")
                .getBytes(StandardCharsets.UTF_8), "application/dash+xml; charset=UTF-8", 8192);
        verify(MediaPrefix.PROGRESSIVE, " ".repeat(10000).getBytes(StandardCharsets.UTF_8), "", 8192);
    }

    @Test public void errorDocumentsNeverReachTheExtractor() {
        assertThrows(IOException.class, () -> verify("", new byte[0], "", 1));
        for (String page : new String[]{"<!DOCTYPE html><html>", "<html>#EXTM3U</html>"}) {
            assertThrows(MediaPrefix.HtmlResponseException.class, () -> verify("", page.getBytes(StandardCharsets.UTF_8),
                    MimeTypes.APPLICATION_M3U8, 1));
        }
    }

    @Test public void fragmentedProxyPlaylistWithBlankLinesBeatsBinaryHeader() throws IOException {
        verify(MimeTypes.APPLICATION_M3U8, "\r\n  #EXTM3U\n#EXTINF:5,\nsegment.ts".getBytes(StandardCharsets.UTF_8),
                "application/octet-stream", 1);
    }

    @Test public void namespacedDashOverridesHlsHeader() throws IOException {
        verify(MimeTypes.APPLICATION_MPD, "<!--relay--><dash:MPD xmlns:dash='urn:mpeg:dash'/>"
                .getBytes(StandardCharsets.UTF_8), MimeTypes.APPLICATION_M3U8, 2);
    }

    @Test public void htmlWithMultilineDoctypeIsRejectedEarly() {
        assertThrows(MediaPrefix.HtmlResponseException.class, () -> verify("",
                "<!DOCTYPE\r\n html><html>Login</html>".getBytes(StandardCharsets.UTF_8), "video/mp4", 1));
    }
}
