package com.fongmi.android.tv.api.loader;

import com.github.catvod.Proxy;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

public class JarProxyRouteTest {
    @Test public void routesAreIndependentAndUnknownKeysNeverFallThrough() {
        Map<String, String> handlers = Map.of("a", "first", "b", "second");
        assertEquals("second", JarProxyRoute.resolve(handlers, "b"));
        assertEquals("first", JarProxyRoute.resolve(handlers, "a"));
        assertNull(JarProxyRoute.resolve(handlers, null));
        assertNull(JarProxyRoute.resolve(Map.of("a", "first"), "b"));
        assertEquals("first", JarProxyRoute.resolve(Map.of("a", "first"), null));
    }

    @Test public void onlyLocalProxyUrlsAreTaggedWithoutReencodingTheQuery() {
        String query = "do=play&url=a%26b+z#part";
        String local = Proxy.getUrl(true) + "?";
        for (String prefix : new String[]{"proxy://", local}) {
            String tagged = JarProxyRoute.bindKey(prefix + query, "a");
            assertEquals(prefix + "__tv_jar=a&" + query, tagged);
            assertEquals(tagged, JarProxyRoute.bindKey(tagged, "b"));
        }
        String remote = "https://example.org/proxy?" + query;
        assertEquals(remote, JarProxyRoute.bindKey(remote, "a"));
    }
}
