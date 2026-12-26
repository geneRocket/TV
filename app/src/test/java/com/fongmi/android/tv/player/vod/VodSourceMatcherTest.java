package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodSourceMatcherTest {
    @Test public void missingCurrentEpisodeIsRejected() {
        assertFalse(VodSourceMatcher.canResume(flag("第1集", "第2集"), "第12集", false));
    }

    @Test public void equivalentEpisodeLabelIsAccepted() {
        assertTrue(VodSourceMatcher.canResume(flag("11", "12"), "第12集", false));
    }

    @Test public void singleMovieCanUseDifferentLabel() {
        assertTrue(VodSourceMatcher.canResume(flag("高清"), "正片", true));
        assertFalse(VodSourceMatcher.canResume(flag("高清"), "第12集", false));
    }

    @Test public void emptyRoutesAreRejected() {
        assertFalse(VodSourceMatcher.canResume(null, "", true));
        assertFalse(VodSourceMatcher.canResume(flag(), "", true));
        assertTrue(VodSourceMatcher.canResume(flag("第1集"), "", false));
    }

    @Test public void singleItemSeriesStillRequiresTheRequestedEpisode() {
        assertFalse(VodSourceMatcher.canResume(flag("第1集"), "第12集", true));
        assertFalse(VodSourceMatcher.canResume(flag("S02E01"), "第一季第1集", true));
        assertTrue(VodSourceMatcher.canResume(flag("EP12"), "第十二集", true));
        assertFalse(VodSourceMatcher.canResume(flag("高清"), "第12集", true));
    }

    @Test public void movieQualityFallbackDoesNotSwitchToTrailers() {
        assertFalse(VodSourceMatcher.canResume(flag("预告片"), "高清", true));
        assertFalse(VodSourceMatcher.canResume(flag("Trailer"), "正片", true));
        assertFalse(VodSourceMatcher.canResume(flag("正片"), "預告片", true));
        assertTrue(VodSourceMatcher.canResume(flag("HD"), "正片", true));
    }

    @Test public void singlePartIsNotAMovieQuality() {
        assertFalse(VodSourceMatcher.canResume(flag("上集"), "下集", true));
        assertFalse(VodSourceMatcher.canResume(flag("正片"), "下篇", true));
        assertTrue(VodSourceMatcher.canResume(flag("后篇"), "下部", true));
    }

    @Test public void singleDatedShowCannotResumeOnAnotherDayOrMovie() {
        assertFalse(VodSourceMatcher.canResume(flag("2025-12-25"), "20261225", true));
        assertFalse(VodSourceMatcher.canResume(flag("高清"), "20261225", true));
        assertFalse(VodSourceMatcher.canResume(flag("20261225"), "正片", true));
        assertFalse(VodSourceMatcher.canResume(flag("20251225期"), "20261225期", true));
        assertTrue(VodSourceMatcher.canResume(flag("2026年12月25日"), "20261225期", true));
    }

    @Test public void errorActionRequiresAnotherLineForThisEpisode() {
        Flag current = flag("第12集");
        current.setFlag("main");
        Flag wrong = flag("第13集");
        wrong.setFlag("other");
        Flag match = flag("12");
        match.setFlag("backup");
        assertFalse(VodSourceMatcher.hasAlternative(java.util.Arrays.asList(null, current, wrong), current, "第12集"));
        assertTrue(VodSourceMatcher.hasAlternative(java.util.Arrays.asList(current, wrong, match), current, "第12集"));
        assertFalse(VodSourceMatcher.isAlternative(match, current, ""));
        assertFalse(VodSourceMatcher.isAlternative(match, null, "12"));
        match.setFlag("main");
        assertFalse(VodSourceMatcher.isAlternative(match, current, "12"));
    }

    private static Flag flag(String... names) {
        Flag flag = new Flag();
        for (String name : names) {
            Episode episode = new Episode();
            episode.setName(name);
            flag.getEpisodes().add(episode);
        }
        return flag;
    }
}
