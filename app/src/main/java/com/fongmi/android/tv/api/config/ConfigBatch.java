package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.utils.OrderedParallelMapper;
import com.fongmi.android.tv.utils.TextValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Function;

/** Shared subscription ordering and cancellation. Callers decide when to publish or refresh cached data. */
final class ConfigBatch {
    private ConfigBatch() {}

    private static Map<String, Config> byUrl(List<Config> configs) {
        Map<String, Config> sources = new LinkedHashMap<>();
        for (Config item : configs) {
            String url = normalizeConfigUrl(item.getUrl());
            if (!TextValues.isEmpty(url)) sources.putIfAbsent(url, item);
        }
        return sources;
    }

    static List<Config> getUniqueConfigs(List<Config> configs) {
        Map<String, Config> sources = byUrl(configs);
        sources.forEach((url, item) -> {
            if (!url.equals(item.getUrl())) item.url(url);
        });
        return new ArrayList<>(sources.values());
    }

    static List<String> getConfigUrls(List<Config> configs) {
        return new ArrayList<>(byUrl(configs).keySet());
    }

    static String normalizeConfigUrl(String url) {
        return url == null ? "" : url.trim();
    }

    static <T> List<T> load(ExecutorService executor, List<Config> sources, boolean cacheFirst,
                            Function<Config, T> cached, Function<Config, T> fetch,
                            Consumer<Config> onCacheHit, Consumer<Throwable> log) {
        ConfigLoadTask.check();
        try {
            List<T> results = OrderedParallelMapper.map(executor, sources, ConfigLoadTask.bind(item -> {
                ConfigLoadTask.check();
                T result = cacheFirst ? cached.apply(item) : null;
                if (result == null) return fetch.apply(item);
                onCacheHit.accept(item);
                return result;
            }), log);
            // Workers may have been cancelled while the owner was waiting for ordered results.
            ConfigLoadTask.check();
            return results;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Configuration load interrupted");
        }
    }
}
