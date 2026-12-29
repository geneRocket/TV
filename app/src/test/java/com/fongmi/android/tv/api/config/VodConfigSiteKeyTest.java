package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Site;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodConfigSiteKeyTest {
    @Test public void savedHomeKeepsItsOwnSubscriptionWhenAllSitesAreMerged() {
        Config primary = new Config().id(10).home("30@movies");
        assertEquals("30@movies", VodConfig.siteKey(primary.getId(), primary.getHome()));
        primary.setHome("movies");
        assertEquals("10@movies", VodConfig.siteKey(primary.getId(), primary.getHome()));
    }

    @Test public void unavailableHomeUsesAnotherSourceUntilTheSavedSiteReturns() {
        VodConfig config = new VodConfig().config(new Config().id(10).home("30@movies"));
        Site backup = new Site() { @Override public String getKey() { return "10@movies"; } };
        Site preferred = new Site() { @Override public String getKey() { return "30@movies"; } };
        config.selectHome(Collections.singletonList(backup));
        assertSame(backup, config.getHome());
        assertEquals("30@movies", config.getConfig().getHome());
        config.selectHome(Arrays.asList(backup, preferred));
        assertSame(preferred, config.getHome());
    }

    @Test public void numericRawKeysOutsideConfigIdRangeKeepTheirIdentity() {
        String raw = "202610170001@source";
        assertFalse(VodConfig.isScopedSiteKey(raw));
        assertEquals(7, VodConfig.siteCid(raw, 7));
        assertEquals(raw, VodConfig.rawSiteKey(raw));
        assertEquals(raw + "@@@video@@@7", History.historyKey(raw, "video", "name", 7));
    }

    @Test public void validScopedKeysStillResolveTheirConfiguration() {
        assertTrue(VodConfig.isScopedSiteKey("2147483647@source"));
        assertEquals(Integer.MAX_VALUE, VodConfig.siteCid("2147483647@source", 7));
        assertEquals("source", VodConfig.rawSiteKey("7@source"));
        assertEquals("source@@@video@@@7", History.historyKey("7@source", "video", "name", 7));
        assertFalse(VodConfig.isScopedSiteKey(null));
        assertFalse(VodConfig.isScopedSiteKey("source@raw"));
    }
}
