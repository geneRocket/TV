package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Config;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodConfigSiteKeyTest {
    @Test public void savedHomeUsesItsOwnConfigEvenIfAnotherConfigHasCache() {
        Config first = new Config().id(10).home("30@movies").json("cached");
        Config second = new Config().id(20).json("cached");
        Config last = new Config().id(30);
        assertSame(last, VodConfig.homeOwner(first.copy(), Arrays.asList(first, second, last)));
        assertSame(last, VodConfig.homeOwner(first, Arrays.asList(first, last, second)));
    }

    @Test public void unscopedHomeBelongsToPrimaryAndNoSelectionKeepsFirstUsablePolicy() {
        Config primary = new Config().id(10).home("movies");
        Config other = new Config().id(20);
        assertSame(primary, VodConfig.homeOwner(primary, Arrays.asList(primary, other)));
        primary.setHome("");
        assertNull(VodConfig.homeOwner(primary, Arrays.asList(primary, other)));
        primary.setHome("30@removed");
        assertNull(VodConfig.homeOwner(primary, Arrays.asList(primary, other)));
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
