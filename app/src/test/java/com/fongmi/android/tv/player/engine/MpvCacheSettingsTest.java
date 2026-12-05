package com.fongmi.android.tv.player.engine;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.assertEquals;

public class MpvCacheSettingsTest {
    @Test public void usesConfiguredForwardLimitWithoutDiskOrBackBuffer() {
        Map<String, String> options = new HashMap<>();
        MpvCacheSettings.apply(128 * 1024 * 1024, options::put);
        assertEquals("134217728", options.get("demuxer-max-bytes"));
        assertEquals("0", options.get("demuxer-max-back-bytes"));
        assertEquals("yes", options.get("cache"));
        assertEquals("no", options.get("cache-on-disk"));
        assertEquals("50", options.get("cache-secs"));
        MpvCacheSettings.apply(64 * 1024 * 1024, options::put);
        assertEquals("67108864", options.get("demuxer-max-bytes"));
    }
}
