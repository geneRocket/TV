package com.fongmi.android.tv.model;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.TaskScheduler;
import org.junit.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class SearchScaleTest {
    @Test public void blockedPluginsDoNotStarveHttpAcrossThousandSites() throws Exception {
        List<Site> sites = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            int id = i;
            sites.add(new Site() {
                @Override public String getKey() { return "scale" + id; }
                @Override public String getName() { return getKey(); }
                @Override public Integer getType() { return id < 500 ? 3 : 1; }
            });
        }
        CountDownLatch blocked = new CountDownLatch(4);
        CountDownLatch unblock = new CountDownLatch(1);
        CountDownLatch httpDone = new CountDownLatch(500);
        Set<String> seen = ConcurrentHashMap.newKeySet();
        AtomicInteger complete = new AtomicInteger();
        BlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        TaskScheduler scheduler = new TaskScheduler() {
            public void post(Runnable task, long delay) { if (delay == 0) deliveries.add(task); }
            public void remove(Runnable task) { deliveries.remove(task); }
        };
        SiteSearchSession.Backend backend = new SiteSearchSession.Backend() {
            public void search(Site site, String keyword, String token) throws InterruptedException {
                seen.add(site.getKey());
                if (site.getType() == 3) {
                    blocked.countDown();
                    unblock.await();
                } else httpDone.countDown();
            }
            public void cancel(String token) {}
            public void finish(String token) {}
        };
        ExecutorService http = Executors.newFixedThreadPool(8);
        ExecutorService plugins = Executors.newFixedThreadPool(8);
        try (SiteSearchSession session = new SiteSearchSession(backend, () -> http, () -> plugins, scheduler, false, 8)) {
            session.start(sites, "film", false, complete::incrementAndGet);
            assertTrue(blocked.await(10, TimeUnit.SECONDS));
            assertTrue(httpDone.await(10, TimeUnit.SECONDS));
            assertEquals(504, seen.size());
            assertTrue(deliveries.isEmpty());
            unblock.countDown();
            Runnable delivery = deliveries.poll(10, TimeUnit.SECONDS);
            assertNotNull(delivery);
            delivery.run();
            assertEquals(1000, seen.size());
            assertEquals(1, complete.get());
            assertFalse(session.hasPending());
        } finally {
            unblock.countDown();
            http.shutdownNow();
            plugins.shutdownNow();
            assertTrue(http.awaitTermination(10, TimeUnit.SECONDS));
            assertTrue(plugins.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
