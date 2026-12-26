package com.fongmi.android.tv.ui.player;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Vod;

/** Coordinates TV playback choices without knowing Activities, adapters or views. */
public final class TvVodPlaybackNavigation {

    public interface Port {
        int currentEpisodeIndex();
        void capturePosition();
        boolean selectFlag(Flag flag, boolean notify);
        boolean isSourceSwitching();
        void keepCurrentPositionOnNextPlay();
        default void clearKeepCurrentPositionOnNextPlay() {}
        boolean playFlag(Flag flag, int preferredEpisode);
        void selectEpisode(Episode episode);
        boolean selectParse(Parse parse, boolean notify);
        void refreshPlayback();
        void stopSourceSearch();
        void openDetail(Vod vod, boolean notify);
        Flag nextPlayableFlag(String episode);
        Vod nextPlayableSite();
        void beginSourceSwitch();
        void markCurrentSourceBroken();
        void startSourceLoading();
        void markSourceSelected();
    }

    private final Port port;

    public TvVodPlaybackNavigation(Port port) {
        this.port = port;
    }

    public boolean switchFlag(Flag flag, boolean notify) {
        return switchFlag(flag, notify, null);
    }

    public boolean switchFlag(Flag flag, boolean notify, Episode matched) {
        if (matched != null && !flag.getEpisodes().contains(matched)) return false;
        int episode = port.currentEpisodeIndex();
        port.capturePosition();
        if (!port.selectFlag(flag, notify)) return false;
        boolean setKeep = !port.isSourceSwitching();
        if (setKeep) port.keepCurrentPositionOnNextPlay();
        if (matched == null) {
            boolean started = port.playFlag(flag, episode);
            if (!started && setKeep) port.clearKeepCurrentPositionOnNextPlay();
            return started;
        }
        switchEpisode(matched);
        return true;
    }

    public void switchEpisode(Episode episode) {
        port.selectEpisode(episode);
    }

    public void switchParse(Parse parse, boolean notify) {
        if (!port.selectParse(parse, notify)) return;
        if (!port.isSourceSwitching()) port.stopSourceSearch();
        port.refreshPlayback();
    }

    public void showDetail(Vod vod, boolean notify) {
        port.openDetail(vod, notify);
    }

    public boolean nextFlag(String episode) {
        Flag next;
        while ((next = port.nextPlayableFlag(episode)) != null) {
            // The line matcher also accepts single movies with different quality labels.
            Episode matched = next.getEpisodes().size() == 1 ? next.getEpisodes().get(0) : next.find(episode, true);
            if (matched != null && switchFlag(next, true, matched)) return true;
        }
        return false;
    }

    public boolean nextSite() {
        Vod next = port.nextPlayableSite();
        if (next == null) return false;
        port.beginSourceSwitch();
        port.markCurrentSourceBroken();
        port.startSourceLoading();
        port.markSourceSelected();
        port.openDetail(next, true);
        return true;
    }
}
