package com.fongmi.android.tv.player;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.OkHttp;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Tracks per-source latency and failure counts so fast healthy sources rank first and broken ones sink. */
public final class SourceHealthRegistry {

    private static final long UNKNOWN_LATENCY_MS = 5_000L;
    private static final long LATENCY_BUCKET_MS = 250L;
    private static final long FAILURE_PENALTY = 10_000L;
    private static final long CIRCUIT_OPEN_PENALTY = 1_000_000L;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    private static final long CIRCUIT_COOLDOWN_MS = 10 * 60_000L;
    private static final long PROBE_COOLDOWN_MS = 60_000L;
    private static final SourceHealthRegistry INSTANCE = new SourceHealthRegistry();

    public static SourceHealthRegistry get() {
        return INSTANCE;
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, OkHttpClient> probeClients = new ConcurrentHashMap<>();

    private OkHttpClient probeClient(long timeoutMs) {
        return probeClients.computeIfAbsent(timeoutMs, timeout -> OkHttp.client().newBuilder()
                .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .build());
    }

    public void recordSuccess(String key, long latencyMs) {
        if (key == null || key.isEmpty()) return;
        long clamped = Math.max(1L, Math.min(latencyMs, 9_999L));
        entries.compute(key, (k, existing) -> {
            Entry next = existing == null ? new Entry() : existing;
            next.latencyMs = clamped;
            next.failures = 0;
            next.probedAt = System.currentTimeMillis();
            return next;
        });
    }

    public void recordFailure(String key) {
        if (key == null || key.isEmpty()) return;
        entries.compute(key, (k, existing) -> {
            Entry next = existing == null ? new Entry() : existing;
            next.failures = Math.min(next.failures + 1, 100);
            next.probedAt = System.currentTimeMillis();
            return next;
        });
    }

    public void clearFailures(String key) {
        if (key == null || key.isEmpty()) return;
        entries.computeIfPresent(key, (k, existing) -> {
            existing.failures = 0;
            return existing;
        });
    }

    public long latencyMs(String key) {
        if (key == null || key.isEmpty()) return -1L;
        Entry entry = entries.get(key);
        return entry == null ? -1L : entry.latencyMs;
    }

    public int failures(String key) {
        if (key == null || key.isEmpty()) return 0;
        Entry entry = entries.get(key);
        return entry == null ? 0 : entry.failures;
    }

    public boolean isCircuitOpen(String key) {
        if (key == null || key.isEmpty()) return false;
        Entry entry = entries.get(key);
        return entry != null && isCircuitOpen(entry, System.currentTimeMillis());
    }

    private static boolean isCircuitOpen(Entry entry, long now) {
        return entry.failures >= CIRCUIT_FAILURE_THRESHOLD && now - entry.probedAt < CIRCUIT_COOLDOWN_MS;
    }

    public static String flagKey(String siteKey, String flag) {
        if (siteKey == null || siteKey.isEmpty() || flag == null || flag.isEmpty()) return "";
        return siteKey + "#" + flag;
    }

    public void recordFlagSuccess(String siteKey, String flag, long latencyMs) {
        String key = flagKey(siteKey, flag);
        if (!key.isEmpty()) recordSuccess(key, latencyMs);
    }

    public void recordFlagFailure(String siteKey, String flag) {
        String key = flagKey(siteKey, flag);
        if (!key.isEmpty()) recordFailure(key);
    }

    public long flagScoreRank(String siteKey, String flag) {
        String key = flagKey(siteKey, flag);
        if (!key.isEmpty() && entries.containsKey(key)) return scoreRank(key);
        return scoreRank(siteKey);
    }

    public List<Flag> sortFlags(String siteKey, List<Flag> flags) {
        if (flags == null || flags.isEmpty()) return Collections.emptyList();
        if (flags.size() < 2) return flags;
        List<Flag> sorted = new ArrayList<>(flags);
        Map<String, Long> ranks = new HashMap<>(sorted.size());
        for (Flag flag : sorted) {
            if (flag == null) continue;
            ranks.putIfAbsent(flag.getFlag(), flagScoreRank(siteKey, flag.getFlag()));
        }
        sorted.sort((a, b) -> {
            if (a == null && b == null) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            return Long.compare(ranks.getOrDefault(a.getFlag(), UNKNOWN_LATENCY_MS),
                    ranks.getOrDefault(b.getFlag(), UNKNOWN_LATENCY_MS));
        });
        return sorted;
    }

    public long scoreRank(String key) {
        if (key == null || key.isEmpty()) return UNKNOWN_LATENCY_MS;
        Entry entry = entries.get(key);
        if (entry == null) return UNKNOWN_LATENCY_MS;
        long base = entry.latencyMs < 0 ? UNKNOWN_LATENCY_MS : (entry.latencyMs / LATENCY_BUCKET_MS) * LATENCY_BUCKET_MS;
        long penalty = entry.failures * FAILURE_PENALTY;
        if (isCircuitOpen(entry, System.currentTimeMillis())) penalty += CIRCUIT_OPEN_PENALTY;
        return penalty + base;
    }

    public int bestIndex(List<String> keys, int currentIndex) {
        if (keys == null || keys.isEmpty()) return 0;
        int safeCurrent = Math.max(0, Math.min(currentIndex, keys.size() - 1));
        int best = safeCurrent;
        long bestRank = scoreRank(keys.get(safeCurrent));
        boolean bestOpen = isCircuitOpen(keys.get(safeCurrent));
        for (int i = 0; i < keys.size(); i++) {
            String candidate = keys.get(i);
            boolean open = isCircuitOpen(candidate);
            long rank = scoreRank(candidate);
            if ((bestOpen && !open) || (bestOpen == open && rank < bestRank)) {
                bestOpen = open;
                bestRank = rank;
                best = i;
            }
        }
        return best;
    }

    public void probeAll(List<String> urls, Map<String, String> headers, long timeoutMs) {
        probeAll(urls, headers, timeoutMs, ThreadPools.search());
    }

    public void probeAll(List<String> urls, Map<String, String> headers, long timeoutMs, Executor executor) {
        if (urls == null || urls.size() <= 1 || executor == null) return;
        long now = System.currentTimeMillis();
        for (String url : urls) {
            if (url == null || url.isEmpty()) continue;
            Entry existing = entries.get(url);
            if (existing != null && now - existing.probedAt < PROBE_COOLDOWN_MS) continue;
            executor.execute(() -> probeUrl(url, headers, timeoutMs));
        }
    }

    public long probeUrl(String url, Map<String, String> headers, long timeoutMs) {
        if (url == null || url.isEmpty()) return -1L;
        long start = System.currentTimeMillis();
        try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                OkHttpClient client = probeClient(timeoutMs);
                Request.Builder builder = new Request.Builder().url(url).header("Range", "bytes=0-0");
                if (headers != null) {
                    for (Map.Entry<String, String> header : headers.entrySet()) {
                        if (header.getKey() != null && header.getValue() != null) {
                            builder.header(header.getKey(), header.getValue());
                        }
                    }
                }
                try (Response response = client.newCall(builder.build()).execute()) {
                    int code = response.code();
                    if (response.isSuccessful() || code == 206) {
                        long elapsed = System.currentTimeMillis() - start;
                        recordSuccess(url, elapsed);
                        return elapsed;
                    }
                    if (code == 405 || code == 416 || code == 501) {
                        return -1L;
                    }
                }
                recordFailure(url);
                return -1L;
            }
            URI uri = URI.create(url);
            if (uri.getHost() != null && !uri.getHost().isEmpty()) {
                int port = uri.getPort() > 0 ? uri.getPort() : ("rtsp".equalsIgnoreCase(uri.getScheme()) ? 554 : 1935);
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(uri.getHost(), port), (int) timeoutMs);
                    long elapsed = System.currentTimeMillis() - start;
                    recordSuccess(url, elapsed);
                    return elapsed;
                }
            }
        } catch (Throwable ignored) {
            recordFailure(url);
        }
        return -1L;
    }

    public void clear() {
        entries.clear();
    }

    private static final class Entry {
        volatile long latencyMs = -1L;
        volatile int failures;
        volatile long probedAt;
    }
}
