package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import org.junit.Test;

import java.util.Arrays;
import java.util.Random;
import static org.junit.Assert.*;

public class PlaybackRandomTest {
    @Test public void replayableMixedPlaybackActions() {
        for (long seed : new long[]{7, 1949, 20261231, 0x5eed}) exercise(seed, 500);
    }

    void exercise(long seed, int steps) {
        Random random = new Random(seed);
        VodPlaybackFlowTest.Fixture page = new VodPlaybackFlowTest.Fixture();
        ExoTestPlayer player = new ExoTestPlayer();
        page.session.replace(new DefaultPlayerSession(player.engine));
        boolean paused = false;
        int episode = 0;
        long target = 0;
        String site = "a";
        open(page, player, site, episode, StartPolicy.FRESH, target);
        for (int step = 0; step < steps; step++) {
            int action = random.nextInt(10);
            String trace = "seed=" + seed + " step=" + step + " action=" + action;
            switch (action) {
                case 0: case 1:
                    target = random.nextInt(95000);
                    page.flow.dispatch(PlaybackInput.seek(target));
                    break;
                case 2:
                    paused = !paused;
                    page.flow.dispatch(PlaybackInput.action(paused ? PlaybackInput.Type.PAUSE : PlaybackInput.Type.PLAY));
                    player.ready(target);
                    break;
                case 3:
                    player.buffering();
                    assertEquals(trace, target, page.coordinator.currentPosition());
                    player.ready(target);
                    break;
                case 4:
                    site = site.equals("a") ? "b" : "a";
                    open(page, player, site, episode, StartPolicy.KEEP_CURRENT_POSITION, target);
                    break;
                case 5:
                    episode = 1 - episode;
                    target = 0;
                    paused = false;
                    open(page, player, site, episode, StartPolicy.FRESH, target);
                    break;
                case 6:
                    page.flow.reload();
                    page.resolve();
                    player.ready(target);
                    break;
                case 7:
                    player.fail();
                    assertEquals(trace, VodPlaybackPhase.ERROR, page.flow.state().getPhase());
                    open(page, player, site, episode, StartPolicy.KEEP_CURRENT_POSITION, target);
                    break;
                case 9:
                    page.flow.close();
                    player.fail();
                    assertEquals(trace, 0, player.listeners);
                    assertEquals(trace, VodPlaybackPhase.RELEASED, page.flow.state().getPhase());
                    page = new VodPlaybackFlowTest.Fixture();
                    player = new ExoTestPlayer();
                    page.session.replace(new DefaultPlayerSession(player.engine));
                    paused = false;
                    target = 0;
                    open(page, player, site, episode, StartPolicy.FRESH, target);
                    break;
                case 8:
                    page.flow.setPlaybackAllowed(false);
                    page.flow.setPlaybackAllowed(true);
                    player.ready(target);
                    break;
            }
            assertEquals(trace, target, player.position);
            assertEquals(trace, !paused, page.coordinator.wantsPlayback());
            assertEquals(trace, paused ? VodPlaybackPhase.PAUSED : VodPlaybackPhase.READY, page.flow.state().getPhase());
            assertEquals(trace, site + episode, page.flow.state().getEpisode().getIdentity());
        }
        page.flow.close();
        player.firstFrame(0);
        assertEquals(VodPlaybackPhase.RELEASED, page.flow.state().getPhase());
        assertEquals(0, player.listeners);
    }

    private void open(VodPlaybackFlowTest.Fixture page, ExoTestPlayer player, String site, int episode,
                      StartPolicy policy, long target) {
        page.coordinator.setEpisodes(Arrays.asList(new VodEpisode(site+"0", site, "line", "one", "u0"),
                new VodEpisode(site+"1", site, "line", "two", "u1")));
        page.flow.playEpisode(episode, policy);
        page.resolve();
        assertEquals(target, player.start);
        player.ready(player.start);
    }
}
