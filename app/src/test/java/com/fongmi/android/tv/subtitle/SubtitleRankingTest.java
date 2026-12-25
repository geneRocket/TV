package com.fongmi.android.tv.subtitle;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SubtitleRankingTest {

    @Test
    public void simplifiesTraditionalChineseAndModernReleaseTags() {
        assertEquals("沙丘2", SubtitleRanking.simplify("沙丘2 第03話 4K 杜比視界"));
        assertEquals("Dune Part Two", SubtitleRanking.simplify("Dune Part Two S01E02 2160p Remux HDR10+"));
        assertEquals("流浪地球2", SubtitleRanking.simplify("流浪地球2 60fps 高码率"));
    }

    @Test
    public void scoresExactAndSimplifiedMatchesAheadOfUnrelated() {
        assertEquals(0, SubtitleRanking.score("Dune.Part.Two", "Dune Part Two"));
        assertEquals(3, SubtitleRanking.score("沙丘2 官方中字", "沙丘2 第01話"));
        assertEquals(4, SubtitleRanking.score("Completely Different", "沙丘2"));
    }
}
