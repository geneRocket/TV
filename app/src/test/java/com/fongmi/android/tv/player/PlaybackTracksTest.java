package com.fongmi.android.tv.player;

import com.fongmi.android.tv.bean.Sub;
import com.google.gson.Gson;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.*;

public class PlaybackTracksTest {
    @Test public void selectedSubtitleSurvivesEngineChangeAndClearsWithMedia() {
        PlaybackEngineHost host = new PlaybackEngineHost();
        PlaybackTracks tracks = new PlaybackTracks(host);
        Gson gson = new Gson();
        Sub selected = gson.fromJson("{'url':'one'}", Sub.class);
        Sub duplicate = gson.fromJson("{'url':'one'}", Sub.class);
        Sub other = gson.fromJson("{'url':'two'}", Sub.class);
        assertTrue(tracks.select(selected));
        assertFalse(tracks.select(duplicate));
        host.initialize(PlayerType.MPV, 0, ignored -> {});
        tracks.prepare(Arrays.asList(other, duplicate));
        assertSame(selected, tracks.subtitles().get(0));
        assertEquals(Arrays.asList(selected, other), tracks.subtitles());
        host.initialize(PlayerType.EXO, 0, ignored -> {});
        assertSame(selected, tracks.selected());
        tracks.clear();
        assertNull(tracks.selected());
        tracks.prepare(null);
        assertTrue(tracks.subtitles().isEmpty());
    }
}
