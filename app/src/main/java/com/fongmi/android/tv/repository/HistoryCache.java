package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/** Bounded snapshot cache. A pending write takes priority over an older database read. */
final class HistoryCache {
    private final Map<String, History> entries = new ConcurrentHashMap<>();
    private static final int MAX_CACHE_SIZE = 512;
    private final Predicate<String> writing;

    HistoryCache(Predicate<String> writing) {
        this.writing = writing;
    }

    void updatePoster(String key, long time, String previous, String picture) {
        entries.computeIfPresent(key, (ignored, current) -> {
            if (current.getCreateTime() != time || !java.util.Objects.equals(current.getVodPic(), previous)) return current;
            History updated = current.copy();
            updated.setVodPic(picture);
            return updated;
        });
    }

    void clear() { entries.clear(); }

    History get(int cid, String key) {
        return copy(entries.get(cacheKey(cid, key)));
    }

    static String cacheKey(int cid, String key) {
        return cid + "@" + key;
    }

    History store(History item, boolean fromStorage) {
        if (item == null) return null;
        String key = cacheKey(item.getCid(), item.getKey());
        History chosen = entries.compute(key, (ignored, old) -> {
            if (old != null && HistoryMergePolicy.supersedes(old, item)) return old;
            // A recent-list read can race a pending seek or an episode change.
            // The database still contains the previous snapshot until the writer drains.
            if (fromStorage && old != null && writing.test(key)
                    && !HistoryMergePolicy.supersedes(item, old)) return old;
            if (old != null && old.getCreateTime() == item.getCreateTime()
                    && old.getPosition() > 0 && item.getPosition() <= 0 && HistoryMergePolicy.sameEpisode(old, item)) return old;
            return copy(item);
        });
        trimCache();
        return copy(chosen);
    }

    List<History> read(List<History> items) {
        List<History> cached = new ArrayList<>(items.size());
        for (History item : items) cached.add(store(item, true));
        return cached;
    }

    void remove(int cid, String key) {
        entries.remove(cacheKey(cid, key));
    }

    private void trimCache() {
        while (entries.size() > MAX_CACHE_SIZE) {
            String eldest = null;
            long oldestTime = Long.MAX_VALUE;
            for (Map.Entry<String, History> entry : entries.entrySet()) {
                History value = entry.getValue();
                long time = value == null ? Long.MIN_VALUE : value.getCreateTime();
                if (time < oldestTime) {
                    oldestTime = time;
                    eldest = entry.getKey();
                }
            }
            if (eldest == null) return;
            entries.remove(eldest);
        }
    }

    void remove(int cid) {
        removeMatching(cid, key -> true);
    }

    void removeMatching(int cid, Predicate<String> matches) {
        String prefix = cid + "@";
        for (String key : entries.keySet()) if (key.startsWith(prefix) && matches.test(key)) entries.remove(key);
    }

    List<History> mergeRows(List<Integer> cids, List<History> rows) {
        return mergeRows(cids, rows, null);
    }

    List<History> mergeRows(List<Integer> cids, List<History> rows, Predicate<History> match) {
        Map<String, History> merged = new LinkedHashMap<>();
        for (History row : rows) {
            String key = cacheKey(row.getCid(), row.getKey());
            // Large lists should not evict the entire hot cache on every home refresh.
            History item = rows.size() > MAX_CACHE_SIZE && !entries.containsKey(key) ? row : store(row, true);
            if (match == null || match.test(item)) merged.put(key, item);
        }
        for (History item : entries.values()) {
            if (!cids.contains(item.getCid())) continue;
            // Only queued changes can introduce a match absent from the persisted index.
            if (match != null && (!writing.test(cacheKey(item.getCid(), item.getKey())) || !match.test(item))) continue;
            String key = cacheKey(item.getCid(), item.getKey());
            History old = merged.get(key);
            if (HistoryMergePolicy.isNewerOrBetterSameVersion(item, old)) merged.put(key, copy(item));
        }
        List<History> result = new ArrayList<>(merged.values());
        result.sort((left, right) -> {
            if (HistoryMergePolicy.isNewerOrBetterSameVersion(left, right)) return -1;
            return HistoryMergePolicy.isNewerOrBetterSameVersion(right, left) ? 1 : 0;
        });
        return result;
    }

    private static History copy(History item) { return item == null ? null : item.copy(); }
}
