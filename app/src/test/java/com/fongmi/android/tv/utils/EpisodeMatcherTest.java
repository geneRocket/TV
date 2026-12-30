package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class EpisodeMatcherTest {

    @Test
    public void separatesPartsBeforeReleaseTags() {
        List<String> names = Arrays.asList("第1期（上）高清", "第1期中 1080P 国语", "第1期（下）高清");
        assertEquals(2, EpisodeMatcher.find(names, "第1期下", true, -1));
        assertEquals(1, EpisodeMatcher.find(names, "第1期中", true, -1));
        assertEquals(false, EpisodeMatcher.sameEpisode(names.get(0), names.get(2)));
        assertEquals(false, EpisodeMatcher.sameEpisode("第1集", "第1集上 1080P"));
        assertEquals(true, EpisodeMatcher.sameEpisode("第1集", "第1集 上海之旅"));
    }

    @Test
    public void recognizesEpisodeCodesNextToChineseText() {
        for (String label : Arrays.asList("剧名S01E01", "S01E01国语", "剧名S01E01高清", "剧名EP01国语")) {
            assertEquals(label, true, EpisodeMatcher.sameEpisode("第1集", label));
            assertEquals(label, 0, EpisodeMatcher.findByRemoteNumber(Collections.singletonList(label), "1"));
        }
        assertEquals(false, EpisodeMatcher.sameEpisode("剧名S02E01国语", "S01E01高清"));
        assertEquals(null, EpisodeMatcher.episodeNumber("XS01E01"));
        assertEquals(null, EpisodeMatcher.episodeNumber("S01E01a"));
    }

    @Test
    public void matchesEquivalentEpisodeFormats() {
        List<String> names = Arrays.asList("第1集", "第2集", "第3集");
        assertEquals(1, EpisodeMatcher.find(names, "S01E02", true, -1));
        assertEquals(0, EpisodeMatcher.find(names, "2024 第01集", true, -1));
        assertEquals(2, EpisodeMatcher.find(Arrays.asList("01", "02", "03"), "EP03", true, -1));
        assertEquals(1, EpisodeMatcher.find(Arrays.asList("第十一集", "第十二集"), "12", true, -1));
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("０１", "０２"), "第1集", true, -1));
    }

    @Test
    public void doesNotTreatQualityOrYearAsEpisodeNumber() {
        List<String> names = Arrays.asList("第1集", "第2集", "第3集");
        assertEquals(-1, EpisodeMatcher.find(names, "1080P", true, -1));
        assertEquals(-1, EpisodeMatcher.find(names, "2024", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("1-2"), "12", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("1 - 2"), "12", true, -1));
    }

    @Test
    public void strictMatchNeverFallsBackToActivatedPosition() {
        List<String> names = Arrays.asList("第1集", "第2集");
        assertEquals(-1, EpisodeMatcher.find(names, "第9集", true, 1));
        assertEquals(1, EpisodeMatcher.find(names, "第9集", false, 1));
    }

    @Test
    public void fuzzyMatchMustBeUnique() {
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("高清正片", "预告"), "正片", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("正片上", "正片下"), "正片", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("上海篇", "北京篇"), "上", true, -1));
    }

    @Test
    public void matchesUnambiguousUpperAndLowerParts() {
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("上集", "下集"), "上", true, -1));
        assertEquals(1, EpisodeMatcher.find(Arrays.asList("前篇", "后篇"), "下部", true, -1));
    }

    @Test
    public void strictSingleEpisodeStillRequiresANameMatch() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("预告"), "正片", true, 0));
        assertEquals(0, EpisodeMatcher.find(Collections.singletonList("预告"), "正片", false, 0));
    }

    @Test
    public void differentExplicitSeasonsDoNotMatch() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("S02E03"), "S01E03", true, -1));
    }

    @Test
    public void missingEpisodeCannotMatchDigitsInsideAnotherEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("112", "113"), "12", true, -1));
    }

    @Test
    public void shorterCandidateCannotMatchDigitsInsideTargetEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("12", "13"), "112", true, -1));
    }

    @Test
    public void seasonEpisodePrefixCannotSelectADifferentEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("S01E030", "S01E040"), "S01E03", true, -1));
    }

    @Test
    public void fuzzyNumberMatchStillAcceptsNonNumericLabels() {
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("12（备用）", "13（备用）"), "12", true, -1));
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("12", "13"), "12（备用）", true, -1));
    }

    @Test
    public void ambiguousEpisodeAcrossSeasonsCannotBeChosenByZeroPadding() {
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("S01E3", "S02E03"), "03", true, -1));
    }

    @Test
    public void nonStrictAmbiguousEpisodeUsesActivatedPosition() {
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("S01E3", "S02E03"), "03", false, 0));
    }

    @Test
    public void explicitSeasonResolvesOtherwiseAmbiguousEpisode() {
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("S01E3", "S02E03"), "S01E03", true, -1));
        assertEquals(1, EpisodeMatcher.find(Arrays.asList("S01E3", "S02E03"), "S02E03", true, -1));
    }

    @Test
    public void remoteDigitsRespectNumberedGapsAndReverseOrder() {
        List<String> names = Arrays.asList("第3集", "第1集");
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(names, "2"));
        assertEquals(0, EpisodeMatcher.findByRemoteNumber(names, "03"));
        assertEquals(1, EpisodeMatcher.findByRemoteNumber(names, "1"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(Arrays.asList("S01E1", "S02E1"), "1"));
        assertEquals(0, EpisodeMatcher.findByRemoteNumber(Arrays.asList("12（备用）", "13（备用）"), "12"));
    }

    @Test
    public void remoteDigitsAllowPositionOnlyForUnnumberedLists() {
        List<String> names = Arrays.asList("上篇", "下篇");
        assertEquals(1, EpisodeMatcher.findByRemoteNumber(names, "2"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(names, "0"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(names, "3"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(Arrays.asList("预告", "第十集"), "1"));
    }

    @Test
    public void chineseSeasonsMatchEnglishLabelsWithoutCrossingSeasons() {
        List<String> names = Arrays.asList("第一季 第三集", "第２季第03集");
        assertEquals(1, EpisodeMatcher.find(names, "S02E03", true, -1));
        assertEquals(0, EpisodeMatcher.find(names, "第1季第3集", true, -1));
        assertEquals(-1, EpisodeMatcher.find(names, "第3集", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第二季第3集"), "第一季第3集", true, -1));
    }

    @Test
    public void fuzzyMatchDoesNotUseSeasonOrQualityAsAnEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("S12E01"), "12", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第1集 720P"), "720", true, -1));
    }

    @Test
    public void previewCannotStandInForAnEpisodeOrMovie() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第3集预告"), "第3集", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("正片預告"), "正片", true, -1));
        assertEquals(1, EpisodeMatcher.find(Arrays.asList("EP03 Trailer", "第03集"), "第三集", true, -1));
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("第3集预告", "第3集"), "EP03 預告", true, -1));
    }

    @Test
    public void fullWidthPreviewIsNotAPlayableEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第3集 Ｔｒａｉｌｅｒ"), "第3集", true, -1));
    }

    @Test
    public void explicitEpisodeOnSameDateBeatsDateOnlyFallback() {
        List<String> names = Arrays.asList("20261225", "20261225 第2期");
        assertEquals(1, EpisodeMatcher.find(names, "2026-12-25 第二期", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("20261225 第2期", "第2期 20261225", "20261225"),
                "2026-12-25 第二期", true, -1));
        assertEquals(0, EpisodeMatcher.find(Collections.singletonList("20261225"), "2026-12-25 第二期", true, -1));
    }

    @Test
    public void remoteDigitsPreferFullEpisodesAndRejectPreviewOnlyNumbers() {
        assertEquals(1, EpisodeMatcher.findByRemoteNumber(Arrays.asList("第3集预告", "EP03"), "3"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(Arrays.asList("第1集预告", "正片"), "1"));
    }

    @Test
    public void switchKeepsTheRequestedPartOfANumberedEpisode() {
        List<String> parts = Arrays.asList("第12期（上）", "第12期（下）");
        assertEquals(1, EpisodeMatcher.find(parts, "第十二期 下篇", true, -1));
        assertEquals(0, EpisodeMatcher.find(parts, "EP12 上", true, -1));
        assertEquals(-1, EpisodeMatcher.find(parts, "第12期", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("下篇"), "第12期下篇", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第12期下篇"), "下篇", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第12期上"), "第12期下", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第12期"), "第12期下", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第12期下"), "第12期", true, -1));
    }

    @Test
    public void partMatchDoesNotOverrideSeasonOrEpisode() {
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第1季第2集上"), "第2季第2集上", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Collections.singletonList("第1集下"), "第2集下", true, -1));
        assertEquals(0, EpisodeMatcher.find(Collections.singletonList("第1集 上海之旅"), "EP01", true, -1));
    }

    @Test
    public void remoteChoicesKeepOriginalOrderAcrossSeasonsAndSkipTrailers() {
        List<String> names = Arrays.asList("S02E03", "第3集预告", "第2集", "第一季第三集");
        assertEquals(Arrays.asList(0, 3), EpisodeMatcher.remoteCandidates(names, "03"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(names, "03"));
    }

    @Test
    public void remoteChoicesOfferBothPartsWithoutGuessing() {
        List<String> names = Arrays.asList("第12期（下）", "第11期", "第十二期上");
        assertEquals(Arrays.asList(0, 2), EpisodeMatcher.remoteCandidates(names, "12"));
        assertEquals(Collections.singletonList(1), EpisodeMatcher.remoteCandidates(names, "11"));
        assertEquals(Collections.emptyList(), EpisodeMatcher.remoteCandidates(names, "4"));
    }

    @Test
    public void remoteChoicesPreservePositionFallbackAndRejectInvalidInput() {
        List<String> names = Arrays.asList("上篇", "下篇");
        assertEquals(Collections.singletonList(1), EpisodeMatcher.remoteCandidates(names, "2"));
        assertEquals(Collections.emptyList(), EpisodeMatcher.remoteCandidates(names, "0"));
        assertEquals(Collections.emptyList(), EpisodeMatcher.remoteCandidates(names, "x"));
        assertEquals(Collections.emptyList(), EpisodeMatcher.remoteCandidates(null, "1"));
    }

    @Test
    public void switchByFullAirDateRespectsPartsAndPreviews() {
        List<String> names = Arrays.asList("2026年1月2日上", "2026-01-02 下预告", "20260102期下", "20250102期下");
        assertEquals(2, EpisodeMatcher.find(names, "２０２６/０１/０２（下）", true, -1));
        assertEquals(0, EpisodeMatcher.find(names, "20260102期上", true, -1));
        assertEquals(-1, EpisodeMatcher.find(names, "20260102", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("20260102预告", "20250102"), "2026-01-02", true, -1));
    }

    @Test
    public void switchByDateRejectsAmbiguityAndConflictingEpisodeNumbers() {
        List<String> names = Arrays.asList("第1期 20261225", "第2期 20261225");
        assertEquals(-1, EpisodeMatcher.find(names, "2026-12-25", true, -1));
        assertEquals(1, EpisodeMatcher.find(names, "2026.12.25 第2期", true, -1));
        assertEquals(-1, EpisodeMatcher.find(names, "2025.12.25 第2期", true, -1));
    }

    @Test
    public void positionalInputNeverPlaysAPreviewOrRenumbersOtherRows() {
        List<String> names = Arrays.asList("预告片", "正片", "Trailer", "Ｔｅａｓｅｒ", "先導片", "幕后");
        for (String digits : Arrays.asList("1", "3", "4", "5")) {
            assertEquals(Collections.emptyList(), EpisodeMatcher.remoteCandidates(names, digits));
        }
        assertEquals(1, EpisodeMatcher.findByRemoteNumber(names, "2"));
        assertEquals(5, EpisodeMatcher.findByRemoteNumber(names, "6"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(Arrays.asList(null, "　"), "1"));
        assertEquals(-1, EpisodeMatcher.findByRemoteNumber(Arrays.asList(null, "　"), "2"));
    }

    @Test
    public void explicitSeasonBeatsUnlabelledMatchesInEitherOrder() {
        assertEquals(2, EpisodeMatcher.find(Arrays.asList("03", "第3集", "第二季第三集"), "S02E03", true, -1));
        assertEquals(0, EpisodeMatcher.find(Arrays.asList("S02E03", "第3集"), "第二季第三集", true, -1));
        assertEquals(-1, EpisodeMatcher.find(Arrays.asList("第2季第3集", "03", "第二季第三集"), "S02E03", true, -1));
        assertEquals(0, EpisodeMatcher.find(Collections.singletonList("第3集"), "S02E03", true, -1));
    }
}
