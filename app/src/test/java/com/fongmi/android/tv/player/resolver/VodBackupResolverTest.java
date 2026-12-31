package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.TaskScheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class VodBackupResolverTest {
    private static Flag line(String name) {
        Flag flag = new Flag();
        flag.setFlag(name);
        flag.createEpisode("第1集$one#第2集$two");
        return flag;
    }

    private static class Requests implements VodBackupResolver.Backend, TaskScheduler {
        final Site site = new Site() {
            @Override public String getKey() { return "test-backup"; }
            @Override public Integer getType() { return 1; }
        };
        final CountDownLatch blocked = new CountDownLatch(3);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(3);
        final BlockingQueue<Runnable> deliveries = new LinkedBlockingQueue<>();
        final BlockingQueue<String> details = new LinkedBlockingQueue<>();
        public Site site(String key) { return site; }
        public void post(Runnable task, long delay) { if (delay == 0) deliveries.add(task); }
        public void remove(Runnable task) { deliveries.remove(task); }

        final List<ExecutorService> pools = new ArrayList<>();
        VodBackupResolver resolver() {
            return new VodBackupResolver(this, this, (name, size) -> {
                ExecutorService pool = Executors.newFixedThreadPool(size);
                pools.add(pool);
                return pool;
            });
        }

        Vod candidate(String id) {
            Vod vod = new Vod();
            vod.setVodName("测试影片");
            vod.setVodId(id);
            vod.setSite(site);
            vod.setVodFlags(List.of(line("other")));
            return vod;
        }

        void block() throws InterruptedException {
            blocked.countDown();
            try { release.await(); }
            catch (InterruptedException error) { interrupted.countDown(); throw error; }
        }

        public Result detail(Site site, String id) throws Exception {
            details.add(id);
            if (id.startsWith("slow")) block();
            Result result = Result.empty();
            result.setList(List.of(candidate(id)));
            return result;
        }

        public SpiderRepository.PreparedPlayer player(Site site, String flag, String url) throws Exception {
            if (flag.equals("alternate")) block();
            return null;
        }

        void saturate(VodBackupResolver resolver) throws Exception {
            resolver.prepare(site.getKey(), line("main"), line("alternate"), "第1集", candidate("slow-a"));
            resolver.prepareOther(line("main"), "第1集", candidate("slow-b"));
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
        }
    }

    @Test public void manualSwitchCanResolveWhileAllSpeculativeWorkersAreBlocked() throws Exception {
        Requests requests = new Requests();
        try (VodBackupResolver resolver = requests.resolver()) {
            requests.saturate(resolver);
            List<Boolean> results = new ArrayList<>();
            resolver.stage(line("main"), "第1集", requests.candidate("manual"), results::add);
            Runnable delivery = requests.deliveries.poll(3, TimeUnit.SECONDS);
            assertNotNull(delivery);
            delivery.run();
            assertEquals(List.of(true), results);
            assertEquals("one", resolver.selectedRoute().getEpisodeUrl());
            assertNotNull(resolver.takeDetail("test-backup", "manual", "token"));
        } finally { requests.release.countDown(); }
    }

    @Test public void changingEpisodeWithoutNewSearchResultsCancelsOldBackups() throws Exception {
        Requests requests = new Requests();
        try (VodBackupResolver resolver = requests.resolver()) {
            requests.saturate(resolver);
            resolver.prepareOther(line("main"), "第1集", requests.candidate("queued"));
            resolver.prepare("test-backup", line("main"), null, "第2集", null);
            assertTrue(requests.interrupted.await(3, TimeUnit.SECONDS));
            assertFalse(requests.details.contains("queued"));
        } finally { requests.release.countDown(); }
    }

    @Test public void consumingDirectDetailStartsNextQueuedCandidate() throws Exception {
        Requests requests = new Requests();
        try (VodBackupResolver resolver = requests.resolver()) {
            Vod first = requests.candidate("first");
            resolver.prepareOther(line("main"), "第1集", first);
            resolver.prepareOther(line("main"), "第1集", requests.candidate("slow-b"));
            resolver.prepareOther(line("main"), "第1集", requests.candidate("next"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!resolver.ready("第1集", first) && System.nanoTime() < deadline) Thread.sleep(5);
            assertNotNull(resolver.takeDetail("test-backup", "first", "token"));
            assertNull(resolver.takeDetail("test-backup", "first", "token"));
            List<String> started = new ArrayList<>();
            for (int i = 0; i < 3; i++) started.add(requests.details.poll(3, TimeUnit.SECONDS));
            assertTrue(started.contains("next"));
        } finally { requests.release.countDown(); }
    }

    @Test public void replacedManualSelectionCannotPublishStaleDetail() throws Exception {
        Requests requests = new Requests();
        try (VodBackupResolver resolver = requests.resolver()) {
            List<Boolean> results = new ArrayList<>();
            resolver.stage(line("main"), "第1集", requests.candidate("first"), results::add);
            Runnable stale = requests.deliveries.poll(3, TimeUnit.SECONDS);
            assertNotNull(stale);
            resolver.stage(line("main"), "第2集", requests.candidate("second"), results::add);
            stale.run();
            assertTrue(results.isEmpty());
            Runnable latest = requests.deliveries.poll(3, TimeUnit.SECONDS);
            assertNotNull(latest);
            latest.run();
            assertEquals(List.of(true), results);
            assertEquals("two", resolver.selectedRoute().getEpisodeUrl());
            assertNull(resolver.takeDetail("test-backup", "first", "token"));
        }
        for (ExecutorService pool : requests.pools) assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS));
    }

    @Test public void delayedCancellationCannotBlockNextSelectionOrStealItsPlayer() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        Requests requests = new Requests() {
            @Override public Result detail(Site site, String id) throws Exception {
                if (id.equals("stuck")) {
                    started.countDown();
                    while (release.getCount() > 0) {
                        try { release.await(); }
                        catch (InterruptedException ignored) { /* simulate a slow plugin */ }
                    }
                    stopped.countDown();
                }
                return super.detail(site, id);
            }
            @Override public SpiderRepository.PreparedPlayer player(Site site, String flag, String url) {
                return select -> Result.empty();
            }
        };
        try (VodBackupResolver resolver = requests.resolver()) {
            List<Boolean> results = new ArrayList<>();
            resolver.stage(line("main"), "第1集", requests.candidate("stuck"), results::add);
            assertTrue(started.await(3, TimeUnit.SECONDS));
            resolver.stage(line("main"), "第2集", requests.candidate("latest"), results::add);
            Runnable delivery = requests.deliveries.poll(3, TimeUnit.SECONDS);
            assertNotNull(delivery);
            delivery.run();
            requests.release.countDown();
            assertTrue(stopped.await(3, TimeUnit.SECONDS));
            ResolveRequest route = resolver.selectedRoute();
            assertEquals("two", route.getEpisodeUrl());
            assertNotNull(resolver.take(route));
            assertNull(resolver.take(route));
            assertNotNull(resolver.takeDetail("test-backup", "latest", "token"));
            assertEquals(List.of(true), results);
        } finally { requests.release.countDown(); }
        for (ExecutorService pool : requests.pools) assertTrue(pool.awaitTermination(3, TimeUnit.SECONDS));
        assertTrue(requests.deliveries.isEmpty());
    }

    private Site site(int type) {
        return new Site() {
            @Override public String getKey() { return "backup"; }
            @Override public Integer getType() { return type; }
        };
    }

    @Test public void aSearchHitAloneCannotShortenTheBufferingWindow() {
        try (VodBackupResolver resolver = new VodBackupResolver()) {
            assertFalse(resolver.ready("12"));
        }
    }

    @Test public void spiderRoutesRequireAnAddressAndCoolingLinesCannotTakeOver() {
        SourceHealthRegistry health = new SourceHealthRegistry();
        assertTrue(VodBackupResolver.usable(site(1), "line", false, health));
        for (int type : new int[]{3, 4}) {
            assertFalse(VodBackupResolver.usable(site(type), "line", false, health));
            assertTrue(VodBackupResolver.usable(site(type), "line", true, health));
        }
        for (int i = 0; i < 3; i++) health.recordFlagFailure("backup", "line");
        assertFalse(VodBackupResolver.usable(site(3), "line", true, health));
        assertTrue(VodBackupResolver.usable(site(3), "other", true, health));
        for (int i = 0; i < 3; i++) health.recordFailure("backup");
        assertFalse(VodBackupResolver.usable(site(3), "other", true, health));
    }
}
