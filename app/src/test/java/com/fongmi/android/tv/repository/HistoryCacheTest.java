package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class HistoryCacheTest {
    private static History entry(String key, long time) {
        History history = new History();
        history.setKey(key);
        history.setCid(999);
        history.setCreateTime(time);
        return history;
    }

    @Test public void cachedProgressAndPendingInsertsKeepHistoryInNewestFirstOrder() {
        HistoryCache cache = new HistoryCache(key -> false);
        cache.store(entry("second", 300), false);
        cache.store(entry("inserted", 400), false);
        List<History> merged = cache.mergeRows(Collections.singletonList(999),
                Arrays.asList(entry("first", 200), entry("second", 100)));
        assertEquals(3, merged.size());
        assertEquals("inserted", merged.get(0).getKey());
        assertEquals("second", merged.get(1).getKey());
        assertEquals(300, merged.get(1).getCreateTime());
        assertEquals("first", merged.get(2).getKey());
        merged.get(0).setPosition(100);
        assertEquals(0, cache.get(999, "inserted").getPosition());
    }

    @Test public void equalTimestampReadCannotUndoAPendingSeek() {
        HistoryCache cache = new HistoryCache("999@film"::equals);
        History pending = entry("film", 100);
        pending.setPosition(30_000);
        cache.store(pending, false);
        History persisted = entry("film", 100);
        persisted.setPosition(90_000);
        assertEquals(30_000, cache.store(persisted, true).getPosition());
        persisted.setCreateTime(101);
        assertEquals(90_000, cache.store(persisted, true).getPosition());
    }
}
