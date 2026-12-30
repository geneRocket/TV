package com.fongmi.android.tv.model;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** A plugin ignoring interruption must not consume HTTP capacity or start another copy. */
final class SiteSearchDeadline {
    private static final class Workers {
        static final int SIZE = ThreadPools.searchConcurrency();
        static final ExecutorService HTTP = ThreadPools.newFixed("search-http", SIZE);
        static final ExecutorService PLUGINS = ThreadPools.newFixed("search-plugin", SIZE * 2);
    }

    private static final ConcurrentHashMap<String, CountDownLatch> running = new ConcurrentHashMap<>();

    static <T> T run(Site site, HttpCallScope calls, Callable<T> request) throws Throwable {
        boolean plugin = site.getType() == 3;
        return run(plugin ? Workers.PLUGINS : Workers.HTTP, plugin ? site.getKey() : null,
                // HTTP requests are cancellable, so their queue drains; a stuck plugin may never return.
                plugin ? 1000 : 10_000, 10_000, calls, request);
    }

    static <T> T run(ExecutorService pool, String plugin, long queueTimeout, long timeout,
                     HttpCallScope calls, Callable<T> request) throws Throwable {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        Future<T> task = null;
        try {
            if (plugin != null) {
                // Claim before submission so two simultaneous searches cannot both pass
                // the check and then race on separate plugin workers.
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(queueTimeout);
                CountDownLatch previous;
                while ((previous = running.putIfAbsent(plugin, finished)) != null) {
                    long remaining = until - System.nanoTime();
                    if (remaining <= 0 || !previous.await(remaining, TimeUnit.NANOSECONDS)) {
                        throw new CancellationException("Previous site search still running");
                    }
                }
            }
            task = pool.submit(() -> {
                started.countDown();
                try {
                    return calls.call(request);
                } finally {
                    // Future.cancel can complete before the plugin actually returns.
                    if (plugin != null) running.remove(plugin, finished);
                    finished.countDown();
                }
            });
            if (!started.await(queueTimeout, TimeUnit.MILLISECONDS)) {
                throw new CancellationException("Search worker unavailable");
            }
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            throw error.getCause();
        } finally {
            if (task != null && !task.isDone()) ThreadPools.cancel(pool, task);
            calls.close();
            // A rejected or cancelled queued task never reaches the worker's finally block.
            if (plugin != null && started.getCount() != 0 && running.remove(plugin, finished)) {
                finished.countDown();
            }
        }
    }
}
