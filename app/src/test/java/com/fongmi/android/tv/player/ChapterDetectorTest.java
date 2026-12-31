package com.fongmi.android.tv.player;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ChapterDetectorTest {
    @Test public void skipsContiguousChaptersButKeepsUnlabelledGaps() {
        List<MediaChapter> chapters = java.util.Arrays.asList(
                new MediaChapter("前情", 15_000, 30_000),
                new MediaChapter("OP", 30_000, 90_000),
                new MediaChapter("ED", 800_000, 860_000),
                new MediaChapter("下集预告", 860_000, 900_000));
        assertEquals(0, ChapterDetector.openingAtPosition(chapters, 5_000, 900_000));
        assertEquals(90_000, ChapterDetector.openingAtPosition(chapters, 16_000, 900_000));
        assertEquals(100_000, ChapterDetector.findEndingOffsetMs(chapters, 900_000));
        assertEquals(0, ChapterDetector.findEndingOffsetMs(chapters, 960_000));
    }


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
    public void detectsTraditionalChineseAndRecapChapterNames() {
        String json = "["
                + "{\"title\":\"片頭曲\",\"time\":0.0},"
                + "{\"title\":\"正片\",\"time\":90.0},"
                + "{\"title\":\"下集預告\",\"time\":2520.0}"
                + "]";
        long durationMs = 2600_000L;
        List<MediaChapter> chapters = ChapterDetector.parseMpvChapters(json, durationMs);
        assertEquals(90_000L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(80_000L, ChapterDetector.findEndingOffsetMs(chapters, durationMs));
    }

    @Test
    public void ignoresRegularChapters() {
        String json = "[{\"title\":\"Chapter 1\",\"time\":0.0},{\"title\":\"Chapter 2\",\"time\":600.0}]";
        List<MediaChapter> chapters = ChapterDetector.parseMpvChapters(json, 1200_000L);
        assertEquals(0L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(0L, ChapterDetector.findEndingOffsetMs(chapters, 1200_000L));
        assertTrue(ChapterDetector.parseMpvChapters("invalid", 1000L).isEmpty());
    }

    @Test
    public void parsesExoChapterFramesAndDetectsOpeningEnding() {
        androidx.media3.extractor.metadata.id3.ChapterFrame op = new androidx.media3.extractor.metadata.id3.ChapterFrame(
                "ch1", 0, 85_000, -1, -1,
                new androidx.media3.extractor.metadata.id3.Id3Frame[]{
                        new androidx.media3.extractor.metadata.id3.TextInformationFrame("TIT2", null, java.util.Collections.singletonList("Opening"))
                });
        androidx.media3.extractor.metadata.id3.ChapterFrame ed = new androidx.media3.extractor.metadata.id3.ChapterFrame(
                "Ending", 1_300_000, 1_400_000, -1, -1,
                new androidx.media3.extractor.metadata.id3.Id3Frame[0]);
        androidx.media3.common.Metadata metadata = new androidx.media3.common.Metadata(ed, op);

        List<MediaChapter> chapters = ChapterDetector.parseExoChapters(metadata, 1_400_000L);
        assertEquals(2, chapters.size());
        assertEquals("Opening", chapters.get(0).getTitle());
        assertEquals(85_000L, ChapterDetector.findOpeningEndMs(chapters));
        assertEquals(100_000L, ChapterDetector.findEndingOffsetMs(chapters, 1_400_000L));
    }

    @Test
    public void preservesColdOpenAndSkipsOnlyInsideIntro() {
        List<MediaChapter> items = java.util.Arrays.asList(
                new MediaChapter("剧情", 0, 60_000), new MediaChapter("片头", 60_000, 150_000));
        assertEquals(0L, ChapterDetector.openingAtPosition(items, 1_000, 900_000));
        assertEquals(150_000L, ChapterDetector.openingAtPosition(items, 60_000, 900_000));
        assertEquals(0L, ChapterDetector.openingAtPosition(items, 150_000, 900_000));
        assertEquals(0L, ChapterDetector.openingAtPosition(items, 70_000, 0));
    }

    @Test
    public void protectsUndelimitedIntrosShortExtrasAndPostCreditsScenes() {
        List<MediaChapter> intro = java.util.Collections.singletonList(new MediaChapter("OP", 0, 900_000));
        assertEquals(0L, ChapterDetector.openingAtPosition(intro, 1_000, 900_000));
        List<MediaChapter> items = java.util.Arrays.asList(
                new MediaChapter("Credits", 800_000, 850_000), new MediaChapter("彩蛋", 850_000, 900_000));
        assertEquals(0L, ChapterDetector.findEndingOffsetMs(items, 900_000));
        assertEquals(0L, ChapterDetector.findEndingOffsetMs(java.util.Collections.singletonList(
                new MediaChapter("ED", 10_000, 90_000)), 90_000));
        assertEquals(100_000L, ChapterDetector.findEndingOffsetMs(java.util.Collections.singletonList(
                new MediaChapter("片尾曲", 800_000, 900_000)), 900_000));
    }

    @Test public void mpvUsesChronologicalBoundariesEvenWhenUnsorted() {
        List<MediaChapter> items = ChapterDetector.parseMpvChapters(
                "[{\"time\":12},{\"time\":0,\"title\":\"OP\"},{\"time\":90,\"title\":\"ED\"}]", 100000);
        assertEquals(12000, ChapterDetector.openingAtPosition(items, 1000, 100000));
        assertEquals(10000, ChapterDetector.findEndingOffsetMs(items, 100000));
    }

    @Test public void malformedMpvEntriesKeepValidBoundaries() {
        List<MediaChapter> items = ChapterDetector.parseMpvChapters(
                "[{\"time\":null},{\"time\":\"bad\"},{\"time\":0,\"title\":\"OP\"},"
                        + "{\"time\":12.5,\"title\":{}},{\"time\":90,\"title\":\"ED\"}]", 100000);
        assertEquals(12500, ChapterDetector.openingAtPosition(items, 1000, 100000));
        assertEquals(10000, ChapterDetector.findEndingOffsetMs(items, 100000));
    }

    @Test public void protectsNamedPostCreditsScenesBeforePreview() {
        for (String title : new String[]{"Post-Credits Scene", "Mid Credits Scene", "片尾彩蛋", "After Credits"}) {
            List<MediaChapter> items = java.util.Arrays.asList(new MediaChapter("ED", 80000, 90000),
                    new MediaChapter(title, 90000, 98000), new MediaChapter("Preview", 98000, 100000));
            assertEquals(title, 2000, ChapterDetector.findEndingOffsetMs(items, 100000));
        }
    }
}
