package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.fongmi.android.tv.bean.*;
import com.fongmi.android.tv.utils.PersistedEntryKey;

/** Application-scoped persistence, cache and synchronization implementation for History. */
public final class HistoryStorage {
    private final java.util.function.Supplier<com.fongmi.android.tv.db.dao.HistoryDao> dao;
    private final java.util.function.Consumer<String> deleteTracks;
    private final Runnable changed;
    private final java.util.concurrent.Executor WRITE_EXECUTOR;
    private final java.util.concurrent.Executor syncExecutor;
    private final java.util.function.LongSupplier clock;
    private final HistoryAggregator titles;
    private final HistoryTitleIndex titleIndex;
    public HistoryStorage(java.util.function.Supplier<com.fongmi.android.tv.db.dao.HistoryDao> dao,
                          java.util.function.Consumer<String> deleteTracks, Runnable changed,
                          java.util.concurrent.Executor writer, java.util.concurrent.Executor syncExecutor,
                          java.util.function.LongSupplier clock, java.util.function.Function<String, String> translate) {
        this.dao = dao; this.deleteTracks = deleteTracks; this.changed = changed;
        this.WRITE_EXECUTOR = writer; this.syncExecutor = syncExecutor; this.clock = clock; this.titles = new HistoryAggregator(translate);
        this.titleIndex = new HistoryTitleIndex(titles);
    }

    private final Map<String, PendingWrite> PENDING_WRITES = new ConcurrentHashMap<>();
    private final Set<String> ACTIVE_WRITES = ConcurrentHashMap.newKeySet();
    private final HistoryCache snapshots = new HistoryCache(ACTIVE_WRITES::contains);
    private final Map<String, Long> WRITE_VERSIONS = new ConcurrentHashMap<>();
    private final Object WRITE_LOCK = new Object();
    private final Object QUEUE_LOCK = new Object();
    private static final long REFRESH_THROTTLE_MS = 1000;
    private long lastRefreshAt;
    // Never reuse a version when an idle key leaves the queue and is enqueued again.
    private long writeSequence;

    void updatePoster(History item, String picture) {
        int cid = item.getCid();
        String key = item.getKey();
        long time = item.getCreateTime();
        String previous = item.getVodPic();
        if (isEmpty(picture) || picture.equals(previous)) return;
        WRITE_EXECUTOR.execute(() -> {
            synchronized (WRITE_LOCK) {
                String cacheKey = HistoryCache.cacheKey(cid, key);
                if (ACTIVE_WRITES.contains(cacheKey)) return;
                if (dao.get().updatePoster(cid, key, time, previous, picture) > 0) {
                    snapshots.updatePoster(cacheKey, time, previous, picture);
                }
            }
        });
    }

    public void clearCache() {
        synchronized (WRITE_LOCK) {
            titleIndex.clear();
            snapshots.clear();
        }
    }

    public void cancelPendingWrites() {
        synchronized (WRITE_LOCK) {
            synchronized (QUEUE_LOCK) {
                for (String key : WRITE_VERSIONS.keySet()) WRITE_VERSIONS.put(key, ++writeSequence);
                PENDING_WRITES.clear();
            }
        }
    }

    public void withWritesPaused(Runnable action) {
        synchronized (WRITE_LOCK) {
            cancelPendingWrites();
            action.run();
        }
    }

    public History create(String key, int cid, Vod vod, float speed, PersistenceScope scope) {
        History history = new History();
        history.setKey(key);
        history.setCid(cid);
        history.setVodName(vod.getVodName());
        history.setVodPic(vod.getVodPic());
        findEpisode(history, vod.getVodFlags(), scope);
        history.setSpeed(speed);
        return history;
    }

