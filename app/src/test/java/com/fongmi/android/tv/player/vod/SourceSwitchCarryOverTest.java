package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Sub;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class SourceSwitchCarryOverTest {

    @Test
    public void appliesSpeedScaleAndSkipMarkersToTargetHistory() {
        History oldHistory = new History();
        oldHistory.setSpeed(1.5f);
        oldHistory.setScale(2);
        oldHistory.setOpening(90_000L);
        oldHistory.setEnding(120_000L);

        SourceSwitchCarryOver carryOver = SourceSwitchCarryOver.capture(oldHistory, null);

        History nextHistory = new History();
        carryOver.applyToHistory(nextHistory);

        assertEquals(1.5f, nextHistory.getSpeed(), 0.001f);
        assertEquals(2, nextHistory.getScale());
        assertEquals(90_000L, nextHistory.getOpening());
        assertEquals(120_000L, nextHistory.getEnding());
    }

    @Test
    public void doesNotOverwriteExistingSkipMarkersOnTargetHistory() {
        History oldHistory = new History();
        oldHistory.setOpening(90_000L);
        oldHistory.setEnding(120_000L);
        SourceSwitchCarryOver carryOver = SourceSwitchCarryOver.capture(oldHistory, null);

        History nextHistory = new History();
        nextHistory.setOpening(60_000L);
        nextHistory.setEnding(100_000L);
        carryOver.applyToHistory(nextHistory);

        assertEquals(60_000L, nextHistory.getOpening());
        assertEquals(100_000L, nextHistory.getEnding());
    }

    @Test
    public void carriesOverNormalSpeedToTargetHistory() {
        History oldHistory = new History();
        oldHistory.setSpeed(1.0f);
        SourceSwitchCarryOver carryOver = SourceSwitchCarryOver.capture(oldHistory, null);

        History nextHistory = new History();
        nextHistory.setSpeed(2.0f);
        carryOver.applyToHistory(nextHistory);

        assertEquals(1.0f, nextHistory.getSpeed(), 0.001f);
    }
}
