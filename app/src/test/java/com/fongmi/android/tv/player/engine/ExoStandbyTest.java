package com.fongmi.android.tv.player.engine;

import com.fongmi.android.tv.player.session.PlaybackItem;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class ExoStandbyTest {
    private final ExoTestPlayer current = new ExoTestPlayer();
    private final ExoTestPlayer candidate = new ExoTestPlayer();
    private final List<Boolean> results = new ArrayList<>();

    private EngineRequest request(String url, String cookie, long start) {
        return new EngineRequest(2, url, Collections.singletonMap("Cookie", cookie), null, null, null, start, false);
    }

    private void stage() {
        current.engine.prepare(request("https://test/a", "a", 0), ignored -> {});
        current.ready(42000);
        current.engine.setSpeed(1.5f);
        PlaybackItem item = new PlaybackItem("next", "https://test/b", Collections.singletonMap("Cookie", "b"),
                null, null, null, 0, false);
        current.engine.stage(item, 42000, results::add, candidate.engine::player);
        assertTrue(results.isEmpty());
        assertTrue(current.engine.player().isPlaying());
        assertFalse(candidate.engine.player().getPlayWhenReady());
    }

    @Test public void readyTransfersWithoutSecondPrepareAndUsesLatestPosition() {
        stage();
        candidate.ready(42000);
        assertEquals(Collections.singletonList(true), results);
        assertEquals(0, current.releases);
        current.position = 45000;
        current.engine.replaceMedia(request("https://test/b", "b", 45000), ignored -> {});
        assertSame(candidate.engine.player(), current.engine.player());
        assertEquals(42000, candidate.start);
        assertEquals(45000, candidate.position);
        assertEquals(1.5f, candidate.speed, 0f);
        assertEquals(1, current.releases);
        assertEquals(EnginePhase.READY, current.engine.snapshot().getPhase());
        current.engine.release();
        assertEquals(1, candidate.releases);
    }

    @Test public void failureKeepsOriginalPlayingAndReportsOnce() {
        stage();
        candidate.fail();
        assertEquals(Collections.singletonList(false), results);
        assertTrue(current.engine.player().isPlaying());
        assertEquals(0, current.releases);
        assertEquals(1, candidate.releases);
    }

    @Test public void cancelledCandidateCannotCommitLateReady() {
        stage();
        current.engine.clearStandby();
        candidate.ready(42000);
        assertTrue(results.isEmpty());
        assertTrue(current.engine.player().isPlaying());
        assertEquals(1, candidate.releases);
    }

    @Test public void differentHeadersDiscardSameUrlStandby() {
        stage();
        candidate.ready(42000);
        current.engine.replaceMedia(request("https://test/b", "other", 47000), ignored -> {});
        assertEquals(1, candidate.releases);
        assertEquals(47000, current.start);
    }

    @Test public void nextEpisodeSurvivesOutgoingStopButNotRelease() {
        stage();
        candidate.ready(42000);
        current.engine.stop();
        current.engine.prepare(request("https://test/b", "b", 0), ignored -> {});
        assertSame(candidate.engine.player(), current.engine.player());
        assertEquals(0, candidate.position);
        current.engine.release();
        assertEquals(1, candidate.releases);
    }
}
