package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Flag;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** One recovery chain. The page is already ranked, but playback may start anywhere in it. */
public final class VodLineRecovery {
    private final Set<String> tried = new HashSet<>();

    public void reset() {
        tried.clear();
    }

    public Flag next(List<Flag> ranked, Flag current, String episode, Predicate<Flag> cooling) {
        if (current == null) return null;
        tried.add(current.getFlag());
        boolean single = current.getEpisodes().size() == 1;
        Flag fallback = null;
        for (Flag line : ranked) {
            if (line == null || line.isActivated() || tried.contains(line.getFlag())) continue;
            if (!VodSourceMatcher.canResume(line, episode, single)) continue;
            if (!cooling.test(line)) return reserve(line);
            if (fallback == null) fallback = line;
        }
        return fallback == null ? null : reserve(fallback);
    }

    private Flag reserve(Flag line) {
        tried.add(line.getFlag());
        return line;
    }
}
