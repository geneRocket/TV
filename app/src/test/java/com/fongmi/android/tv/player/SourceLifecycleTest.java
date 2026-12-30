package com.fongmi.android.tv.player;

import android.net.Uri;
import com.fongmi.android.tv.player.extractor.JianPian;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Collections;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

public class SourceLifecycleTest {
    private static class Extractor implements Source.Extractor {
        int stops;
        public boolean match(Uri uri) { return true; }
        public String fetch(String url) { return url; }
        public void stop() { stops++; }
        public void exit() {}
    }

    @Test public void latestServiceRequestWaitsForNativeCleanupAndSupersedesMiddle() throws Exception {
        JianPian jp = new JianPian();
        Source source = new Source(Collections.singletonList(jp));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FutureTask<Long> first = new FutureTask<>(() ->
                new Source.Handoff().resolve(() -> {
                    long generation = source.prepare(jp);
                    started.countDown();
                    release.await();
                    return generation;
                }));
        new Thread(first).start();
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS));
            FutureTask<Long> middle = new FutureTask<>(() -> source.prepare(jp));
            waitForWorker(middle);
            FutureTask<Long> latest = new FutureTask<>(() -> source.prepare(jp));
            waitForWorker(latest);
            ExecutionException error = assertThrows(
                    ExecutionException.class, () -> middle.get(3, TimeUnit.SECONDS));
            assertTrue(error.getCause() instanceof java.io.InterruptedIOException);
            release.countDown();
            assertEquals(first.get(3, TimeUnit.SECONDS) + 1,
                    latest.get(3, TimeUnit.SECONDS).longValue());
        } finally {
            release.countDown();
        }
    }

    private static void waitForWorker(Runnable task) throws InterruptedException {
        Thread thread = new Thread(task);
        thread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (thread.isAlive() && thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.sleep(1);
        assertEquals(Thread.State.WAITING, thread.getState());
    }

    @Test public void specialCandidateOnlyRetiresPreviousAfterCommit() throws Exception {
        Extractor previous = new Extractor();
        Extractor candidate = new Extractor();
        Source source = new Source(java.util.Arrays.asList(previous, candidate));
        source.prepare(previous);
        Source.Handoff failed = new Source.Handoff();
        failed.resolve(() -> source.prepare(candidate));
        failed.discard();
        failed.discard();
        assertEquals(1, candidate.stops);
        assertEquals(0, previous.stops);
        Source.Handoff next = new Source.Handoff();
        next.resolve(() -> source.prepare(candidate));
        assertEquals(0, previous.stops);
        next.commit();
        next.discard();
        assertEquals(1, previous.stops);
        assertEquals(1, candidate.stops);
    }

    @Test public void cancelledWorkerReleasesOnlyItsCandidateAfterAnotherStageStarts() throws Exception {
        Extractor playing = new Extractor(), slow = new Extractor(), latest = new Extractor();
        Source source = new Source(java.util.Arrays.asList(playing, slow, latest));
        source.prepare(playing);
        Source.Handoff first = new Source.Handoff(), second = new Source.Handoff();
        first.resolve(() -> {
            source.prepare(slow);
            second.resolve(() -> source.prepare(latest));
            return null;
        });
        assertEquals(1, slow.stops);
        assertEquals(0, playing.stops);
        second.commit();
        assertEquals(1, playing.stops);
        assertEquals(0, latest.stops);
    }

    @Test public void failedCandidateDoesNotStopLocalPlaybackAndCommitRunsOnce() throws Exception {
        Extractor previous = new Extractor();
        Source source = new Source(Collections.singletonList(previous));
        source.prepare(previous);
        new Source.Handoff().resolve(() -> source.prepare(null));
        assertEquals(0, previous.stops);
        Source.Handoff next = new Source.Handoff();
        next.resolve(() -> source.prepare(null));
        assertEquals(0, previous.stops);
        next.commit();
        next.commit();
        assertEquals(1, previous.stops);
    }

    @Test public void jianPianOwnsSameExtractorTransitionsButStillStopsForOtherMedia() throws Exception {
        AtomicInteger stops = new AtomicInteger();
        JianPian jp = new JianPian() {
            @Override public void stop() { stops.incrementAndGet(); }
        };
        Source source = new Source(Collections.singletonList(jp));
        long first = source.prepare(jp);
        Runnable cleanup = source.deferStop();
        assertEquals(first + 1, source.prepare(jp));
        cleanup.run();
        assertEquals(0, stops.get());
        source.prepare(null);
        assertEquals(1, stops.get());
    }

    @Test public void deferredStopDoesNotStopANewerPlaybackUsingTheSameExtractor() throws Exception {
        Extractor extractor = new Extractor();
        Source source = new Source(Collections.singletonList(extractor));
        source.prepare(extractor);
        Runnable cleanup = source.deferStop();
        source.prepare(extractor);
        int stops = extractor.stops;
        cleanup.run();
        assertEquals(stops, extractor.stops);
    }

    @Test public void deferredStopCleansUpWhenNoNewPlaybackStarted() throws Exception {
        Extractor extractor = new Extractor();
        Source source = new Source(Collections.singletonList(extractor));
        source.prepare(extractor);
        Runnable cleanup = source.deferStop();
        assertEquals(0, extractor.stops);
        cleanup.run();
        assertEquals(1, extractor.stops);
    }

    @Test public void directPlaybackAlsoSupersedesDeferredCleanup() throws Exception {
        Extractor extractor = new Extractor();
        Source source = new Source(Collections.singletonList(extractor));
        source.prepare(extractor);
        Runnable cleanup = source.deferStop();
        source.prepare(null);
        assertEquals(1, extractor.stops);
        cleanup.run();
        assertEquals(1, extractor.stops);
    }

    @Test public void explicitStopSupersedesQueuedCleanup() throws Exception {
        Extractor extractor = new Extractor();
        Source source = new Source(Collections.singletonList(extractor));
        source.prepare(extractor);
        Runnable cleanup = source.deferStop();
        source.stop();
        cleanup.run();
        assertEquals(1, extractor.stops);
    }
}
