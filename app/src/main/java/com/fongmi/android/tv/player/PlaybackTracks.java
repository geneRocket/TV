package com.fongmi.android.tv.player;

import com.fongmi.android.tv.bean.Sub;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.exo.ExoUtil;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Keeps subtitle selection across engine changes and routes track operations to the active engine. */
final class PlaybackTracks {
    private final PlaybackEngineHost engines;
    private Sub selected;
    private List<Sub> subtitles;

    PlaybackTracks(PlaybackEngineHost engines) {
        this.engines = engines;
    }

    Sub selected() { return selected; }

    boolean select(Sub next) {
        if (selected == next || (selected != null && next != null && Objects.equals(selected.getUrl(), next.getUrl()))) return false;
        selected = next;
        return true;
    }

    void clear() {
        selected = null;
        subtitles = null;
    }

    void prepare(List<Sub> sources) {
        subtitles = Sub.withSelected(sources, selected);
    }

    void restore(List<Sub> sources) {
        subtitles = sources;
    }

    List<Sub> subtitles() { return subtitles; }

    boolean supportsSubtitleDelay() {
        return engines.type() == PlayerType.MPV && engines.mpv() != null;
    }

    long getSubtitleDelay() {
        return engines.mpv() != null ? engines.mpv().getSubtitleDelay() : 0L;
    }

    long addSubtitleDelay(long deltaMs) {
        if (engines.mpv() == null) return 0L;
        long next = engines.mpv().getSubtitleDelay() + deltaMs;
        engines.mpv().setSubtitleDelay(next);
        return next;
    }

    void resetSubtitleDelay() {
        if (engines.mpv() != null) engines.mpv().setSubtitleDelay(0L);
    }

    boolean haveTrack(int type) {
        if (PlayerType.isExo(engines.type()) && engines.exo() != null) return ExoUtil.haveTrack(engines.exo().getCurrentTracks(), type);
        if (PlayerType.isIjk(engines.type()) && engines.ijk() != null) return engines.ijk().haveTrack(type);
        if (engines.type() == PlayerType.MPV && engines.mpv() != null) return engines.mpv().haveTrack(type);
        return false;
    }

    boolean haveMultipleTracks(int type) {
        if (PlayerType.isExo(engines.type()) && engines.exo() != null) return ExoUtil.trackCount(engines.exo().getCurrentTracks(), type) > 1;
        if (PlayerType.isIjk(engines.type()) && engines.ijk() != null) return engines.ijk().trackCount(type) > 1;
        if (engines.type() == PlayerType.MPV && engines.mpv() != null) return engines.mpv().getTracks(type).size() > 1;
        return false;
    }

    List<Track> getMpvTracks(int type) {
        return engines.mpv() != null ? engines.mpv().getTracks(type) : Collections.emptyList();
    }

    void setTrack(List<Track> tracks) {
        for (Track track : tracks) {
            if (engines.engine() == null) return;
            if (track.isExo(engines.type()) || track.isIjk(engines.type()) || track.isMpv(engines.type())) engines.session().setTrack(track);
        }
    }
}
