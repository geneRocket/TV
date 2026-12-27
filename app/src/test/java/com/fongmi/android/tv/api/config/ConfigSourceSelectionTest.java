package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Config;
import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class ConfigSourceSelectionTest {
    private Config source(int id, String url) {
        Config item = new Config();
        item.setId(id);
        return item.url(url);
    }

    @Test public void unusableRemoteSitesFallBackToCacheWithoutWritingThemBack() {
        Config item = source(7, "one").json("{\"sites\":[{\"key\":\"cached\"}]}");
        VodConfigLoader loader = new VodConfigLoader(url -> "{\"sites\":[{}, {\"key\":\" \"}]}");
        VodConfigLoader.Result result = loader.loadResult(item);
        assertNull(result.error);
        assertFalse(result.cacheable);
        assertEquals("cached", result.object.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
    }

    @Test public void duplicateUrlsAndInvalidKeysCannotDuplicateOrHideAnotherSourcesSites() {
        Config first = source(7, "one");
        Config second = source(8, "two");
        List<Config> input = Arrays.asList(first, source(9, " one "), second);
        VodConfigLoader loader = new VodConfigLoader(url ->
                "{\"sites\":[{\"key\":false},{\"key\":\" shared \",\"api\":\"csp_Test\"}]}");
        List<Config> unique = loader.getUniqueConfigs(input);
        assertEquals(Arrays.asList(first, second), unique);
        assertEquals(unique, new LiveConfigLoader().getUniqueConfigs(input));
        JsonObject merged = new JsonObject();
        for (Config item : unique) ConfigMerger.vod(merged, loader.loadResult(item).object, item);
        assertEquals(2, merged.getAsJsonArray("sites").size());
        assertEquals("7@shared", merged.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
        assertEquals("8@shared", merged.getAsJsonArray("sites").get(1).getAsJsonObject().get("key").getAsString());
    }
}
