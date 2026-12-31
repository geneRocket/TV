package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.utils.SearchSorter;
import com.fongmi.android.tv.utils.TitleNormalizer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;

/** Handoff from the combined search tab to playback. Per-site tabs keep every original item. */
public final class VodAggregationService {
    private static final Map<String, List<Vod>> groups = new LinkedHashMap<>();
    private static final int LIMIT = 256;
    private static final int MAX_SOURCES = 32;

    private VodAggregationService() {}

    private static String key(String site, String id) {
        return site + '\u001f' + id;
    }

    private static String kind(String type) {
        if (type.contains("综艺")) return "综艺";
        if (type.contains("动漫") || type.contains("动画")) return "动漫";
        if (type.contains("电影") || type.endsWith("片")) return "电影";
        if (type.endsWith("剧") || type.contains("连续剧")) return "剧";
        return type;
    }

    static String identity(Vod item) {
        if (item.isFolder() || item.isManga() || item.isAction() || item.getSiteKey().isEmpty() || item.getVodId().isEmpty()) return "";
        String title = SearchSorter.normalizeTitle(item.getVodName());
        String year = SearchSorter.releaseYear(item.getVodYear());
        Matcher embedded = TitleNormalizer.searchBracketedYear().matcher(TitleNormalizer.searchQuality().matcher(item.getVodName()).replaceFirst(""));
        if (embedded.find()) {
            if (!year.isEmpty() && !year.equals(embedded.group(1))) return "";
            year = embedded.group(1);
        }
        // No release date and no corroborating metadata is too little to collapse remakes.
        if (title.isEmpty() || year.isEmpty() && item.getVodDirector().isEmpty()) return "";
        return title + '\u001f' + (year.isEmpty() ? item.getVodDirector() : year) + '\u001f' + kind(item.getTypeName());
    }

    private static boolean containsRoute(List<Vod> group, Vod candidate) {
        for (Vod item : group) {
            if (candidate.getSiteKey().equals(item.getSiteKey()) && candidate.getVodId().equals(item.getVodId())) return true;
        }
        return false;
    }

    public static synchronized List<Vod> collapse(List<Vod> ranked) {
        List<Vod> visible = new ArrayList<>();
        Map<String, List<Vod>> batch = new LinkedHashMap<>();
        Map<String, Integer> positions = new LinkedHashMap<>();
        Map<String, Long> ranks = new LinkedHashMap<>();
        SourceHealthRegistry health = SourceHealthRegistry.get();
        for (Vod item : ranked) {
            String id = identity(item);
            if (id.isEmpty()) {
                visible.add(item);
                continue;
            }
            List<Vod> group = batch.computeIfAbsent(id, ignored -> new ArrayList<>());
            // Overlapping pages must not spend the bounded handoff slots on duplicate routes.
            if (containsRoute(group, item)) continue;
            if (group.isEmpty()) {
                positions.put(id, visible.size());
                visible.add(item);
            }
            int position = positions.get(id);
            Vod representative = visible.get(position);
            if (ranks.computeIfAbsent(item.getSiteKey(), health::playbackRank)
                    < ranks.computeIfAbsent(representative.getSiteKey(), health::playbackRank)) {
                visible.set(position, item);
                if (group.size() == MAX_SOURCES) group.remove(MAX_SOURCES - 1);
            }
            if (group.size() < MAX_SOURCES) group.add(item);
        }
        for (List<Vod> group : batch.values()) {
            Set<String> seen = new HashSet<>();
            for (Vod item : group) seen.add(key(item.getSiteKey(), item.getVodId()));
            // The previous batch may already have been collapsed to one representative.
            for (int i = 0, size = group.size(); i < size && group.size() < MAX_SOURCES; i++) {
                Vod item = group.get(i);
                List<Vod> previous = groups.get(key(item.getSiteKey(), item.getVodId()));
                if (previous == null || previous.stream().noneMatch(old -> old == item)) continue;
                for (Vod other : previous) {
                    if (group.size() >= MAX_SOURCES) break;
                    if (seen.add(key(other.getSiteKey(), other.getVodId()))) group.add(other);
                }
            }
            if (group.size() < 2) continue;
            for (Vod item : group) groups.put(key(item.getSiteKey(), item.getVodId()), group);
            while (groups.size() > LIMIT) groups.remove(groups.keySet().iterator().next());
        }
        return visible;
    }

    public static List<Vod> alternatives(String site, String id, Vod detail) {
        return alternatives(site, id, detail, VodConfig.get()::getSite);
    }

    static synchronized List<Vod> alternatives(String site, String id, Vod detail, Function<String, Site> lookup) {
        List<Vod> result = new ArrayList<>();
        List<Vod> group = groups.get(key(site, id));
        if (group == null || group.stream().noneMatch(item -> site.equals(item.getSiteKey())
                && id.equals(item.getVodId()) && item.getSite() == lookup.apply(site))) return result;
        String title = SearchSorter.matchTitle(detail.getVodName(), detail.getVodYear());
        for (Vod item : group) {
            if (site.equals(item.getSiteKey()) && id.equals(item.getVodId())) continue;
            if (item.getSite() == null || lookup.apply(item.getSiteKey()) != item.getSite()
                    || !item.getSite().isChangeable() || !item.getSite().isSearchable()) continue;
            if (SearchSorter.isSourceCandidate(item, title, true, 0)) result.add(item);
        }
        result.sort(SearchSorter.comparator(title, ""));
        return result;
    }
}
