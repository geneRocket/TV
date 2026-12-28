package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.utils.EpisodeMatcher;
import com.fongmi.android.tv.utils.TextValues;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.fongmi.android.tv.bean.*;
import com.fongmi.android.tv.utils.PersistedEntryKey;
import com.fongmi.android.tv.utils.TitleNormalizer;

/** Application-scoped persistence, cache and synchronization implementation for History. */
public final class HistoryStorage {
    private final java.util.function.Supplier<com.fongmi.android.tv.db.dao.HistoryDao> dao;
    private final java.util.function.Consumer<String> deleteTracks;
    private final Runnable changed;
    private final java.util.concurrent.Executor WRITE_EXECUTOR;
    private final java.util.concurrent.Executor syncExecutor;
    private final java.util.function.LongSupplier clock;
    private final java.util.function.Function<String, String> translate;
    public HistoryStorage(java.util.function.Supplier<com.fongmi.android.tv.db.dao.HistoryDao> dao,
                          java.util.function.Consumer<String> deleteTracks, Runnable changed,
                          java.util.concurrent.Executor writer, java.util.concurrent.Executor syncExecutor,
                          java.util.function.LongSupplier clock, java.util.function.Function<String, String> translate) {
        this.dao = dao; this.deleteTracks = deleteTracks; this.changed = changed;
        this.WRITE_EXECUTOR = writer; this.syncExecutor = syncExecutor; this.clock = clock; this.translate = translate;
    }

    private static final long CLOCK_SKEW_MS = 10 * 60_000L;
    private final Map<String, History> CACHE = new ConcurrentHashMap<>();
    private static final int MAX_CACHE_SIZE = 512;
    private final Map<String, PendingWrite> PENDING_WRITES = new ConcurrentHashMap<>();
    private final Set<String> ACTIVE_WRITES = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> WRITE_VERSIONS = new ConcurrentHashMap<>();
    private final Object WRITE_LOCK = new Object();
    private final Object QUEUE_LOCK = new Object();
    private static final long REFRESH_THROTTLE_MS = 1000;
    private long lastRefreshAt;

    public void clearCache() {
        CACHE.clear();
    }

