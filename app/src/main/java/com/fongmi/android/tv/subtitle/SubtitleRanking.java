package com.fongmi.android.tv.subtitle;

import java.util.Locale;
import java.util.regex.Pattern;
import java.util.*;
import com.fongmi.android.tv.bean.Subtitle;

/** Shared query normalization and stable provider result ranking. */
public final class SubtitleRanking {
    private SubtitleRanking() {}
    private static final Pattern SEASON_SUFFIX = Pattern.compile("第\\s*[零〇一二两兩三四五六七八九十百0-9]+\\s*季$");
    private static final Pattern REGEX_EPISODE = Pattern.compile("(?i)(?:[\\[（(]?(?:s\\d{1,2}e?\\d{0,3}|e\\d{1,3}|第\\s*\\d{1,4}\\s*[集话話季]|\\d{1,4}\\s*[集话話])[\\]）)]?|[\\s._-]+(?:1080|720|2160|4k|web[- ]?dl|webrip|bluray|remux|x26[45]|h\\.?26[45]|hevc|aac|hdr10\\+?|hdr|dv|60fps|杜比视界|杜比視界|高码率|高碼率)[\\w.-]*)$");

    public static String simplify(String keyword) {
        String result = keyword == null ? "" : keyword.trim();
        String previous;
        do {
            previous = result;
            result = REGEX_EPISODE.matcher(result).replaceFirst("").trim();
        } while (!java.util.Objects.equals(previous, result));
        return result.replaceAll("[\\s._-]+$", "").trim();
    }

    public static int score(String name, String keyword) {
        String title = normalizeForMatch(name);
        String query = normalizeForMatch(keyword);
        if (title.equals(query)) return 0;
        if (title.startsWith(query)) return 1;
        if (title.contains(query)) return 2;
        String simplified = normalizeForMatch(simplify(keyword));
        return !com.fongmi.android.tv.utils.TextValues.isEmpty(simplified) && title.contains(simplified) ? 3 : 4;
    }

    public static String normalizeForMatch(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[\\s._\\-\\[\\]（）()]+", "");
    }

    public static List<Subtitle> order(List<Subtitle> items, List<String> aliases, SubtitlePreference preference) {
        return order(items, aliases, preference, SubtitleEpisode.playback("", ""), null);
    }

    static List<Subtitle> order(List<Subtitle> items, List<String> aliases, SubtitlePreference preference,
                                SubtitleEpisode target, String archive) {
        boolean files = archive != null;
        List<String> titles = new ArrayList<>(aliases);
        if (target.season != null) {
            for (String alias : aliases) {
                String base = SEASON_SUFFIX.matcher(alias).replaceFirst("").trim();
                if (!base.isEmpty() && !base.equals(alias)) titles.add(base);
            }
        }
        List<Rank> ranks = new ArrayList<>(items.size());
        Set<Integer> seasons = new HashSet<>();
        for (Subtitle item : items) {
            SubtitleEpisode candidate = SubtitleEpisode.candidate(item, archive);
            if (candidate.season != null) seasons.add(candidate.season);
            int title = files ? 0 : Math.min(titleScore(item.getName(), titles), titleScore(item.getMovieTitle(), titles));
            int number = files && target.episode != null && candidate.episode != null ? candidate.episode : Integer.MAX_VALUE;
            ranks.add(new Rank(item, candidate, title, target.rank(candidate), number, languageScore(item, preference)));
        }
        // Keep unrelated titles below name matches even if they happen to have the same episode.
        ranks.sort(Comparator.comparingInt((Rank r) -> r.title == 4 ? 1 : 0)
                .thenComparingInt(r -> r.match)
                .thenComparingInt(r -> r.number)
                .thenComparingInt(r -> r.title)
                .thenComparingInt(r -> r.language));
        List<Subtitle> ordered = new ArrayList<>(items.size());
        for (Rank ranked : ranks) {
            Subtitle item = ranked.item;
            boolean ambiguous = seasons.size() > 1 && (target.season == null || ranked.candidate.season == null);
            if (files && !ambiguous && target.isCurrent(ranked.candidate)) {
                item = item.copy();
                item.setCurrentEpisode(true);
            }
            ordered.add(item);
        }
        return ordered;
    }

    private static final class Rank {
        final Subtitle item;
        final SubtitleEpisode candidate;
        final int title, match, number, language;

        Rank(Subtitle item, SubtitleEpisode candidate, int title, int match, int number, int language) {
            this.item = item;
            this.candidate = candidate;
            this.title = title;
            this.match = match;
            this.number = number;
            this.language = language;
        }
    }

    private static int titleScore(String name, List<String> aliases) {
        int best = 4;
        for (String alias : aliases) best = Math.min(best, score(name, alias));
        return best;
    }

    private static int languageScore(Subtitle item, SubtitlePreference preference) {
        String text = (item.getLanguage() + " " + item.getName()).toLowerCase(Locale.ROOT);
        boolean cantonese = text.matches("(?s).*(?:粤|粵|cantonese|zh[-_]hk).*"),
                traditional = text.matches("(?s).*(?:繁|traditional|cht|zh[-_](?:hant|tw)).*"),
                chinese = cantonese || traditional || text.matches("(?s).*(?:简|簡|中文|chinese|chs|zh[-_]cn).*"),
                english = text.matches("(?s).*(?:英语|英語|english|\\beng\\b).*"),
                bilingual = text.contains("双语") || text.contains("雙語") || (chinese && english);
        switch (preference) {
            case ALL: return 0;
            case CANTONESE: return cantonese ? 0 : chinese ? 1 : 2;
            case TRADITIONAL: return traditional ? 0 : chinese ? 1 : 2;
            case BILINGUAL: return bilingual ? 0 : chinese ? 1 : 2;
            default: return chinese ? 0 : 1;
        }
    }
}
