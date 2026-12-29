package com.fongmi.android.tv.bean;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;

public class SitePreferenceTest {
    private Site site(String key) {
        return new Site() {
            @Override public String getKey() { return key; }
        };
    }

    @Test public void sameRawKeyKeepsSeparateOverridesAndLegacyFallback() {
        Map<String, Site> cache = new HashMap<>();
        cache.put("movies", site("movies").setSearchable(false));
        cache.put("1@movies", site("1@movies").setSearchable(true));
        cache.put("2@movies", site("2@movies").setSearchable(false));
        assertTrue(site("1@movies").sync(cache).isSearchable());
        assertFalse(site("2@movies").sync(cache).isSearchable());
        assertFalse(site("3@movies").sync(cache).isSearchable());
        Site blocked = site("1@movies");
        blocked.setSearchable(0);
        assertFalse(blocked.sync(cache).isSearchable());
    }
}
