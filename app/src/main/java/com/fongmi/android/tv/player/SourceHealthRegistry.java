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
import java.util.function.LongSupplier;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Tracks per-source latency and failure counts so fast healthy sources rank first and broken ones sink. */
public final class SourceHealthRegistry {

    private static final long INCONCLUSIVE = -2L;
    // Ranks form separate bands: played < probed only < never measured < failed < circuit open.
    // A probe times one tiny response, so it cannot be compared with playback startup time.
    private static final long PROBE_ONLY_RANK = 10_000L;
    private static final long UNKNOWN_RANK = 20_000L;
    private static final long LATENCY_BUCKET_MS = 250L;
    private static final long BUFFER_PENALTY_MS = 1_500L;
    private static final double EMA_OLD_WEIGHT = 0.7d;
    private static final double EMA_NEW_WEIGHT = 0.3d;
    private static final long FAILURE_PENALTY = 30_000L;
    private static final long CIRCUIT_OPEN_PENALTY = 10_000_000L;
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
    private final ConcurrentHashMap<String, Object> probing = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private OkHttpClient probeBase;
    private OkHttpClient probeVariant;

    public SourceHealthRegistry() {
        // TV boxes can correct their wall clock after boot. Zero means never sampled.
        long start = System.nanoTime();
        clock = () -> 1L + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    SourceHealthRegistry(LongSupplier clock) {
        this.clock = clock;
    }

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
        long now = clock.getAsLong();
        entries.compute(key, (k, existing) -> {
            probing.remove(k);
            Entry next = isFresh(existing, now) ? existing : new Entry();
            next.probeFailed = false;
            updateHost(next, host);
            // Start a new average when actual startup replaces a handshake estimate.
            if (!hasMeasuredLatency(next, now)) next.latencyMs = -1L;
            updateLatency(next, latencyMs);
            next.measuredAt = now;
            next.failures = 0;
            next.failedAt = 0L;
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    private static boolean hasMeasuredLatency(Entry entry, long now) {
        return entry.measuredAt > 0 && now - entry.measuredAt <= ENTRY_TTL_MS;
    }

    private static void updateLatency(Entry entry, long latencyMs) {
        long sample = Math.max(1L, Math.min(latencyMs, 9_999L));
        entry.latencyMs = entry.latencyMs < 0 ? sample :
                Math.round(entry.latencyMs * EMA_OLD_WEIGHT + sample * EMA_NEW_WEIGHT);
    }

    public void recordBufferPenalty(String key) {
        if (key == null || key.isEmpty()) return;
        long now = clock.getAsLong();
        entries.compute(key, (k, existing) -> {
            probing.remove(k);
            Entry next = isFresh(existing, now) ? existing : new Entry();
            // A stall is not a successful start. Do not promote unknown or
            // probe-only lines into the measured playback band.
            if (next.latencyMs >= 0) {
                next.latencyMs = Math.min(9_999L, next.latencyMs + BUFFER_PENALTY_MS);
            }
            if (hasMeasuredLatency(next, now)) next.measuredAt = now;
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
        long now = clock.getAsLong();
        entries.compute(key, (k, existing) -> {
            probing.remove(k);
            Entry next = isFresh(existing, now) ? existing : new Entry();
            next.probeFailed = false;
            updateHost(next, host);
            next.failures = now - next.failedAt > ENTRY_TTL_MS ? 1 : Math.min(next.failures + 1, 100);
            next.failedAt = now;
            next.probedAt = now;
            return next;
        });
        evictIfNeeded(now);
    }

    public void clearFailures(String key) {
        if (key == null || key.isEmpty()) return;
        entries.computeIfPresent(key, (k, existing) -> {
            probing.remove(k);
            existing.probeFailed = false;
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
        return isFresh(entry, clock.getAsLong()) ? entry : null;
    }

    public long latencyMs(String key) {
        if (key == null || key.isEmpty()) return -1L;
        Entry entry = currentEntry(key);
        return entry == null ? -1L : entry.latencyMs;
    }

    public int failures(String key) {
        if (key == null || key.isEmpty()) return 0;
        Entry entry = currentEntry(key);
        return entry == null ? 0 : failureCount(entry, clock.getAsLong());
    }

    // A failed reachability check is a ranking hint, never a playback strike.
    private static int failureCount(Entry entry, long now) {
        int actual = now - entry.failedAt > ENTRY_TTL_MS ? 0 : entry.failures;
        return Math.max(actual, entry.probeFailed ? 1 : 0);
    }

    public boolean isCircuitOpen(String key) {
        if (key == null || key.isEmpty()) return false;
        Entry entry = currentEntry(key);
        return entry != null && isCircuitOpen(entry, clock.getAsLong());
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
        long now = clock.getAsLong();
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

    // Playback samples have their own namespace. A fast search must never erase a bad playback result.
    private String playbackKey(String key) { return "vod:" + key; }

    public void recordPlayback(String site, String flag, long startup, long buffering, int height, int player, boolean failed) {
        if (site == null || site.isEmpty() || flag == null || flag.isEmpty()) return;
        long now = clock.getAsLong();
        for (String key : new String[]{site, flagKey(site, flag)}) {
            entries.compute(playbackKey(key), (ignored, existing) -> {
                Entry next = isFresh(existing, now) ? existing : new Entry();
                // Recent outcomes dominate, but a single good start cannot erase repeated failures.
                double sample = failed ? 35000 : Math.min(8000, Math.max(0, startup))
                        + Math.min(20000, Math.max(0, buffering) * 2) - Math.min(1500, Math.max(0, height));
                next.cost = next.probedAt == 0 ? Math.round(sample) : Math.round(next.cost * .6 + sample * .4);
                next.probedAt = now;
                next.player = failed ? -1 : player;
                return next;
            });
        }
        evictIfNeeded(now);
    }

    public int preferredPlayer(String site, int fallback) {
        Entry sample = currentEntry(playbackKey(site));
        return sample != null && sample.player >= 0 && sample.cost < 10000 ? sample.player : fallback;
    }

    public long playbackRank(String site) {
        Entry sample = currentEntry(playbackKey(site));
        long network = scoreRank(site);
        if (sample == null || network >= FAILURE_PENALTY) return network;
        return sample.cost - 10000L;
    }

    public long flagScoreRank(String siteKey, String flag) {
        String key = flagKey(siteKey, flag);
        Entry entry = currentEntry(key);
        // Lines are only compared with their siblings; the site's search time says nothing about them.
        if (entry == null) return UNKNOWN_RANK;
        String host = entry.lastHost;
        Entry hostEntry = host == null ? null : currentEntry(host);
        long rank = scoreRank(entry);
        Entry sample = currentEntry(playbackKey(key));
        long measured = hostEntry == null ? rank : Math.max(rank, scoreRank(hostEntry));
        return sample == null ? measured : measured + sample.cost - 8000L;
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
            return Long.compare(ranks.getOrDefault(a.getFlag(), UNKNOWN_RANK),
                    ranks.getOrDefault(b.getFlag(), UNKNOWN_RANK));
        });
        return sorted;
    }

    public long scoreRank(String key) {
        if (key == null || key.isEmpty()) return UNKNOWN_RANK;
        Entry entry = currentEntry(key);
        return entry == null ? UNKNOWN_RANK : scoreRank(entry);
    }

    private long scoreRank(Entry entry) {
        long now = clock.getAsLong();
        long base = UNKNOWN_RANK;
        if (entry.latencyMs >= 0) {
            base = (entry.latencyMs / LATENCY_BUCKET_MS) * LATENCY_BUCKET_MS;
            if (!hasMeasuredLatency(entry, now)) base += PROBE_ONLY_RANK;
        }
        long penalty = failureCount(entry, now) * FAILURE_PENALTY;
        if (isCircuitOpen(entry, now)) penalty += CIRCUIT_OPEN_PENALTY;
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
        executor.execute(() -> probe(key, true, () -> measure(url, headers, timeoutMs)));
    }

    // Acquire inside the task so discarded work never reserves a key. Playback
    // updates revoke the token under the same per-key lock as the result below.
    long probe(String key, boolean respectCooldown, java.util.function.LongSupplier measure) {
        Object token = new Object();
        if (probing.putIfAbsent(key, token) != null) return -1L;
        try {
            if (respectCooldown && recentlyProbed(key)) return -1L;
            long elapsed = measure.getAsLong();
            if (elapsed == INCONCLUSIVE) return -1L;
            long now = clock.getAsLong();
            entries.compute(key, (k, existing) -> {
                if (probing.get(k) != token) return existing;
                Entry next = isFresh(existing, now) ? existing : new Entry();
                next.probeFailed = elapsed < 0;
                if (elapsed >= 0 && !hasMeasuredLatency(next, now)) {
                    if (next.measuredAt != 0) next.latencyMs = -1L;
                    next.measuredAt = 0;
                    updateLatency(next, elapsed);
                }
                next.probedAt = now;
                return next;
            });
            evictIfNeeded(now);
            return elapsed;
        } finally {
            probing.remove(key, token);
        }
    }

    private boolean recentlyProbed(String url) {
        Entry existing = entries.get(url);
        if (existing == null) return false;
        long age = clock.getAsLong() - existing.probedAt;
        return age >= 0 && age < PROBE_COOLDOWN_MS;
    }

    public long probeUrl(String url, Map<String, String> headers, long timeoutMs) {
        if (url == null || url.isEmpty()) return -1L;
        return probe(url, false, () -> measure(url, headers, timeoutMs));
    }

    private long measure(String url, Map<String, String> headers, long timeoutMs) {
        if (timeoutMs <= 0 || timeoutMs > Integer.MAX_VALUE) return INCONCLUSIVE;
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
                    long result = probeResponse(response, start);
                    return base == OkHttp.client() ? result : INCONCLUSIVE;
                }
            }
            URI uri = URI.create(url);
            int port = defaultTcpProbePort(uri);
            if (port > 0 && uri.getHost() != null && !uri.getHost().isEmpty()) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(uri.getHost(), port), (int) timeoutMs);
                    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                }
            }
            return INCONCLUSIVE;
        } catch (Exception ignored) {
            return base == null || base == OkHttp.client() ? -1L : INCONCLUSIVE;
        }
    }

    static long probeResponse(Response response, long start) throws java.io.IOException {
        int code = response.code();
        if (code == 405 || code == 416 || code == 501) return INCONCLUSIVE;
        if (!response.isSuccessful()) return -1L;
        String type = response.header("Content-Type", "").toLowerCase(java.util.Locale.ROOT);
        if (type.startsWith("text/html") || type.startsWith("application/json")) return -1L;
        // The one-byte range must yield data. Headers alone can arrive immediately
        // even when a live stream stalls or returns an empty success response.
        if (response.body() == null || !response.body().source().request(1)) return -1L;
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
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
        long now = clock.getAsLong();
        int count = 0;
        for (Entry entry : entries.values()) if (isFresh(entry, now)) count++;
        return count;
    }

    public int circuitOpenCount() {
        long now = clock.getAsLong();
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

    public void clear() {
        probing.clear();
        entries.clear();
    }

    private static final class Entry {
        volatile long cost;
        volatile int player = -1;
        volatile long latencyMs = -1L;
        volatile long measuredAt;
        volatile int failures;
        volatile boolean probeFailed;
        volatile long failedAt;
        volatile long probedAt;
        volatile String lastHost;
    }
}
