package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class HistoryScaleTest {
    @Test public void hundredThousandRowsReuseOneTitleIndexAcrossSources() {
        MemoryPersistence db = new MemoryPersistence();
        for (int i = 0; i < 100_000; i++) {
            History row = MemoryPersistence.entry(i % 2 + 1, "film" + i / 2, i);
            row.setCreateTime(i);
            db.history.insert(row);
        }
        HistoryStorage store = new HistoryStorage(() -> db.history, key -> {}, () -> {},
                Runnable::run, Runnable::run, () -> 100_001L, name -> name);
        PersistenceScope scope = new PersistenceScope(1, List.of(1, 2));
        for (int limit : new int[]{20, 10, 1}) {
            List<History> rows = store.recent(scope, limit);
            assertEquals(limit, rows.size());
            for (int i = 0; i < limit; i++) assertEquals(99_999 - 2 * i, rows.get(i).getPosition());
        }
        assertEquals(1, db.titleReads);
        assertEquals(0, db.fullReads);
    }
}
