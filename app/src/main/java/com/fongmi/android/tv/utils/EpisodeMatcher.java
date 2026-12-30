package com.fongmi.android.tv.utils;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class EpisodeMatcher {

    private static final int AMBIGUOUS = -2;

    private static final Pattern AIR_DATE = Pattern.compile(
            "(?<![0-9])((?:19|20)[0-9]{2})(?:([0-9]{2})([0-9]{2})|([./-])([0-9]{1,2})\\4([0-9]{1,2})|年([0-9]{1,2})月([0-9]{1,2})日?)(?![0-9])");
    private static final Pattern NUMBERED_PART = Pattern.compile("(?:[集話话期日]|[0-9])([上中下](?:集|部|篇)?|前篇|后篇|後篇)"
            + "(?:" + TitleNormalizer.VERSION_SUFFIX + "|webdl)*+$");
    private static final Pattern PREVIEW = Pattern.compile("预告|預告|先导片|先導片|(?i)(?<![a-z])(?:trailer|teaser|preview)(?![a-z])");
    private static final Pattern SEASON_EPISODE = Pattern.compile("(?i)(?<![a-z0-9])S(?:EASON)?\\s*0*(\\d{1,3})\\s*[-._ ]*E(?:P(?:ISODE)?)?\\s*0*(\\d{1,4})(?![a-z0-9])");
    private static final Pattern CHINESE_EPISODE = Pattern.compile("第?\\s*0*(\\d{1,4})\\s*[集話话期]");
    private static final Pattern CHINESE_NUMBER_EPISODE = Pattern.compile("第?\\s*([零〇一二兩两三四五六七八九十百千]+)\\s*[集話话期]");
    private static final Pattern ENGLISH_EPISODE = Pattern.compile("(?i)(?<![a-z0-9])E(?:P(?:ISODE)?)?\\s*0*(\\d{1,4})(?![a-z0-9])");
    private static final Pattern LABELED_NUMBER = Pattern.compile("^0*(\\d{1,4})\\s*[（(【\\[]");
    private static final Pattern PLAIN_NUMBER = Pattern.compile("^0*(\\d{1,4})$");
    private static final Pattern PLAIN_CHINESE_NUMBER = Pattern.compile("^([零〇一二兩两三四五六七八九十百千]+)$");
    private static final Pattern CHINESE_SEASON = Pattern.compile("第\\s*0*(\\d{1,3})\\s*季");
    private static final Pattern CHINESE_NUMBER_SEASON = Pattern.compile("第\\s*([零〇一二兩两三四五六七八九十百千]+)\\s*季");
    private static final Pattern SEASON = Pattern.compile("(?i)(?<![a-z0-9])S(?:EASON)?\\s*0*(\\d{1,3})(?![a-z0-9])");

    private EpisodeMatcher() {
    }

    /** History has no preferred lookup direction. A one-way fallback is not enough to merge progress. */
    public static boolean sameEpisode(String left, String right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) return false;
        if (left.equals(right)) return true;
        return find(Collections.singletonList(left), right, true, -1) == 0
                && find(Collections.singletonList(right), left, true, -1) == 0;
    }

    public static int find(List<String> names, String target, boolean strict, int position) {
        if (names == null || names.isEmpty()) return -1;
        String normalizedTarget = normalize(target);
        if (!normalizedTarget.isEmpty()) {
            for (int i = 0; i < names.size(); i++) if (normalize(names.get(i)).equals(normalizedTarget)) return i;
            LocalDate date = airDate(target);
            EpisodeNumber targetNumber = numberOf(target);
            boolean preview = isPreview(target);
            int part = segmentOf(normalizedTarget);
            int numberMatch = targetNumber == null && date == null ? -1 : uniqueNumber(names, targetNumber, date, preview, part);
            if (numberMatch >= 0) return numberMatch;
            int partMatch = uniquePart(names, partOf(normalizedTarget));
            if (partMatch != -1) return partMatch;
            int fuzzy = date != null || numberMatch == AMBIGUOUS ? -1 : uniqueContains(names, normalizedTarget, targetNumber, preview, part);
            if (fuzzy != -1) return fuzzy;
        }
        if (strict) return -1;
        return position >= 0 && position < names.size() ? position : 0;
    }

    /** Remote digits name an episode. Use list position only for unnumbered catalogs. */
    public static int findByRemoteNumber(List<String> names, String digits) {
        List<Integer> matches = remoteCandidates(names, digits);
        return matches.size() == 1 ? matches.get(0) : -1;
    }

    /** Keep original adapter positions so the viewer can choose a season or segment. */
    public static List<Integer> remoteCandidates(List<String> names, String digits) {
        if (names == null || names.isEmpty() || digits == null || !PLAIN_NUMBER.matcher(digits).matches()) return Collections.emptyList();
        Integer target = parse(digits);
        if (target == null) return Collections.emptyList();
        List<Integer> matches = new ArrayList<>();
        boolean allowPosition = true;
        for (int i = 0; i < names.size(); i++) {
            String label = names.get(i);
            if (label == null) continue;
            String normalized = Normalizer.normalize(label, Normalizer.Form.NFKC).trim();
            LocalDate date = normalizedDate(normalized);
            // A date ending in 期 is not an episode number. Keep independent 第N期 labels.
            String title = date == null ? normalized : AIR_DATE.matcher(normalized).replaceFirst(" ").trim();
            EpisodeNumber parsed = normalizedNumber(title);
            Integer number = parsed == null ? null : parsed.episode;
            if (number == null && date == null) number = find(LABELED_NUMBER, title);
            if (number != null) allowPosition = false;
            if (target.equals(number) && !isPreview(normalized)) matches.add(i);
        }
        if (allowPosition && target > 0 && target <= names.size()) {
            String row = names.get(target - 1);
            String label = row == null ? "" : Normalizer.normalize(row, Normalizer.Form.NFKC).trim();
            if (!label.isEmpty() && !isPreview(label)) matches.add(target - 1);
        }
        return matches;
    }

    public static boolean hasAirDate(String label) {
        return airDate(label) != null;
    }

    private static LocalDate airDate(String value) {
        return value == null ? null : normalizedDate(Normalizer.normalize(value, Normalizer.Form.NFKC));
    }

    private static LocalDate normalizedDate(String normalized) {
        if (normalized.length() < 8) return null;
        Matcher match = AIR_DATE.matcher(normalized);
        while (match.find()) {
            int monthGroup = match.group(2) != null ? 2 : match.group(4) != null ? 5 : 7;
            try {
                return LocalDate.of(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(monthGroup)),
                        Integer.parseInt(match.group(monthGroup + 1)));
            } catch (DateTimeException ignored) {
            }
        }
        return null;
    }

    private static int uniqueNumber(List<String> names, EpisodeNumber target, LocalDate date, boolean preview, int part) {
        int match = -1;
        int bestScore = -1;
        for (int i = 0; i < names.size(); i++) {
            String label = names.get(i);
            if (date != null && !date.equals(airDate(label))) continue;
            EpisodeNumber candidate = numberOf(label);
            if (date == null && candidate == null) continue;
            if (target != null && candidate != null && !target.matches(candidate)) continue;
            if (isPreview(label) != preview) continue;
            if (segmentOf(normalize(names.get(i))) != part) continue;
            // Prefer an explicit season and episode, then an episode, then just the date.
            int score = target == null || candidate == null ? 0
                    : target.season != null && candidate.season != null ? 2 : 1;
            if (score > bestScore) {
                bestScore = score;
                match = i;
            } else if (score == bestScore) {
                match = AMBIGUOUS;
            }
        }
        return match;
    }

    private static int uniquePart(List<String> names, int target) {
        if (target == 0) return -1;
        int match = -1;
        for (int i = 0; i < names.size(); i++) {
            if (partOf(normalize(names.get(i))) != target) continue;
            if (match != -1) return -1;
            match = i;
        }
        return match;
    }

    private static int uniqueContains(List<String> names, String target, EpisodeNumber targetNumber, boolean preview, int part) {
        if (target.codePointCount(0, target.length()) < 2) return -1;
        int match = -1;
        for (int i = 0; i < names.size(); i++) {
            String name = normalize(names.get(i));
            if (name.isEmpty() || !containsAtNumberBoundary(name, target) && !containsAtNumberBoundary(target, name)) continue;
            if (isPreview(names.get(i)) != preview || segmentOf(name) != part) continue;
            // A bare part label cannot identify which numbered episode to resume.
            if (part != 0 && partOf(name) != partOf(target)) continue;
            if (targetNumber != null && numberOf(names.get(i)) != null) continue;
            if (match != -1) return -1;
            match = i;
        }
        return match;
    }

    private static boolean containsAtNumberBoundary(String value, String part) {
        for (int from = 0; from <= value.length() - part.length();) {
            int start = value.indexOf(part, from);
            if (start < 0) return false;
            int end = start + part.length();
            boolean joinsBefore = start > 0 && Character.isDigit(part.charAt(0)) && Character.isDigit(value.charAt(start - 1));
            boolean joinsAfter = end < value.length() && Character.isDigit(part.charAt(part.length() - 1)) && Character.isDigit(value.charAt(end));
            if (!joinsBefore && !joinsAfter) return true;
            from = start + 1;
        }
        return false;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        String lower = normalized.trim().toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char current = lower.charAt(i);
            if (Character.isWhitespace(current)) continue;
            if (isPunctuation(current)) {
                boolean betweenDigits = hasDigitBefore(lower, i) && hasDigitAfter(lower, i);
                if (betweenDigits) result.append('-');
                continue;
            }
            result.append(current);
        }
        return result.toString();
    }

    private static boolean hasDigitBefore(String value, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (Character.isWhitespace(value.charAt(i))) continue;
            return Character.isDigit(value.charAt(i));
        }
        return false;
    }

    private static boolean hasDigitAfter(String value, int index) {
        for (int i = index + 1; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) continue;
            return Character.isDigit(value.charAt(i));
        }
        return false;
    }

    private static boolean isPunctuation(char value) {
        int type = Character.getType(value);
        return type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION
                || value == '·' || value == '•';
    }

    public static boolean isPreview(String label) {
        return label != null && PREVIEW.matcher(Normalizer.normalize(label, Normalizer.Form.NFKC)).find();
    }

    public static boolean hasEpisodeNumber(String label) {
        return numberOf(label) != null;
    }

    private static EpisodeNumber numberOf(String value) {
        if (value == null) return null;
        value = Normalizer.normalize(value, Normalizer.Form.NFKC);
        if (normalizedDate(value) != null) value = AIR_DATE.matcher(value).replaceFirst(" ").trim();
        return normalizedNumber(value);
    }

    private static EpisodeNumber normalizedNumber(String value) {
        Matcher combined = SEASON_EPISODE.matcher(value);
        if (combined.find()) return new EpisodeNumber(parse(combined.group(1)), parse(combined.group(2)));
        Integer episode = find(CHINESE_EPISODE, value);
        if (episode == null) episode = findChinese(CHINESE_NUMBER_EPISODE, value);
        if (episode == null) episode = find(ENGLISH_EPISODE, value);
        if (episode == null) {
            episode = find(PLAIN_NUMBER, value.trim());
            if (episode != null && episode >= 1900 && episode <= 2199) episode = null;
        }
        if (episode == null) episode = findChinese(PLAIN_CHINESE_NUMBER, value.trim());
        if (episode == null) return null;
        return new EpisodeNumber(standaloneSeason(value), episode);
    }

    public static Integer episodeNumber(String label) {
        EpisodeNumber number = numberOf(label);
        return number == null ? null : number.episode;
    }

    public static Integer seasonNumber(String value) {
        if (value == null) return null;
        Matcher combined = SEASON_EPISODE.matcher(value);
        if (combined.find()) return parse(combined.group(1));
        return standaloneSeason(value);
    }

    private static Integer standaloneSeason(String value) {
        Integer season = find(SEASON, value);
        if (season == null) season = find(CHINESE_SEASON, value);
        if (season == null) season = findChinese(CHINESE_NUMBER_SEASON, value);
        return season;
    }

    private static Integer find(Pattern pattern, String value) {
        Matcher matcher = pattern.matcher(value);
        return matcher.find() ? parse(matcher.group(1)) : null;
    }

    private static Integer findChinese(Pattern pattern, String value) {
        Matcher matcher = pattern.matcher(value);
        return matcher.find() ? parseChinese(matcher.group(1)) : null;
    }

    private static Integer parseChinese(String value) {
        if (value == null || value.isEmpty()) return null;
        boolean hasUnit = value.indexOf('十') >= 0 || value.indexOf('百') >= 0 || value.indexOf('千') >= 0;
        int result = 0;
        int digit = 0;
        for (int i = 0; i < value.length(); i++) {
            int number = chineseDigit(value.charAt(i));
            if (number >= 0) {
                if (hasUnit) digit = number;
                else result = result * 10 + number;
                continue;
            }
            int unit = chineseUnit(value.charAt(i));
            if (unit == 0) return null;
            result += (digit == 0 ? 1 : digit) * unit;
            digit = 0;
        }
        return hasUnit ? result + digit : result;
    }

    private static int chineseDigit(char value) {
        switch (value) {
            case '零': case '〇': return 0;
            case '一': return 1;
            case '二': case '兩': case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    private static int chineseUnit(char value) {
        if (value == '十') return 10;
        if (value == '百') return 100;
        if (value == '千') return 1000;
        return 0;
    }

    public static boolean hasPart(String label) {
        return segmentOf(normalize(label)) != 0;
    }

    private static int segmentOf(String normalized) {
        Matcher suffix = NUMBERED_PART.matcher(normalized);
        return partOf(suffix.find() ? suffix.group(1) : normalized);
    }

    private static int partOf(String value) {
        if ("上".equals(value) || "上集".equals(value) || "上部".equals(value) || "上篇".equals(value) || "前篇".equals(value)) return 1;
        if ("中".equals(value) || "中集".equals(value) || "中部".equals(value) || "中篇".equals(value)) return 2;
        if ("下".equals(value) || "下集".equals(value) || "下部".equals(value) || "下篇".equals(value) || "后篇".equals(value) || "後篇".equals(value)) return 3;
        return 0;
    }

    private static Integer parse(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final class EpisodeNumber {

        private final Integer season;
        private final Integer episode;

        private EpisodeNumber(Integer season, Integer episode) {
            this.season = season;
            this.episode = episode;
        }

        private boolean matches(EpisodeNumber other) {
            if (other == null || episode == null || !episode.equals(other.episode)) return false;
            return season == null || other.season == null || season.equals(other.season);
        }
    }
}
