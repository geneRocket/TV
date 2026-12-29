package com.fongmi.android.tv.player.live;

import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;

import java.util.Locale;

/** Match conservatively: local names such as 新闻 or 综合 need regional context. */
public final class LiveFallback {
    private LiveFallback() {}

    private static String normalize(String value) {
        return value.trim().toUpperCase(Locale.ROOT).replace(" ", "").replace("＋", "+")
                .replace("CCTV-", "CCTV").replace("PLUS", "+");
    }

    static boolean matches(Channel selected, String group, Channel candidate, String otherGroup) {
        String name = normalize(selected.getName());
        if (name.isEmpty() || !name.equals(normalize(candidate.getName()))) return false;
        if (selected.hasTvgId() && candidate.hasTvgId()) {
            return selected.getTvgId().equalsIgnoreCase(candidate.getTvgId());
        }
        return name.matches("CCTV[0-9]+[+]?") || name.endsWith("卫视")
                || (!group.isEmpty() && normalize(group).equals(normalize(otherGroup)));
    }

    public static Channel find(Channel selected, Live source) {
        String group = selected.getGroup() == null ? "" : selected.getGroup().getName();
        for (Group other : source.getGroups()) {
            if (other.isHidden() || other.isKeep()) continue;
            for (Channel candidate : other.getChannel()) {
                if (Thread.currentThread().isInterrupted()) return null;
                if (!candidate.getUrls().isEmpty() && matches(selected, group, candidate, other.getName())) {
                    return Channel.create(candidate).group(other);
                }
            }
        }
        return null;
    }
}
