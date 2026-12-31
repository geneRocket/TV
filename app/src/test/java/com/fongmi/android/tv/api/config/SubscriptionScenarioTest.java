package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class SubscriptionScenarioTest {
    private static Config source(int id, String url) {
        Config config = new Config();
        config.setId(id);
        return config.url(url);
    }

    private static String document(String name) {
        return "{'spider':'" + name + ".jar','sites':[{'key':'same','api':'csp_Test'}],"
                + "'lives':[{'name':'" + name + "','api':'csp_Live'}]}";
    }

    @Test public void singleSubscriptionLoadsVodAndLiveFromSameDocument() {
        Config config = source(7, "one");
        VodConfigLoader.Result vod = new VodConfigLoader(url -> document(url)).loadResult(config, false);
        LiveConfigLoader.Result live = new LiveConfigLoader(url -> document(url), depot -> {}, null).loadResult(config, false);
        assertNull(vod.error);
        assertNull(live.error);
        assertTrue(vod.cacheable && live.cacheable);
        assertEquals("same", vod.object.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
        assertEquals("one", live.object.getAsJsonArray("lives").get(0).getAsJsonObject().get("name").getAsString());
    }

    @Test public void failedHomeCachedSiblingAndOnlineSiblingKeepOrderAndJarOwnership() {
        Config home = source(7, "offline").home("same");
        Config cached = source(8, "cached").json(document("saved"));
        Config online = source(9, "online").json("broken");
        List<Config> unique = ConfigBatch.getUniqueConfigs(Arrays.asList(home, cached, source(10, " cached "), online));
        AtomicInteger reads = new AtomicInteger(), hits = new AtomicInteger();
        VodConfigLoader loader = new VodConfigLoader(url -> {
            reads.incrementAndGet();
            if ("offline".equals(url)) throw new IOException();
            return document(url);
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<VodConfigLoader.Result> batch = loader.loadAll(pool, unique, true, true,
                    item -> hits.incrementAndGet(), error -> { throw new AssertionError(error); });
            assertEquals(3, batch.size());
            assertNotNull(batch.get(0).error);
            assertEquals(2, reads.get());
            assertEquals(1, hits.get());
            JsonObject merged = new JsonObject();
            for (VodConfigLoader.Result item : batch) {
                if (item.error == null) ConfigMerger.vod(merged, item.object, item.config);
            }
            JsonArray sites = merged.getAsJsonArray("sites");
            assertEquals(2, sites.size());
            for (int i = 0; i < 2; i++) {
                String jar = i == 0 ? "saved.jar" : "online.jar";
                assertEquals((8 + i) + "@same", sites.get(i).getAsJsonObject().get("key").getAsString());
                assertEquals(jar, sites.get(i).getAsJsonObject().get("jar").getAsString());
                assertEquals(jar, merged.getAsJsonArray("lives").get(i).getAsJsonObject().get("jar").getAsString());
            }
        } finally { pool.shutdownNow(); }
    }

    @Test public void disablingCacheForcesNetworkEvenAfterSuccessfulCachedLoad() {
        Config item = source(12, "offline").json(document("old"));
        VodConfigLoader loader = new VodConfigLoader(url -> { throw new IOException("offline"); });
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            for (boolean enabled : new boolean[]{true, false, true}) {
                VodConfigLoader.Result result = loader.loadAll(pool, Collections.singletonList(item), enabled, enabled,
                        hit -> assertTrue(enabled), error -> { throw new AssertionError(error); }).get(0);
                assertEquals(enabled, result.error == null);
                assertFalse(result.cacheable);
            }
        } finally { pool.shutdownNow(); }
    }
}
