package com.fongmi.android.tv.player.vod;

import android.app.Application;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.PlaybackDatabase;
import com.fongmi.android.tv.db.dao.HistoryDao;
import com.fongmi.android.tv.player.PlaybackInput;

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

    @Test public void failureBeforeFirstFrameCreatesNoHistory() {
        Page page = new Page();
        page.exo.fail();
        page.progress.save();
        page.flow.close();
        assertNull(reopen());
    }
}
