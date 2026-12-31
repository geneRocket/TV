package com.fongmi.android.tv.player.vod;

import android.app.Application;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.PlaybackDatabase;
import com.fongmi.android.tv.db.dao.HistoryDao;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.bean.Result;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ExoRoomIntegrationTest extends ExoHistoryFixture {
    @Rule public final PlaybackDatabase database = new PlaybackDatabase();

    @Override HistoryDao dao() { return database.get().getHistoryDao(); }

    private History reopen() {
        while (!writes.isEmpty()) writes.remove().run();
        database.reopen();
        return dao().find(1, KEY);
    }

    @Test public void failedSwitchDoesNotReplaceLastPlayableRouteOnDisk() {
        Page page = watched();
        page.switchRoute();
        page.exo.fail();
        page.progress.save();
        page.flow.close();
        History saved = reopen();
        assertEquals("main", saved.getVodFlag());
        assertEquals("url1", saved.getEpisodeUrl());
        assertEquals(42000, saved.getPosition());
    }

    @Test public void backupRouteIsDurableOnlyAfterResumeAdvances() {
        Page page = watched();
        page.switchRoute();
        page.exo.ready(42000);
        page.tick(42000);
        assertEquals("main", reopen().getVodFlag());
        page.tick(43500);
        page.flow.close();
        History saved = reopen();
        assertEquals("backup", saved.getVodFlag());
        assertEquals("alt1", saved.getEpisodeUrl());
        assertEquals(43500, saved.getPosition());
    }

    @Test public void pausedRewindSurvivesReopenAndIsPassedToNextEngine() {
        Page page = watched();
        page.seek(12000);
        page.flow.dispatch(PlaybackInput.action(PlaybackInput.Type.PAUSE));
        page.progress.save();
        page.flow.close();
        assertEquals(12000, reopen().getPosition());
        Page next = new Page();
        assertEquals(12000, next.exo.start);
        next.flow.close();
    }

    @Test public void exitingWhileNextEpisodeBuffersKeepsPreviousProgress() {
        Page page = watched();
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.progress.save();
        page.flow.close();
        History saved = reopen();
        assertEquals("url1", saved.getEpisodeUrl());
        assertEquals(42000, saved.getPosition());
    }

    @Test public void quickEpisodeChangesIgnoreLateResolutionAndResumeLastPlayedEpisode() {
        Page page = watched();
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.flow.playEpisode(0, StartPolicy.FRESH);
        PlaybackResolver.Callback stale = page.callback;
        long old = page.requestId;
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.exo.ready(0);
        page.tick(13000);
        stale.onResolved(new ResolveResult(old, Result.empty()));
        page.progress.save();
        page.flow.close();
        History saved = reopen();
        assertEquals("第2集", saved.getVodRemarks());
        assertEquals("url2", saved.getEpisodeUrl());
        assertEquals(13000, saved.getPosition());
        Page next = new Page();
        assertEquals(1, next.flow.state().getEpisodeIndex());
        assertEquals(13000, next.exo.start);
        next.flow.close();
    }

    @Test public void replacedEngineCannotRollBackProgressAfterDatabaseReopen() {
        Page page = watched();
        ExoTestPlayer old = page.exo;
        page.seek(52000);
        page.flow.nextPlayer();
        page.resolve();
        page.exo.ready(52000);
        page.tick(54000);
        old.ready(0);
        old.fail();
        page.progress.save();
        page.flow.close();
        assertEquals(54000, reopen().getPosition());
    }

    @Test public void skippedCreditsReopenAsCompletedRatherThanResumingInOutro() {
        Page page = watched();
        page.history.setEnding(10000);
        page.tick(90500);
        page.progress.save();
        page.flow.close();
        assertEquals(100000, reopen().getPosition());
        Page next = new Page();
        assertEquals(0, next.exo.start);
        next.flow.close();
    }

    @Test public void privatePlaybackDoesNotOverwriteSavedEpisodeOnExit() {
        Page first = watched();
        first.flow.close();
        enabled = false;
        Page page = new Page();
        page.flow.playEpisode(1, StartPolicy.FRESH);
        page.resolve();
        page.exo.ready(0);
        page.tick(15000);
        page.progress.save();
        page.flow.close();
        History saved = reopen();
        assertEquals("url1", saved.getEpisodeUrl());
        assertEquals(42000, saved.getPosition());
    }

    @Test public void pendingTickCannotOverwriteExitRewindOnDisk() {
        Page page = watched();
        page.tick(61000);
        assertFalse(writes.isEmpty());
        page.seek(8000);
        page.progress.save();
        page.flow.close();
        History saved = reopen();
        assertEquals("url1", saved.getEpisodeUrl());
        assertEquals(8000, saved.getPosition());
    }

    @Test public void failureBeforeFirstFrameCreatesNoHistory() {
        Page page = new Page();
        page.exo.fail();
        page.progress.save();
        page.flow.close();
        assertNull(reopen());
    }
}
