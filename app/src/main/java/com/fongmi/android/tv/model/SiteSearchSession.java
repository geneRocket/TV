package com.fongmi.android.tv.model;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.SearchRecords;
import com.fongmi.android.tv.utils.TaskScheduler;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

public final class SiteSearchSession implements AutoCloseable {

    private enum Mode { MANUAL, SELECT_FIRST, RECOVERING }

    private static final long SEARCH_TIMEOUT_MS = Constant.TIMEOUT_VOD;

    interface Backend {
        void search(Site site, String keyword, String token) throws Throwable;
        void cancel(String token);
        void finish(String token);
        /** The site used up the whole search window without answering. */
        default void timedOut(Site site) {}
    }

    private final Backend backend;
    private final Supplier<ExecutorService> executorFactory;
    private final TaskScheduler scheduler;
    private final boolean ownsExecutor;
    private final int concurrency;
    private final Map<Future<?>, ExecutorService> workers = new LinkedHashMap<>();
    private final Supplier<ExecutorService> pluginFactory;

    private static final class PluginDispatch {
        static final ExecutorService POOL = ThreadPools.newFixed("plugin-dispatch", ThreadPools.searchConcurrency());
    }
    // Sites that started with the session and are still running.
    private final List<Site> firstBatch = new ArrayList<>();
    private ExecutorService executor;
    private String token;
    private Runnable completion;
    private Runnable deadline;
    private boolean settled;
    private boolean timedOut;
    private int generation;
    private int pending;
    private boolean active;
    private Mode mode = Mode.MANUAL;

    public SiteSearchSession(SiteViewModel viewModel, String executorName, int concurrency) {
        this(new Backend() {
            @Override public void search(Site site, String keyword, String token) throws Throwable { viewModel.searchContent(site, keyword, false, token); }
            @Override public void cancel(String token) { viewModel.cancelSearch(token); }
            @Override public void finish(String token) { viewModel.finishSearch(token); }
            @Override public void timedOut(Site site) { SourceHealthRegistry.get().recordFailure(site.getKey()); }
        }, ThreadPools::siteSearch, () -> PluginDispatch.POOL, AppTaskScheduler.get(), false, concurrency);
    }

    SiteSearchSession(Backend backend, Supplier<ExecutorService> executorFactory, TaskScheduler scheduler) {
        this(backend, executorFactory, scheduler, true, Integer.MAX_VALUE);
    }

    SiteSearchSession(Backend backend, Supplier<ExecutorService> executorFactory, TaskScheduler scheduler,
                      boolean ownsExecutor, int concurrency) {
        this(backend, executorFactory, null, scheduler, ownsExecutor, concurrency);
    }

    SiteSearchSession(Backend backend, Supplier<ExecutorService> executorFactory, Supplier<ExecutorService> pluginFactory,
                      TaskScheduler scheduler, boolean ownsExecutor, int concurrency) {
        this.pluginFactory = pluginFactory;
        this.backend = backend;
        this.executorFactory = executorFactory;
        this.scheduler = scheduler;
        this.ownsExecutor = ownsExecutor;
        this.concurrency = Math.max(1, concurrency);
    }

    /** Preserve the chosen home site, then prioritize responsive sources without excluding slow ones. */
    public static List<Site> searchSites(List<Site> sites, Site home) {
        return searchSites(sites, home, SourceHealthRegistry.get()::scoreRank);
    }

    static List<Site> searchSites(List<Site> sites, Site home, java.util.function.ToLongFunction<String> rank) {
        Map<String, Site> unique = new LinkedHashMap<>();
        if (sites != null) for (Site site : sites) {
            if (site == null || !site.isSearchable()) continue;
            String key = site.getKey();
            if (key != null && !key.isEmpty()) unique.putIfAbsent(key, site);
        }
        Site first = home == null ? null : unique.remove(home.getKey());
        List<Site> ordered = new ArrayList<>(unique.values());
        sortByHealth(ordered, rank);
        if (first != null) ordered.add(0, first);
        return ordered;
    }

