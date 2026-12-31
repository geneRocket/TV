package com.fongmi.android.tv.player;

import org.junit.Test;
import static org.junit.Assert.*;

public class MpvAudioTest {
    @Test public void raisingLoudnessNeverInvertsVolumeOrExceedsPlayerSetting() {
        for (double system : new double[]{0, 0.1, 0.5, 1}) {
            for (double player : new double[]{0, 0.25, 1}) {
                double lastVolume = 0, lastThreshold = 0;
                for (int level : new int[]{0, 1, 10, 50, 1000, 32768, Integer.MAX_VALUE}) {
                    double volume = MpvAudio.volume(level, system, player);
                    double threshold = MpvAudio.threshold(level, system, player);
                    assertTrue(volume >= lastVolume && volume <= player);
                    assertTrue(threshold >= lastThreshold && threshold <= 1);
                    lastVolume = volume;
                    lastThreshold = threshold;
                }
                assertEquals(player, lastVolume, 0);
            }
        }
    }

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

    @Test public void compressorAndSoftwareVolumeTogetherRespectFullScaleCeiling() {
        // At full scale a 20:1 hard-knee compressor outputs threshold^(1 - 1/20).
        for (int level : new int[]{0, 1, 10, 44, 45, 46, 50, 1000, 5000, 32768}) {
            for (double system : new double[]{0, 0.01, 0.25, 0.75, 1}) {
                for (double player : new double[]{0, 0.1, 0.5, 1}) {
                    double volume = MpvAudio.volume(level, system, player);
                    double compressed = Math.pow(MpvAudio.threshold(level, system, player), 19.0 / 20);
                    assertEquals(Math.min(level, 32768 * system * player),
                            compressed * volume * system * 32768, 1e-6);
                }
            }
        }
    }

    @Test public void increasingSystemVolumeTightensCompressionWithoutChangingPlayerVolume() {
        double previous = 1;
        for (int step = 1; step <= 100; step++) {
            double system = step / 100.0;
            double threshold = MpvAudio.threshold(1000, system, 0.75);
            assertTrue(threshold <= previous);
            assertEquals(0.75, MpvAudio.volume(1000, system, 0.75), 0);
            previous = threshold;
        }
        assertTrue(previous < 1);
    }
}
