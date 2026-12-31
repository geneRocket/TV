package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveFailure;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.repository.HistoryStorage;
import com.fongmi.android.tv.repository.MemoryPersistence;
import com.fongmi.android.tv.utils.TaskScheduler;
import org.junit.Test;

import java.util.*;
import static org.junit.Assert.*;

public class PlaybackStressTest {
    private final Set<Runnable> timers = new HashSet<>();
    private final VodPlaybackFlowTest.Fixture page = new VodPlaybackFlowTest.Fixture();

    private void monitorDeadlines() {
        page.coordinator.configureTimeout(new TaskScheduler() {
            @Override public void post(Runnable task, long delay) {
                assertTrue(timers.add(task));
                assertEquals(1, timers.size());
            }
            @Override public void remove(Runnable task) { timers.remove(task); }
        }, 5000);
    }

    @Test public void thousandEpisodesDiscardDelayedSuccessFailureAndEnd() {
        monitorDeadlines();
        page.start();
        List<VodEpisode> episodes = new ArrayList<>();
        for (int i = 0; i < 1000; i++) episodes.add(new VodEpisode("id"+i, "site", "line", "ep"+i, "url"+i));
        page.coordinator.setEpisodes(episodes);
        List<Runnable> late = new ArrayList<>();
        for (int i = 0; i < episodes.size(); i++) {
            page.flow.playEpisode(i, StartPolicy.FRESH);
            PlaybackResolver.Callback callback = page.callback;
            long id = page.requestId;
            if (i % 10 == 9) {
                page.resolve();
                page.engine.emit(EnginePhase.READY, 1000);
                Collections.reverse(late);
                for (Runnable task : late) task.run();
                late.clear();
                assertEquals(i, page.flow.state().getEpisodeIndex());
                assertEquals(VodPlaybackPhase.READY, page.flow.state().getPhase());
                assertTrue(timers.isEmpty());
            } else {
                late.add(() -> callback.onResolved(new ResolveResult(id, Result.empty())));
                late.add(() -> callback.onFailure(new ResolveFailure(id, new IllegalStateException())));
                page.engine.emit(EnginePhase.ENDED, 100000);
            }
        }
        assertTrue(page.order.isEmpty());
        page.flow.close();
        assertTrue(timers.isEmpty());
    }

    @Test public void thousandSourceSwitchesRetainLatestPositionAndClearTimers() {
        monitorDeadlines();
        page.start();
        for (int i = 0; i < 1000; i++) {
            String site = "site" + i % 3;
            page.coordinator.setEpisodes(Collections.singletonList(new VodEpisode(site, site, "line", "ep", site)));
            page.flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
            page.resolve();
            assertEquals(40000 + 2 * i, page.engine.request.getStartPosition());
            page.engine.emit(EnginePhase.READY, 40001 + 2 * i);
            assertEquals(site, page.flow.state().getEpisode().getSiteKey());
            page.coordinator.confirmResume(100000);
            page.engine.emit(EnginePhase.READY, 40002 + 2 * i);
            page.coordinator.confirmResume(100000);
        }
        page.flow.close();
        assertTrue(timers.isEmpty());
    }

    @Test public void thousandEngineLifetimesReleaseListeners() {
        for (int i = 0; i < 1000; i++) {
            ExoTestPlayer player = new ExoTestPlayer();
            VodPlaybackFlowTest.Fixture f = new VodPlaybackFlowTest.Fixture();
            f.session.replace(new DefaultPlayerSession(player.engine));
            f.flow.playEpisode(0, StartPolicy.FRESH);
            f.resolve();
            player.ready(5000);
            f.flow.close();
            f.flow.close();
            assertEquals(0, player.listeners);
            assertEquals(1, player.releases);
            assertEquals(VodPlaybackPhase.RELEASED, f.flow.state().getPhase());
        }
    }

    @Test public void fullDayAtOneSecondIntervalsBoundsWritesAndQueue() {
        MemoryPersistence db = new MemoryPersistence();
        Queue<Runnable> tasks = new ArrayDeque<>();
        HistoryStorage store = new HistoryStorage(() -> db.history, key -> {}, () -> {},
                tasks::add, tasks::add, () -> 0, value -> value);
        int[] saves = {0};
        VodHistoryController controller = new VodHistoryController(new VodHistoryController.Persistence() {
            @Override public boolean enabled() { return true; }
            @Override public void save(History snapshot, boolean async) {
                saves[0]++;
                store.saveAsync(snapshot);
            }
        }, () -> 86400000);
        History history = MemoryPersistence.entry(1, "day", 0);
        for (long now = 1000; now <= 86400000; now += 1000) {
            controller.saveTick(history, true, now, 90000000, now);
            assertTrue(tasks.size() <= 1);
            if (now % 60000 == 0) tasks.remove().run();
        }
        assertEquals(28800, saves[0]);
        assertTrue(tasks.isEmpty());
        assertEquals(86400000, db.history.find(1, history.getKey()).getPosition());
    }
}
