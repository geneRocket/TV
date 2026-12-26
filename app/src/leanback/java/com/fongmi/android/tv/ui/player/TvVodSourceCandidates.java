package com.fongmi.android.tv.ui.player;

import android.text.TextUtils;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.utils.SearchSorter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TvVodSourceCandidates {

    private static final int LIMIT = 50;
    private static final int AUTO_FLUSH_THRESHOLD = 3;

    private final Map<String, Vod> candidates = new LinkedHashMap<>();
    private final Set<String> broken = new HashSet<>();
    private String keyword = "";

    public void setKeyword(String keyword) {
        String next = keyword == null ? "" : keyword;
        if (this.keyword.equals(next)) return;
        this.keyword = next;
        for (Vod item : candidates.values()) SearchSorter.prepare(item, next);
    }

    public boolean add(List<Vod> items) {
        boolean changed = false;
        for (Vod item : items) {
            String key = SearchSorter.key(item);
            if (key.isEmpty() || broken.contains(key) || candidates.containsKey(key)) continue;
            candidates.put(key, item);
            changed = true;
        }
        if (candidates.size() > LIMIT) {
            List<Vod> ranked = sortedItems();
            for (int i = LIMIT; i < ranked.size(); i++) remove(ranked.get(i));
        }
        return changed;
    }

    public boolean isBroken(String key) {
        return !TextUtils.isEmpty(key) && broken.contains(key);
    }

    public void markBroken(String key) {
        if (!TextUtils.isEmpty(key)) broken.add(key);
    }

    public Vod next(String currentBrokenKey) {
        for (Vod item : sortedItems()) {
            String key = SearchSorter.key(item);
            candidates.remove(key);
            if (!key.equals(currentBrokenKey) && !broken.contains(key)) return item;
        }
        return null;
    }

    public void remove(Vod item) {
        if (item != null) candidates.remove(SearchSorter.key(item));
    }

    public boolean hasItems() {
        return !candidates.isEmpty();
    }

    public int size() {
        return candidates.size();
    }

    public boolean shouldAutoFlush() {
        return candidates.size() >= AUTO_FLUSH_THRESHOLD;
    }

    public List<Vod> sortedItems() {
        // Health can change while requests complete. Freeze ranks only for this sort.
        List<Vod> result = new ArrayList<>(candidates.values());
        result.sort(SearchSorter.comparator(keyword, "").thenComparing(item -> SearchSorter.key(item)));
        return result;
    }

    public void clearCandidates() {
        candidates.clear();
    }

    public void clearBroken() {
        broken.clear();
    }
}