    private static void sortByHealth(List<Site> requests, java.util.function.ToLongFunction<String> rank) {
        if (requests.size() < 2) return;
        Map<String, Long> scores = new HashMap<>(requests.size());
        for (Site site : requests) scores.put(site.getKey(), rank.applyAsLong(site.getKey()));
        requests.sort((a, b) -> Long.compare(scores.get(a.getKey()), scores.get(b.getKey())));
    }

    public synchronized void start(List<Site> sites, String keyword, boolean auto, Runnable onComplete) {
        cancel();
        String query = SearchRecords.trimKeyword(keyword);
        Map<String, Site> unique = new LinkedHashMap<>();
        Map<String, Site> circuitOpenFallback = auto ? new LinkedHashMap<>() : null;
        if (!query.isEmpty() && sites != null) {
            SourceHealthRegistry health = SourceHealthRegistry.get();
            for (Site site : sites) {
                if (site == null || !site.isSearchable() || site.getKey().isEmpty()) continue;
                if (auto) {
                    if (!site.isChangeable()) continue;
                    if (health.isCircuitOpen(site.getKey())) {
                        circuitOpenFallback.putIfAbsent(site.getKey(), site);
                        continue;
                    }
                }
                unique.putIfAbsent(site.getKey(), site);
            }
        }
        // Never leave automatic source switching completely dead when a transient blip trips every site.
        if (unique.isEmpty() && circuitOpenFallback != null && !circuitOpenFallback.isEmpty()) {
            unique.putAll(circuitOpenFallback);
        }
        List<Site> requests = new ArrayList<>(unique.values());
        sortByHealth(requests, SourceHealthRegistry.get()::scoreRank);
        settled = false;
        timedOut = false;
        this.token = SearchRequestToken.next("search");
        this.active = true;
        this.pending = requests.size();
        this.mode = auto ? Mode.SELECT_FIRST : Mode.MANUAL;
        String currentToken = this.token;
        int currentGeneration = ++generation;
        if (requests.isEmpty()) {
            scheduleComplete(currentGeneration, onComplete);
            return;
        }
        deadline = () -> expire(currentGeneration, onComplete);
        scheduler.post(deadline, SEARCH_TIMEOUT_MS);
        executor = executorFactory.get();
        List<Site> direct = new ArrayList<>();
        List<Site> plugins = new ArrayList<>();
        for (Site site : requests) (site.getType() == 3 ? plugins : direct).add(site);
        int reserved = SearchDispatch.httpWorkers(concurrency, direct.size(), plugins.size());
        dispatch(executor, direct, reserved, query, currentToken, currentGeneration, onComplete);
        if (!plugins.isEmpty()) {
            dispatch(pluginFactory == null ? executor : pluginFactory.get(), plugins,
                    Math.min(plugins.size(), Math.max(1, concurrency - reserved)), query, currentToken, currentGeneration, onComplete);
        }
    }

    private void dispatch(ExecutorService pool, List<Site> requests, int parallel, String query,
                          String currentToken, int currentGeneration, Runnable onComplete) {
        AtomicInteger next = new AtomicInteger();
        Runnable worker = () -> {
            int index;
            while (isCurrent(currentGeneration, currentToken) && (index = next.getAndIncrement()) < requests.size())
                search(requests.get(index), index < parallel, query, currentToken, currentGeneration, onComplete);
        };
        for (int i = 0; i < parallel; i++) {
            try {
                workers.put(pool.submit(worker), pool);
            } catch (RejectedExecutionException rejected) {
                // Any accepted worker drains this entire queue. With none, only this pool's
                // sites are unavailable. Other pools can still deliver their results.
                if (i == 0 && accountFor(requests.size())) scheduleComplete(currentGeneration, onComplete);
                ThreadPools.log(rejected, "Search worker unavailable");
                return;
            }
        }
    }

