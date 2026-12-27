package com.fongmi.android.tv.api.config;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DepotTraversalTest {
    private static final String ROOT = "{\"urls\":[{\"url\":\"B\"},{\"url\":\"B\"},{\"url\":\"C\"}]}";
    private static final String BACK = "{\"urls\":[{\"url\":\"A\"}]}";

    @Test public void vodSkipsCyclesAndRegistersFirstOccurrenceInOrder() throws Throwable {
        List<String> reads = new ArrayList<>();
        List<String> registered = new ArrayList<>();
        ConfigJsonLoader loader = new ConfigJsonLoader(url -> {
            reads.add(url);
            if (url.equals("A")) return ROOT;
            if (url.equals("B")) return BACK;
            return "{}";
        }, object -> {}, entry -> registered.add(entry.getUrl()));
        loader.load("A", 0);
        assertEquals(Arrays.asList("A", "B", "C"), reads);
        assertEquals(Arrays.asList("B", "C"), registered);
    }

    @Test public void liveSkipsBackEdgeAndAcceptsTextFallbackOnEveryReload() throws Throwable {
        List<String> reads = new ArrayList<>();
        LiveConfigLoader loader = new LiveConfigLoader(url -> {
            reads.add(url);
            return url.equals("B") ? BACK : "playlist";
        }, entry -> {}, (url, text) -> assertEquals("playlist", text));
        for (int i = 0; i < 2; i++) {
            reads.clear();
            LiveConfigLoader.Payload payload = loader.resolvePayload("A", ROOT, 0);
            assertEquals("C", payload.url);
            assertEquals("playlist", payload.text);
            assertEquals(Arrays.asList("B", "C"), reads);
        }
    }

    @Test public void depthLimitStopsBeforeFetchingChildren() {
        List<String> reads = new ArrayList<>();
        ConfigJsonLoader loader = new ConfigJsonLoader(url -> {
            reads.add(url);
            return ROOT;
        }, object -> {}, entry -> {});
        assertThrows(IllegalStateException.class, () -> loader.load("A", 5));
        assertEquals(Arrays.asList("A"), reads);
        reads.clear();
        LiveConfigLoader live = new LiveConfigLoader(url -> {
            reads.add(url);
            return BACK;
        }, entry -> {}, (url, text) -> {});
        assertThrows(IllegalStateException.class, () -> live.resolvePayload("A", ROOT, 5));
        assertTrue(reads.isEmpty());
    }

    @Test public void cancelledReadDoesNotOpenAnotherMirror() {
        List<String> reads = new ArrayList<>();
        ConfigJsonLoader loader = new ConfigJsonLoader(url -> {
            reads.add(url);
            throw new CancellationException();
        }, object -> {}, entry -> {});
        assertThrows(CancellationException.class, () -> loader.resolve(
                com.google.gson.JsonParser.parseString(ROOT).getAsJsonObject(), 0));
        assertEquals(Arrays.asList("B"), reads);
    }

    @Test public void invalidAndRepeatedMirrorsAreNotRegisteredOrRequested() throws Throwable {
        List<String> registered = new ArrayList<>();
        List<String> reads = new ArrayList<>();
        ConfigJsonLoader loader = new ConfigJsonLoader(url -> {
            reads.add(url);
            return "{\"sites\":[]}";
        }, ConfigPayloadValidator::vod, entry -> registered.add(entry.getUrl()));
        loader.resolve(com.google.gson.JsonParser.parseString(
                "{\"urls\":[{\"url\":false},{\"url\":\" \"},{\"url\":\" B \"},{\"url\":\"B\"}]}").getAsJsonObject(), 0);
        assertEquals(Arrays.asList("B"), registered);
        assertEquals(registered, reads);
    }
}
