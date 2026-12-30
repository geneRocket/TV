package com.fongmi.android.tv.player.vod;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class VodHistoryPolicyTest {

    @Test
    public void switchingWithoutAnEpisodePrefersActualProgress() {
        assertEquals(120_000, VodHistoryPolicy.fallbackPosition(120_000, 480_000));
        assertEquals(480_000, VodHistoryPolicy.fallbackPosition(0, 480_000));
        assertEquals(480_000, VodHistoryPolicy.fallbackPosition(-1, 480_000));
        assertEquals(0, VodHistoryPolicy.fallbackPosition(0, -1));
    }

    @Test
    public void finishedVideoStartsOver() {
        assertEquals(0, VodHistoryPolicy.resumePosition(600_000, 600_000, 0));
        assertEquals(0, VodHistoryPolicy.resumePosition(596_000, 600_000, 0));
        assertEquals(0, VodHistoryPolicy.resumePosition(600_000, 600_000, 90_000));
    }

    @Test
    public void unfinishedVideoResumes() {
        assertEquals(43 * 60000, VodHistoryPolicy.resumePosition(43 * 60000, 45 * 60000, 3 * 60000));
        assertEquals(590_000, VodHistoryPolicy.resumePosition(590_000, 600_000, 0));
        assertEquals(500_000, VodHistoryPolicy.resumePosition(500_000, 600_000, 90_000));
        // A series marker longer than half of a short episode is ignored.
        assertEquals(50_000, VodHistoryPolicy.resumePosition(50_000, 100_000, 90_000));
        assertEquals(1_000, VodHistoryPolicy.resumePosition(1_000, 0, 90_000));
    }

    @Test public void shortClipsKeepRealProgressAndNegativeOffsetsNeverReachThePlayer() {
        assertEquals(2_000, VodHistoryPolicy.resumePosition(2_000, 4_000, 0));
        assertEquals(0, VodHistoryPolicy.resumePosition(3_900, 4_000, 0));
        assertEquals(0, VodHistoryPolicy.resumePosition(-1, 0, 0));
    }
}
