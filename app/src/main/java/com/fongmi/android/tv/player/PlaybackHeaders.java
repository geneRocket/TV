package com.fongmi.android.tv.player;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.utils.UrlUtil;
import com.google.common.net.HttpHeaders;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

public final class PlaybackHeaders {

    private PlaybackHeaders() {}

    public static Map<String, String> merge(Map<String, String> defaults, Map<String, String> overrides) {
        Map<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        putHeaders(result, defaults);
        putHeaders(result, overrides);
        return result;
    }

    static void putHeaders(Map<String, String> target, Map<String, String> source) {
        if (source == null) return;
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String name = entry.getKey();
            target.put("ua".equalsIgnoreCase(name) ? HttpHeaders.USER_AGENT : UrlUtil.fixHeader(name), entry.getValue());
        }
    }

    static Map<String, String> mergeInlineHeaders(Map<String, String> headers, String url) {
        return merge(headers, UrlUtil.getTagHeaders(url));
    }

    public static Map<String, String> applyUserAgent(Map<String, String> headers) {
        Map<String, String> result = headers == null ? new HashMap<>() : new HashMap<>(headers);
        if (Setting.getUa().isEmpty()) return result;
        for (String name : result.keySet()) if (HttpHeaders.USER_AGENT.equalsIgnoreCase(name)) return result;
        result.put(HttpHeaders.USER_AGENT, Setting.getUa());
        return result;
    }
}
