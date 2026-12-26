package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.utils.EpisodeMatcher;

/** Selects recovery routes without silently moving to an unrelated episode. */
public final class VodSourceMatcher {
    private VodSourceMatcher() {}

    public static boolean isAlternative(Flag candidate, Flag current, String episode) {
        return current != null && candidate != null && !candidate.equals(current) && !candidate.isActivated()
                && episode != null && !episode.isEmpty()
                && canResume(candidate, episode, current.getEpisodes().size() == 1);
    }

    public static boolean hasAlternative(Iterable<Flag> flags, Flag current, String episode) {
        for (Flag candidate : flags) if (isAlternative(candidate, current, episode)) return true;
        return false;
    }

    public static boolean canResume(Flag candidate, String episode, boolean singleEpisode) {
        if (candidate == null || candidate.getEpisodes().isEmpty()) return false;
        if (episode == null || episode.isEmpty()) return true;
        if (singleEpisode && candidate.getEpisodes().size() == 1) {
            String label = candidate.getEpisodes().get(0).getName();
            if (EpisodeMatcher.isPreview(episode) != EpisodeMatcher.isPreview(label)) return false;
            // Movie quality labels may differ. A one-item series still needs an episode match.
            if (!EpisodeMatcher.hasEpisodeNumber(episode) && !EpisodeMatcher.hasEpisodeNumber(label)
                    && !EpisodeMatcher.hasAirDate(episode) && !EpisodeMatcher.hasAirDate(label)
                    && !EpisodeMatcher.hasPart(episode) && !EpisodeMatcher.hasPart(label)) return true;
        }
        return candidate.find(episode, true) != null;
    }
}
