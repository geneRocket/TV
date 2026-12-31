package com.fongmi.android.tv.utils;

import android.text.TextUtils;

import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.function.Supplier;

public final class SearchSorter {

    private static final java.util.regex.Pattern RELEASE_YEAR = java.util.regex.Pattern.compile(
            "((?:19|20)\\d{2})(?:年|[-/.](?:0?[1-9]|1[0-2])[-/.](?:0?[1-9]|[12]\\d|3[01]))?");

    public static String releaseYear(String value) {
        if (value == null) return "";
        Matcher matcher = RELEASE_YEAR.matcher(java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC).trim());
        return matcher.matches() ? matcher.group(1) : "";
    }

    private SearchSorter() {
    }

    public static List<Vod> merge(List<Vod> current, List<Vod> incoming, String keyword) {
        List<Vod> result = new ArrayList<>();
        Set<String> loaded = new HashSet<>();
        String normalizedKeyword = Util.normalize(keyword);
        if (current != null) {
            for (Vod item : current) {
                String key = key(item);
                if (key.isEmpty() || !loaded.add(key)) continue;
                prepareNormalized(item, normalizedKeyword);
                result.add(item);
            }
        }
        if (incoming != null) {
            for (Vod item : incoming) {
                String key = key(item);
                if (key.isEmpty() || !loaded.add(key)) continue;
                prepareNormalized(item, normalizedKeyword);
                result.add(item);
            }
        }
        result.sort(comparator(keyword, ""));
        return result;
    }

    public static void sort(List<Vod> items, String keyword) {
        if (items == null || items.size() < 2) return;
        String normalizedKeyword = Util.normalize(keyword);
        for (Vod item : items) prepareNormalized(item, normalizedKeyword);
        items.sort(comparator(keyword, ""));
    }

    public static Comparator<Vod> comparator(String keyword, String actor) {
        String targetActor = Objects.toString(actor, "");
        String[] targetActors = splitActors(targetActor);
        Map<Vod, Integer> actorRanks = new IdentityHashMap<>();
        Map<String, Long> healthRanks = new HashMap<>();
        SourceHealthRegistry health = SourceHealthRegistry.get();
        return (left, right) -> comparePrepared(left, right,
                actorRanks.computeIfAbsent(left, item -> actorRank(item, targetActor, targetActors)),
                actorRanks.computeIfAbsent(right, item -> actorRank(item, targetActor, targetActors)),
                healthRanks.computeIfAbsent(left.getSiteKey(), health::playbackRank),
                healthRanks.computeIfAbsent(right.getSiteKey(), health::playbackRank));
    }

    public static int compare(Vod left, Vod right, String keyword, String actor) {
        String targetActor = Objects.toString(actor, "");
        String[] targetActors = splitActors(targetActor);
        SourceHealthRegistry health = SourceHealthRegistry.get();
        return comparePrepared(left, right, actorRank(left, targetActor, targetActors), actorRank(right, targetActor, targetActors),
                health.playbackRank(left.getSiteKey()), health.playbackRank(right.getSiteKey()));
    }

    /**
     * Strict matching used by automatic source switching. Metadata suffixes are ignored, but
     * semantic additions and sequel numbers are retained to avoid switching to another title.
     */
    public static boolean matchesTitle(String source, String target) {
        String normalizedSource = normalizeTitle(source);
        String normalizedTarget = normalizeTitle(target);
        return !normalizedSource.isEmpty() && normalizedSource.equals(normalizedTarget);
    }

    /** Keep the actual search query unchanged. Add separate year metadata only for matching. */
    public static String matchTitle(String title, String year) {
        if (title == null || title.trim().isEmpty() || year == null) return title;
        String normalized = releaseYear(year);
        if (normalized.isEmpty()) return title;
        String name = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC);
        if (TitleNormalizer.searchBracketedYear().matcher(TitleNormalizer.searchQuality().matcher(name).replaceFirst("")).find()) return title;
        return title + " (" + normalized + ")";
    }

    public static boolean matchesDetailFallback(String title, String candidate, String year) {
        if (!matchesTitle(title, candidate)) return false;
        String expectedTitle = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKC);
        String candidateTitle = java.text.Normalizer.normalize(candidate, java.text.Normalizer.Form.NFKC);
        Matcher expected = TitleNormalizer.searchBracketedYear().matcher(TitleNormalizer.searchQuality().matcher(expectedTitle).replaceFirst(""));
        if (!expected.find()) return true;
        Matcher embedded = TitleNormalizer.searchBracketedYear().matcher(TitleNormalizer.searchQuality().matcher(candidateTitle).replaceFirst(""));
        if (embedded.find() && !expected.group(1).equals(embedded.group(1))) return false;
        String actual = releaseYear(year);
        return actual.isEmpty() || expected.group(1).equals(actual);
    }

    /** Automatic replacement requires the same title; manual suggestions retain fuzzy ranking. */
    public static boolean isSourceCandidate(Vod item, String keyword, boolean automatic, double minimumScore) {
        if (item == null) return false;
        prepare(item, keyword);
        return automatic ? matchesDetailFallback(keyword, item.getVodName(), item.getVodYear()) : item.getScore() >= minimumScore;
    }

    /** Polls the existing candidate pool for an automatic handoff, not a manual click. */
    public static Vod pollMatchingSource(Supplier<Vod> poll, String title) {
        Vod item;
        while ((item = poll.get()) != null) {
            // The pool may have come from a manual search, or the setting may have changed.
            if (item.getSite() != null && (!item.getSite().isChangeable() || !item.getSite().isSearchable())) continue;
            if (matchesDetailFallback(title, item.getVodName(), item.getVodYear())) return item;
        }
        return null;
    }

    private static final java.util.regex.Pattern SEASON_SUFFIX = java.util.regex.Pattern.compile(
            "(?:第\\s*[0-9零〇一二兩两三四五六七八九十百千]+\\s*季|(?<![a-z0-9])s(?:eason)?\\s*\\d{1,3})$");

    public static String normalizeTitle(String value) {
        if (value == null) return "";
        String normalized = TitleNormalizer.normalizeSearchTitle(java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC), null);
        Matcher suffix = SEASON_SUFFIX.matcher(normalized);
        if (!suffix.find()) return normalized;
        Integer season = EpisodeMatcher.seasonNumber(suffix.group());
        return season == null ? normalized : normalized.substring(0, suffix.start()).trim() + " s" + season;
    }

    public static String detailFallbackKeyword(String title) {
        return TitleNormalizer.stripSearchMetadata(title);
    }

    private static int comparePrepared(Vod left, Vod right, int leftActorRank, int rightActorRank,
                                       long leftHealthRank, long rightHealthRank) {
        int result = Double.compare(right.getScore(), left.getScore());
        if (result != 0) return result;
        result = Integer.compare(leftActorRank, rightActorRank);
        if (result != 0) return result;
        result = Long.compare(leftHealthRank, rightHealthRank);
        if (result != 0) return result;
        result = Long.compare(left.getInsertTimestamp(), right.getInsertTimestamp());
        if (result != 0) return result;
        return key(left).compareToIgnoreCase(key(right));
    }

    public static String key(Vod item) {
        if (item == null) return "";
        return key(item.getSiteKey(), item.getVodId(), item.getVodName());
    }

    public static String key(String site, String id, String name) {
        String normalizedSite = site == null ? "" : site.trim();
        String normalizedId = id == null ? "" : id.trim();
        if (normalizedSite.isEmpty()) return "";
        String normalizedName = Util.normalize(name);
        if (normalizedId.isEmpty() && normalizedName.isEmpty()) return "";
        return normalizedSite + "@" + (normalizedId.isEmpty() ? normalizedName : normalizedId);
    }

    public static void prepare(Vod item, String keyword) {
        prepareNormalized(item, Util.normalize(keyword));
    }

    private static void prepareNormalized(Vod item, String normalizedKeyword) {
        if (item == null) return;
        String name = Util.normalize(item.getVodName());
        item.setScore(Util.similarity(name, normalizedKeyword));
        if (item.getInsertTimestamp() == 0) item.setInsertTimestamp(System.currentTimeMillis());
    }

    private static int actorRank(Vod item, String targetActor, String[] targetActors) {
        String source = item == null ? "" : item.getVodActor();
        if (targetActors.length == 0 || TextUtils.isEmpty(source)) return 2;
        String[] sourceActors = splitActors(source);
        if (Util.similarity(source, targetActor) >= 0.8) return 0;
        return hasActorOverlap(sourceActors, targetActors) ? 1 : 3;
    }

    private static boolean hasActorOverlap(String[] sourceActors, String[] targetActors) {
        for (String sourceActor : sourceActors) {
            if (sourceActor.isEmpty()) continue;
            for (String targetActor : targetActors) {
                if (targetActor.isEmpty()) continue;
                if (sourceActor.equals(targetActor)) return true;
            }
        }
        return false;
    }

    private static String[] splitActors(String text) {
        String value = Objects.toString(text, "").trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() ? new String[0] : value.split("[\\s,，、/／;；|｜]+");
    }
}
