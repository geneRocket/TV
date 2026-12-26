package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ProbeSchedulerTest {
    @Test
    public void saturatedChannelCannotBlockReplacementOrRunOnCaller() throws Exception {
        ProbeScheduler pool = new ProbeScheduler(Executors.defaultThreadFactory());
        CountDownLatch started = new CountDownLatch(20);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger stale = new AtomicInteger();
        CountDownLatch completed = new CountDownLatch(2);
        try {
            ProbeScheduler.Group screen = pool.newGroup();
            Executor old = screen.replace();
            for (int i = 0; i < 20; i++) old.execute(() -> {
                started.countDown();
                try { release.await(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            pool.newGroup().replace().execute(completed::countDown);
            for (int i = 0; i < 1000; i++) old.execute(stale::incrementAndGet);
            assertEquals(0, stale.get());
            assertEquals(2, completed.getCount()); // the other screen shares the same 20 slots
            Executor latest = screen.replace();
            old.execute(stale::incrementAndGet);
            latest.execute(completed::countDown);
            release.countDown();
            assertTrue(completed.await(2, TimeUnit.SECONDS));
            assertEquals(0, stale.get());
        } finally {
            release.countDown();
            pool.close();
        }
    }

    @Test
    public void closedScreenCannotQueueMoreWork() throws Exception {
        try (ProbeScheduler pool = new ProbeScheduler(Executors.defaultThreadFactory())) {
            ProbeScheduler.Group screen = pool.newGroup();
            Executor previous = screen.replace();
            screen.close();
            CountDownLatch stale = new CountDownLatch(1);
            previous.execute(stale::countDown);
            screen.replace().execute(stale::countDown);
            assertFalse(stale.await(100, TimeUnit.MILLISECONDS));
        }
    }
}
