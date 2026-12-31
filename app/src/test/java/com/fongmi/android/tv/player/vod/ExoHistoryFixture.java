package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.dao.HistoryDao;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.engine.NativeHandoffPlayer;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.repository.HistoryStorage;
import com.fongmi.android.tv.repository.MemoryPersistence;
import com.fongmi.android.tv.repository.PersistenceScope;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Queue;

import static org.junit.Assert.*;

/** Same playback callbacks and write queue for in-memory DAO and file-backed Room tests. */
abstract class ExoHistoryFixture {
    static final String KEY = "site@@@series@@@1";
    abstract HistoryDao dao();
    final Queue<Runnable> writes = new ArrayDeque<>();
    long now = 10000;
    boolean enabled = true;

    HistoryRepository open() {
        HistoryStorage storage = new HistoryStorage(this::dao, key -> {}, () -> {},
                writes::add, writes::add, () -> now, value -> value);
        return new HistoryRepository(storage, () -> PersistenceScope.single(1));
    }

    History stored() {
        while (!writes.isEmpty()) writes.remove().run();
        return open().find(KEY);
    }

    final class Page extends VodPlaybackFlowTest.Fixture {
        ExoTestPlayer exo = new ExoTestPlayer();
        final HistoryRepository repo = open();
        final History history;
        final VodHistorySession progress;

        Page() {
            session.replace(new DefaultPlayerSession(exo.engine));
            History loaded = repo.find(KEY);
            history = loaded == null ? MemoryPersistence.entry(1, "series", 0) : loaded;
            VodHistoryController controller = new VodHistoryController(new VodHistoryController.Persistence() {
                @Override public boolean enabled() { return enabled; }
                @Override public void save(History snapshot, boolean async) {
                    if (async) repo.saveAsync(snapshot);
                    else repo.save(snapshot);
                }
            }, () -> now);
            progress = new VodHistorySession(coordinator, flow, controller, () -> history, () -> exo.engine.getChapters());
            flow.observe(state -> {
                VodEpisode item = state.getEpisode();
                if (item != null && state.getPhase() == VodPlaybackPhase.READY) {
                    progress.sync(state, Flag.create(item.getFlag()), Episode.create(item.getName(), item.getResolverUrl()));
                }
            });
            coordinator.setEpisodes(Arrays.asList(new VodEpisode("one", "site", "main", "第1集", "url1"),
                    new VodEpisode("two", "site", "main", "第2集", "url2")));
            int index = "url2".equals(history.getEpisodeUrl()) ? 1 : 0;
            coordinator.setResumePosition(index == 0 ? "one" : "two",
                    VodHistoryPolicy.resumePosition(history.getPosition(), history.getDuration(), history.getEnding()),
                    history.getDuration());
            flow.playEpisode(index, StartPolicy.RESUME_SAVED);
            resolve();
        }

        void tick(long position) {
            exo.position = position;
            progress.tick(now += 4000);
        }

        NativeHandoffPlayer nativePlayer;
        @Override public void selectPlayer(int type) {
            if (type == PlayerType.EXO) nextPlayer();
            else {
                nativePlayer = new NativeHandoffPlayer(type);
                session.replace(new DefaultPlayerSession(nativePlayer));
            }
        }

        @Override public void nextPlayer() {
            exo = new ExoTestPlayer();
            session.replace(new DefaultPlayerSession(exo.engine));
        }

        void switchRoute() {
            coordinator.setEpisodes(Collections.singletonList(new VodEpisode("alt", "site", "backup", "第1集", "alt1")));
            flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
            resolve();
        }

        void seek(long position) { flow.dispatch(PlaybackInput.seek(position)); }
    }

    Page watched() {
        Page page = new Page();
        page.exo.ready(0);
        page.tick(42000);
        assertEquals(42000, stored().getPosition());
        return page;
    }
}
