package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class HistoryPosterTest {
    private final MemoryPersistence db = new MemoryPersistence();
    private final List<Runnable> writes = new ArrayList<>();
    private final HistoryStorage storage = new HistoryStorage(() -> db.history, key -> {}, () -> {},
            writes::add, Runnable::run, () -> 5000L, value -> value);

    private History row(int cid, long time, String pic, long duration) {
        History item = MemoryPersistence.entry(cid, "Film", time * 10);
        item.setCreateTime(time);
        item.setVodPic(pic);
        item.setDuration(duration);
        db.history.insertOrUpdate(item);
        return item;
    }

    @Test public void brokenNewestPosterKeepsRouteAndUsesCompatibleSourcesNewestFirst() {
        row(1, 100, "/old.jpg", 60000);
        row(2, 200, "/new.jpg", 61000);
        row(3, 300, "/remake.jpg", 120000);
        row(4, 400, "", 60000);
        History latest = row(5, 500, "/broken.jpg", 60000);
        List<History> rows = storage.getLoaded(new PersistenceScope(5, Arrays.asList(1, 2, 3, 4, 5)));
        assertEquals(1, rows.size());
        History visible = rows.get(0);
        assertEquals(latest.getKey(), visible.getKey());
        assertEquals(5000, visible.getPosition());
        assertEquals("/broken.jpg", visible.getVodPic());
        assertEquals(2, RecentHistory.alternatives(visible).size());
        assertEquals("2@site", RecentHistory.alternatives(visible).get(0).siteKey);
        assertEquals("/old.jpg", RecentHistory.alternatives(visible).get(1).url);
        assertTrue(RecentHistory.alternatives(visible.copy()).isEmpty());
        assertTrue(RecentHistory.alternatives(storage.find(latest.getKey(), 5)).isEmpty());
    }

    @Test public void missingPosterDoesNotBorrowTheOtherSitesPlaybackIdentity() {
        row(1, 100, "/old.jpg", 0);
        History latest = row(2, 200, null, 0);
        History visible = storage.getLoaded(new PersistenceScope(2, Arrays.asList(1, 2))).get(0);
        assertEquals(latest.getKey(), visible.getKey());
        assertNull(visible.getVodPic());
        assertEquals("1@site", RecentHistory.alternatives(visible).get(0).siteKey);
        assertEquals("/old.jpg", RecentHistory.alternatives(visible).get(0).url);
    }

    @Test public void repairUpdatesOnlyPictureInStorageAndCache() {
        History row = row(1, 100, null, 60000);
        History visible = storage.find(row.getKey(), 1);
        storage.updatePoster(visible, "fixed");
        row.setPosition(9999);
        db.history.update(row);
        writes.remove(0).run();
        assertEquals("fixed", storage.find(row.getKey(), 1).getVodPic());
        History saved = db.history.find(1, row.getKey());
        assertEquals("fixed", saved.getVodPic());
        assertEquals(9999, saved.getPosition());
        assertEquals(100, saved.getCreateTime());
    }

    @Test public void staleRepairsCannotReplaceNewerPicturesOrRecreateDeletedRows() {
        History row = row(1, 100, "broken", 60000);
        storage.updatePoster(row, "late");
        row(1, 100, "changed", 60000);
        writes.remove(0).run();
        assertEquals("changed", db.history.find(1, row.getKey()).getVodPic());
        storage.updatePoster(row, "late");
        row(1, 200, "broken", 60000);
        writes.remove(0).run();
        assertEquals("broken", db.history.find(1, row.getKey()).getVodPic());
        storage.updatePoster(row, "late");
        db.history.delete(1, row.getKey());
        writes.remove(0).run();
        assertNull(db.history.find(1, row.getKey()));
    }
}
