package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.utils.EpisodeMatcher;

import java.util.List;
import java.util.function.Predicate;

/** Small explicit state machine for automatic source replacement. */
public final class VodSourceSwitchState {

    public enum Phase { IDLE, SEARCHING, LOADING, PREPARING }

    private Phase phase = Phase.IDLE;
    private String episode = "";
    private boolean singleEpisode;

    public String getEpisode() { return episode; }
    public boolean isActive() { return phase != Phase.IDLE; }
    public boolean isLoading() { return phase == Phase.LOADING; }

    /** A chosen source owns the attempt until it plays or explicitly fails. */
    public boolean isBusy() { return phase == Phase.LOADING || phase == Phase.PREPARING; }

    public void startPlayback() {
        if (phase == Phase.LOADING) phase = Phase.PREPARING;
    }

    public Flag findTargetFlag(List<Flag> flags) {
        return findTargetFlag(flags, flag -> false);
    }

    public Flag findTargetFlag(List<Flag> flags, Predicate<Flag> isCircuitOpen) {
        if (flags == null) return null;
        Flag fallback = null;
        for (Flag flag : flags) {
            if (!matchesTargetFlag(flag)) continue;
            if (isCircuitOpen == null || !isCircuitOpen.test(flag)) return flag;
            if (fallback == null) fallback = flag;
        }
        if (fallback != null) return fallback;
        return isActive() ? null : firstPlayableFlag(flags, isCircuitOpen);
    }

    public void search(String episode, Flag currentFlag) {
        phase = Phase.SEARCHING;
        this.episode = episode == null ? "" : episode;
        this.singleEpisode = isSingleEpisode(currentFlag);
    }

    public void resumeSearch() {
        if (isActive()) phase = Phase.SEARCHING;
    }

    public void startLoading() {
        if (isActive()) phase = Phase.LOADING;
    }

    public void clear() {
        phase = Phase.IDLE;
        episode = "";
        singleEpisode = false;
    }

    private boolean matchesTargetFlag(Flag flag) {
        if (flag == null || !isLoading()) return false;
        // Partial catalogs can have different sizes. Only cross that boundary
        // for a specific episode number or air date confirmed by the matcher.
        if (singleEpisode != isSingleEpisode(flag) && !EpisodeMatcher.hasEpisodeNumber(episode)
                && !EpisodeMatcher.hasAirDate(episode)) return false;
        return VodSourceMatcher.canResume(flag, episode, singleEpisode);
    }

    private boolean isSingleEpisode(Flag flag) {
        return flag != null && flag.getEpisodes().size() == 1;
    }

    private Flag firstPlayableFlag(List<Flag> flags, Predicate<Flag> isCircuitOpen) {
        Flag fallback = null;
        for (Flag flag : flags) {
            if (flag == null || flag.getEpisodes().isEmpty()) continue;
            if (isCircuitOpen == null || !isCircuitOpen.test(flag)) return flag;
            if (fallback == null) fallback = flag;
        }
        return fallback;
    }
}