    public void cancelPendingWrites() {
        synchronized (WRITE_LOCK) {
            synchronized (QUEUE_LOCK) {
                for (String key : WRITE_VERSIONS.keySet()) WRITE_VERSIONS.merge(key, 1L, Long::sum);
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
        if (!TextValues.isEmpty(mark)) applyEpisodeMark(prepared, vod.getVodFlags(), mark);
        prepared.setVodPic(vod.getVodPic());
        return prepared;
    }

    private String rawSiteKey(String key) {
        return PersistedEntryKey.rawSite(key);
    }

    private boolean isEmpty(String value) {
        return value == null || value.length() == 0;
    }

    private String cacheKey(int cid, String key) {
        return cid + "@" + key;
    }

    // A stamp from the future means the clock was wrong when it was written (common on
    // TV boxes). Honoring it would silently drop every later save of that title.
    private static boolean supersedes(History held, History incoming) {
        return held.getCreateTime() > incoming.getCreateTime()
                && held.getCreateTime() <= System.currentTimeMillis() + CLOCK_SKEW_MS;
    }

    private History cache(History item) {
        return cache(item, false);
    }

    private History cache(History item, boolean fromStorage) {
        if (item == null) return null;
        String key = cacheKey(item.getCid(), item.getKey());
        History chosen = CACHE.compute(key, (ignored, old) -> {
            if (old != null && supersedes(old, item)) return old;
            // A recent-list read can race a pending seek or an episode change.
            // The database still contains the previous snapshot until the writer drains.
            if (fromStorage && old != null && ACTIVE_WRITES.contains(key)
                    && !supersedes(item, old)) return old;
            if (old != null && old.getCreateTime() == item.getCreateTime()
                    && old.getPosition() > 0 && item.getPosition() <= 0 && sameEpisode(old, item)) return old;
            return copy(item);
        });
        trimCache();
        return copy(chosen);
    }

    private List<History> cache(List<History> items) {
        List<History> cached = new ArrayList<>(items.size());
        for (History item : items) cached.add(cache(item, true));
        return cached;
    }

    private void removeCache(int cid, String key) {
        CACHE.remove(cacheKey(cid, key));
    }

    private void trimCache() {
        while (CACHE.size() > MAX_CACHE_SIZE) {
            String eldest = null;
            long oldestTime = Long.MAX_VALUE;
            for (Map.Entry<String, History> entry : CACHE.entrySet()) {
                History value = entry.getValue();
                long time = value == null ? Long.MIN_VALUE : value.getCreateTime();
                if (time < oldestTime) {
                    oldestTime = time;
                    eldest = entry.getKey();
                }
            }
            if (eldest == null) return;
            CACHE.remove(eldest);
        }
    }

    public int keyCid(String key, int fallback) {
        return PersistedEntryKey.config(key, fallback);
    }

    private void removeCache(int cid) {
        for (String key : new ArrayList<>(CACHE.keySet())) if (key.startsWith(cid + "@")) CACHE.remove(key);
    }

    /** Returns loaded history for UI display, aggregated by normalized title across the scope. */
    public List<History> getLoaded(PersistenceScope scope) {
        List<Integer> cids = scope.ids();
        List<History> items = cids.size() == 1 ? get(cids.get(0)) : copy(withCached(cids, cache(dao.get().find(cids))));
        return aggregateByName(items);
    }

    private List<History> aggregateByName(List<History> items) {
        // withCached already sorts newest first. Use the same work boundaries
        // as deletion so a hidden remake cannot replace a deleted card.
        Map<String, List<History>> grouped = new LinkedHashMap<>();
        List<History> visible = new ArrayList<>();
        for (History item : items) {
            if (item == null) continue;
            String name = normalizedName(item.getVodName());
            if (TextValues.isEmpty(name)) {
                visible.add(item);
                continue;
            }
            List<History> versions = grouped.computeIfAbsent(name, ignored -> new ArrayList<>());
            if (versions.stream().anyMatch(other -> sameWork(other, item))) continue;
            versions.add(item);
            visible.add(item);
        }
        return visible;
    }

    /** Returns raw per-config history entries without title aggregation (used by sync/backup). */
    public List<History> get(int cid) {
        return copy(withCached(Collections.singletonList(cid), cache(dao.get().find(cid))));
    }

    private List<History> withCached(List<Integer> cids, List<History> items) {
        Map<String, History> merged = new LinkedHashMap<>();
        for (History item : items) merged.put(cacheKey(item.getCid(), item.getKey()), item);
        for (History item : CACHE.values()) {
            if (!cids.contains(item.getCid())) continue;
            String key = cacheKey(item.getCid(), item.getKey());
            History old = merged.get(key);
            if (isNewerOrBetterSameVersion(item, old)) merged.put(key, item);
        }
        List<History> result = new ArrayList<>(merged.values());
        result.sort((left, right) -> {
            if (isNewerOrBetterSameVersion(left, right)) return -1;
            return isNewerOrBetterSameVersion(right, left) ? 1 : 0;
        });
        return result;
    }

    public static boolean isNewerOrBetterSameVersion(History item, History old) {
        if (item == null) return false;
        if (old == null) return true;
        if (item.getCreateTime() != old.getCreateTime()) return item.getCreateTime() > old.getCreateTime();
        // A duration-only snapshot must not win over a playable resume point.
        if ((item.getPosition() > 0) != (old.getPosition() > 0)) return item.getPosition() > 0;
        return old.getDuration() <= 0 && item.getDuration() > 0;
    }

    private String normalizedName(String name) {
        return TitleNormalizer.normalizeHistoryKey(name, translate::apply);
    }

    public History find(String key, int fallback) {
        int cid = keyCid(key, fallback);
        History item = CACHE.get(cacheKey(cid, key));
        if (item != null) return copy(item);
        History db = cache(dao.get().find(cid, key), true);
        return copy(db);
    }

    public void delete(int cid) {
        synchronized (WRITE_LOCK) {
            cancelWrites(cid);
            dao.get().delete(cid);
            removeCache(cid);
        }
        changed.run();
    }

    public void deleteLoaded(PersistenceScope scope) {
        List<Integer> cids = scope.ids();
        synchronized (WRITE_LOCK) {
            for (Integer cid : cids) cancelWrites(cid);
            dao.get().delete(cids);
            for (Integer cid : cids) removeCache(cid);
        }
        changed.run();
    }

    private void checkParam(History subject, History item) {
        if (subject.getOpening() == 0) subject.setOpening(item.getOpening());
        if (subject.getEnding() == 0) subject.setEnding(item.getEnding());
        if (subject.getSpeed() == 1) subject.setSpeed(item.getSpeed());
    }

    private static boolean sameEpisode(History a, History b) {
        String left = a.getVodRemarks().trim();
        String right = b.getVodRemarks().trim();
        if (!left.isEmpty() || !right.isEmpty()) return EpisodeMatcher.sameEpisode(left, right);
        return !a.getEpisodeUrl().isEmpty() && a.getEpisodeUrl().equals(b.getEpisodeUrl());
    }

    private void checkProgress(History subject, History item) {
        if (item == null) return;
        if (item.getCreateTime() < subject.getCreateTime()) return;
        if (item.getCreateTime() == subject.getCreateTime() && subject.getPosition() > 0 && item.getPosition() <= 0) return;
        subject.setPosition(item.getPosition());
        if (item.getDuration() > 0) subject.setDuration(item.getDuration());
        if (item.getCreateTime() > subject.getCreateTime()) subject.setCreateTime(item.getCreateTime());
    }

    private void merge(History subject, List<History> items, boolean force) {
        for (History item : items) {
            if (!sameWork(subject, item)) continue;
            if (!force && subject.getKey().equals(item.getKey())) continue;
            boolean same = sameEpisode(subject, item);
            if (!same && item.getCreateTime() >= subject.getCreateTime() && !subject.getKey().equals(item.getKey())) continue;
            checkParam(subject, item);
            if (same) checkProgress(subject, item);
            deleteSelf(item);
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
            if (latest != null && supersedes(latest, subject)) return copy(latest);
            if (cancelPending) cancelWrite(subject.getCid(), subject.getKey());
            preserveCurrentProgressIfNeeded(subject, latest);
            dao.get().insertOrUpdate(subject);
            return cache(subject);
        }
    }

    // Called under WRITE_LOCK on the writer, never during UI enqueue. A cold
    // cache can already contain the pending snapshot before the first DB read.
    private History latestBeforeWrite(History subject) {
        History persisted = dao.get().find(subject.getCid(), subject.getKey());
        History queued = CACHE.get(cacheKey(subject.getCid(), subject.getKey()));
        if (persisted == null) return queued;
        if (queued == null || supersedes(persisted, queued)) return cache(persisted);
        // Use a same-episode resume point to fill in a duration-only snapshot,
        // without replacing a pending episode switch in the visible cache.
        if (persisted.getCreateTime() == queued.getCreateTime() && sameEpisode(persisted, queued)
                && isNewerOrBetterSameVersion(persisted, queued)) return persisted;
        return queued;
    }

    private void preserveCurrentProgressIfNeeded(History subject, History current) {
        if (subject.getPosition() > 0) return;
        if (current == null || !sameEpisode(subject, current) || current.getCreateTime() != subject.getCreateTime() || current.getPosition() <= 0) return;
        subject.setPosition(current.getPosition());
        if (subject.getDuration() <= 0 && current.getDuration() > 0) subject.setDuration(current.getDuration());
    }

    public void saveAsync(History subject) {
        if (isEmpty(subject.getKey())) return;
        History snapshot = copy(subject);
        String key = cacheKey(snapshot.getCid(), snapshot.getKey());
        synchronized (QUEUE_LOCK) {
            PendingWrite pending = PENDING_WRITES.get(key);
            if (pending != null && supersedes(pending.item, snapshot)) return;
            if (supersedes(cache(snapshot), snapshot)) return;
            long version = WRITE_VERSIONS.merge(key, 1L, Long::sum);
            PENDING_WRITES.put(key, new PendingWrite(snapshot, version));
            scheduleWrite(key);
        }
    }

    private void scheduleWrite(String key) {
        if (!ACTIVE_WRITES.add(key)) return;
        WRITE_EXECUTOR.execute(() -> drainWrite(key));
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
                    History latest = latestBeforeWrite(pending.item);
                    if (latest != null && supersedes(latest, pending.item)) continue;
                    preserveCurrentProgressIfNeeded(pending.item, latest);
                    dao.get().insertOrUpdate(pending.item);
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
     * The history list shows one card per title, so deleting it must also remove the rows other
     * sources left for the same work. Otherwise an older row takes the card's place.
     */
    public History delete(History subject, PersistenceScope scope) {
        synchronized (WRITE_LOCK) {
            if (!TextValues.isEmpty(normalizedName(subject.getVodName()))) {
                for (History item : find(subject, scope)) if (sameWork(subject, item)) deleteSelf(item, false);
            }
            deleteSelf(subject, false);
        }
        changed.run();
        return subject;
    }

    /** Same-titled works with clearly different lengths, such as remakes, are kept apart. */
    private static boolean sameWork(History a, History b) {
        if (a.getDuration() <= 0 || b.getDuration() <= 0) return true;
        long threshold = Math.min(Math.min(a.getDuration(), b.getDuration()) / 10, 10 * 60 * 1000);
        return Math.abs(a.getDuration() - b.getDuration()) <= threshold;
    }

    private History deleteSelf(History subject) {
        return deleteSelf(subject, true);
    }

    private History deleteSelf(History subject, boolean notify) {
        synchronized (WRITE_LOCK) {
            cancelWrite(subject.getCid(), subject.getKey());
            dao.get().delete(subject.getCid(), subject.getKey());
            deleteTracks.accept(subject.getKey());
            removeCache(subject.getCid(), subject.getKey());
        }
        if (notify) changed.run();
        return subject;
    }

    private void cancelWrites(int cid) {
        String prefix = cid + "@";
        for (String key : WRITE_VERSIONS.keySet()) if (key.startsWith(prefix)) cancelWrite(key);
    }

    private void cancelWrite(int cid, String key) {
        cancelWrite(cacheKey(cid, key));
    }

    private void cancelWrite(String key) {
        synchronized (QUEUE_LOCK) {
            WRITE_VERSIONS.merge(key, 1L, Long::sum);
            PENDING_WRITES.remove(key);
            if (!ACTIVE_WRITES.contains(key)) WRITE_VERSIONS.remove(key);
        }
    }

    public List<History> find(History subject, PersistenceScope scope) {
        return find(subject, scope.ids());
    }

    private List<History> find(History subject, List<Integer> cids) {
        String name = normalizedName(subject.getVodName());
        List<History> items = TextValues.isEmpty(name) ? dao.get().findByName(cids, subject.getVodName()) : findByNormalizedName(subject, name, cids);
        Map<String, History> unique = new LinkedHashMap<>();
        for (History item : cache(items)) {
            String key = cacheKey(item.getCid(), item.getKey());
            if (isNewerOrBetterSameVersion(item, unique.get(key))) unique.put(key, item);
        }
        return copy(new ArrayList<>(unique.values()));
    }

    public List<History> find(History subject, int cid) {
        return find(subject, Collections.singletonList(cid));
    }

    public History findBestMatch(History subject, PersistenceScope scope) {
        History best = null;
        for (History item : find(subject, scope)) {
            if (item.getCid() != subject.getCid() || !sameWork(subject, item)) continue;
            if (!Objects.equals(rawSiteKey(PersistedEntryKey.site(item.getKey())), rawSiteKey(PersistedEntryKey.site(subject.getKey())))) continue;
            if (best == null || subject.isNewerOrBetterSameVersion(item, best)) best = item;
        }
        return copy(best);
    }

    private List<History> findByNormalizedName(History subject, String name, List<Integer> cids) {
        List<History> result = new ArrayList<>();
        for (History item : withCached(cids, cache(dao.get().find(cids)))) {
            if (name.equals(normalizedName(item.getVodName()))) result.add(item);
        }
        return result;
    }

    public void findEpisode(History subject, List<Flag> flags, PersistenceScope scope) {
        if (flags.size() > 0 && TextValues.isEmpty(subject.getVodFlag())) {
            subject.setVodFlag(flags.get(0).getFlag());
        }
        if (flags.size() > 0 && TextValues.isEmpty(subject.getVodRemarks()) && flags.get(0).getEpisodes().size() > 0) {
            subject.setVodRemarks(flags.get(0).getEpisodes().get(0).getName());
        }
        EpisodeMatch best = null;
        for (History item : find(subject, scope)) {
            if (!sameWork(subject, item)) continue;
            EpisodeMatch match = findEpisode(subject, flags, item.getVodFlag(), item.getVodRemarks());
            if (match == null) continue;
            if (isBetterMatch(best, match, item)) best = match.history(item);
        }
        if (best == null || best.history.getCreateTime() < subject.getCreateTime()) return;
        if (!sameEpisode(subject, best.history)) {
            subject.setPosition(0);
            subject.setDuration(0);
        }
        subject.setVodFlag(best.flag.getFlag());
        subject.setVodRemarks(best.episode.getName());
        subject.setEpisodeUrl(best.episode.getUrl());
        checkParam(subject, best.history);
        checkProgress(subject, best.history);
    }

    private void applyEpisodeMark(History history, List<Flag> flags, String mark) {
        EpisodeMatch match = findEpisode(history, flags, history.getVodFlag(), mark);
        String name = match == null ? mark : match.episode.getName();
        String url = match == null ? "" : match.episode.getUrl();
        if (!name.equals(history.getVodRemarks()) || !url.equals(history.getEpisodeUrl())) {
            history.setPosition(0);
            history.setDuration(0);
        }
        if (match != null) history.setVodFlag(match.flag.getFlag());
        history.setVodRemarks(name);
        history.setEpisodeUrl(url);
    }

    private boolean isBetterMatch(EpisodeMatch best, EpisodeMatch match, History item) {
        if (best == null) return true;
        if (item.getCreateTime() != best.history.getCreateTime()) return item.getCreateTime() > best.history.getCreateTime();
        if (match.sameFlag != best.sameFlag) return match.sameFlag;
        return isNewerOrBetterSameVersion(item, best.history);
    }

    private EpisodeMatch findEpisode(History subject, List<Flag> flags, String targetFlag, String remarks) {
        if (TextValues.isEmpty(remarks)) return null;
        for (Flag flag : flags) {
            if (!flag.getFlag().equals(targetFlag)) continue;
            Episode episode = flag.find(remarks, true);
            if (episode != null) return new EpisodeMatch(flag, episode, true);
        }
        for (Flag flag : flags) {
            Episode episode = flag.find(remarks, true);
            if (episode != null) return new EpisodeMatch(flag, episode, false);
        }
        return null;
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
                if (force) delete(cid);
                startSync(cid, captured);
            }
            changed.run();
        });
    }

    private History copy(History item) { return item == null ? null : item.copy(); }

    private List<History> copy(List<History> items) {
        List<History> result = new ArrayList<>(items.size());
        for (History item : items) result.add(copy(item));
        return result;
    }

    private static class EpisodeMatch {

        private final Flag flag;
        private final Episode episode;
        private final boolean sameFlag;
        private History history;

        private EpisodeMatch(Flag flag, Episode episode, boolean sameFlag) {
            this.flag = flag;
            this.episode = episode;
            this.sameFlag = sameFlag;
        }

        private EpisodeMatch history(History history) {
            this.history = history;
            return this;
        }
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
