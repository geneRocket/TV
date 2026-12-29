package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Group;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveFallbackTest {
    @Test public void protectsNumberSuffixRegionAndExplicitIds() {
        Channel selected = Channel.create("CCTV-5");
        Channel candidate = Channel.create("CCTV5");
        assertTrue(LiveFallback.matches(selected, "A", candidate, "B"));
        assertFalse(LiveFallback.matches(selected, "A", Channel.create("CCTV5+"), "A"));
        selected.setTvgId("5");
        candidate.setTvgId("6");
        assertFalse(LiveFallback.matches(selected, "A", candidate, "A"));
        assertFalse(LiveFallback.matches(Channel.create("新闻"), "广东", Channel.create("新闻"), "北京"));
    }

    @Test public void abandonedDraftDoesNotChangeActiveGroups() {
        Live live = new Live();
        Group original = new Group("original");
        live.getGroups().add(original);
        Live draft = live.playlistCopy(true);
        Group replacement = new Group("replacement");
        draft.getGroups().add(replacement);
        assertSame(original, live.getGroups().get(0));
        live.acceptPlaylist(draft);
        assertSame(replacement, live.getGroups().get(0));
    }
}
