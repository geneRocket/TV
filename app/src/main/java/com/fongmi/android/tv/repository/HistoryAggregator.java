package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.TitleNormalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Groups recent items by the same normalized title used for lookup and deletion. */
final class HistoryAggregator {
    private final Function<String, String> translate;

    HistoryAggregator(Function<String, String> translate) {
        this.translate = translate;
    }

    List<History> aggregateByName(List<History> items) {
        // HistoryCache.mergeRows sorts newest first. Duration only matters for progress and deletion.
        Set<String> seen = new HashSet<>();
        List<History> visible = new ArrayList<>();
        for (History item : items) {
            if (item == null) continue;
            String name = normalizedName(item.getVodName());
            if (TextValues.isEmpty(name) || seen.add(name)) visible.add(item);
        }
        return visible;
    }

    String normalizedName(String name) {
        return TitleNormalizer.normalizeHistoryKey(name, translate::apply);
    }
}
