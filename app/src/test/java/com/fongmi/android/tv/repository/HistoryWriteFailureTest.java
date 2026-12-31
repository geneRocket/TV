package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

public class HistoryWriteFailureTest {
    private final MemoryPersistence db = new MemoryPersistence();
    private final Queue<Runnable> tasks = new ArrayDeque<>();
    private boolean reject;
    private final HistoryStorage store = new HistoryStorage(() -> db.history, key -> {}, () -> {}, task -> {
        if (reject) throw new RejectedExecutionException("writer busy");
        tasks.add(task);
    }, Runnable::run, () -> 10000, value -> value);
    private final History row = MemoryPersistence.entry(1, "video", 1000);

    private void enqueue(long position) {
        row.setPosition(position);
        row.setCreateTime(row.getCreateTime() + 1);
        store.saveAsync(row);
    }

    private void verify(long expected) {
        assertEquals(expected, store.find(row.getKey(), 1).getPosition());
        assertEquals(expected, db.history.find(1, row.getKey()).getPosition());
    }

    @Test public void rejectedSubmissionDoesNotStrandTheNextSave() {
        store.save(row);
        reject = true;
        enqueue(2000);
        verify(1000);
        reject = false;
        enqueue(3000);
        tasks.remove().run();
        verify(3000);
    }

    @Test public void failedInsertCannotMasqueradeAsDurableProgress() {
        store.save(row);
        db.beforeHistoryInsert = () -> { throw new IllegalStateException("disk full"); };
        enqueue(2200);
        tasks.remove().run();
        verify(1000);
        db.beforeHistoryInsert = () -> {};
        enqueue(3300);
        tasks.remove().run();
        verify(3300);
    }

    @Test public void newerSaveDuringFailureSurvivesCleanup() {
        db.beforeHistoryInsert = () -> {
            db.beforeHistoryInsert = () -> {};
            enqueue(4500);
            throw new IllegalStateException("transaction failed");
        };
        enqueue(2300);
        tasks.remove().run();
        assertTrue(tasks.isEmpty());
        verify(4500);
    }

    @Test public void olderSnapshotArrivingLastCannotUndoRewind() {
        enqueue(50000);
        History stale = row.copy();
        enqueue(7000);
        store.saveAsync(stale);
        assertEquals(1, tasks.size());
        tasks.remove().run();
        verify(7000);
    }

    @Test public void deletionBeforeDrainDoesNotResurrectProgress() {
        store.save(row);
        enqueue(32000);
        store.delete(row, PersistenceScope.single(1));
        tasks.remove().run();
        assertNull(store.find(row.getKey(), 1));
        assertNull(db.history.find(1, row.getKey()));
    }
}
