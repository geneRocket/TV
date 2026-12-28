package com.fongmi.android.tv.player.engine;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MpvPlayerEngineTest {
    @Test public void decoderFrameDroppingStartsAtTwoAndAHalfTimesSpeed() {
        assertEquals("vo", MpvPlayerEngine.frameDropForSpeed(1f));
        assertEquals("vo", MpvPlayerEngine.frameDropForSpeed(2.25f));
        assertEquals("decoder+vo", MpvPlayerEngine.frameDropForSpeed(2.5f));
        assertEquals("decoder+vo", MpvPlayerEngine.frameDropForSpeed(3f));
        assertEquals("decoder+vo", MpvPlayerEngine.frameDropForSpeed(5f));
    }
}
