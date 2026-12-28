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

    @Test public void disabledCacheDoesNotHideNetworkFailures() {
        Config item = source(7, "one").json("{'sites':[{'key':'saved'}],'lives':[{'name':'TV'}]}");
        VodConfigLoader vod = new VodConfigLoader(url -> { throw new java.io.IOException(); });
        LiveConfigLoader live = new LiveConfigLoader(url -> { throw new java.io.IOException(); }, depot -> {}, null);
        assertNotNull(vod.loadResult(item, false).error);
        assertNotNull(live.loadResult(item, false).error);
        assertNull(vod.loadResult(item, true).error);
        assertNull(live.loadResult(item, true).error);
    }

    @Test public void unusableRemoteSitesFallBackToCacheWithoutWritingThemBack() {
        Config item = source(7, "one").json("{\"sites\":[{\"key\":\"cached\"}]}");
        VodConfigLoader loader = new VodConfigLoader(url -> "{\"sites\":[{}, {\"key\":\" \"}]}");
        VodConfigLoader.Result result = loader.loadResult(item, true);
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
        for (Config item : unique) ConfigMerger.vod(merged, loader.loadResult(item, true).object, item);
        assertEquals(2, merged.getAsJsonArray("sites").size());
        assertEquals("7@shared", merged.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
        assertEquals("8@shared", merged.getAsJsonArray("sites").get(1).getAsJsonObject().get("key").getAsString());
    }

    @Test public void wrappedSingleSourceAndMergedSourcesUseTheSamePolicies() {
        Config item = source(7, "one");
        VodConfigLoader loader = new VodConfigLoader(url ->
                "{'lives':[{'name':'outer'}],'video':{'sites':[{'key':'a'}],'ads':['ad.test'],"
                + "'parses':[{'name':'parse'}],'lives':[{'name':'inner'}]}}");
        JsonObject input = loader.loadResult(item, true).object;
        JsonObject single = ConfigMerger.unwrap(input);
        JsonObject merged = new JsonObject();
        ConfigMerger.vod(merged, input, item);
        assertEquals(2, single.getAsJsonArray("lives").size());
        for (String key : Arrays.asList("lives", "ads", "parses")) assertEquals(single.get(key), merged.get(key));
        assertTrue(input.has("video"));
    }

    @Test public void invalidApiCannotReplaceWorkingCache() {
        Config item = source(7, "one").json("{'sites':[{'key':'saved'}]}");
        VodConfigLoader.Result result = new VodConfigLoader(url -> "{'sites':[{'key':'bad','api':{}}]}").loadResult(item, true);
        assertFalse(result.cacheable);
        assertEquals("saved", result.object.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
    }

    @Test public void differentSubscriptionsCanBothProvideATvSource() {
        JsonObject merged = new JsonObject();
        for (String url : Arrays.asList("first", "second", "second")) {
            JsonObject source = com.google.gson.JsonParser.parseString(
                    "{'lives':[{'name':'TV','url':'" + url + "'}]}").getAsJsonObject();
            ConfigMerger.live(merged, source);
        }
        com.google.gson.JsonArray lives = merged.getAsJsonArray("lives");
        assertEquals(2, lives.size());
        assertEquals("TV", lives.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("TV (2)", lives.get(1).getAsJsonObject().get("name").getAsString());
        assertEquals("second", lives.get(1).getAsJsonObject().get("url").getAsString());
    }

    @Test public void invalidInheritedDefaultsFallBackBeforePublishingWrappedConfig() {
        Config item = source(1, "one").json("{\"sites\":[{\"key\":\"cached\"}]}");
        VodConfigLoader loader = new VodConfigLoader(url -> "{\"headers\":{},\"video\":{\"sites\":[]}}");
        VodConfigLoader.Result result = loader.loadResult(item, true);
        assertFalse(result.cacheable);
        assertEquals("cached", result.object.getAsJsonArray("sites").get(0).getAsJsonObject().get("key").getAsString());
        ConfigPayloadValidator.vod(com.google.gson.JsonParser.parseString(
                "{\"headers\":{},\"video\":{\"sites\":[],\"headers\":[]}}").getAsJsonObject());
    }

    @Test public void nestedLiveInheritsItsOwnSubscriptionsSpider() {
        JsonObject merged = new JsonObject();
        for (int i = 1; i <= 2; i++) {
            Config item = source(i, "source" + i);
            VodConfigLoader loader = new VodConfigLoader(url -> "{\"spider\":\"" + url
                    + "\",\"video\":{\"lives\":[{\"name\":\"TV\",\"api\":\"csp_Test\"}]}}");
            ConfigMerger.vod(merged, loader.loadResult(item, true).object, item);
        }
        assertEquals(2, merged.getAsJsonArray("lives").size());
        assertEquals("source2", merged.getAsJsonArray("lives").get(1).getAsJsonObject().get("jar").getAsString());
    }

    @Test public void mixedPlaylistAndJsonSourcesCannotOverwriteEachOther() {
        JsonObject merged = com.google.gson.JsonParser.parseString(
                "{\"lives\":[{\"name\":\"tv.m3u\"},{\"name\":\"tv.m3u (2)\"}]}").getAsJsonObject();
        ConfigMerger.reservePlaylistNames(merged, java.util.Collections.singleton("tv.m3u"));
        assertEquals("tv.m3u (3)", merged.getAsJsonArray("lives").get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("tv.m3u (2)", merged.getAsJsonArray("lives").get(1).getAsJsonObject().get("name").getAsString());
    }
}
