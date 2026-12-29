package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodBackupResolverTest {
    private Site site(int type) {
        return new Site() {
            @Override public String getKey() { return "backup"; }
            @Override public Integer getType() { return type; }
        };
    }

    @Test public void aSearchHitAloneCannotShortenTheBufferingWindow() {
        try (VodBackupResolver resolver = new VodBackupResolver()) {
            assertFalse(resolver.ready("12"));
        }
    }

    @Test public void spiderRoutesRequireAnAddressAndCoolingLinesCannotTakeOver() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        assertTrue(VodBackupResolver.usable(site(1), "line", false, health));
        for (int type : new int[]{3, 4}) {
            assertFalse(VodBackupResolver.usable(site(type), "line", false, health));
            assertTrue(VodBackupResolver.usable(site(type), "line", true, health));
        }
        for (int i = 0; i < 3; i++) health.recordFlagFailure("backup", "line");
        assertFalse(VodBackupResolver.usable(site(3), "line", true, health));
        assertTrue(VodBackupResolver.usable(site(3), "other", true, health));
        for (int i = 0; i < 3; i++) health.recordFailure("backup");
        assertFalse(VodBackupResolver.usable(site(3), "other", true, health));
    }
}
