package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Vod;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DetailHistoryTest {

    @Test
    public void savedFlagAndSortOrderSurviveDetailLoad() {
        MemoryPersistence db = new MemoryPersistence();
        History saved = MemoryPersistence.entry(7, "show", 120_000L);
        saved.setVodFlag("backup");
        saved.setVodRemarks("Episode 2");
        saved.setRevSort(true);
        db.history.insert(saved);

        History loaded = repository(db).loadDetail(saved.getKey(), 7, detail(), "Episode 1");

        assertEquals("backup", loaded.getVodFlag());
        assertEquals("Episode 2", loaded.getVodRemarks());
        assertEquals("two", loaded.getEpisodeUrl());
        assertTrue(loaded.isRevSort());
    }

    @Test
    public void missingHistoryDefaultsToFirstFlagAndUsesRequestedMark() {
        HistoryRepository repository = repository(new MemoryPersistence());
        String key = "site@@@show@@@7";

        History defaults = repository.loadDetail(key, 7, detail(), null);
        History marked = repository.loadDetail(key, 7, detail(), "Episode 2");

        assertEquals(key, defaults.getKey());
        assertEquals(7, defaults.getCid());
        assertEquals("main", defaults.getVodFlag());
        assertEquals("Episode 1", defaults.getVodRemarks());
        assertEquals("main", marked.getVodFlag());
        assertEquals("Episode 2", marked.getVodRemarks());
    }

    @Test
    public void missingDetailPosterKeepsOnlyTheOriginalEntryArtwork() {
        HistoryRepository repo = repository(new MemoryPersistence());
        History saved = MemoryPersistence.entry(7, "show", 120_000L);
        saved.setVodPic("/images/show.jpg");
        Vod vod = detail();
        assertEquals("/images/show.jpg", repo.prepare(saved, saved.getKey(), 7, vod, 1, null).getVodPic());
        assertEquals("", repo.prepare(saved, "other@@@show@@@7", 7, vod, 1, null).getVodPic());
        vod.setVodPic("/images/new.jpg");
        assertEquals("/images/new.jpg", repo.prepare(saved, saved.getKey(), 7, vod, 1, null).getVodPic());
        assertEquals("/images/new.jpg", repo.prepare(null, saved.getKey(), 7, vod, 1, null).getVodPic());
    }

    private static HistoryRepository repository(MemoryPersistence db) {
        HistoryStorage storage = new HistoryStorage(() -> db.history, key -> {}, () -> {},
                Runnable::run, Runnable::run, () -> 5_000L, value -> value);
        return new HistoryRepository(storage, () -> PersistenceScope.single(7));
    }

    private static Vod detail() {
        Flag main = new Flag();
        main.setFlag("main");
        main.createEpisode("Episode 1$one#Episode 2$two");
        Flag backup = new Flag();
        backup.setFlag("backup");
        backup.createEpisode("Episode 1$one#Episode 2$two");
        Vod vod = new Vod();
        vod.setVodName("show");
        vod.setVodFlags(Arrays.asList(main, backup));
        return vod;
    }
}
