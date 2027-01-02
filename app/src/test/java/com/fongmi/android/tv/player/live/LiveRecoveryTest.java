package com.fongmi.android.tv.player.live;

import androidx.media3.common.PlaybackException;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LiveRecoveryTest {

    @Test
    public void parseAndFlagErrorsDoNotPenalizeLineOrHost() {
        SourceHealthRegistry health = SourceHealthRegistry.get();
        health.clear();
        LiveRecovery recovery = new LiveRecovery();
        Channel channel = new Channel();
        String url = "https://live-parse.example/ch1.m3u8";
        channel.setUrls(Arrays.asList(url));
        assertTrue(recovery.beginChannel(channel, false));
        recovery.load(channel, Runnable::run);

        for (int i = 0; i < 3; i++) {
            recovery.failed(ErrorEvent.parse());
            recovery.failed(ErrorEvent.flag());
        }

        assertEquals(0, health.failures(url));
        assertEquals(0, health.failures(SourceHealthRegistry.hostKey(url)));
    }

    @Test
    public void badHttpStatusPenalizesLineWithoutPoisoningSharedHost() {
        SourceHealthRegistry health = SourceHealthRegistry.get();
        health.clear();
        LiveRecovery recovery = new LiveRecovery();
        Channel channel = new Channel();
        String url = "https://live-shared.example/missing.m3u8";
        channel.setUrls(Arrays.asList(url));
        assertTrue(recovery.beginChannel(channel, false));
        recovery.load(channel, Runnable::run);

        ErrorEvent http404 = ErrorEvent.url(0, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS);
        for (int i = 0; i < 3; i++) recovery.failed(http404);

        assertTrue(health.isCircuitOpen(url));
        assertFalse(health.isCircuitOpen(SourceHealthRegistry.hostKey(url)));
    }

    @Test
    public void advanceSkipsDuplicateUrls() {
        SourceHealthRegistry health = SourceHealthRegistry.get();
        health.clear();
        LiveRecovery recovery = new LiveRecovery();
        Channel channel = new Channel();
        channel.setUrls(Arrays.asList("https://dup.example/a.m3u8", "https://dup.example/a.m3u8", "https://dup.example/b.m3u8"));
        channel.setLine(0);
        assertTrue(recovery.advance(channel));
        assertEquals(2, channel.getLine());
        assertFalse(recovery.advance(channel));
    }

    @Test
    public void decoderFailureDoesNotBlameNetwork() {
        SourceHealthRegistry health = SourceHealthRegistry.get();
        health.clear();
        Channel channel = new Channel();
        String url = "https://shared.example/live";
        channel.setUrls(Arrays.asList(url));
        LiveRecovery recovery = new LiveRecovery();
        recovery.load(channel, Runnable::run);
        recovery.failed(ErrorEvent.url(0, PlaybackException.ERROR_CODE_DECODING_FAILED));
        assertEquals(0, health.failures(url));
        assertEquals(0, health.failures(SourceHealthRegistry.hostKey(url)));
    }

    @Test public void lineLabelBeforeHeadersDoesNotTruncateDollarInsideCookie() {
        Channel channel = new Channel();
        String url = "https://live.example/playlist.m3u8";
        channel.setUrls(Arrays.asList(url + "$HD@Cookie=session=abc$xyz", url + "@User-Agent=TV$SD"));
        assertEquals(url + "@Cookie=session=abc$xyz", channel.getLineUrl(0));
        assertEquals(url + "@User-Agent=TV", channel.getLineUrl(1));
    }

    private static Channel lines(String... urls) {
        Channel channel = new Channel();
        channel.setUrls(Arrays.asList(urls));
        return channel;
    }

    @Test public void stablePlaybackOnlyProbesTwoDirectLinesPerNeighbor() {
        SourceHealthRegistry.get().clear();
        LiveRecovery recovery = new LiveRecovery();
        Channel active = lines("https://test/current");
        Channel before = lines("https://test/current", "https://test/b", "https://test/c", "https://test/d");
        Channel after = lines("rtsp://test/live", "https://test/b", "https://test/e", "https://test/f");
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        recovery.probeNeighbors(Arrays.asList(before, active, after), active, queued::add);
        assertEquals(4, queued.size());
        assertEquals(0, before.getLine());
        assertEquals(0, after.getLine());
    }

    @Test public void neighborProbeSkipsSingleLineParsingAndOffscreenGroups() {
        LiveRecovery recovery = new LiveRecovery();
        Channel active = lines("https://test/current");
        Channel before = lines("https://test/only");
        Channel after = lines("https://test/one", "https://test/two");
        after.setParse(1);
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        recovery.probeNeighbors(Arrays.asList(before, active, after), active, queued::add);
        after.setParse(0);
        recovery.probeNeighbors(Arrays.asList(before, after), active, queued::add);
        assertTrue(queued.isEmpty());
    }
}
