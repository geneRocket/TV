package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.utils.EpisodeMatcher;

/** Progress and version rules shared by cache reads, episode selection and database writes. */
final class HistoryMergePolicy {
    private static final long CLOCK_SKEW_MS = 10 * 60_000L;

    private HistoryMergePolicy() {}

    // A stamp from the future means the clock was wrong when it was written (common on
    // TV boxes). Honoring it would silently drop every later save of that title.
    static boolean supersedes(History held, History incoming) {
        return held.getCreateTime() > incoming.getCreateTime()
                && held.getCreateTime() <= System.currentTimeMillis() + CLOCK_SKEW_MS;
    }

    static boolean isNewerOrBetterSameVersion(History item, History old) {
        if (item == null) return false;
        if (old == null) return true;
        if (item.getCreateTime() != old.getCreateTime()) return item.getCreateTime() > old.getCreateTime();
        // A duration-only snapshot must not win over a playable resume point.
        if ((item.getPosition() > 0) != (old.getPosition() > 0)) return item.getPosition() > 0;
        return old.getDuration() <= 0 && item.getDuration() > 0;
    }

    /** Same-titled works with clearly different lengths, such as remakes, are kept apart. */
    static boolean sameWork(History a, History b) {
        if (a.getDuration() <= 0 || b.getDuration() <= 0) return true;
        long threshold = Math.min(Math.min(a.getDuration(), b.getDuration()) / 10, 10 * 60 * 1000);
        return Math.abs(a.getDuration() - b.getDuration()) <= threshold;
    }

    static void checkParam(History subject, History item) {
        if (subject.getOpening() == 0) subject.setOpening(item.getOpening());
        if (subject.getEnding() == 0) subject.setEnding(item.getEnding());
        if (subject.getSpeed() == 1) subject.setSpeed(item.getSpeed());
    }

    static boolean sameEpisode(History a, History b) {
        String left = a.getVodRemarks().trim();
        String right = b.getVodRemarks().trim();
        if (!left.isEmpty() || !right.isEmpty()) return EpisodeMatcher.sameEpisode(left, right);
        return !a.getEpisodeUrl().isEmpty() && a.getEpisodeUrl().equals(b.getEpisodeUrl());
    }

    static void checkProgress(History subject, History item) {
        if (item == null) return;
        if (item.getCreateTime() < subject.getCreateTime()) return;
        if (item.getCreateTime() == subject.getCreateTime() && subject.getPosition() > 0 && item.getPosition() <= 0) return;
        subject.setPosition(item.getPosition());
        if (item.getDuration() > 0) subject.setDuration(item.getDuration());
        if (item.getCreateTime() > subject.getCreateTime()) subject.setCreateTime(item.getCreateTime());
    }

    static void preserveCurrentProgressIfNeeded(History subject, History current) {
        if (subject.getPosition() > 0) return;
        if (current == null || !sameEpisode(subject, current) || current.getCreateTime() != subject.getCreateTime() || current.getPosition() <= 0) return;
        subject.setPosition(current.getPosition());
        if (subject.getDuration() <= 0 && current.getDuration() > 0) subject.setDuration(current.getDuration());
    }

    /** True when the caller can delete the merged row under its existing write lock. */
    static boolean mergeInto(History subject, History item, boolean force) {
        if (!sameWork(subject, item)) return false;
        boolean sameKey = subject.getKey().equals(item.getKey());
        if (!force && sameKey) return false;
        boolean same = sameEpisode(subject, item);
        if (!same && item.getCreateTime() >= subject.getCreateTime() && !sameKey) return false;
        checkParam(subject, item);
        if (same) checkProgress(subject, item);
        return true;
    }
}
