package com.fongmi.android.tv.model;

import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Keep blocking plugins off the dispatch workers. Two spare slots cover late interrupts. */
final class SiteSearchDeadline {
    private static final class Workers {
        static final ExecutorService POOL = ThreadPools.newFixed("search-site", ThreadPools.searchConcurrency() + 2);
    }

    static <T> T run(HttpCallScope calls, Callable<T> request) throws Throwable {
        return run(Workers.POOL, 10_000, calls, request);
    }

    static <T> T run(ExecutorService pool, long timeout, HttpCallScope calls, Callable<T> request) throws Throwable {
        Future<T> task = pool.submit(() -> calls.call(request));
        try {
            return task.get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            throw error.getCause();
        } finally {
            if (!task.isDone()) ThreadPools.cancel(pool, task);
            calls.close();
        }
    }
}
