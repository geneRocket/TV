package com.fongmi.android.tv.ui.presenter;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

public class VodEpisodeOrderTest {
    private static Flag line(String name) {
        Flag flag = new Flag();
        flag.setFlag(name);
        flag.getEpisodes().add(new Episode());
        return flag;
    }

    @Test
    public void cursorAndFallbackUseDisplayedOrderUntilNextDetail() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        VodEpisodeSelection selection = new VodEpisodeSelection();
        Flag slow = line("slow");
        Flag fast = line("fast");
        Vod vod = new Vod();
        vod.setVodFlags(Arrays.asList(slow, null, new Flag(), fast));
        health.recordFlagSuccess("site", "fast", 120);
        selection.detail(vod, "site", health);
        assertSame(slow, vod.getVodFlags().get(0));
        assertEquals(2, selection.flags().size());
        assertTrue(selection.selectFlag(line("missing"), true));
        assertSame(fast, selection.flag());
        health.recordFlagFailure("site", "fast");
        assertEquals(0, selection.flagIndex());
        assertSame(slow, selection.flags().get(selection.flagIndex() + 1));
        assertTrue(selection.selectFlag(slow, false));
        assertEquals(1, selection.flagIndex());
        selection.detail(vod, "site", health);
        assertSame(slow, selection.flags().get(0));
        assertEquals(0, selection.flagIndex());
    }

    @Test
    public void onePlayableLineSurvivesFiltering() {
        Vod vod = new Vod();
        Flag only = line("only");
        vod.setVodFlags(Arrays.asList(new Flag(), only));
        VodEpisodeSelection selection = new VodEpisodeSelection();
        selection.detail(vod, "site", new SourceHealthRegistry());
        assertSame(only, selection.flag());
    }
}
