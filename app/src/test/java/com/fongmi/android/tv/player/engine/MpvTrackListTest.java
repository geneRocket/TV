package com.fongmi.android.tv.player.engine;

import androidx.media3.common.C;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.PlayerType;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MpvTrackListTest {

    @Test
    public void parsesVideoAudioAndSubtitleTracks() {
        String json = "["
                + "{\"id\":1,\"type\":\"video\",\"codec\":\"hevc\",\"demux-w\":3840,\"demux-h\":2160,\"selected\":true},"
                + "{\"id\":2,\"type\":\"audio\",\"title\":\"国语\",\"lang\":\"chi\",\"codec\":\"aac\",\"selected\":true},"
                + "{\"id\":3,\"type\":\"audio\",\"title\":\"English\",\"lang\":\"eng\",\"codec\":\"ac3\",\"selected\":false},"
                + "{\"id\":4,\"type\":\"sub\",\"title\":\"简体中文\",\"lang\":\"zh\",\"codec\":\"ass\",\"selected\":false}"
                + "]";
        List<Track> tracks = MpvTrackList.parse(json);
        assertEquals(4, tracks.size());

        assertEquals(C.TRACK_TYPE_VIDEO, tracks.get(0).getType());
        assertTrue(tracks.get(0).isMpv(PlayerType.MPV));
        assertTrue(tracks.get(0).isSelected());
        assertTrue(tracks.get(0).getName().contains("3840x2160"));

        assertEquals(C.TRACK_TYPE_AUDIO, tracks.get(1).getType());
        assertEquals(2, tracks.get(1).getTrack());
        assertTrue(tracks.get(1).isSelected());

        assertEquals(C.TRACK_TYPE_AUDIO, tracks.get(2).getType());
        assertFalse(tracks.get(2).isSelected());

        assertEquals(C.TRACK_TYPE_TEXT, tracks.get(3).getType());
        assertEquals(4, tracks.get(3).getTrack());
        assertTrue(tracks.get(3).getName().contains("简体中文"));
    }

    @Test
    public void handlesEmptyOrInvalidJsonSafely() {
        assertTrue(MpvTrackList.parse("").isEmpty());
        assertTrue(MpvTrackList.parse(null).isEmpty());
        assertTrue(MpvTrackList.parse("not-json").isEmpty());
    }

    @Test
    public void skipsNullFieldsWithoutDroppingValidTracks() {
        String json = "["
                + "{\"id\":null,\"type\":\"video\"},"
                + "{\"id\":1,\"type\":\"video\",\"demux-w\":null,\"demux-h\":1080,\"selected\":null,\"codec\":\"h264\"}"
                + "]";
        List<Track> tracks = MpvTrackList.parse(json);
        assertEquals(1, tracks.size());
        assertEquals(1, tracks.get(0).getTrack());
        assertEquals(C.TRACK_TYPE_VIDEO, tracks.get(0).getType());
        assertFalse(tracks.get(0).isSelected());
    }

    @Test
    public void labelsAudioChannelsAndExternalTracks() {
        String json = "["
                + "{\"id\":1,\"type\":\"audio\",\"lang\":\"eng\",\"demux-channel-count\":6,\"codec\":\"eac3\",\"selected\":true},"
                + "{\"id\":2,\"type\":\"sub\",\"title\":\"CHS\",\"codec\":\"ass\",\"external\":true,\"selected\":true}"
                + "]";
        List<Track> tracks = MpvTrackList.parse(json);
        assertEquals(2, tracks.size());
        assertTrue(tracks.get(0).getName().contains("5.1"));
        assertTrue(tracks.get(1).getName().contains("External"));
    }
}
