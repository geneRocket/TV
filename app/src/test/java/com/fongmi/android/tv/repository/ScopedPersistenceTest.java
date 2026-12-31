package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScopedPersistenceTest {
    @Test public void resumeAcrossConfigsThenReopenKeepsTheNewRouteAndProgress() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        HistoryStorage store = storage(db, writes, new AtomicInteger());
        PersistenceScope both = new PersistenceScope(2, Arrays.asList(1, 2));
        History old = MemoryPersistence.entry(1, "series", 42000);
        old.setVodRemarks("剧名S01E02国语");
        old.setEpisodeUrl("old-url");
        old.setDuration(180000);
        store.save(old);
        Flag flag = new Flag();
        flag.setFlag("next");
        flag.createEpisode("第1集$first#第2集$second");
        Vod vod = new Vod();
        vod.setVodName("series");
        vod.setVodFlags(Collections.singletonList(flag));
        String key = "backup@@@other@@@2";
        History next = store.prepare(null, key, 2, vod, 1, "", both);
        assertEquals("second", next.getEpisodeUrl());
        assertEquals(42000, next.getPosition());
        next.setPosition(63000);
        next.setCreateTime(200);
        store.saveAsync(next);
        assertEquals(63000, store.recent(both, 1).get(0).getPosition());
        writes.remove(0).run();
        HistoryStorage reopened = storage(db, writes, new AtomicInteger());
        List<History> recent = reopened.recent(both, 10);
        assertEquals(1, recent.size());
        assertEquals(key, recent.get(0).getKey());
        assertEquals(63000, recent.get(0).getPosition());
        assertEquals(42000, reopened.recent(PersistenceScope.single(1), 1).get(0).getPosition());
    }

    @Test public void deletedAggregateCannotReturnAfterBothQueuedWritesDrain() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        HistoryStorage store = storage(db, writes, new AtomicInteger());
        PersistenceScope scope = new PersistenceScope(1, Arrays.asList(1, 2));
        for (int cid : Arrays.asList(1, 2, 3)) {
            History item = MemoryPersistence.entry(cid, "same", 1000);
            store.save(item);
            item.setPosition(3000);
            store.saveAsync(item);
        }
        store.delete(store.recent(scope, 1).get(0), scope);
        writes.forEach(Runnable::run);
        HistoryStorage reopened = storage(db, writes, new AtomicInteger());
        assertTrue(reopened.recent(scope, 10).isEmpty());
        assertEquals(3000, reopened.recent(PersistenceScope.single(3), 1).get(0).getPosition());
    }

    @Test public void invalidForceSyncCannotEraseHistory() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        AtomicInteger changes = new AtomicInteger();
        HistoryStorage store = storage(db, writes, changes);
        History old = MemoryPersistence.entry(1, "old", 10);
        store.save(old);
        store.sync(1, Collections.singletonList(new History()), true);
        writes.remove(0).run();
        assertNotNull(db.history.find(1, old.getKey()));
        assertEquals(0, changes.get());
    }

    @Test public void failedForceSyncKeepsHistoryAndPendingProgress() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        AtomicInteger changes = new AtomicInteger();
        HistoryStorage store = storage(db, writes, changes);
        History old = MemoryPersistence.entry(1, "old", 10);
        store.save(old);
        store.find(old, 1);
        old.setPosition(20);
        store.saveAsync(old);
        History first = MemoryPersistence.entry(2, "new", 30);
        History conflict = first.copy();
        conflict.setVodName("other");
        store.sync(1, Arrays.asList(first, conflict), true);
        writes.remove(1).run();
        assertEquals(0, changes.get());
        assertEquals(1, db.history.find(1).size());
        assertEquals(10, db.history.find(1, old.getKey()).getPosition());
        assertEquals(20, store.find(old, 1).get(0).getPosition());
        writes.remove(0).run();
        assertEquals(20, db.history.find(1, old.getKey()).getPosition());
    }

    @Test public void forceSyncCancelsOnlyEarlierWritesAndNotifiesOnce() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        AtomicInteger changes = new AtomicInteger();
        HistoryStorage store = storage(db, writes, changes);
        History old = MemoryPersistence.entry(1, "old", 10);
        History playing = MemoryPersistence.entry(1, "playing", 20);
        History remote = MemoryPersistence.entry(2, "new", 30);
        store.save(remote);
        store.save(old);
        store.find(old, 1);
        store.saveAsync(old);
        store.saveAsync(playing);
        db.duringHistoryReplace = () -> {
            playing.setPosition(40);
            store.saveAsync(playing);
        };
        store.sync(1, Collections.singletonList(remote), true);
        writes.remove(2).run();
        assertEquals(1, changes.get());
        assertTrue(store.find(old, 1).isEmpty());
        assertNull(store.find(old.getKey(), 1));
        assertEquals(40, store.find(playing.getKey(), 1).getPosition());
        writes.forEach(Runnable::run);
        assertNull(db.history.find(1, old.getKey()));
        assertEquals(40, db.history.find(1, playing.getKey()).getPosition());
        assertEquals(30, db.history.find(1, "site@@@new@@@1").getPosition());
        assertNotNull(db.history.find(2, remote.getKey()));
    }

    @Test public void titleIndexTracksChangesAndPreservesOlderArtworkWithoutFullRowsScan() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        HistoryStorage store = storage(db, writes, new AtomicInteger());
        PersistenceScope scope = new PersistenceScope(1, Arrays.asList(1, 2));
        History old = MemoryPersistence.entry(1, "movie", 10);
        old.setVodPic("poster");
        store.save(old);
        History newer = MemoryPersistence.entry(2, "movie", 20);
        newer.setCreateTime(200);
        store.save(newer);
        store.save(MemoryPersistence.entry(2, "other", 30));
        List<History> recent = store.recent(scope, 1);
        assertEquals(1, recent.size());
        assertEquals(newer.getKey(), recent.get(0).getKey());
        assertEquals(1, RecentHistory.alternatives(recent.get(0)).size());
        assertEquals(2, store.find(old, scope).size());
        newer.setVodName("renamed");
        newer.setCreateTime(300);
        store.saveAsync(newer);
        assertEquals(1, store.find(old, scope).size());
        assertEquals(1, store.find(newer, scope).size());
        assertEquals("renamed", store.recent(scope, 1).get(0).getVodName());
        writes.remove(0).run();
        assertEquals(1, store.find(newer, scope).size());
        assertEquals(1, db.titleReads);
        assertEquals(0, db.fullReads);
        store.delete(2);
        assertTrue(store.find(newer, scope).isEmpty());
        assertEquals(1, store.recent(scope, 10).size());
    }

    private HistoryStorage storage(MemoryPersistence db,List<Runnable> writes,AtomicInteger changes) {
        return new HistoryStorage(()->db.history,key->{},changes::incrementAndGet,writes::add,writes::add,()->5000L,value->value);
    }
    private History mergeProgress(String targetLabel, String sourceLabel) {
        HistoryStorage storage = storage(new MemoryPersistence(), new ArrayList<>(), new AtomicInteger());
        History target = MemoryPersistence.entry(1, "movie", 1000);
        History source = MemoryPersistence.entry(2, "movie", 42000);
        target.setVodRemarks(targetLabel);
        source.setVodRemarks(sourceLabel);
        target.setEpisodeUrl("site-a");
        source.setEpisodeUrl("site-b");
        source.setCreateTime(200);
        storage.save(source);
        storage.update(target, new PersistenceScope(1, Arrays.asList(1, 2)));
        return storage.find(target.getKey(), 1);
    }

    @Test public void equivalentEpisodeLabelsShareProgressWithoutReplacingTheTargetRoute() {
        for (String label : Arrays.asList("第十二集", "EP12", "12", "０１２", "S01E12")) {
            History merged = mergeProgress("第12集", label);
            assertEquals(label, 42000, merged.getPosition());
            assertEquals("第12集", merged.getVodRemarks());
            assertEquals("site-a", merged.getEpisodeUrl());
            assertEquals(label, 42000, mergeProgress(label, "第12集").getPosition());
        }
        assertEquals(42000, mergeProgress("2025-02-03", "20250203").getPosition());
    }

    @Test public void progressDoesNotCrossEpisodeBoundaries() {
        for (String[] labels : new String[][] {
                {"第12集", "第112集"}, {"S01E12", "S02E12"}, {"第12集上", "第12集下"},
                {"第12集", "第12集预告"}, {"2025-02-03", "2025-02-04"},
                {"第12集", ""}, {"", ""}
        }) {
            assertEquals(Arrays.toString(labels), 1000, mergeProgress(labels[0], labels[1]).getPosition());
        }
    }

    @Test public void capturedRepositoryDoesNotFollowLaterConfigurationSelection() {
        MemoryPersistence db=new MemoryPersistence(); List<Runnable> writes=new ArrayList<>();
        HistoryStorage storage=storage(db,writes,new AtomicInteger());
        storage.save(MemoryPersistence.entry(1,"movie",900)); storage.save(MemoryPersistence.entry(2,"movie",200));
        AtomicReference<PersistenceScope> active=new AtomicReference<>(PersistenceScope.single(1));
        HistoryRepository repository=new HistoryRepository(storage,active::get);
        HistoryRepository request=repository.in(repository.captureScope()); active.set(PersistenceScope.single(2));
        assertEquals(900,request.all().get(0).getPosition()); assertEquals(200,repository.all().get(0).getPosition());
    }
    @Test public void queuedDeleteOnlyDeletesTheScopeCapturedWhenUserConfirmed() {
        MemoryPersistence db=new MemoryPersistence(); HistoryStorage storage=storage(db,new ArrayList<>(),new AtomicInteger());
        storage.save(MemoryPersistence.entry(1,"a",10)); storage.save(MemoryPersistence.entry(2,"b",20));
        AtomicReference<PersistenceScope> active=new AtomicReference<>(PersistenceScope.single(1));
        HistoryRepository repository=new HistoryRepository(storage,active::get);
        Runnable delete=repository.prepareDeleteLoaded(); active.set(PersistenceScope.single(2)); delete.run();
        assertTrue(storage.get(1).isEmpty()); assertEquals(1,storage.get(2).size());
    }
    @Test public void independentStoresDoNotShareUnsavedCacheOrCancellation() {
        MemoryPersistence db=new MemoryPersistence(); List<Runnable> work=new ArrayList<>();
        HistoryStorage first=storage(db,work,new AtomicInteger()), second=storage(db,new ArrayList<>(),new AtomicInteger());
        History row=MemoryPersistence.entry(1,"movie",99); first.saveAsync(row);
        assertNotNull(first.find(row.getKey(),1)); assertNull(second.find(row.getKey(),1));
        second.cancelPendingWrites(); work.remove(0).run(); second.clearCache();
        assertEquals(99,second.find(row.getKey(),1).getPosition());
    }
    @Test public void asyncWriteOwnsSnapshotAndCancellationPreventsResurrection() {
        MemoryPersistence db=new MemoryPersistence(); List<Runnable> work=new ArrayList<>();
        AtomicInteger changes=new AtomicInteger(); HistoryStorage storage=storage(db,work,changes);
        History row=MemoryPersistence.entry(7,"movie",99); storage.saveAsync(row); row.setPosition(1);
        work.remove(0).run(); storage.clearCache(); assertEquals(99,storage.find(row.getKey(),7).getPosition());
        row.setCreateTime(200); storage.saveAsync(row); storage.delete(7); work.remove(0).run();
        assertTrue(db.historyRows.isEmpty()); assertEquals(2,changes.get());
    }
    @Test public void favoriteImportCapturesMappingAndRowsBeforeScheduling() {
        MemoryPersistence db=new MemoryPersistence(); List<Runnable> work=new ArrayList<>();
        KeepStorage storage=new KeepStorage(()->db.keep,()->{},work::add);
        Keep row=new Keep(); row.setCid(99); row.setKey("site@@@opaque@@@99"); row.setVodName("saved");
        Map<Integer,Integer> ids=new HashMap<>(); ids.put(99,7);
        storage.sync(ids,Collections.singletonList(row),false); ids.put(99,8); row.setVodName("draft");
        work.remove(0).run(); Keep saved=storage.find(7,"site@@@opaque@@@7");
        assertEquals("saved",saved.getVodName()); assertNull(storage.find(8,"site@@@opaque@@@8"));
    }
    @Test public void scopeIsImmutableAndDeDuplicatesIds() {
        List<Integer> ids=new ArrayList<>(Arrays.asList(1,1,2)); PersistenceScope scope=new PersistenceScope(1,ids); ids.clear();
        assertEquals(Arrays.asList(1,2),scope.ids());
        try { scope.ids().clear(); fail(); } catch(UnsupportedOperationException expected) { }
    }

    @Test public void aRowStampedByAWrongClockDoesNotBlockLaterProgress() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> work = new ArrayList<>();
        HistoryStorage storage = storage(db, work, new AtomicInteger());
        History future = MemoryPersistence.entry(12, "movie", 1000);
        future.setCreateTime(System.currentTimeMillis() + 86_400_000L);
        storage.save(future);

        History now = MemoryPersistence.entry(12, "movie", 2000);
        now.setCreateTime(System.currentTimeMillis());
        storage.saveAsync(now);
        assertEquals(2000, storage.getLoaded(PersistenceScope.single(12)).get(0).getPosition());
        work.remove(0).run();

        assertEquals(2000, db.history.find(12, now.getKey()).getPosition());
        assertEquals(2000, storage.find(now.getKey(), 12).getPosition());
    }

    @Test public void deletingATitleRemovesTheRowsLeftByOtherSources() {
        MemoryPersistence db = new MemoryPersistence();
        HistoryStorage storage = storage(db, new ArrayList<>(), new AtomicInteger());
        History older = MemoryPersistence.entry(10, "siteA", 120000);
        History newer = MemoryPersistence.entry(10, "siteB", 180000);
        older.setVodName("Movie");
        newer.setVodName("Movie");
        newer.setCreateTime(200);
        storage.save(older);
        storage.save(newer);

        storage.delete(newer, PersistenceScope.single(10));

        assertTrue(storage.get(10).isEmpty());
    }

    @Test public void deletingAHistoryCardRemovesEveryRowWithThatTitle() {
        MemoryPersistence db = new MemoryPersistence();
        HistoryStorage storage = storage(db, new ArrayList<>(), new AtomicInteger());
        History first = MemoryPersistence.entry(10, "film-1933", 120000);
        first.setVodName("King Kong");
        first.setDuration(100 * 60000L);
        first.setCreateTime(200L);
        History second = MemoryPersistence.entry(20, "film-2005", 180000);
        second.setVodName("King Kong");
        second.setDuration(187 * 60000L);
        storage.save(first);
        storage.save(second);

        PersistenceScope scope = new PersistenceScope(10, Arrays.asList(10, 20));
        List<History> visible = storage.getLoaded(scope);
        assertEquals(1, visible.size());
        assertEquals(first.getKey(), visible.get(0).getKey());
        storage.delete(first, scope);

        assertNull(db.history.find(10, first.getKey()));
        assertNull(db.history.find(20, second.getKey()));
        assertEquals(0, storage.getLoaded(scope).size());
    }

    @Test public void historyListsBothWorksWithTheSameTitle() {
        MemoryPersistence db = new MemoryPersistence();
        HistoryStorage storage = storage(db, new ArrayList<>(), new AtomicInteger());
        History original = MemoryPersistence.entry(10, "film-1933", 120000);
        History remake = MemoryPersistence.entry(10, "film-2005", 180000);
        original.setVodName("King Kong");
        remake.setVodName("King Kong");
        storage.save(original);
        storage.save(remake);

        assertEquals(2, storage.get(10).size());
    }

    @Test public void loadedHistoryAggregatesSameNormalizedTitleKeepingNewest() {
        MemoryPersistence db = new MemoryPersistence();
        HistoryStorage storage = storage(db, new ArrayList<>(), new AtomicInteger());
        History older = MemoryPersistence.entry(10, "siteA", 120000);
        older.setVodName("斗破苍穹");
        older.setDuration(45 * 60000L);
        older.setCreateTime(1000L);
        History newer = MemoryPersistence.entry(10, "siteB", 240000);
        newer.setVodName("斗破苍穹 4K 蓝光");
        newer.setDuration(38 * 60000L);
        newer.setCreateTime(2000L);
        History other = MemoryPersistence.entry(10, "siteC", 60000);
        other.setVodName("凡人修仙传");
        other.setCreateTime(1500L);
        storage.save(older);
        storage.save(newer);
        storage.save(other);

        List<History> loaded = storage.getLoaded(PersistenceScope.single(10));
        assertEquals(2, loaded.size());
        assertEquals(newer.getKey(), loaded.get(0).getKey());
        assertEquals(other.getKey(), loaded.get(1).getKey());
    }

    @Test public void explicitEpisodeKeepsItsSelectionAndStartsWithoutOtherEpisodeProgress() {
        MemoryPersistence db = new MemoryPersistence();
        HistoryStorage storage = storage(db, new ArrayList<>(), new AtomicInteger());
        History saved = MemoryPersistence.entry(10, "show", 120000);
        saved.setVodFlag("main");
        saved.setVodRemarks("Episode 2");
        saved.setEpisodeUrl("two");
        saved.setDuration(450000);
        storage.save(saved);
        Flag flag = new Flag();
        flag.setFlag("main");
        flag.createEpisode("Episode 2$two#Episode 5$five");
        Vod vod = new Vod();
        vod.setVodName(saved.getVodName());
        vod.setVodFlags(Collections.singletonList(flag));

        History prepared = storage.prepare(saved, saved.getKey(), 10, vod, 1, "Episode 5", PersistenceScope.single(10));

        assertEquals("Episode 5", prepared.getVodRemarks());
        assertEquals("five", prepared.getEpisodeUrl());
        assertEquals(0, prepared.getPosition());
        assertEquals(0, prepared.getDuration());
    }

    @Test public void olderSnapshotsCannotReplaceQueuedOrPersistedProgress() {
        MemoryPersistence db = new MemoryPersistence();
        List<Runnable> writes = new ArrayList<>();
        HistoryStorage store = storage(db, writes, new AtomicInteger());
        History old = MemoryPersistence.entry(1, "movie", 15000);
        History latest = old.copy();
        latest.setCreateTime(200);
        latest.setPosition(60000);
        store.saveAsync(latest);
        store.saveAsync(old);
        writes.remove(0).run();
        store.clearCache();
        assertEquals(60000, store.find(old.getKey(), 1).getPosition());
        store.clearCache();
        store.saveAsync(old);
        writes.remove(0).run();
        store.clearCache();
        assertEquals(60000, store.find(old.getKey(), 1).getPosition());
        old.setCreateTime(300);
        store.save(old);
        assertEquals(15000, store.find(old.getKey(), 1).getPosition());
    }

    @Test public void readingRecentHistoryCannotUndoAQueuedSeekWithTheSameTimestamp() {
        List<Runnable> work = new ArrayList<>();
        HistoryStorage store = storage(new MemoryPersistence(), work, new AtomicInteger());
        History row = MemoryPersistence.entry(1, "movie", 60000);
        store.save(row);
        row.setPosition(15000);
        store.saveAsync(row);
        assertEquals(15000, store.getLoaded(PersistenceScope.single(1)).get(0).getPosition());
        assertEquals(15000, store.find(row.getKey(), 1).getPosition());
        work.remove(0).run();
        store.clearCache();
        assertEquals(15000, store.find(row.getKey(), 1).getPosition());
    }

    @Test public void sameEpisodeAcrossConfigsCannotMergeDifferentCuts() {
        HistoryStorage store = storage(new MemoryPersistence(), new ArrayList<>(), new AtomicInteger());
        History shorter = MemoryPersistence.entry(1, "movie", 5000);
        History longer = MemoryPersistence.entry(2, "movie", 150000);
        shorter.setVodRemarks("第1集");
        longer.setVodRemarks("EP01");
        shorter.setDuration(100000);
        longer.setDuration(200000);
        longer.setCreateTime(200);
        store.save(longer);
        store.update(shorter, new PersistenceScope(1, Arrays.asList(1, 2)));
        assertEquals(5000, store.find(shorter.getKey(), 1).getPosition());
        assertEquals(150000, store.find(longer.getKey(), 2).getPosition());
    }
}
