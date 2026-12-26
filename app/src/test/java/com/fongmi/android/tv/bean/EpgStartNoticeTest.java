package com.fongmi.android.tv.bean;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class EpgStartNoticeTest {
    private final EpgData program = new EpgData();
    private final long now = 1_780_000_000_000L;

    @Test
    public void missingOrStartedProgramDoesNotBlockReplay() {
        assertEquals(0, program.minutesUntilStart(now));
        program.setStartTime(now - 1);
        assertEquals(0, program.minutesUntilStart(now));
        program.setStartTime(now);
        assertEquals(0, program.minutesUntilStart(now));
    }

    @Test
    public void remainingMinutesRoundUpUntilAirtime() {
        program.setStartTime(now + 60_001);
        assertEquals(2, program.minutesUntilStart(now));
        assertEquals(1, program.minutesUntilStart(now + 1));
        assertEquals(1, program.minutesUntilStart(now + 60_000));
        assertEquals(0, program.minutesUntilStart(now + 60_001));
    }
}