    public History prepare(History history, String key, int cid, Vod vod, float speed, String mark, PersistenceScope scope) {
        History prepared = history == null ? create(key, cid, vod, speed, scope) : history.copy();
        prepared.setKey(key);
        prepared.setCid(cid);
        prepared.setVodName(vod.getVodName());
        // create() has already resolved the episode for a new history entry.
        if (history != null) findEpisode(prepared, vod.getVodFlags(), scope);
        if (!TextValues.isEmpty(mark)) HistoryEpisodeMatcher.applyEpisodeMark(prepared, vod.getVodFlags(), mark);
        // A progress match can belong to another site with a different image base URL.
        if (history != null && (!vod.getVodPic().isEmpty() || history.getCid() != cid || !key.equals(history.getKey()))) {
            prepared.setVodPic(vod.getVodPic());
        }
        return prepared;
    }

    private String rawSiteKey(String key) {
        return PersistedEntryKey.rawSite(key);
    }

    private boolean isEmpty(String value) {
        return value == null || value.length() == 0;
    }

    private History cache(History item) {
        return snapshots.store(item, false);
    }

    public int keyCid(String key, int fallback) {
        return PersistedEntryKey.config(key, fallback);
    }

    List<History> recent(PersistenceScope scope, int limit) {
        if (limit <= 0) return Collections.emptyList();
        synchronized (WRITE_LOCK) {
            List<Integer> ids = scope.ids();
            List<History> rows = titleIndex.recent(dao.get(), ids, limit);
            List<History> visible = titles.aggregateByName(snapshots.mergeRows(ids, rows, item -> true));
            return visible.size() <= limit ? visible : new ArrayList<>(visible.subList(0, limit));
        }
    }

    /** Returns loaded history for UI display, aggregated by normalized title across the scope. */
    public List<History> getLoaded(PersistenceScope scope) {
        List<Integer> cids = scope.ids();
        List<History> items = cids.size() == 1 ? get(cids.get(0)) : snapshots.mergeRows(cids, dao.get().find(cids));
        return titles.aggregateByName(items);
    }

    /** Returns raw per-config history entries without title aggregation (used by sync/backup). */
    public List<History> get(int cid) {
        return snapshots.mergeRows(Collections.singletonList(cid), dao.get().find(cid));
    }

    public static boolean isNewerOrBetterSameVersion(History item, History old) {
        return HistoryMergePolicy.isNewerOrBetterSameVersion(item, old);
    }

    public History find(String key, int fallback) {
        int cid = keyCid(key, fallback);
        History item = snapshots.get(cid, key);
        return item != null ? item : snapshots.store(dao.get().find(cid, key), true);
    }

    public void delete(int cid) {
        synchronized (WRITE_LOCK) {
            cancelWrites(cid);
            dao.get().delete(cid);
            titleIndex.clear();
            snapshots.remove(cid);
        }
        changed.run();
    }

    public void deleteLoaded(PersistenceScope scope) {
        List<Integer> cids = scope.ids();
        synchronized (WRITE_LOCK) {
            for (Integer cid : cids) cancelWrites(cid);
            dao.get().delete(cids);
            titleIndex.clear();
            for (Integer cid : cids) snapshots.remove(cid);
        }
        changed.run();
    }

    private void merge(History subject, List<History> items, boolean force) {
        for (History item : items) {
            if (HistoryMergePolicy.mergeInto(subject, item, force)) deleteSelf(item);
        }
    }

    public void update(History subject, PersistenceScope scope) {
        synchronized (WRITE_LOCK) {
            merge(subject, find(subject, scope), false);
            save(subject);
        }
    }

    public History update(History subject, int cid, PersistenceScope scope) {
        return update(subject, cid, find(subject, scope));
    }

    public History update(History subject, int cid, List<History> items) {
        synchronized (WRITE_LOCK) {
            subject.setKey(PersistedEntryKey.rebase(subject.getKey(), cid));
            subject.setCid(cid);
            merge(subject, items, true);
            return save(subject);
        }
    }

    public History save(History subject) {
        return save(subject, true);
    }

