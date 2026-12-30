package com.fongmi.android.tv.model;

import androidx.lifecycle.Observer;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Main-thread owner of a result page's multi-site search. Pagination has its own token. */
public final class CollectSearchSession {
    private static final long FIRST_RESULT_DELAY = 50;
    private static final long RESULT_FLUSH_DELAY = 200;

    private final int concurrency;
    private final Consumer<List<Result>> render;
    private final Runnable completed;
    private final List<Result> pending = new ArrayList<>();
    private final List<Future<?>> tasks = new ArrayList<>();
    private final Observer<Result> observer = this::enqueue;
    private final Runnable flushTask = this::flush;
    private final Runnable timeout = () -> finish(true);
    private SiteViewModel model;
    private SearchDispatch dispatch;
    private String keyword;
    private String token;
    private boolean resumed;
    private boolean scheduled;
    private boolean firstBatch;

    public CollectSearchSession(int concurrency, Consumer<List<Result>> render, Runnable completed) {
        this.concurrency = concurrency;
        this.render = render;
        this.completed = completed;
    }

    public boolean isRunning() {
        return dispatch != null;
    }

    public void start(SiteViewModel model, List<Site> sites, String keyword) {
        stop();
        this.model = model;
        this.keyword = keyword;
        token = SearchRequestToken.next("collect");
        firstBatch = true;
        if (keyword.isEmpty() || sites.isEmpty()) {
            if (resumed) completed.run();
            return;
        }
        dispatch = new SearchDispatch(Math.min(concurrency, ThreadPools.searchConcurrency()), sites);
        // LiveData otherwise replays only the last site when returning from details.
        model.search().observeForever(observer);
        String request = token;
        AtomicInteger remaining = new AtomicInteger(sites.size());
        for (Site site : sites) tasks.add(dispatch.submit(site, () -> {
            try {
                if (!Thread.currentThread().isInterrupted()) model.searchContent(site, keyword, false, request);
            } catch (Throwable e) {
                ThreadPools.log(e, "Collect search failed for " + site.getName());
            } finally {
                // All results are posted to the main queue before this completion.
                if (remaining.decrementAndGet() == 0) App.post(() -> {
                    if (request.equals(token)) finish(false);
                });
            }
        }));
        scheduleTimeout();
    }

    private void enqueue(Result result) {
        if (!isRunning() || result == null || !token.equals(result.getRequestToken())
                || !keyword.equals(result.getKeyword()) || result.getList().isEmpty()) return;
        pending.add(result);
        scheduleTimeout();
        if (!resumed || scheduled) return;
        scheduled = true;
        App.post(flushTask, firstBatch ? FIRST_RESULT_DELAY : RESULT_FLUSH_DELAY);
    }

    private void scheduleTimeout() {
        if (resumed && isRunning()) App.post(timeout, 2L * Constant.TIMEOUT_VOD);
    }

    private void flush() {
        scheduled = false;
        if (!resumed || pending.isEmpty()) return;
        List<Result> batch = new ArrayList<>(pending);
        pending.clear();
        firstBatch = false;
        render.accept(batch);
    }

    public void resume() {
        resumed = true;
        flush();
        if (isRunning()) {
            scheduleTimeout();
            dispatch.resume();
        } else if (token != null) completed.run();
    }

    public void pause() {
        resumed = false;
        clearCallbacks();
        if (isRunning()) dispatch.pause();
    }

    private void clearCallbacks() {
        App.removeCallbacks(timeout);
        App.removeCallbacks(flushTask);
        scheduled = false;
    }

    private void finish(boolean expired) {
        if (!isRunning()) return;
        release(expired);
        flush();
        if (resumed) completed.run();
    }

    public void stop() {
        release(true);
        pending.clear();
        token = null;
        model = null;
    }

    private void release(boolean cancel) {
        clearCallbacks();
        if (!isRunning()) return;
        model.search().removeObserver(observer);
        if (cancel) model.cancelSearch(token);
        else model.finishSearch(token);
        for (Future<?> task : tasks) task.cancel(true);
        tasks.clear();
        dispatch.shutdownNow();
        dispatch = null;
    }
}
