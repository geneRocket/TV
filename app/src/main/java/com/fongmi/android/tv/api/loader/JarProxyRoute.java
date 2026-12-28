package com.fongmi.android.tv.api.loader;

import com.github.catvod.Proxy;
import com.github.catvod.utils.Util;

import java.util.Map;

/** Carry only the loader key through this app's local proxy, never the JAR descriptor. */
public final class JarProxyRoute {
    static final String PARAM = "__tv_jar";

    private JarProxyRoute() {}

    public static String bind(String url, String jar) {
        if (url == null || jar == null || jar.isEmpty()) return url;
        if (!url.startsWith("proxy://") && !(url.startsWith("http://") && url.contains("/proxy?"))) return url;
        return bindKey(url, Util.md5(jar));
    }

    static String bindKey(String url, String key) {
        int start;
        if (url.startsWith("proxy://")) {
            start = "proxy://".length();
            if (url.startsWith("?", start)) url = url.substring(0, start) + url.substring(start + 1);
        } else {
            String suffix = ":" + Proxy.getPort() + "/proxy?";
            if (!url.contains(suffix)) return url;
            if (!url.startsWith("http://127.0.0.1" + suffix) && !url.startsWith("http://localhost" + suffix)
                    && !url.startsWith(Proxy.getUrl(false) + "?")) return url;
            start = url.indexOf('?') + 1;
        }
        String query = url.substring(start);
        if (query.startsWith(PARAM + "=") || query.contains("&" + PARAM + "=")) return url;
        return url.substring(0, start) + PARAM + "=" + key + "&" + query;
    }

    static <T> T resolve(Map<String, T> handlers, String key) {
        if (key != null) return handlers.get(key);
        // Untagged legacy requests are safe only when the handler is unambiguous.
        return handlers.size() == 1 ? handlers.values().stream().findFirst().orElse(null) : null;
    }
}