    private History save(History subject, boolean cancelPending) {
        if (TextValues.isEmpty(subject.getKey())) return subject;
        synchronized (WRITE_LOCK) {
            History latest = latestBeforeWrite(subject);
            if (latest != null && HistoryMergePolicy.supersedes(latest, subject)) return copy(latest);
            if (cancelPending) cancelWrite(subject.getCid(), subject.getKey());
            HistoryMergePolicy.preserveCurrentProgressIfNeeded(subject, latest);
            dao.get().insertOrUpdate(subject);
            titleIndex.saved(subject);
            return cache(subject);
        }
    }

    // Called under WRITE_LOCK on the writer, never during UI enqueue. A cold
    // cache can already contain the pending snapshot before the first DB read.
    private History latestBeforeWrite(History subject) {
        History persisted = dao.get().find(subject.getCid(), subject.getKey());
        History queued = snapshots.get(subject.getCid(), subject.getKey());
        if (persisted == null) return queued;
        if (queued == null || HistoryMergePolicy.supersedes(persisted, queued)) return cache(persisted);
        // Use a same-episode resume point to fill in a duration-only snapshot,
        // without replacing a pending episode switch in the visible cache.
        if (persisted.getCreateTime() == queued.getCreateTime() && HistoryMergePolicy.sameEpisode(persisted, queued)
                && isNewerOrBetterSameVersion(persisted, queued)) return persisted;
        return queued;
    }

    public void saveAsync(History subject) {
        if (isEmpty(subject.getKey())) return;
        History snapshot = copy(subject);
        String key = HistoryCache.cacheKey(snapshot.getCid(), snapshot.getKey());
        synchronized (QUEUE_LOCK) {
            PendingWrite pending = PENDING_WRITES.get(key);
            if (pending != null && HistoryMergePolicy.supersedes(pending.item, snapshot)) return;
            if (HistoryMergePolicy.supersedes(cache(snapshot), snapshot)) return;
            long version = ++writeSequence;
            WRITE_VERSIONS.put(key, version);
            PENDING_WRITES.put(key, new PendingWrite(snapshot, version));
            scheduleWrite(key);
        }
    }

    private void scheduleWrite(String key) {
        if (!ACTIVE_WRITES.add(key)) return;
        try {
            WRITE_EXECUTOR.execute(() -> drainWrite(key));
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            // Submission runs under QUEUE_LOCK. Do not leave an unscheduled key marked active.
            ACTIVE_WRITES.remove(key);
            PendingWrite pending = PENDING_WRITES.remove(key);
            WRITE_VERSIONS.remove(key);
            if (pending != null) snapshots.remove(pending.item.getCid(), pending.item.getKey());
            ThreadPools.log(rejected, "History writer rejected progress update.");
        }
    }

    private void drainWrite(String key) {
        try {
            PendingWrite pending;
            while ((pending = PENDING_WRITES.remove(key)) != null) {
                synchronized (WRITE_LOCK) {
                    synchronized (QUEUE_LOCK) {
                        if (pending.version != WRITE_VERSIONS.getOrDefault(key, 0L)) continue;
                    }
                    // Never hold the enqueue lock during disk I/O: lifecycle saves
                    // must not wait for a slow database transaction on the UI thread.
                    try {
                        History latest = latestBeforeWrite(pending.item);
                        if (latest != null && HistoryMergePolicy.supersedes(latest, pending.item)) continue;
                        HistoryMergePolicy.preserveCurrentProgressIfNeeded(pending.item, latest);
                        dao.get().insertOrUpdate(pending.item);
                    } catch (RuntimeException failure) {
                        synchronized (QUEUE_LOCK) {
                            // A newer queued seek owns the cache now, even if this transaction failed.
                            if (pending.version == WRITE_VERSIONS.getOrDefault(key, 0L)) {
                                snapshots.remove(pending.item.getCid(), pending.item.getKey());
                            }
                        }
                        ThreadPools.log(failure, "Failed to persist playback history.");
                        continue;
                    }
                    titleIndex.saved(pending.item);
                    synchronized (QUEUE_LOCK) {
                        if (pending.version == WRITE_VERSIONS.getOrDefault(key, 0L)) cache(pending.item);
                    }
                    notifyHistoryChangedLocked();
                }
            }
        } finally {
            synchronized (QUEUE_LOCK) {
                ACTIVE_WRITES.remove(key);
                if (PENDING_WRITES.containsKey(key)) scheduleWrite(key);
                else WRITE_VERSIONS.remove(key);
            }
        }
    }

