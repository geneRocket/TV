package com.fongmi.android.tv.bean;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class DanmuTimeTest {
    @Test
    public void acceptsClockAndNumericFormats() {
        assertEquals(83.5f, DanmuTime.parse("01:23.500", false), 0.001f);
        assertEquals(3723.25f, DanmuTime.parse("1:02:03,250", true), 0.001f);
        assertEquals(5400f, DanmuTime.parse("90:00", false), 0f);
        assertEquals(1.25f, DanmuTime.parse("1250", true), 0f);
        assertEquals(1250f, DanmuTime.parse("1250", false), 0f);
    }

    @Test
    public void invalidSecondsFallBackToMillisecondsButZeroWins() {
        Map<String, String> item = new HashMap<>();
        item.put("time", "unknown");
        item.put("progress", "1250");
        assertEquals(1.25f, DanmuTime.first(item::get), 0f);
        item.put("videoTime", "2");
        assertEquals(2f, DanmuTime.first(item::get), 0f);
        item.put("time", "0");
        assertEquals(0f, DanmuTime.first(item::get), 0f);
    }

    @Test
    public void rejectsBadTimestampsInsteadOfMovingToStart() {
        for (String input : new String[]{null, "", " ", "-1", "NaN", "Infinity", "1e99", "1:60", "1:60:00", "1::2", "oops"})
            assertEquals(-1f, DanmuTime.parse(input, false), 0f);
        assertEquals(-1f, DanmuTime.first(key -> ""), 0f);
    }
}
