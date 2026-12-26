package com.fongmi.android.tv.ui.dialog;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SeekTimeTest {
    @Test
    public void acceptsShortAndPaddedTimes() {
        assertEquals(0L, SeekTime.parse("0", 1));
        assertEquals(5000L, SeekTime.parse("5", 6000));
        assertEquals(65000L, SeekTime.parse("105", 65001));
        assertEquals(5025000L, SeekTime.parse("１２３４５", 5025001));
        assertEquals(5025000L, SeekTime.parse("012345", 5025001));
        assertEquals(359999000L, SeekTime.parse("995959", 360000000));
    }

    @Test
    public void rejectsMalformedTimesAndEndOfMedia() {
        for (String input : new String[]{null, "", "-1", "1:20", "60", "6000", "016001", "1000000"})
            assertEquals(-1L, SeekTime.parse(input, Long.MAX_VALUE));
        assertEquals(-1L, SeekTime.parse("0", -1));
        assertEquals(-1L, SeekTime.parse("0", 0));
        assertEquals(-1L, SeekTime.parse("100", 60000));
        assertEquals(-1L, SeekTime.parse("101", 60000));
    }
}