    private void notifyHistoryChangedLocked() {
        long now = clock.getAsLong();
        if (now - lastRefreshAt < REFRESH_THROTTLE_MS) return;
        lastRefreshAt = now;
        changed.run();
    }

    /**
     * The history list shows one card per title, so deleting it must remove every row with that
     * title, whatever its duration. Otherwise a hidden row takes the card's place.
     */
    public History delete(History subject, PersistenceScope scope) {
        synchronized (WRITE_LOCK) {
            if (!TextValues.isEmpty(titles.normalizedName(subject.getVodName()))) {
                for (History item : find(subject, scope)) deleteSelf(item, false);
            }
            deleteSelf(subject, false);
        }
        changed.run();
        return subject;
    }

    private History deleteSelf(History subject) {
        return deleteSelf(subject, true);
    }

    private History deleteSelf(History subject, boolean notify) {
        synchronized (WRITE_LOCK) {
            cancelWrite(subject.getCid(), subject.getKey());
            dao.get().delete(subject.getCid(), subject.getKey());
            titleIndex.remove(subject.getKey());
            deleteTracks.accept(subject.getKey());
            snapshots.remove(subject.getCid(), subject.getKey());
        }
        if (notify) changed.run();
        return subject;
    }

    private void cancelWrites(int cid) {
        String prefix = cid + "@";
        for (String key : WRITE_VERSIONS.keySet()) if (key.startsWith(prefix)) cancelWrite(key);
    }

    private void cancelWrite(int cid, String key) {
        cancelWrite(HistoryCache.cacheKey(cid, key));
    }

    private void cancelWrite(String key) {
        synchronized (QUEUE_LOCK) {
            WRITE_VERSIONS.put(key, ++writeSequence);
            PENDING_WRITES.remove(key);
            if (!ACTIVE_WRITES.contains(key)) WRITE_VERSIONS.remove(key);
        }
    }

    public List<History> find(History subject, PersistenceScope scope) {
        return find(subject, scope.ids());
    }

    private List<History> find(History subject, List<Integer> cids) {
        String name = titles.normalizedName(subject.getVodName());
        if (!TextValues.isEmpty(name)) return findByNormalizedName(name, cids);
        List<History> items = dao.get().findByName(cids, subject.getVodName());
        Map<String, History> unique = new LinkedHashMap<>();
        for (History item : snapshots.read(items)) {
            String key = HistoryCache.cacheKey(item.getCid(), item.getKey());
            if (isNewerOrBetterSameVersion(item, unique.get(key))) unique.put(key, item);
        }
        return new ArrayList<>(unique.values());
    }

    public List<History> find(History subject, int cid) {
        return find(subject, Collections.singletonList(cid));
    }

    public History findBestMatch(History subject, PersistenceScope scope) {
        History best = null;
        for (History item : find(subject, scope)) {
            if (item.getCid() != subject.getCid() || !HistoryMergePolicy.sameWork(subject, item)) continue;
            if (!Objects.equals(rawSiteKey(PersistedEntryKey.site(item.getKey())), rawSiteKey(PersistedEntryKey.site(subject.getKey())))) continue;
            if (best == null || isNewerOrBetterSameVersion(item, best)) best = item;
        }
        return copy(best);
    }

    private List<History> findByNormalizedName(String name, List<Integer> cids) {
        synchronized (WRITE_LOCK) {
            List<History> rows = titleIndex.find(dao.get(), cids, name);
            return snapshots.mergeRows(cids, rows, item -> name.equals(titles.normalizedName(item.getVodName())));
        }
    }

