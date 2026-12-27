package com.fongmi.android.tv.player.engine;

import org.junit.Test;
import static org.junit.Assert.*;

public class MpvPropertiesTest {
    @Test public void cachesPlaybackPropertiesWithoutNativeReads() {
        MpvProperties values = new MpvProperties();
        values.reset(12000);
        values.setDouble("time-pos", 15.25);
        values.setDouble("duration", 60.5);
        values.setDouble("demuxer-cache-time", 20.0);
        values.setLong("width", 1920);
        values.setLong("height", 1080);
        assertEquals(15250, values.position);
        assertEquals(60500, values.duration);
        assertEquals(20000, values.buffered);
        assertEquals(1920, values.width);
        assertEquals(1080, values.height);
    }
    @Test public void waitsForPlaybackRestartBeforeReady() {
        MpvProperties values = new MpvProperties();
        values.reset(0);
        assertEquals(EnginePhase.BUFFERING, values.phase(true));
        values.started = true;
        assertEquals(EnginePhase.READY, values.phase(true));
        values.buffering = true;
        assertEquals(EnginePhase.BUFFERING, values.phase(true));
        assertEquals(EnginePhase.PAUSED, values.phase(false));
    }
    @Test public void resetClearsOldMediaProperties() {
        MpvProperties values = new MpvProperties();
        values.setDouble("duration", 90);
        values.setLong("width", 1920);
        values.reset(7000);
        assertEquals(7000, values.position);
        assertEquals(-9223372036854775807L, values.duration);
        assertEquals(0, values.width);
    }

    @Test public void seekDoesNotRetainCacheProgressFromOldPosition() {
        MpvProperties values = new MpvProperties();
        values.setDouble("demuxer-cache-time", 180);
        values.seek(5000);
        assertEquals(5000, values.buffered);
        values.seek(-1);
        assertEquals(0, values.position);
        assertEquals(0, values.buffered);
    }
}
