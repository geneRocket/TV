package com.fongmi.android.tv.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class MpvAudioTest {
    @Test public void loudnessUsesBothSystemAndPlayerVolume() {
        assertEquals(Math.pow(0.1220703125, 20.0 / 19), MpvAudio.threshold(1000, 0.5, 0.5), 0.000001);
    }
    @Test public void changingTheCeilingKeepsTheChosenVolume() {
        assertEquals(0.5, MpvAudio.volume(1000, 0.5, 0.5), 0.0);
        assertEquals(0.5, MpvAudio.volume(2000, 0.5, 0.5), 0.0);
        assertTrue(MpvAudio.threshold(1000, 0.5, 0.5) < MpvAudio.threshold(2000, 0.5, 0.5));
    }
    @Test public void muteAndVeryLowLoudnessAreRespected() {
        assertEquals(0.0, MpvAudio.volume(0, 1.0, 1.0), 0.0);
        assertEquals(0.0, MpvAudio.volume(0, 0.0, 1.0), 0.0);
        assertTrue(MpvAudio.volume(1, 1.0, 1.0) < 1.0);
        assertEquals(0.5, MpvAudio.volume(1000, 0.25, 0.5), 0.000001);
    }
    @Test public void thresholdStaysInCompressorRange() {
        assertEquals(1.0, MpvAudio.threshold(1000, 0, 1), 0);
        assertEquals(0.00097563, MpvAudio.threshold(0, 1, 1), 0.00000001);
        assertEquals(1.0, MpvAudio.threshold(100000, 1, 1), 0);
    }
}
