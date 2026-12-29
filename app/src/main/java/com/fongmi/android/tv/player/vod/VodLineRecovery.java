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

    /** A probe must not reserve a route. Cooling lines remain a last resort after a real error. */
    public Flag peek(List<Flag> ranked, Flag current, String episode, Predicate<Flag> cooling) {
        return choose(ranked, current, episode, cooling, false);
    }

    public Flag next(List<Flag> ranked, Flag current, String episode, Predicate<Flag> cooling) {
        if (current == null) return null;
        tried.add(current.getFlag());
        Flag selected = choose(ranked, current, episode, cooling, true);
        if (selected != null) tried.add(selected.getFlag());
        return selected;
    }

    private Flag choose(List<Flag> ranked, Flag current, String episode, Predicate<Flag> cooling, boolean allowFallback) {
        Flag fallback = null;
        for (Flag line : ranked) {
            if (line == null || tried.contains(line.getFlag()) || !VodSourceMatcher.isAlternative(line, current, episode)) continue;
            if (!cooling.test(line)) return line;
            if (allowFallback && fallback == null) fallback = line;
        }
        return fallback;
    }
}
