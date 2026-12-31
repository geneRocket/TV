package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Result;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class VodPlaybackResolverTest {
    private static com.fongmi.android.tv.player.session.PlaybackItem preflight(Result result) {
        return new com.fongmi.android.tv.player.session.PlaybackItem("candidate", "https://example.com/signed",
                null, null, null, null, 0, false);
    }

    @Test public void failedManualPreflightDoesNotPublishOrPoisonTheNextAttempt() throws Exception {
        AtomicInteger changes = new AtomicInteger();
        try (VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                (site, flag, url) -> {
                    if (url.equals("timeout")) throw new java.net.SocketTimeoutException();
                    if (url.equals("null")) return null;
                    return media(url);
                }, result -> changes.incrementAndGet(), result -> false)) {
            for (String url : new String[]{"timeout", "null", "   ", "https://example.com/ok"}) {
                CountDownLatch done = new CountDownLatch(1);
                AtomicReference<Boolean> accepted = new AtomicReference<>();
                resolver.stage(new ResolveRequest(1, "other", "HD", url), VodPlaybackResolverTest::preflight, ok -> {
                    accepted.set(ok);
                    done.countDown();
                });
                assertTrue(url, done.await(3, TimeUnit.SECONDS));
                assertEquals(url, Boolean.valueOf(url.startsWith("https")), accepted.get());
                assertEquals(0, changes.get());
            }
        }
    }

    @Test public void rejectedPlaybackItemNeverPublishesCandidate() throws Exception {
        CountDownLatch complete = new CountDownLatch(1);
        AtomicBoolean changed = new AtomicBoolean();
        AtomicReference<Boolean> ready = new AtomicReference<>();
        try (VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                (site, flag, url) -> media("https://example.com/ad"), value -> changed.set(true), result -> false)) {
            resolver.stage(new ResolveRequest(1, "b", "HD", "ep"), result -> {
                throw new IllegalArgumentException("blocked");
            }, ok -> { ready.set(ok); complete.countDown(); });
            assertTrue(complete.await(3, TimeUnit.SECONDS));
            assertEquals(Boolean.FALSE, ready.get());
            assertFalse(changed.get());
        }
    }

    private static Result media(String url) {
        return new Result() {
            @Override public Integer getParse(Integer def) { return 0; }
            @Override public String getFlag() { return "HD"; }
            @Override public String getDanmaku() { return ""; }
            @Override public String getRealUrl() { return url; }
            @Override public java.util.Map<String, String> getHeaders() { return java.util.Collections.emptyMap(); }
        };
    }

    @Test public void exactStagePublishesOnlyAtHandoffAndResolvesOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger(), changes = new AtomicInteger();
        CountDownLatch complete = new CountDownLatch(1);
        AtomicBoolean ready = new AtomicBoolean();
        try (VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                (site, flag, url) -> {
                    calls.incrementAndGet();
                    return media("https://example.com/signed");
                }, result -> changes.incrementAndGet(), result -> false)) {
            resolver.stage(new ResolveRequest(1, "b", "HD", "ep"), VodPlaybackResolverTest::preflight, ok -> {
                ready.set(ok);
                complete.countDown();
            });
            assertTrue(complete.await(3, TimeUnit.SECONDS));
            assertTrue(ready.get());
            assertEquals(0, changes.get());
            AtomicReference<ResolveResult> resolved = new AtomicReference<>();
            resolver.resolve(new ResolveRequest(23, "b", "HD", "ep"), new PlaybackResolver.Callback() {
                @Override public void onResolved(ResolveResult result) { resolved.set(result); }
                @Override public void onFailure(ResolveFailure failure) { fail(); }
            });
            assertEquals(23, resolved.get().getRequestId());
            assertNotNull(resolved.get().getPrepared());
            assertEquals(1, calls.get());
            assertEquals(1, changes.get());
        }
    }

    @Test public void finalAddressFailureCannotChangePlayerOrPage() throws Exception {
        for (String url : new String[]{"", "bad-parser"}) {
            AtomicBoolean changed = new AtomicBoolean();
            AtomicReference<Boolean> ready = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            try (VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                    (site, flag, id) -> media(url), result -> changed.set(true), result -> {
                        if (!url.isEmpty()) throw new IllegalStateException("parser unavailable");
                        return false;
                    })) {
                resolver.stage(new ResolveRequest(1, "other", "HD", "ep"), VodPlaybackResolverTest::preflight, ok -> {
                    ready.set(ok);
                    done.countDown();
                });
                assertTrue(done.await(3, TimeUnit.SECONDS));
                assertEquals(Boolean.FALSE, ready.get());
                assertFalse(changed.get());
            }
        }
    }

    @Test public void cancelledStageIgnoresQueuedDelivery() throws Exception {
        java.util.concurrent.BlockingQueue<Runnable> tasks = new java.util.concurrent.LinkedBlockingQueue<>();
        AtomicBoolean called = new AtomicBoolean();
        try (VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), tasks::add,
                (site, flag, id) -> media("https://example.com/old"), result -> called.set(true), result -> false)) {
            resolver.stage(new ResolveRequest(1, "other", "HD", "ep"), VodPlaybackResolverTest::preflight, ok -> called.set(true));
            Runnable late = tasks.poll(3, TimeUnit.SECONDS);
            assertNotNull(late);
            resolver.cancelStage();
            late.run();
            assertFalse(called.get());
        }
    }


    @Test
    public void nullGatewayResultIsReportedAsFailure() throws Exception {
        assertFailure((site, flag, url) -> null, result -> {}, result -> false);
    }

    @Test
    public void preparationExceptionIsReportedAsFailure() throws Exception {
        assertFailure((site, flag, url) -> Result.empty(), result -> {
            throw new IllegalStateException("prepare failed");
        }, result -> false);
    }

    @Test
    public void closedResolverRejectsNewRequests() {
        VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                (site, flag, url) -> Result.empty(), result -> {}, result -> false);
        resolver.close();

        try {
            resolver.resolve(new ResolveRequest(1, "site", "flag", "episode"), new PlaybackResolver.Callback() {
                @Override public void onResolved(ResolveResult result) {}
                @Override public void onFailure(ResolveFailure failure) {}
            });
            fail("Expected closed resolver to reject work");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("closed"));
        }
    }

    @Test
    public void queuedMediaPreparationIsDiscardedAfterClose() throws Exception {
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicBoolean prepared = new AtomicBoolean();
        CountDownLatch dispatched = new CountDownLatch(1);
        VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), task -> {
            queued.set(task);
            dispatched.countDown();
        }, (site, flag, url) -> Result.empty(), result -> prepared.set(true), result -> false);

        resolver.resolve(new ResolveRequest(1, "site", "flag", "episode"), new PlaybackResolver.Callback() {
            @Override public void onResolved(ResolveResult result) {}
            @Override public void onFailure(ResolveFailure failure) {}
        });
        assertTrue(dispatched.await(3, TimeUnit.SECONDS));
        resolver.close();
        queued.get().run();

        assertTrue(!prepared.get());
    }

    @Test
    public void closeDuringResultPreparationDoesNotStartMediaResolution() throws Exception {
        AtomicReference<VodPlaybackResolver> reference = new AtomicReference<>();
        AtomicBoolean mediaResolutionStarted = new AtomicBoolean();
        CountDownLatch prepared = new CountDownLatch(1);
        VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                (site, flag, url) -> Result.empty(), result -> {
                    reference.get().close();
                    prepared.countDown();
                }, result -> {
                    mediaResolutionStarted.set(true);
                    return false;
                });
        reference.set(resolver);

        resolver.resolve(new ResolveRequest(1, "site", "flag", "episode"), new PlaybackResolver.Callback() {
            @Override public void onResolved(ResolveResult result) {}
            @Override public void onFailure(ResolveFailure failure) {}
        });

        assertTrue(prepared.await(3, TimeUnit.SECONDS));
        assertTrue(!mediaResolutionStarted.get());
    }

    private void assertFailure(PlaybackGateway gateway, java.util.function.Consumer<Result> prepare,
                               java.util.function.Predicate<Result> useParse) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ResolveFailure> failure = new AtomicReference<>();
        VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(), Runnable::run,
                gateway, prepare, useParse);
        try {
            resolver.resolve(new ResolveRequest(1, "site", "flag", "episode"), new PlaybackResolver.Callback() {
                @Override public void onResolved(ResolveResult result) {}
                @Override public void onFailure(ResolveFailure value) { failure.set(value); done.countDown(); }
            });

            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertNotNull(failure.get());
            assertNotNull(failure.get().getCause());
        } finally {
            resolver.close();
        }
    }

    @Test public void rapidCancellationRemovesPendingEpisodesEvenWhileWorkerIsBusy() throws Exception {
        java.util.concurrent.ThreadPoolExecutor executor =
                (java.util.concurrent.ThreadPoolExecutor) Executors.newFixedThreadPool(1);
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        AtomicInteger resolved = new AtomicInteger();
        executor.submit(() -> { busy.countDown(); unblock.await(); return null; });
        try (VodPlaybackResolver resolver = new VodPlaybackResolver(executor, Runnable::run,
                (site, flag, url) -> { resolved.incrementAndGet(); return media(url); },
                result -> {}, result -> false)) {
            assertTrue(busy.await(3, TimeUnit.SECONDS));
            for (int i = 1; i <= 500; i++) {
                resolver.resolve(new ResolveRequest(i, "site", "line", "ep" + i), new PlaybackResolver.Callback() {
                    @Override public void onResolved(ResolveResult result) { fail(); }
                    @Override public void onFailure(ResolveFailure failure) { fail(); }
                }).cancel();
            }
            assertEquals(0, executor.getQueue().size());
        } finally { unblock.countDown(); }
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
        assertEquals(0, resolved.get());
    }
}
