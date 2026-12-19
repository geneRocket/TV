package com.fongmi.android.tv.player;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ChapterDetectorTest {

    @Test
    public void parsesChaptersAndDetectsOpeningAndEnding() {
        String json = "["
                + "{\"title\":\"Opening (OP)\",\"time\":0.0},"
                + "{\"title\":\"Main Episode\",\"time\":90.0},"
                + "{\"title\":\"Ending Credits\",\"time\":1320.0}"
                + "]";
        long durationMs = 1440_000L;
        List<MediaChapter> chapters = ChapterDetector.parseMpvChapters(json, durationMs);
        assertEquals(3, chapters.size());
        assertEquals(90_000L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(120_000L, ChapterDetector.findEndingOffsetMs(chapters, durationMs));
    }

    @Test
    public void detectsChineseChapterNames() {
        String json = "["
                + "{\"title\":\"片头曲\",\"time\":5.0},"
                + "{\"title\":\"正片\",\"time\":95.0},"
                + "{\"title\":\"片尾\",\"time\":2500.0}"
                + "]";
        long durationMs = 2600_000L;
        List<MediaChapter> chapters = ChapterDetector.parseMpvChapters(json, durationMs);
        assertEquals(95_000L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(100_000L, ChapterDetector.findEndingOffsetMs(chapters, durationMs));
    }

    @Test
    public void ignoresRegularChapters() {
        String json = "[{\"title\":\"Chapter 1\",\"time\":0.0},{\"title\":\"Chapter 2\",\"time\":600.0}]";
        List<MediaChapter> chapters = ChapterDetector.parseMpvChapters(json, 1200_000L);
        assertEquals(0L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(0L, ChapterDetector.findEndingOffsetMs(chapters, 1200_000L));
        assertTrue(ChapterDetector.parseMpvChapters("invalid", 1000L).isEmpty());
    }
}
