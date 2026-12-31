package com.fongmi.android.tv.model;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.TaskScheduler;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SiteSearchSessionTest {
    private final Scheduler scheduler = new Scheduler();
    private final Backend backend = new Backend();
    private final List<QueueExecutor> executors = new ArrayList<>();
    private final SiteSearchSession session = new SiteSearchSession(backend, () -> {
        QueueExecutor executor = new QueueExecutor();
        executors.add(executor);
        return executor;
    }, scheduler);
    private int completed;

    @Test public void rejectedPluginWorkerDoesNotLoseHttpResultsOrWaitForDeadline() {
        QueueExecutor http = new QueueExecutor();
        QueueExecutor rejected = new QueueExecutor();
        rejected.shutdown();
        Site plugin = new Site() {
            @Override public String getKey() { return "busy"; }
            @Override public Integer getType() { return 3; }
        };
        SiteSearchSession mixed = new SiteSearchSession(backend, () -> http, () -> rejected, scheduler, false, 2);
        mixed.start(Arrays.asList(plugin, site("http")), "film", true, () -> completed++);
        http.runAll();
        scheduler.runImmediate();
        assertEquals(Collections.singletonList("http:film"), backend.searches);
        assertFalse(mixed.hasPending());
        assertEquals(1, completed);
        assertTrue(backend.timedOut.isEmpty());
    }

    @Test public void rejectedSearchSettlesOnceAndCanRestart() {
        QueueExecutor pool = new QueueExecutor();
        pool.shutdown();
        SiteSearchSession search = new SiteSearchSession(backend, () -> pool, scheduler, false, 2);
        search.start(Arrays.asList(site("a"), site("b")), "film", true, () -> completed++);
        Runnable completion = scheduler.immediate();
        completion.run();
        completion.run();
        assertFalse(search.hasPending());
        assertEquals(1, completed);
        assertTrue(backend.timedOut.isEmpty());
        pool.shutdown = false;
        search.start(Collections.singletonList(site("new")), "film", true, () -> completed++);
        pool.runAll();
        scheduler.runImmediate();
        assertEquals(2, completed);
        assertEquals(Collections.singletonList("new:film"), backend.searches);
    }

    @Test public void oneAcceptedWorkerDrainsQueueAfterAnotherSubmissionIsRejected() {
        QueueExecutor pool = new QueueExecutor();
        pool.capacity = 1;
        SiteSearchSession search = new SiteSearchSession(backend, () -> pool, scheduler, false, 3);
        search.start(Arrays.asList(site("a"), site("b"), site("c")), "film", true, () -> completed++);
        pool.runAll();
        scheduler.runImmediate();
        assertEquals(3, backend.searches.size());
        assertEquals(1, completed);
    }

    @Test public void allSitesThrowWithoutLeavingOutstandingWork() {
        backend.onSearch = () -> { throw new IllegalStateException("offline"); };
        session.start(Arrays.asList(site("bad1"), site("bad2")), "film", true, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertFalse(session.hasPending());
        assertEquals(2, backend.searches.size());
        assertEquals(1, completed);
    }

    @Test public void httpRunsWhilePluginDispatchIsBusy() {
        QueueExecutor http = new QueueExecutor();
        QueueExecutor plugins = new QueueExecutor();
        Site plugin = new Site() {
            @Override public String getKey() { return "plugin"; }
            @Override public Integer getType() { return 3; }
        };
        SiteSearchSession mixed = new SiteSearchSession(backend, () -> http, () -> plugins, scheduler, false, 2);
        mixed.start(Arrays.asList(plugin, site("http")), "film", false, () -> completed++);
        http.runAll();
        assertEquals(Collections.singletonList("http:film"), backend.searches);
        assertTrue(mixed.hasPending());
        plugins.runAll();
        scheduler.runImmediate();
        assertEquals(Arrays.asList("http:film", "plugin:film"), backend.searches);
        assertEquals(1, completed);
    }

    @Test public void manualSearchSkipsDisabledSites() {
        Site disabled = site("disabled");
        disabled.setSearchable(Integer.valueOf(0));
        session.start(Arrays.asList(disabled, site("working")), "film", false, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertEquals(Collections.singletonList("working:film"), backend.searches);
        assertEquals(1, completed);
    }

    @Test public void oneBrokenSourceDoesNotDiscardOtherSourcesOrLeaveSearchSpinning() {
        backend.failingSite = "broken";
        session.start(Arrays.asList(site("broken"), site("working")), "film", false, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertEquals(Arrays.asList("broken:film", "working:film"), backend.searches);
        assertEquals(1, completed);
        assertFalse(session.hasPending());
        assertTrue(session.accepts(result(session.getToken())));
    }

    @Test public void restartingSearchRejectsPreviousResultsEvenWhenTheKeywordIsTheSame() {
        session.start(Collections.singletonList(site("1@site")), "film", false, null);
        Result old = result(session.getToken());
        session.start(Collections.singletonList(site("2@site")), "film", false, () -> completed++);
        assertFalse(session.accepts(old));
        assertTrue(session.accepts(result(session.getToken())));
        executors.get(0).runAll();
        executors.get(1).runAll();
        scheduler.runImmediate();
        assertEquals(Collections.singletonList("2@site:film"), backend.searches);
        assertEquals(1, completed);
    }

    @Test public void switchingAutomaticSearchToManualStopsAutomaticSelectionButKeepsResults() {
        session.start(Collections.singletonList(site("site")), "film", true, null);
        Result current = result(session.getToken());
        assertTrue(session.shouldSelectFirst());
        session.markSelected();
        assertTrue(session.isAutomatic());
        assertFalse(session.shouldSelectFirst());
        session.setManual();
        assertFalse(session.isAutomatic());
        assertFalse(session.shouldSelectFirst());
        assertTrue(session.accepts(current));
        session.close();
    }

    @Test public void completionMayStartAnotherSearchWithoutOldCleanupCancellingIt() {
        session.start(Collections.singletonList(site("first")), "first", false, () ->
                session.start(Collections.singletonList(site("second")), "second", false, () -> completed++));
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertTrue(session.hasPending());
        executors.get(1).runAll();
        scheduler.runImmediate();
        assertEquals(Arrays.asList("first:first", "second:second"), backend.searches);
        assertEquals(1, completed);
        assertFalse(session.hasPending());
    }

    @Test public void leavingPageBeforeWorkersRunCannotShowResultsOrCompletionLater() {
        session.start(Collections.singletonList(site("site")), "film", false, () -> completed++);
        Result old = result(session.getToken());
        Runnable worker = executors.get(0).tasks.get(0);
        Runnable timeout = scheduler.delayed();
        session.close();
        session.close();
        worker.run();
        timeout.run();
        assertFalse(session.accepts(old));
        assertEquals(0, completed);
        assertTrue(backend.searches.isEmpty());
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test public void automaticSearchSkipsDisabledAndConfigLockedSourcesBeforeDeduplication() {
        Site disabled = site("disabled");
        disabled.setChangeable(Integer.valueOf(2));
        Site locked = site("locked");
        locked.setChangeable(Integer.valueOf(0));
        Site duplicateDisabled = site("enabled");
        duplicateDisabled.setChangeable(Integer.valueOf(2));
        session.start(Arrays.asList(disabled, locked, duplicateDisabled, site("enabled")), "film", true, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertEquals(Collections.singletonList("enabled:film"), backend.searches);
        assertEquals(1, completed);
        assertFalse(session.hasPending());
    }

    @Test public void manualSearchStillIncludesSourcesExcludedFromAutomaticSwitching() {
        Site disabled = site("disabled");
        disabled.setChangeable(Integer.valueOf(2));
        Site locked = site("locked");
        locked.setChangeable(Integer.valueOf(0));
        session.start(Arrays.asList(disabled, locked), "film", false, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertEquals(Arrays.asList("disabled:film", "locked:film"), backend.searches);
        assertEquals(1, completed);
    }

    @Test public void automaticSearchWithNoEligibleSourcesSettlesWithoutWorkers() {
        Site disabled = site("disabled");
        disabled.setChangeable(Integer.valueOf(2));
        session.start(Collections.singletonList(disabled), "film", true, () -> completed++);
        assertTrue(executors.isEmpty());
        scheduler.runImmediate();
        assertEquals(1, completed);
        assertFalse(session.hasPending());
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test public void deduplicatesScopedSitesAndTrimsQuery() {
        session.start(Arrays.asList(site("a/x"), null, site("a/x"), site("b/x")), "  film  ", false, () -> completed++);
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertEquals(Arrays.asList("a/x:film", "b/x:film"), backend.searches);
        assertEquals(1, completed);
        assertFalse(session.hasPending());
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test public void deadlineCancelsWorkersAndRejectsLateResults() {
        session.start(Collections.singletonList(site("a")), "film", true, () -> completed++);
        String token = session.getToken();
        Runnable lateWorker = executors.get(0).tasks.get(0);
        Runnable timeout = scheduler.delayed();
        timeout.run();
        timeout.run();
        lateWorker.run();
        Result late = result(token);
        assertFalse(session.accepts(late));
        assertFalse(session.hasPending());
        assertTrue(backend.cancelled.contains(token));
        assertTrue(executors.get(0).isShutdown());
        assertTrue(backend.searches.isEmpty());
        assertEquals(1, completed);
    }

    @Test public void restartIgnoresOldDeadlineAndCompletion() {
        session.start(Collections.singletonList(site("a")), "old", false, () -> completed += 100);
        Runnable deadline = scheduler.delayed();
        executors.get(0).runAll();
        Runnable completion = scheduler.immediate();
        session.start(Collections.singletonList(site("b")), "new", false, () -> completed++);
        deadline.run();
        completion.run();
        assertTrue(session.hasPending());
        assertEquals(0, completed);
        executors.get(1).runAll();
        scheduler.runImmediate();
        assertEquals(1, completed);
    }

    @Test public void blankQueryDoesNotAllocateWorkers() {
        session.start(Collections.singletonList(site("a")), "  ", false, null);
        scheduler.runImmediate();
        assertTrue(executors.isEmpty());
        assertFalse(session.hasPending());
    }

    @Test public void completedSearchAcceptsAlreadyPostedResultsUntilCancelled() {
        session.start(Collections.singletonList(site("a")), "film", false, () -> completed++);
        Result result = result(session.getToken());
        executors.get(0).runAll();
        scheduler.runImmediate();
        assertTrue(session.accepts(result));
        session.cancel();
        assertFalse(session.accepts(result));
        assertTrue(scheduler.tasks.isEmpty());
    }

    @Test public void sharedPoolSurvivesCancellationAndLimitsSubmittedWorkers() {
        QueueExecutor shared = new QueueExecutor();
        Backend firstBackend = new Backend();
        Backend secondBackend = new Backend();
        SiteSearchSession first = new SiteSearchSession(firstBackend, () -> shared, scheduler, false, 2);
        SiteSearchSession second = new SiteSearchSession(secondBackend, () -> shared, scheduler, false, 1);
        first.start(Arrays.asList(site("a"), site("b"), site("c")), "old", false, null);
        assertEquals(2, shared.tasks.size());
        first.cancel();
        assertFalse(shared.isShutdown());
        second.start(Arrays.asList(site("x"), site("y")), "new", false, () -> completed++);
        shared.runAll();
        scheduler.runImmediate();
        assertTrue(firstBackend.searches.isEmpty());
        assertEquals(Arrays.asList("x:new", "y:new"), secondBackend.searches);
        assertEquals(1, completed);
        assertFalse(shared.isShutdown());
        second.close();
        assertFalse(shared.isShutdown());
    }

    @Test public void interruptedSpiderDoesNotStrandRemainingSitesOnSingleWorker() {
        QueueExecutor pool = new QueueExecutor();
        SiteSearchSession single = new SiteSearchSession(backend, () -> pool, scheduler, false, 1);
        backend.interruptingSite = "slow";
        single.start(Arrays.asList(site("slow"), site("backup")), "film", false, () -> completed++);
        try {
            pool.runAll();
            assertEquals(Arrays.asList("slow:film", "backup:film"), backend.searches);
            assertFalse(single.hasPending());
            scheduler.runImmediate();
            assertEquals(1, completed);
            assertTrue(scheduler.tasks.isEmpty());
        } finally {
            Thread.interrupted();
            single.close();
        }
    }

    @Test public void cancellationDuringSiteSearchStillStopsTheWorker() {
        QueueExecutor pool = new QueueExecutor();
        SiteSearchSession single = new SiteSearchSession(backend, () -> pool, scheduler, false, 1);
        backend.onSearch = single::cancel;
        single.start(Arrays.asList(site("first"), site("backup")), "film", false, () -> completed++);
        try {
            pool.runAll();
            assertEquals(Collections.singletonList("first:film"), backend.searches);
            assertFalse(single.hasPending());
            assertFalse(single.isActive());
            assertTrue(scheduler.tasks.isEmpty());
            assertEquals(0, completed);
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void fullSearchKeepsHomeFirstAndRanksEachEligibleKeyOnce() {
        Site blocked = site("fast");
        blocked.setSearchable(Integer.valueOf(0));
        Site slow = site("slow"), fast = site("fast"), tie = site("tie"), home = site("home");
        List<String> reads = new ArrayList<>();
        List<Site> ordered = SiteSearchSession.searchSites(
                Arrays.asList(null, site(""), blocked, slow, fast, tie, home, site("slow")), site("home"),
                key -> { reads.add(key); return key.equals("slow") ? 5000L : 100L; });
        assertEquals(Arrays.asList(home, fast, tie, slow), ordered);
        assertTrue(ordered.get(1) == fast);
        assertEquals(Arrays.asList("slow", "fast", "tie"), reads);
    }

    @Test public void fullSearchDoesNotReinsertDisabledHomeOrDropScopedKeys() {
        Site disabled = site("home");
        disabled.setSearchable(Integer.valueOf(2));
        Site left = site("a/x"), right = site("b/x");
        assertEquals(Arrays.asList(left, right), SiteSearchSession.searchSites(
                Arrays.asList(disabled, left, right), disabled, key -> 1L));
    }

    private static Result result(String token) {
        return new Result() { @Override public String getRequestToken() { return token; } };
    }

    private static Site site(String key) {
        return new Site() {
            @Override public String getKey() { return key; }
            @Override public String getName() { return key; }
        };
    }

    @Test public void automaticSearchFallsBackToCircuitOpenSourcesWhenAllAreOpen() {
        com.fongmi.android.tv.player.SourceHealthRegistry health = com.fongmi.android.tv.player.SourceHealthRegistry.get();
        health.clear();
        try {
            for (int i = 0; i < 3; i++) {
                health.recordFailure("openA");
                health.recordFailure("openB");
            }
            session.start(Arrays.asList(site("openA"), site("openB")), "film", true, () -> completed++);
            executors.get(0).runAll();
            scheduler.runImmediate();
            assertEquals(Arrays.asList("openA:film", "openB:film"), backend.searches);
            assertEquals(1, completed);
        } finally {
            health.clear();
        }
    }

    @Test public void deadlineReportsOnlyFirstBatchSitesThatNeverAnswered() {
        session.start(Arrays.asList(site("fast"), site("hanging")), "film", false, null);
        backend.duringSearch = key -> {
            if (key.equals("hanging")) scheduler.delayed().run();
        };
        executors.get(0).runAll();
        assertEquals(Collections.singletonList("hanging"), backend.timedOut);
    }

    private static final class Backend implements SiteSearchSession.Backend {
        final List<String> timedOut = new ArrayList<>();
        java.util.function.Consumer<String> duringSearch;
        @Override public void timedOut(Site site) { timedOut.add(site.getKey()); }
        final List<String> searches = new ArrayList<>();
        final List<String> cancelled = new ArrayList<>();
        String failingSite;
        String interruptingSite;
        Runnable onSearch;
        public void search(Site site, String keyword, String token) {
            searches.add(site.getKey() + ":" + keyword);
            if (onSearch != null) onSearch.run();
            if (duringSearch != null) duringSearch.accept(site.getKey());
            if (site.getKey().equals(interruptingSite)) Thread.currentThread().interrupt();
            if (site.getKey().equals(failingSite)) throw new IllegalStateException("Source unavailable");
        }
        public void cancel(String token) { cancelled.add(token); }
        public void finish(String token) {}
    }

    private static final class Scheduler implements TaskScheduler {
        final Map<Runnable, Long> tasks = new LinkedHashMap<>();
        public void post(Runnable task, long delay) { tasks.put(task, delay); }
        public void remove(Runnable task) { tasks.remove(task); }
        Runnable delayed() { return tasks.entrySet().stream().filter(e -> e.getValue() > 0).findFirst().get().getKey(); }
        Runnable immediate() { return tasks.entrySet().stream().filter(e -> e.getValue() == 0).findFirst().get().getKey(); }
        void runImmediate() { immediate().run(); }
    }

    private static final class QueueExecutor extends AbstractExecutorService {
        final List<Runnable> tasks = new ArrayList<>();
        boolean shutdown;
        int capacity = Integer.MAX_VALUE;
        public void execute(Runnable task) {
            if (shutdown || tasks.size() >= capacity) throw new java.util.concurrent.RejectedExecutionException();
            tasks.add(task);
        }
        void runAll() { for (Runnable task : new ArrayList<>(tasks)) task.run(); tasks.clear(); }
        public void shutdown() { shutdown = true; }
        public List<Runnable> shutdownNow() { shutdown = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending; }
        public boolean isShutdown() { return shutdown; }
        public boolean isTerminated() { return shutdown; }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }
    }

    @Test public void sourceSwitchTrimsUnicodeWhitespaceWithoutChangingInteriorSpaces() {
        session.start(Arrays.asList(site("a")), "\u3000film  2\u00a0", true, () -> completed++);
        executors.get(0).runAll();
        assertEquals(Collections.singletonList("a:film  2"), backend.searches);
    }
}
