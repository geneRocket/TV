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
import java.util.HashSet;
import java.util.Set;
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
    private static final long BUFFER_PENALTY_MS = 1_500L;
    private static final double EMA_OLD_WEIGHT = 0.7d;
    private static final double EMA_NEW_WEIGHT = 0.3d;
    private static final long FAILURE_PENALTY = 10_000L;
    private static final long CIRCUIT_OPEN_PENALTY = 1_000_000L;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 3;
    private static final long CIRCUIT_COOLDOWN_MS = 10 * 60_000L;
    private static final long PROBE_COOLDOWN_MS = 60_000L;
    private static final long ENTRY_TTL_MS = 60 * 60_000L;
    static final int MAX_ENTRIES = 512;
    private static final SourceHealthRegistry INSTANCE = new SourceHealthRegistry();

    public static SourceHealthRegistry get() {
        return INSTANCE;
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final Set<String> probing = ConcurrentHashMap.newKeySet();
    private OkHttpClient probeBase;
    private OkHttpClient probeVariant;

    // The base client changes when DNS, proxy or header policy is replaced.
    synchronized OkHttpClient probeClient(OkHttpClient base, long timeoutMs) {
        if (base != probeBase || probeVariant == null || probeVariant.callTimeoutMillis() != timeoutMs) {
            probeVariant = base.newBuilder()
                    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            probeBase = base;
        }
        return probeVariant;
    }

    public void recordSuccess(String key, long latencyMs) {
        recordSuccess(key, latencyMs, null);
    }

    private void recordSuccess(String key, long latencyMs, String host) {
        if (key == null || key.isEmpty()) return;
        long clamped = Math.max(1L, Math.min(latencyMs, 9_999L));
        long now = System.currentTimeMillis();
        entries.compute(key, (k, existing) -> {
            Entry next = isFresh(existing, now) ? existing : new Entry();
            updateHost(next, host);
            if (next.latencyMs < 0) next.latencyMs = clamped;
            else next.latencyMs = Math.max(1L, Math.min(9_999L, Math.round(next.latencyMs * EMA_OLD_WEIGHT + clamped * EMA_NEW_WEIGHT)));
            next.failures = 0;
            next.failedAt = 0L;
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    private void recordProbeSuccess(String key, long latencyMs) {
        if (key == null || key.isEmpty()) return;
        long clamped = Math.max(1L, Math.min(latencyMs, 9_999L));
        long now = System.currentTimeMillis();
        entries.compute(key, (k, existing) -> {
            Entry next = isFresh(existing, now) ? existing : new Entry();
            if (next.latencyMs < 0) next.latencyMs = clamped;
            else next.latencyMs = Math.max(1L, Math.min(9_999L, Math.round(next.latencyMs * EMA_OLD_WEIGHT + clamped * EMA_NEW_WEIGHT)));
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    public void recordBufferPenalty(String key) {
        if (key == null || key.isEmpty()) return;
        long now = System.currentTimeMillis();
        entries.compute(key, (k, existing) -> {
            Entry next = isFresh(existing, now) ? existing : new Entry();
            long base = next.latencyMs < 0 ? UNKNOWN_LATENCY_MS : next.latencyMs;
            next.latencyMs = Math.min(9_999L, base + BUFFER_PENALTY_MS);
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    public void recordFailure(String key) {
        recordFailure(key, null);
    }

    private void recordFailure(String key, String host) {
        if (key == null || key.isEmpty()) return;
        long now = System.currentTimeMillis();
        entries.compute(key, (k, existing) -> {
            Entry next = isFresh(existing, now) ? existing : new Entry();
            updateHost(next, host);
            next.failures = Math.min(next.failures + 1, 100);
            next.failedAt = now;
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    public void clearFailures(String key) {
        if (key == null || key.isEmpty()) return;
        entries.computeIfPresent(key, (k, existing) -> {
            existing.failures = 0;
            existing.failedAt = 0L;
            return existing;
        });
    }

    private static boolean isFresh(Entry entry, long now) {
        return entry != null && now - entry.probedAt <= ENTRY_TTL_MS;
    }

    private Entry currentEntry(String key) {
        Entry entry = entries.get(key);
        return isFresh(entry, System.currentTimeMillis()) ? entry : null;
    }

    public long latencyMs(String key) {
        if (key == null || key.isEmpty()) return -1L;
        Entry entry = currentEntry(key);
        return entry == null ? -1L : entry.latencyMs;
    }

    public int failures(String key) {
        if (key == null || key.isEmpty()) return 0;
        Entry entry = currentEntry(key);
        return entry == null ? 0 : entry.failures;
    }

    public boolean isCircuitOpen(String key) {
        if (key == null || key.isEmpty()) return false;
        Entry entry = currentEntry(key);
        return entry != null && isCircuitOpen(entry, System.currentTimeMillis());
    }

    private static boolean isCircuitOpen(Entry entry, long now) {
        return entry.failures >= CIRCUIT_FAILURE_THRESHOLD && entry.failedAt > 0 && now - entry.failedAt < CIRCUIT_COOLDOWN_MS;
    }

    public static String flagKey(String siteKey, String flag) {
        if (siteKey == null || siteKey.isEmpty() || flag == null || flag.isEmpty()) return "";
        return siteKey + "#" + flag;
    }

    public static String hostKey(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            if (host == null || host.isEmpty()) return "";
            String lower = host.toLowerCase(java.util.Locale.ROOT);
            if ("localhost".equals(lower) || "0.0.0.0".equals(lower) || "::1".equals(lower)
                    || "[::1]".equals(lower) || lower.startsWith("127.")) {
                return "";
            }
            return "host:" + lower;
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    // Update the association in the same compute as the measurement. Null means no
    // URL was supplied; an empty host denotes a route without a tracked CDN.
    private static void updateHost(Entry entry, String host) {
        if (host != null) entry.lastHost = host.isEmpty() ? null : host;
    }

    public void recordFlagSuccess(String siteKey, String flag, long latencyMs) {
        recordFlagSuccess(siteKey, flag, latencyMs, null);
    }

    public void recordFlagSuccess(String siteKey, String flag, long latencyMs, String url) {
        String key = flagKey(siteKey, flag);
        String host = hostKey(url);
        recordSuccess(key, latencyMs, url == null || url.trim().isEmpty() ? null : host);
        if (!host.isEmpty()) recordSuccess(host, latencyMs);
        clearFailures(siteKey);
    }

    public void recordFlagFailure(String siteKey, String flag) {
        recordFlagFailure(siteKey, flag, null);
    }

    public void recordFlagFailure(String siteKey, String flag, String url) {
        String key = flagKey(siteKey, flag);
        String host = hostKey(url);
        recordFailure(key, url == null || url.trim().isEmpty() ? null : host);
        if (!host.isEmpty()) recordFailure(host);
    }

    public void recordFlagBufferPenalty(String siteKey, String flag, String url) {
        String key = flagKey(siteKey, flag);
        String host = hostKey(url);
        if (!key.isEmpty()) recordBufferPenalty(key);
        if (!host.isEmpty()) recordBufferPenalty(host);
    }

    public boolean isFlagCircuitOpen(String siteKey, String flag) {
        return flagCooldownMs(siteKey, flag) > 0;
    }

    /** Automatic selection waits for both the line and its last CDN to recover. */
    public long flagCooldownMs(String siteKey, String flag) {
        String key = flagKey(siteKey, flag);
        if (key.isEmpty()) return 0;
        long now = System.currentTimeMillis();
        Entry line = entries.get(key);
        if (!isFresh(line, now)) return 0;
        String host = line.lastHost;
        return Math.max(remaining(line, now), host == null ? 0 : remaining(entries.get(host), now));
    }

    private static long remaining(Entry entry, long now) {
        if (!isFresh(entry, now) || !isCircuitOpen(entry, now)) return 0;
        return Math.max(0, Math.min(CIRCUIT_COOLDOWN_MS, CIRCUIT_COOLDOWN_MS - (now - entry.failedAt)));
    }

    public boolean hasHealthyFlag(String siteKey, List<Flag> flags) {
        if (flags == null || flags.isEmpty()) return false;
        for (Flag flag : flags) {
            if (flag == null || flag.getEpisodes().isEmpty()) continue;
            if (!isFlagCircuitOpen(siteKey, flag.getFlag())) return true;
        }
        return false;
    }

    public long flagScoreRank(String siteKey, String flag) {
        String key = flagKey(siteKey, flag);
        Entry entry = currentEntry(key);
        if (entry == null) return scoreRank(siteKey);
        String host = entry.lastHost;
        Entry hostEntry = host == null ? null : currentEntry(host);
        long rank = scoreRank(entry);
        return hostEntry == null ? rank : Math.max(rank, scoreRank(hostEntry));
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
        Entry entry = currentEntry(key);
        return entry == null ? UNKNOWN_LATENCY_MS : scoreRank(entry);
    }

    private static long scoreRank(Entry entry) {
        long base = entry.latencyMs < 0 ? UNKNOWN_LATENCY_MS : (entry.latencyMs / LATENCY_BUCKET_MS) * LATENCY_BUCKET_MS;
        long penalty = entry.failures * FAILURE_PENALTY;
        if (isCircuitOpen(entry, System.currentTimeMillis())) penalty += CIRCUIT_OPEN_PENALTY;
        return penalty + base;
    }

    public int bestIndex(List<String> keys, int currentIndex) {
        if (keys == null || keys.isEmpty()) return 0;
        int safeCurrent = Math.max(0, Math.min(currentIndex, keys.size() - 1));
        int best = safeCurrent;
        String currentKey = keys.get(safeCurrent);
        boolean bestValid = currentKey != null && !currentKey.isEmpty();
        long bestRank = bestValid ? urlScoreRank(currentKey) : Long.MAX_VALUE;
        boolean bestOpen = !bestValid || isUrlCircuitOpen(currentKey);
        for (int i = 0; i < keys.size(); i++) {
            String candidate = keys.get(i);
            if (candidate == null || candidate.isEmpty()) continue;
            boolean open = isUrlCircuitOpen(candidate);
            long rank = urlScoreRank(candidate);
            if (!bestValid || (bestOpen && !open) || (bestOpen == open && rank < bestRank)) {
                bestValid = true;
                bestOpen = open;
                bestRank = rank;
                best = i;
            }
        }
        return best;
    }

    private long urlScoreRank(String url) {
        long rank = scoreRank(url);
        String host = hostKey(url);
        Entry hostEntry = host.isEmpty() ? null : currentEntry(host);
        return hostEntry == null ? rank : Math.max(rank, scoreRank(hostEntry));
    }

    private boolean isUrlCircuitOpen(String url) {
        if (isCircuitOpen(url)) return true;
        String host = hostKey(url);
        return !host.isEmpty() && isCircuitOpen(host);
    }

    public void probeAll(List<String> urls, Map<String, String> headers, long timeoutMs) {
        probeAll(urls, headers, timeoutMs, ThreadPools.probes());
    }

    public void probeAll(List<String> urls, Map<String, String> headers, long timeoutMs, Executor executor) {
        if (urls == null || urls.size() <= 1 || executor == null) return;
        Map<String, String> snapshot = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
        Set<String> scheduled = new HashSet<>();
        for (String url : urls) {
            if (scheduled.add(url)) probeLine(url, url, snapshot, timeoutMs, executor);
        }
    }

    public void probeLine(String key, String url, Map<String, String> headers, long timeoutMs, Executor executor) {
        if (executor == null || key == null || key.isEmpty() || url == null || url.isEmpty() || recentlyProbed(key)) return;
        executor.execute(() -> {
            // Acquire inside the task so a discarded probe cannot block later batches.
            if (!probing.add(key)) return;
            try {
                if (!recentlyProbed(key)) probeUrl(key, url, headers, timeoutMs);
            } finally {
                probing.remove(key);
            }
        });
    }

    private boolean recentlyProbed(String url) {
        Entry existing = entries.get(url);
        if (existing == null) return false;
        long age = System.currentTimeMillis() - existing.probedAt;
        return age >= 0 && age < PROBE_COOLDOWN_MS;
    }

    public long probeUrl(String url, Map<String, String> headers, long timeoutMs) {
        return probeUrl(url, url, headers, timeoutMs);
    }

    private long probeUrl(String healthKey, String url, Map<String, String> headers, long timeoutMs) {
        if (url == null || url.isEmpty()) return -1L;
        long start = System.nanoTime();
        OkHttpClient base = null;
        try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                base = OkHttp.client();
                OkHttpClient client = probeClient(base, timeoutMs);
                Request.Builder builder = new Request.Builder().url(url).header("Range", "bytes=0-0");
                if (headers != null) {
                    for (Map.Entry<String, String> header : headers.entrySet()) {
                        String key = header.getKey();
                        String value = header.getValue();
                        if (key == null || value == null || key.trim().isEmpty()) continue;
                        if ("range".equalsIgnoreCase(key) || "host".equalsIgnoreCase(key)) continue;
                        try {
                            builder.header(key, value);
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                try (Response response = client.newCall(builder.build()).execute()) {
                    if (base != OkHttp.client()) return -1L;
                    int code = response.code();
                    if (response.isSuccessful() || code == 206) {
                        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                        recordProbeSuccess(healthKey, elapsed);
                        return elapsed;
                    }
                    if (code == 405 || code == 416 || code == 501) {
                        return -1L;
                    }
                }
                recordFailure(healthKey);
                return -1L;
            }
            URI uri = URI.create(url);
            int port = defaultTcpProbePort(uri);
            if (port > 0 && uri.getHost() != null && !uri.getHost().isEmpty()) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(uri.getHost(), port), (int) timeoutMs);
                    long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                    recordSuccess(healthKey, elapsed);
                    return elapsed;
                }
            }
        } catch (Exception ignored) {
            if (base == null || base == OkHttp.client()) recordFailure(healthKey);
        }
        return -1L;
    }

    static int defaultTcpProbePort(URI uri) {
        if (uri == null || uri.getScheme() == null) return -1;
        String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        int explicit = uri.getPort();
        switch (scheme) {
            case "rtsp":
            case "rtspt":
                return explicit > 0 ? explicit : 554;
            case "rtsps":
                return explicit > 0 ? explicit : 322;
            case "rtmp":
                return explicit > 0 ? explicit : 1935;
            case "rtmps":
                return explicit > 0 ? explicit : 443;
            default:
                return -1;
        }
    }

    public int trackedCount() {
        long now = System.currentTimeMillis();
        int count = 0;
        for (Entry entry : entries.values()) if (isFresh(entry, now)) count++;
        return count;
    }

    public int circuitOpenCount() {
        long now = System.currentTimeMillis();
        int count = 0;
        for (Entry entry : entries.values()) {
            if (isFresh(entry, now) && isCircuitOpen(entry, now)) count++;
        }
        return count;
    }

    private void evictIfNeeded(long now) {
        if (entries.size() <= MAX_ENTRIES) return;
        entries.entrySet().removeIf(e -> !isFresh(e.getValue(), now));
        while (entries.size() > MAX_ENTRIES) {
            String victim = null;
            long oldest = Long.MAX_VALUE;
            for (Map.Entry<String, Entry> entry : entries.entrySet()) {
                long ts = entry.getValue().probedAt;
                if (ts < oldest) {
                    oldest = ts;
                    victim = entry.getKey();
                }
            }
            if (victim == null) break;
            entries.remove(victim);
        }
    }

    public String exportSnapshotJson() {
        return exportSnapshotJson(System.currentTimeMillis());
    }

    String exportSnapshotJson(long now) {
        com.google.gson.JsonArray array = new com.google.gson.JsonArray();
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry e = item.getValue();
            if (!isFresh(e, now)) continue;
            com.google.gson.JsonObject obj = new com.google.gson.JsonObject();
            obj.addProperty("k", item.getKey());
            obj.addProperty("l", e.latencyMs);
            obj.addProperty("f", e.failures);
            obj.addProperty("fa", e.failedAt);
            obj.addProperty("p", e.probedAt);
            if (e.lastHost != null && !e.lastHost.isEmpty()) obj.addProperty("h", e.lastHost);
            array.add(obj);
        }
        return array.toString();
    }

    public void importSnapshotJson(String json) {
        importSnapshotJson(json, System.currentTimeMillis());
    }

    void importSnapshotJson(String json, long now) {
        if (json == null || json.trim().isEmpty()) return;
        com.google.gson.JsonArray array;
        try {
            array = com.google.gson.JsonParser.parseString(json).getAsJsonArray();
        } catch (RuntimeException malformedSnapshot) {
            return;
        }
        for (com.google.gson.JsonElement element : array) {
            if (!element.isJsonObject()) continue;
            try {
                restoreEntry(element.getAsJsonObject(), now);
            } catch (NumberFormatException malformedMeasurement) {
                // A damaged measurement must not prevent other lines from loading.
            }
        }
        evictIfNeeded(now);
    }

    private void restoreEntry(com.google.gson.JsonObject obj, long now) {
        String key = field(obj, "k", "");
        if (key.isEmpty()) return;
        long measured = Long.parseLong(field(obj, "p", "0"));
        if (measured <= 0 || measured > now || now - measured > ENTRY_TTL_MS) return;
        Entry entry = new Entry();
        entry.probedAt = measured;
        entry.latencyMs = Long.parseLong(field(obj, "l", "-1"));
        if (entry.latencyMs != -1 && (entry.latencyMs < 1 || entry.latencyMs > 9_999L)) return;
        entry.failures = Math.max(0, Math.min(100, Integer.parseInt(field(obj, "f", "0"))));
        entry.failedAt = Long.parseLong(field(obj, "fa", "0"));
        if (entry.failedAt < 0 || entry.failedAt > measured) return;
        String host = field(obj, "h", "");
        if (host.startsWith("host:") && host.length() > 5) entry.lastHost = host;
        // Startup restore races live playback. Prefer the live entry on equal timestamps.
        entries.merge(key, entry, (current, saved) -> current.probedAt >= saved.probedAt ? current : saved);
    }

    private static String field(com.google.gson.JsonObject obj, String key, String fallback) {
        com.google.gson.JsonElement value = obj.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    public void clear() {
        entries.clear();
    }

    private static final class Entry {
        volatile long latencyMs = -1L;
        volatile int failures;
        volatile long failedAt;
        volatile long probedAt;
        volatile String lastHost;
    }
}
