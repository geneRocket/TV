package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.utils.TextValues;
import java.util.List;

/** Resolves saved episodes against the available lines, preferring the original line on ties. */
final class HistoryEpisodeMatcher {
    private HistoryEpisodeMatcher() {}

    static void initialize(History subject, List<Flag> flags) {
        if (flags.size() > 0 && TextValues.isEmpty(subject.getVodFlag())) {
            subject.setVodFlag(flags.get(0).getFlag());
        }
        if (flags.size() > 0 && TextValues.isEmpty(subject.getVodRemarks()) && flags.get(0).getEpisodes().size() > 0) {
            subject.setVodRemarks(flags.get(0).getEpisodes().get(0).getName());
        }
    }

    static void restore(History subject, List<Flag> flags, List<History> candidates) {
        EpisodeMatch best = null;
        for (History item : candidates) {
            if (!HistoryMergePolicy.sameWork(subject, item)) continue;
            EpisodeMatch match = findEpisode(flags, item.getVodFlag(), item.getVodRemarks());
            if (match == null) continue;
            if (isBetterMatch(best, match, item)) best = match.history(item);
        }
        if (best == null || best.history.getCreateTime() < subject.getCreateTime()) return;
        if (!HistoryMergePolicy.sameEpisode(subject, best.history)) {
            subject.setPosition(0);
            subject.setDuration(0);
        }
        subject.setVodFlag(best.flag.getFlag());
        subject.setVodRemarks(best.episode.getName());
        subject.setEpisodeUrl(best.episode.getUrl());
        HistoryMergePolicy.checkParam(subject, best.history);
        HistoryMergePolicy.checkProgress(subject, best.history);
    }

    static void applyEpisodeMark(History history, List<Flag> flags, String mark) {
        EpisodeMatch match = findEpisode(flags, history.getVodFlag(), mark);
        String name = match == null ? mark : match.episode.getName();
        String url = match == null ? "" : match.episode.getUrl();
        if (!name.equals(history.getVodRemarks()) || !url.equals(history.getEpisodeUrl())) {
            history.setPosition(0);
            history.setDuration(0);
        }
        if (match != null) history.setVodFlag(match.flag.getFlag());
        history.setVodRemarks(name);
        history.setEpisodeUrl(url);
    }

    private static boolean isBetterMatch(EpisodeMatch best, EpisodeMatch match, History item) {
        if (best == null) return true;
        if (item.getCreateTime() != best.history.getCreateTime()) return item.getCreateTime() > best.history.getCreateTime();
        if (match.sameFlag != best.sameFlag) return match.sameFlag;
        return HistoryMergePolicy.isNewerOrBetterSameVersion(item, best.history);
    }

    private static EpisodeMatch findEpisode(List<Flag> flags, String targetFlag, String remarks) {
        if (TextValues.isEmpty(remarks)) return null;
        for (Flag flag : flags) {
            if (!flag.getFlag().equals(targetFlag)) continue;
            Episode episode = flag.find(remarks, true);
            if (episode != null) return new EpisodeMatch(flag, episode, true);
        }
        for (Flag flag : flags) {
            Episode episode = flag.find(remarks, true);
            if (episode != null) return new EpisodeMatch(flag, episode, false);
        }
        return null;
    }

    private static class EpisodeMatch {

        private final Flag flag;
        private final Episode episode;
        private final boolean sameFlag;
        private History history;

        private EpisodeMatch(Flag flag, Episode episode, boolean sameFlag) {
            this.flag = flag;
            this.episode = episode;
            this.sameFlag = sameFlag;
        }

        private EpisodeMatch history(History history) {
            this.history = history;
            return this;
        }
    }
}
