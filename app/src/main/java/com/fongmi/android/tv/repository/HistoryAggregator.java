package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.TitleNormalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Groups recent items by the same normalized title used for lookup and deletion. */
final class HistoryAggregator {
    private final Function<String, String> translate;

    HistoryAggregator(Function<String, String> translate) {
        this.translate = translate;
    }

    List<History> aggregateByName(List<History> items) {
        // HistoryCache.mergeRows sorts newest first. Keep the newest playback route even when its artwork fails.
        Map<String, Integer> seen = new HashMap<>();
        List<History> visible = new ArrayList<>();
        for (History item : items) {
            if (item == null) continue;
            String name = normalizedName(item.getVodName());
            Integer index = TextValues.isEmpty(name) ? null : seen.putIfAbsent(name, visible.size());
            if (index == null) {
                visible.add(item);
                continue;
            }
            History latest = visible.get(index);
            if (TextValues.isEmpty(item.getVodPic()) || !HistoryMergePolicy.sameWork(latest, item)) continue;
            RecentHistory recent;
            if (latest instanceof RecentHistory) {
                recent = (RecentHistory) latest;
            } else {
                recent = new RecentHistory(latest);
                visible.set(index, recent);
            }
            recent.addPoster(item);
        }
        return visible;
    }

    String normalizedName(String name) {
        return TitleNormalizer.normalizeHistoryKey(name, translate::apply);
    }
}
