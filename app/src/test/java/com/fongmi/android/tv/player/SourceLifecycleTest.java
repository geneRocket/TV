package com.fongmi.android.tv.player;

import android.net.Uri;
import com.fongmi.android.tv.player.extractor.JianPian;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Collections;
import static org.junit.Assert.assertEquals;

public class SourceLifecycleTest {
    private static class Extractor implements Source.Extractor {
        int stops;
        public boolean match(Uri uri) { return true; }
        public String fetch(String url) { return url; }
        public void stop() { stops++; }
        public void exit() {}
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
