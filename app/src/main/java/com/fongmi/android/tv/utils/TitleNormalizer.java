package com.fongmi.android.tv.utils;

import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** Shared title normalization and metadata-suffix stripping for history aggregation and source matching. */
public final class TitleNormalizer {

    private static final String VERSION_SUFFIX =
            "(?:4k|8k|2160p|1080p|720p|uhd|hdr10\\+?|hdr|bluray|blu-ray|web-dl|webrip|remux|hevc|60fps|120fps|60帧|高码率"
                    + "|dolby|杜比全景声|杜比视界|杜比|蓝光原盘|蓝光|超清|高清版|高清|原盘|完整版|未删减版|导演剪辑版|加长版|修复版|正片|全集"
                    + "|粤语版|国语版|普通话版|粤语中字|国语中字|国粤双语|双语版|中英双字|中文字幕|中字"
                    + "|粤语|国语|普通话|hd中字|hd|bd|x264|x265|h264|h265|mp4|mkv|m3u8|mp3|avi|flv|wmv|ts|mov)";

    private static final Pattern SEARCH_SEPARATORS = Pattern.compile("[\\p{P}\\p{Z}\\s]+");
    private static final Pattern SEARCH_QUALITY = Pattern.compile(
            "(?i)(?:[\\p{P}\\p{Z}\\s&&[^\\p{Pe}\\p{Pf}]]+|(?<=[\\p{Pe}\\p{Pf}]))" + VERSION_SUFFIX
                    + "(?:[\\p{P}\\p{Z}\\s]+" + VERSION_SUFFIX + ")*[\\p{P}\\p{Z}\\s]*$");
    private static final Pattern SEARCH_BRACKETED_YEAR = Pattern.compile(
            "[\\p{Z}\\s]*[（(\\[【{][\\p{Z}\\s]*((?:19|20)\\d{2})[\\p{Z}\\s]*[）)\\]】}][\\p{Z}\\s]*$");

    private static final Pattern HISTORY_END = Pattern.compile("(?i)[\\s\\p{P}\\p{S}]+$");
    private static final Pattern HISTORY_VERSION = Pattern.compile("(?i)(?<![a-z])" + VERSION_SUFFIX + "$");
    private static final Pattern HISTORY_ALL = Pattern.compile("[\\s\\p{P}\\p{S}]+");

    private TitleNormalizer() {}

    public static Pattern searchSeparators() {
        return SEARCH_SEPARATORS;
    }

    public static Pattern searchQuality() {
        return SEARCH_QUALITY;
    }

    public static Pattern searchBracketedYear() {
        return SEARCH_BRACKETED_YEAR;
    }

    public static String stripSearchMetadata(String title) {
        if (title == null) return "";
        String normalized = title.trim();
        String previous;
        do {
            previous = normalized;
            normalized = SEARCH_BRACKETED_YEAR.matcher(normalized).replaceFirst("").trim();
            normalized = SEARCH_QUALITY.matcher(normalized).replaceFirst("").trim();
        } while (!normalized.equals(previous));
        return normalized;
    }

    public static String normalizeSearchTitle(String value, UnaryOperator<String> translate) {
        if (value == null) return "";
        String stripped = stripSearchMetadata(value);
        if (translate != null) stripped = translate.apply(stripped);
        return SEARCH_SEPARATORS.matcher(stripped.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    public static String normalizeHistoryKey(String name, UnaryOperator<String> translate) {
        if (TextValues.isEmpty(name)) return "";
        String translated = translate == null ? name : translate.apply(name);
        String value = java.text.Normalizer.normalize(translated, java.text.Normalizer.Form.NFKC).trim().toLowerCase(Locale.US);
        String old;
        do {
            old = value;
            value = HISTORY_END.matcher(value).replaceAll("");
            value = HISTORY_VERSION.matcher(value).replaceAll("");
        } while (!old.equals(value));
        return HISTORY_ALL.matcher(value).replaceAll("");
    }
}
