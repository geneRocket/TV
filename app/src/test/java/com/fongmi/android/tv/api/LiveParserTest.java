package com.fongmi.android.tv.api;

import com.github.catvod.utils.Json;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Live;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.junit.Test;

import java.util.Map;
import java.util.List;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class LiveParserTest {

    @Test public void sameAddressKeepsSeparateHeadersThroughSnapshot() throws Exception {
        Live live = new Live() {
            @Override public String getEpg() { return ""; }
        };
        Method parse = LiveParser.class.getDeclaredMethod("m3u", Live.class, String.class);
        parse.setAccessible(true);
        parse.invoke(null, live, "#EXTM3U\n#EXTINF:-1 group-title=\"News\",First\n"
                + "#EXTVLCOPT:http-referrer=https://one/\nhttps://host/live|User-Agent=A&Cookie=id=1\n"
                + "#EXTINF:-1 group-title=\"News\",First\n#EXTVLCOPT:http-referer=https://two/\n"
                + "https://host/live|User-Agent=B\n");
        Channel channel = live.getGroups().get(0).getChannel().get(0);
        assertEquals("https://one/", channel.headersFor(0).get("Referer"));
        assertEquals("id=1", channel.headersFor(0).get("Cookie"));
        assertEquals("A", channel.headersFor(0).get("User-Agent"));
        Channel copy = Channel.create(channel);
        copy.setLine(1);
        assertEquals("https://two/", copy.getHeaders().get("Referer"));
        assertEquals("B", copy.getHeaders().get("User-Agent"));
        assertNull(copy.getHeaders().get("Cookie"));
    }

    @Test public void sourceDefaultsSurvivePartialLineOverrides() {
        Live live = new Live() {
            @Override public String getEpg() { return ""; }
            @Override public String getLogo() { return ""; }
            @Override public String getClick() { return ""; }
            @Override public Map<String, String> getHeaders() {
                Map<String, String> map = new java.util.HashMap<>();
                map.put("Authorization", "shared");
                map.put("User-Agent", "default");
                return map;
            }
        };
        LiveParser.text(live, "#EXTM3U\n#EXTINF:-1 group-title=\"News\",First\n"
                + "https://host/one|user-agent=override\n#EXTINF:-1 group-title=\"News\",First\nhttps://host/two\n");
        Channel channel = live.getGroups().get(0).getChannel().get(0);
        assertEquals("shared", channel.headersFor(0).get("Authorization"));
        assertEquals("override", channel.headersFor(0).get("User-Agent"));
        assertEquals("default", channel.headersFor(1).get("User-Agent"));
    }

    @Test public void proxyHttpErrorDoesNotBecomePlaylistData() throws Exception {
        okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain ->
                new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(503).message("Unavailable").body(okhttp3.ResponseBody.create(
                                "#EXTM3U", okhttp3.MediaType.get("text/plain"))).build()).build();
        okhttp3.Call call = client.newCall(new okhttp3.Request.Builder().url("http://127.0.0.1/proxy").build());
        try {
            LiveParser.readProxyPlaylist(call);
            org.junit.Assert.fail("503 response was accepted as a playlist");
        } catch (com.fongmi.android.tv.exception.ExtractException expected) {
            org.junit.Assert.assertTrue(expected.getMessage().contains("503"));
        }
    }

    @Test public void readsCatchupRewriteFromPlaylistAndChannel() throws Exception {
        Live live = new Live() {
            @Override public String getEpg() { return ""; }
        };
        Method parse = LiveParser.class.getDeclaredMethod("m3u", Live.class, String.class);
        parse.setAccessible(true);
        parse.invoke(null, live, "#EXTM3U catchup=\"append\" catchup-source=\"?start={utc:timestamp}\" catchup-replace=\"/live/,/replay/\" catchup-days=\"5\"\n"
                + "#EXTINF:-1 group-title=\"News\",First\nhttps://example.com/live/first\n"
                + "#EXTINF:-1 group-title=\"News\" catchup=\"append\" catchup-source=\"?start={utc:timestamp}\" catchup-replace=\"/live/,/archive/\",Second\n"
                + "https://example.com/live/second\n"
                + "#EXTINF:-1 group-title=\"News\" catchup-days=\"2\",Third\nhttps://example.com/live/third\n");
        List<Channel> channels = live.getGroups().get(0).getChannel();
        Gson gson = new Gson();
        assertEquals(new JsonPrimitive("/live/,/replay/"), gson.toJsonTree(channels.get(0).getCatchup()).getAsJsonObject().get("replace"));
        assertEquals(new JsonPrimitive("/live/,/archive/"), gson.toJsonTree(channels.get(1).getCatchup()).getAsJsonObject().get("replace"));
        assertEquals("5", channels.get(0).getCatchup().getDays());
        assertEquals("5", channels.get(1).getCatchup().getDays());
        assertEquals("2", channels.get(2).getCatchup().getDays());
    }

    @Test public void readsUrlTvgFallbackAndTrimsStreamUrl() throws Exception {
        Live live = new Live() {
            private String epg = "";
            @Override public String getEpg() { return epg; }
            @Override public void setEpg(String epg) { this.epg = epg; }
        };
        Method parse = LiveParser.class.getDeclaredMethod("m3u", Live.class, String.class);
        parse.setAccessible(true);
        parse.invoke(null, live, "#EXTM3U url-tvg=\"https://example.com/epg.xml\"\n"
                + "#EXTINF:-1 group-title=\"News\",Channel 1\nhttps://example.com/live/ch1   \n");
        assertEquals("https://example.com/epg.xml", live.getEpg());
        assertEquals("https://example.com/live/ch1", live.getGroups().get(0).getChannel().get(0).getUrls().get(0));
    }

    @Test public void vlcCookiePreservesHeaderValues() throws Exception {
        List<Channel> channels = parseTxtChannels("News,#genre#\n"
                + "#EXTHTTP:{\"X-Common\":\"shared\"}\n"
                + "#EXTVLCOPT:http-cookie=\"session=a=b; token=\"signed\"&x\"\n"
                + "First,https://example.com/first\n");
        assertEquals("session=a=b; token=\"signed\"&x", channels.get(0).getHeader().get("Cookie"));
        assertEquals("shared", channels.get(0).getHeader().get("X-Common"));
    }

    @Test public void txtHeaderUpdatesDoNotRewriteEarlierChannels() throws Exception {
        List<Channel> channels = parseTxtChannels("News,#genre#\n"
                + "#KODIPROP:inputstream.adaptive.stream_headers=Cookie=first&X-Common=shared\n"
                + "First,https://example.com/first\n"
                + "#KODIPROP:inputstream.adaptive.stream_headers=Cookie=second&X-Next=next\n"
                + "Second,https://example.com/second\n");
        assertEquals(2, channels.size());
        assertEquals("first", channels.get(0).getHeader().get("Cookie"));
        assertEquals("shared", channels.get(0).getHeader().get("X-Common"));
        assertNull(channels.get(0).getHeader().get("X-Next"));
        assertEquals("second", channels.get(1).getHeader().get("Cookie"));
        assertEquals("shared", channels.get(1).getHeader().get("X-Common"));
        assertEquals("next", channels.get(1).getHeader().get("X-Next"));
    }

    @Test public void txtKodiOverridesDoNotMutateEarlierJsonHeaders() throws Exception {
        List<Channel> channels = parseTxtChannels("News,#genre#\n"
                + "header={\"Authorization\":\"Bearer first\",\"Cookie\":\"session=a=b\"}\n"
                + "First,https://example.com/first\n"
                + "#KODIPROP:inputstream.adaptive.stream_headers=Authorization=Bearer second\n"
                + "Second,https://example.com/second\n");
        assertEquals("Bearer first", channels.get(0).getHeader().get("Authorization"));
        assertEquals("Bearer second", channels.get(1).getHeader().get("Authorization"));
        assertEquals("session=a=b", channels.get(0).getHeader().get("Cookie"));
        assertEquals("session=a=b", channels.get(1).getHeader().get("Cookie"));
    }

    // Exercise parsing without the Android resource and live-default enrichment in text().
    private static List<Channel> parseTxtChannels(String text) throws Exception {
        Live live = new Live();
        Method parse = LiveParser.class.getDeclaredMethod("txt", Live.class, String.class);
        parse.setAccessible(true);
        parse.invoke(null, live, text);
        return live.getGroups().get(0).getChannel();
    }

    @Test public void channelMetadataPreservesProviderIdSeparatelyFromDisplayName() {
        Channel channel = new Channel();
        LiveParser.channelMetadata(channel, "#EXTINF:-1 tvg-id=\"provider.101\" tvg-name=\"News HD\" tvg-logo=\"https://example.com/logo.png\",News");
        JsonObject metadata = new Gson().toJsonTree(channel).getAsJsonObject();
        assertEquals("provider.101", metadata.get("tvgId").getAsString());
        assertEquals("News HD", metadata.get("tvgName").getAsString());
        assertEquals("https://example.com/logo.png", metadata.get("logo").getAsString());

        LiveParser.channelMetadata(channel, "#EXTINF:-1 tvg-name=\"Other\",Other");
        assertEquals("", new Gson().toJsonTree(channel).getAsJsonObject().get("tvgId").getAsString());
    }

    @Test
    public void channelNamesIgnoreCommasInsideMetadata() {
        assertEquals("Channel, HD", LiveParser.channelName(
                "#EXTINF:-1 group-title=\"News, International\" tvg-name=\"Channel, One\",Channel, HD"));
        assertEquals("CCTV 1", LiveParser.channelName("#EXTINF:-1 tvg-name=\"CCTV 1\", CCTV 1"));
        assertEquals("", LiveParser.channelName("#EXTINF:-1 group-title=\"News, International\""));
    }

    @Test
    public void jsonHeadersKeepQuotesAndCookieDelimiters() {
        String json = "{\"Cookie\":\"session=a=b; token=c\",\"Referer\":\"https://example.com/live?id=1\",\"User-Agent\":\"Player/1.0 (TV)\"}";
        for (String prefix : new String[]{"header=", "#EXTHTTP:"}) {
            Map<String, String> headers = Json.toMap(Json.parse(LiveParser.extractValue(prefix + json, prefix)));
            assertEquals("session=a=b; token=c", headers.get("Cookie"));
            assertEquals("https://example.com/live?id=1", headers.get("Referer"));
            assertEquals("Player/1.0 (TV)", headers.get("User-Agent"));
        }
    }

    @Test
    public void scalarValuesRemoveOnlySurroundingQuotes() {
        assertEquals("Player/1.0", LiveParser.extractValue("ua=\"Player/1.0\"", "ua="));
        assertEquals("session=\"signed\"", LiveParser.extractValue("ua=session=\"signed\"", "ua="));
        assertEquals("https://example.com/?a=b=c", LiveParser.extractValue("referer=https://example.com/?a=b=c", "referer="));
    }
}