    public synchronized boolean accepts(Result result) {
        return active && !timedOut && result != null && Objects.equals(token, result.getRequestToken());
    }

    public synchronized boolean isActive() {
        return active;
    }

    public synchronized boolean hasPending() {
        return active && pending > 0;
    }

    public synchronized String getToken() {
        return token;
    }

    public synchronized boolean isAutomatic() {
        return mode != Mode.MANUAL;
    }

    public synchronized boolean shouldSelectFirst() {
        return mode == Mode.SELECT_FIRST;
    }

    public synchronized void markSelected() {
        if (mode == Mode.SELECT_FIRST) mode = Mode.RECOVERING;
    }

    public synchronized void setManual() {
        mode = Mode.MANUAL;
    }

    public synchronized void cancel() {
        active = false;
        pending = 0;
        generation++;
        if (completion != null) scheduler.remove(completion);
        completion = null;
        clearDeadline();
        firstBatch.clear();
        if (token != null) backend.cancel(token);
        token = null;
        cancelWorkers();
    }

    @Override
    public void close() {
        cancel();
    }

    private void search(Site site, boolean first, String keyword, String token, int generation, Runnable onComplete) {
        try {
            synchronized (this) {
                if (!isCurrent(generation, token)) return;
                if (first) firstBatch.add(site);
            }
            backend.search(site, keyword, token);
        } catch (Throwable error) {
            ThreadPools.log(error, "Video search failed for " + site.getName());
        } finally {
            if (finish(generation, site)) scheduleComplete(generation, onComplete);
        }
    }

    private void scheduleComplete(int generation, Runnable callback) {
        Runnable delivery = () -> complete(generation, callback);
        synchronized (this) {
            if (!active || settled || this.generation != generation || pending > 0) return;
            completion = delivery;
            scheduler.post(delivery, 0);
        }
    }

    private synchronized boolean isCurrent(int generation, String token) {
        return active
                && this.generation == generation
                && !timedOut
                && Objects.equals(this.token, token)
                && !Thread.currentThread().isInterrupted();
    }

    private synchronized boolean finish(int generation, Site site) {
        if (!active || timedOut || this.generation != generation || pending <= 0) return false;
        firstBatch.remove(site);
        boolean done = accountFor(1);
        // A Spider may restore its own interrupt after a timeout. Only reset it
        // between sites while this generation still owns a running worker.
        if (pending > 0 && executor != null && !executor.isShutdown()) Thread.interrupted();
        return done;
    }

    // Under the session lock. Rejected batches never started and must not clear the caller's interrupt.
    private boolean accountFor(int count) {
        pending -= count;
        if (pending == 0 && executor != null) {
            if (ownsExecutor) executor.shutdown();
            workers.clear();
            executor = null;
        }
        return pending == 0;
    }

    private synchronized void expire(int generation, Runnable callback) {
        if (!active || settled || this.generation != generation || pending <= 0) return;
        timedOut = true;
        pending = 0;
        for (Site site : firstBatch) backend.timedOut(site);
        firstBatch.clear();
        backend.cancel(token);
        cancelWorkers();
        complete(generation, callback);
    }

    private void cancelWorkers() {
        workers.forEach((worker, pool) -> ThreadPools.cancel(pool, worker));
        workers.clear();
        if (ownsExecutor && executor != null) executor.shutdownNow();
        executor = null;
    }

    private void clearDeadline() {
        if (deadline != null) scheduler.remove(deadline);
        deadline = null;
    }

    private synchronized void complete(int generation, Runnable callback) {
        if (!active || settled || this.generation != generation || pending > 0) return;
        settled = true;
        clearDeadline();
        if (completion != null) scheduler.remove(completion);
        completion = null;
        backend.finish(token);
        if (callback != null) callback.run();
    }
}
