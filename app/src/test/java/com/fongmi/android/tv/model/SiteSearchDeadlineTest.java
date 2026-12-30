package com.fongmi.android.tv.model;

import com.github.catvod.net.HttpCallScope;
import org.junit.Test;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class SiteSearchDeadlineTest {
    @Test(timeout = 5000) public void slowPluginDoesNotBlockNextSiteOrDeliverLateResult() throws Throwable {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        try {
            try {
                SiteSearchDeadline.run(pool, "slow", 1000, 300, new HttpCallScope(), () -> {
                    try { release.await(); }
                    catch (InterruptedException ignored) { interrupted.countDown(); release.await(); }
                    return "late";
                });
                fail("Expected timeout");
            } catch (TimeoutException expected) {
                assertTrue(interrupted.await(1, TimeUnit.SECONDS));
            }
            try {
                SiteSearchDeadline.run(pool, "slow", 50, 1000, new HttpCallScope(), () -> "duplicate");
                fail("The interrupted plugin still owns this site");
            } catch (CancellationException expected) {
                assertTrue(SiteViewModel.isSearchCancellation(expected));
            }
            assertEquals("fast", SiteSearchDeadline.run(pool, "fast", 1000, 1000, new HttpCallScope(), () -> "fast"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test(timeout = 5000) public void queueTimeoutDoesNotPenalizeAnUnstartedSite() throws Throwable {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        pool.submit(() -> { release.await(); return null; });
        try {
            SiteSearchDeadline.run(pool, "queued", 50, 1000, new HttpCallScope(), () -> "unexpected");
            fail("Expected local cancellation");
        } catch (CancellationException expected) {
            assertTrue(SiteViewModel.isSearchCancellation(expected));
            release.countDown();
            assertEquals("retry", SiteSearchDeadline.run(pool, "queued", 1000, 1000, new HttpCallScope(), () -> "retry"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test(timeout = 5000) public void concurrentRequestsForOnePluginRunInOrder() throws Throwable {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<String> first = callers.submit(() -> {
                try {
                    return SiteSearchDeadline.run(pool, "shared", 1000, 2000, new HttpCallScope(), () -> {
                        entered.countDown();
                        release.await();
                        return "first";
                    });
                } catch (Throwable error) { throw new AssertionError(error); }
            });
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            Future<String> second = callers.submit(() -> {
                try {
                    return SiteSearchDeadline.run(pool, "shared", 1000, 2000, new HttpCallScope(), () -> "second");
                } catch (Throwable error) { throw new AssertionError(error); }
            });
            try {
                second.get(100, TimeUnit.MILLISECONDS);
                fail("Concurrent call entered the same plugin");
            } catch (TimeoutException expected) { }
            release.countDown();
            assertEquals("first", first.get());
            assertEquals("second", second.get());
        } finally {
            release.countDown();
            callers.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test public void originalCancellationReachesCaller() throws Throwable {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        InterruptedException cancelled = new InterruptedException();
        try {
            SiteSearchDeadline.run(pool, "fast", 1000, 1000, new HttpCallScope(), () -> { throw cancelled; });
            fail("Expected cancellation");
        } catch (InterruptedException expected) {
            assertSame(cancelled, expected);
        } finally {
            pool.shutdownNow();
        }
    }
}
