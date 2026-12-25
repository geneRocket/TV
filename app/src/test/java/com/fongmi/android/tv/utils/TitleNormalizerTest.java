package com.fongmi.android.tv.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TitleNormalizerTest {

    @Test
    public void stripsModernQualityAndEditionSuffixesInHistoryKeys() {
        String base = TitleNormalizer.normalizeHistoryKey("流浪地球2", null);
        assertEquals(base, TitleNormalizer.normalizeHistoryKey("流浪地球2 4K HDR10+", null));
        assertEquals(base, TitleNormalizer.normalizeHistoryKey("流浪地球2 杜比视界 高码率 60帧", null));
        assertEquals(base, TitleNormalizer.normalizeHistoryKey("流浪地球2 BluRay Remux HEVC", null));
        assertEquals(base, TitleNormalizer.normalizeHistoryKey("流浪地球2 导演剪辑版 WEB-DL", null));
        assertEquals(base, TitleNormalizer.normalizeHistoryKey("流浪地球2 蓝光原盘 杜比全景声", null));
    }

    @Test
    public void stripsBracketedYearAndQualityForSearchTitles() {
        assertEquals("dune part two", TitleNormalizer.normalizeSearchTitle("Dune: Part Two (2024) 2160p WEB-DL HDR10+", null));
        assertEquals("流浪地球2", TitleNormalizer.stripSearchMetadata("流浪地球2（2023）4K 杜比视界"));
    }

    @Test
    public void handlesNullAndBlankInputs() {
        assertEquals("", TitleNormalizer.stripSearchMetadata(null));
        assertEquals("", TitleNormalizer.normalizeSearchTitle(null, null));
        assertEquals("", TitleNormalizer.normalizeHistoryKey("", null));
        assertEquals("", TitleNormalizer.normalizeHistoryKey("   ", null));
    }
}
