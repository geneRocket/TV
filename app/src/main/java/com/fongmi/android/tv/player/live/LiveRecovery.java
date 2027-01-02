package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.utils.UrlUtil;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Main-thread recovery state shared by the TV and mobile live screens. */
public final class LiveRecovery {
    private final SourceHealthRegistry health = SourceHealthRegistry.get();
    private final Set<Channel> exhausted = new HashSet<>();
    private final Set<Integer> attempted = new HashSet<>();
    private final Set<String> visited = new HashSet<>();
    private Channel fallback;
    private EpgData program;

    private long replayPosition;
    private String current = "";
    private long started;
    private long latency = -1;

    public Set<String> visitedSources() { return visited; }

    public Channel playback(Channel selected) {
        return fallback == null ? selected : fallback;
    }

    public void useFallback(Channel channel) {
        attempted.clear();
        fallback = channel;
        channel.setLine(health.bestIndex(keys(channel), channel.getLine()));
    }

    public boolean beginChannel(Channel channel, boolean automatic) {
        if (automatic && exhausted.contains(channel)) return false;
        reset(automatic);
        List<String> urls = keys(channel);
        if (!urls.isEmpty()) channel.setLine(health.bestIndex(urls, channel.getLine()));
        return true;
    }

    public void reset(boolean automatic) {
        if (!automatic) exhausted.clear();
        attempted.clear();
        visited.clear();
        fallback = null;
        program = null;
        replayPosition = 0;
        current = "";
        started = 0;
        latency = -1;
    }

    public void replay(EpgData item) {
        reset(false);
        program = item;
    }

    public EpgData program() { return program; }

    public void rememberPosition(long position) {
        if (program != null && position > 0) replayPosition = position;
    }

    public long replayPosition() { return replayPosition; }

    // The same endpoint can require different inline headers. Keep their
    // measurements separate without putting the header values in saved scores.
    private static String key(Channel channel, int index) {
        String line = channel.getLineUrl(index);
        String url = UrlUtil.stripTag(line);
        if (url.isEmpty()) return url;
        int headers = channel.headersFor(index).hashCode();
        if (headers == 0 && url.equals(line)) return url;
        return url + (url.contains("#") ? "&" : "#") + "line=" + Integer.toHexString(31 * line.hashCode() + headers);
    }

    private static List<String> keys(Channel channel) {
        List<String> urls = new ArrayList<>(channel.getUrls().size());
        for (int i = 0; i < channel.getUrls().size(); i++) {
            urls.add(key(channel, i));
        }
        return urls;
    }

    public void load(Channel channel, Executor probes) {
        current = key(channel, channel.getLine());
        started = 0;
        latency = -1;
        if (channel.getUrls().size() < 2) return;
        Set<String> scheduled = new HashSet<>();
        for (int i = 0; i < channel.getUrls().size(); i++) {
            String line = channel.getLineUrl(i);
            String key = key(channel, i);
            // Playback measures the current line; a second connection could also be refused.
            if (key.isEmpty() || key.equals(current) || !scheduled.add(key)) continue;
            health.probeLine(key, UrlUtil.stripTag(line), channel.headersFor(i), 3000, probes);
            if (scheduled.size() >= 4) break;
        }
    }

    /** Only compare alternatives after stable playback. Never request the active stream twice. */
    public void probeNeighbors(List<Channel> group, Channel selected, Executor probes) {
        if (program != null || fallback != null || selected == null || group.size() < 2) return;
        int index = -1;
        for (int i = 0; i < group.size(); i++) if (group.get(i) == selected) { index = i; break; }
        if (index < 0) return;
        Set<String> scheduled = new HashSet<>();
        String active = UrlUtil.stripTag(selected.getLineUrl(selected.getLine()));
        for (int offset : new int[]{1, -1}) {
            int target = index + offset;
            if (target < 0 || target >= group.size()) continue;
            Channel other = group.get(target);
            if (other == null || other == selected || other.getUrls().size() < 2 || other.getDrm() != null
                    || other.isReplay() || other.getParse() != 0 || !other.getClick().isEmpty()) continue;
            int count = 0;
            for (int i = 0; i < other.getUrls().size() && count < 2; i++) {
                String url = UrlUtil.stripTag(other.getLineUrl(i));
                if (url.equals(active) || !(url.startsWith("http://") || url.startsWith("https://"))) continue;
                String key = key(other, i);
                if (!scheduled.add(key) || health.isCircuitOpen(key)) continue;
                health.probeLine(key, url, other.headersFor(i), 2000, probes);
                count++;
            }
        }
    }

    public void preparing() {
        if (program != null) return;
        started = System.nanoTime();
        latency = -1;
    }

    public void ready() {
        if (started == 0) return;
        latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        started = 0;
    }

    public void stable() {
        attempted.clear();
        exhausted.clear();
        replayPosition = 0;
        if (program != null || current.isEmpty() || latency < 0) return;
        health.recordSuccess(current, latency);
        String host = SourceHealthRegistry.hostKey(current);
        if (!host.isEmpty()) health.recordSuccess(host, latency);
        latency = -1;
    }

    public void failed() {
        failed(null);
    }

    public void failed(com.fongmi.android.tv.event.ErrorEvent event) {
        started = 0;
        latency = -1;
        if (program != null || current.isEmpty()) return;
        if (event != null && (event.isDecode() || event.getType() == com.fongmi.android.tv.event.ErrorEvent.Type.PARSE
                || event.getType() == com.fongmi.android.tv.event.ErrorEvent.Type.FLAG)) {
            return;
        }
        health.recordFailure(current);
        boolean badHttp = event != null
                && event.getCode() == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS;
        if (!badHttp) {
            String host = SourceHealthRegistry.hostKey(current);
            if (!host.isEmpty()) health.recordFailure(host);
        }
    }

    public boolean advance(Channel channel) {
        attempted.add(channel.getLine());
        List<String> candidates = keys(channel);
        Set<String> attemptedKeys = new HashSet<>();
        for (int index : attempted) {
            if (index >= 0 && index < candidates.size()) {
                String k = candidates.get(index);
                if (!k.isEmpty()) attemptedKeys.add(k);
            }
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (attempted.contains(i) || attemptedKeys.contains(candidates.get(i))) candidates.set(i, "");
        }
        int next = health.bestIndex(candidates, channel.getLine());
        if (candidates.isEmpty() || candidates.get(next).isEmpty()) return false;
        channel.setLine(next);
        return true;
    }

    public boolean exhaust(Channel channel) {
        return exhausted.add(channel);
    }
}