    public void findEpisode(History subject, List<Flag> flags, PersistenceScope scope) {
        HistoryEpisodeMatcher.initialize(subject, flags);
        HistoryEpisodeMatcher.restore(subject, flags, find(subject, scope));
    }

    public void startSync(int cid, List<History> targets) {
        startSync(cid, targets, new SyncAccess() {
            @Override public List<History> find(History target, int config) { return HistoryStorage.this.find(target, config); }
            @Override public void update(History target, int config, List<History> items) { HistoryStorage.this.update(target, config, items); }
        });
    }

    public interface SyncAccess {
        List<History> find(History target, int config);
        void update(History target, int config, List<History> items);
    }

    public static void startSync(int cid, List<History> targets, SyncAccess access) {
        for (History target : targets) {
            List<History> items = access.find(target, cid);
            // Compare against the newest local route, independent of database order.
            boolean newer = true;
            for (History item : items) {
                if (item.getCreateTime() >= target.getCreateTime()) {
                    newer = false;
                    break;
                }
            }
            if (newer) access.update(target, cid, items);
        }
    }

    public void sync(int cid, List<History> targets, boolean force) {
        List<History> captured = copy(targets);
        syncExecutor.execute(() -> {
            synchronized (WRITE_LOCK) {
                if (force) {
                    if (!replaceHistory(cid, captured)) return;
                } else {
                    startSync(cid, captured);
                }
            }
            changed.run();
        });
    }

    // Called under WRITE_LOCK. Enqueue stays available while Room commits the replacement.
    private boolean replaceHistory(int cid, List<History> targets) {
        long cutoff;
        synchronized (QUEUE_LOCK) {
            cutoff = writeSequence;
        }
        try {
            dao.get().replaceHistory(cid, replacementRows(cid, targets));
        } catch (RuntimeException failure) {
            com.fongmi.android.tv.utils.ThreadPools.log(failure, "History import rolled back.");
            return false;
        }
        titleIndex.clear();
        synchronized (QUEUE_LOCK) {
            snapshots.removeMatching(cid, key -> WRITE_VERSIONS.getOrDefault(key, 0L) <= cutoff);
            String prefix = cid + "@";
            for (String key : WRITE_VERSIONS.keySet()) {
                if (key.startsWith(prefix) && WRITE_VERSIONS.get(key) <= cutoff) cancelWrite(key);
            }
        }
        return true;
    }

    // Apply the usual sync ordering and merge rules without publishing intermediate rows.
    private List<History> replacementRows(int cid, List<History> targets) {
        Map<String, List<History>> groups = new LinkedHashMap<>();
        for (History target : targets) {
            if (target == null || target.getKey() == null || target.getKey().trim().isEmpty()) {
                throw new IllegalArgumentException("Missing history key");
            }
            target.setKey(PersistedEntryKey.rebase(target.getKey(), cid));
            target.setCid(cid);
        }
        startSync(cid, targets, new SyncAccess() {
            @Override public List<History> find(History target, int config) {
                String name = titles.normalizedName(target.getVodName());
                return groups.computeIfAbsent(isEmpty(name) ? target.getVodName() : name, ignored -> new ArrayList<>());
            }

            @Override public void update(History target, int config, List<History> items) {
                items.removeIf(item -> HistoryMergePolicy.mergeInto(target, item, true));
                items.add(target);
            }
        });
        List<History> rows = new ArrayList<>();
        for (List<History> group : groups.values()) rows.addAll(group);
        return rows;
    }

    private History copy(History item) { return item == null ? null : item.copy(); }

    private List<History> copy(List<History> items) {
        List<History> result = new ArrayList<>(items.size());
        for (History item : items) result.add(copy(item));
        return result;
    }

    private static class PendingWrite {

        private final History item;
        private final long version;

        private PendingWrite(History item, long version) {
            this.item = item;
            this.version = version;
        }
    }
}
