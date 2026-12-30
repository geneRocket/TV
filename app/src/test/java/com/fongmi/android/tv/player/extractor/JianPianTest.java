package com.fongmi.android.tv.player.extractor;

import com.fongmi.android.tv.utils.Sniffer;
import com.github.catvod.net.HttpCallScope;

import org.junit.Test;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class JianPianTest {
    private static class Fake extends JianPian {
        final List<String> events = new ArrayList<>();
        @Override void start(String path, boolean register) throws Exception {
            events.add("start " + path);
            if (register) events.add("add " + path);
        }
        @Override void pause(String path) { events.add("pause " + path); }
        @Override void remove(String path) { events.add("remove " + path); }
        @Override void clearCache() { events.add("clear"); }
        @Override String playbackUrl(String path) { return path; }
    }

    @Test public void stagingPreservesActivePathAndOnlyRetiresLosingTask() throws Exception {
        Fake jp = new Fake();
        jp.fetch("xg://host/1");
        jp.events.clear();
        jp.stage("xg://host/2", () -> true);
        jp.finishStage(false);
        assertEquals(Arrays.asList("start ftp://host/2", "add ftp://host/2",
                "pause ftp://host/2", "remove ftp://host/2"), jp.events);
        jp.events.clear();
        jp.stage("xg://host/1", () -> true);
        jp.finishStage(false);
        assertTrue(jp.events.isEmpty());
        jp.stage("xg://host/3", () -> true);
        jp.finishStage(true);
        assertEquals(Arrays.asList("start ftp://host/3", "add ftp://host/3",
                "pause ftp://host/1", "remove ftp://host/1"), jp.events);
    }

    @Test public void sameResourceAcrossPlayersResumesWithoutDeletingOrRegisteringAgain() throws Exception {
        Fake jp = new Fake();
        jp.fetch("tvbox-xg:xgplay://host/a+b.mp4|metadata");
        jp.fetch("jianpian://pathtype=url&path=xg://host/a%2Bb.mp4");
        jp.fetch("XGPLAY://host/a+b.mp4@Referer=https://example.com");
        assertEquals(Arrays.asList("start ftp://host/a+b.mp4", "add ftp://host/a+b.mp4",
                "pause ftp://host/a+b.mp4", "start ftp://host/a+b.mp4",
                "pause ftp://host/a+b.mp4", "start ftp://host/a+b.mp4"), jp.events);
    }

    @Test public void switchingEpisodesAndExplicitStopKeepExistingCleanup() throws Exception {
        Fake jp = new Fake();
        jp.fetch("xg://a/01.mp4");
        jp.events.clear();
        jp.fetch("xgplay://b/01.mp4");
        jp.stop();
        jp.stop();
        assertEquals(Arrays.asList("pause ftp://a/01.mp4", "clear", "remove ftp://a/01.mp4",
                "start ftp://b/01.mp4", "add ftp://b/01.mp4", "pause ftp://b/01.mp4", "clear"), jp.events);
    }

    @Test public void directProtocolsAreRecognizedInSharedText() throws Exception {
        for (String scheme : Arrays.asList("xg", "xgplay", "tvbox-xg", "jianpian", "ftp")) {
            assertTrue(JianPian.supports(scheme));
            java.util.regex.Matcher link = Sniffer.AI_PUSH.matcher("分享 " + scheme + "://host/v 更多");
            assertTrue(link.find());
            assertEquals(scheme + "://host/v", link.group());
        }
        assertFalse(JianPian.supports("https"));
        assertEquals("ftp://host/中文.mp4", JianPian.decodePath("XG://host/%E4%B8%AD%E6%96%87.mp4"));
    }

    @Test public void supersededAndCancelledFetchCannotReplaceLatestEpisode() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicInteger current = new AtomicInteger(1);
        Fake jp = new Fake() {
            @Override void start(String path, boolean register) throws Exception {
                if (path.endsWith("/1")) {
                    started.countDown();
                    assertTrue(resume.await(5, TimeUnit.SECONDS));
                }
                super.start(path, register);
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            java.util.concurrent.Future<?> first = pool.submit(() -> assertThrows(InterruptedIOException.class,
                    () -> jp.fetch("xg://host/1", () -> current.get() == 1)));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            current.set(2);
            java.util.concurrent.Future<?> middle = pool.submit(() -> assertThrows(InterruptedIOException.class,
                    () -> jp.fetch("xg://host/2", () -> current.get() == 2)));
            current.set(3);
            java.util.concurrent.Future<String> last = pool.submit(() -> jp.fetch("xg://host/3", () -> current.get() == 3));
            resume.countDown();
            first.get(5, TimeUnit.SECONDS);
            middle.get(5, TimeUnit.SECONDS);
            assertEquals("ftp://host/3", last.get(5, TimeUnit.SECONDS));
            assertFalse(jp.events.contains("start ftp://host/2"));
            int count = jp.events.size();
            try (HttpCallScope scope = new HttpCallScope()) {
                assertThrows(InterruptedIOException.class, () -> scope.call(() -> {
                    scope.close();
                    return jp.fetch("xg://host/old");
                }));
            }
            assertEquals(count, jp.events.size());
            assertEquals("add ftp://host/3", jp.events.get(count - 1));
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }
}
