package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Config;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConfigScaleTest {
    @Test public void fiveThousandSitesWithRepeatedKeysKeepOrderAndJarOwner() {
        JsonObject merged = new JsonObject();
        JsonObject source = new JsonObject();
        JsonArray sites = new JsonArray();
        source.add("sites", sites);
        for (int i = 0; i < 100; i++) {
            JsonObject site = new JsonObject();
            site.addProperty("key", "s" + i);
            site.addProperty("api", "csp_Player");
            sites.add(site);
        }
        for (int cid = 1; cid <= 50; cid++) {
            source.addProperty("spider", cid + ".jar");
            ConfigMerger.vod(merged, source, new Config().id(cid));
        }
        JsonArray result = merged.getAsJsonArray("sites");
        assertEquals(5000, result.size());
        for (int i = 0; i < result.size(); i++) {
            JsonObject site = result.get(i).getAsJsonObject();
            int cid = i / 100 + 1;
            assertEquals(cid + "@s" + i % 100, site.get("key").getAsString());
            assertEquals(cid + ".jar", site.get("jar").getAsString());
        }
    }
}
