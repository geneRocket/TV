package com.fongmi.android.tv.subtitle;

import com.fongmi.android.tv.bean.Subtitle;
import com.fongmi.android.tv.utils.EpisodeMatcher;

import java.text.Normalizer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Playback coordinates are independent of the broad query sent to each provider. */
final class SubtitleEpisode {
    private static final Pattern FILE_NUMBER = Pattern.compile(
            "(?i)^(?:.*[ .\\-])?\\[?(\\d{1,3})\\]?(?:[ .-](?:chs|cht|zh|cn|eng|sc|tc|简体|繁体|双语))*(?:\\.(?:srt|ass|ssa|vtt|sub))$");
    // Remove release metadata before interpreting a dash as an episode range.
    private static final Pattern METADATA = Pattern.compile(
            "(?i)(?<![a-z0-9])(?:(?:19|20)\\d{2}[-./]\\d{1,2}[-./]\\d{1,2}"
                    + "|\\d{3,4}[x×-]\\d{3,4}|\\d{3,4}[pi](?:\\d{2,3})?|[248]k|(?:8|10|12)bit|\\d{2,3}fps)(?![a-z0-9])");
    private static final Pattern CROSS = Pattern.compile("(?i)(?<![a-z0-9])(\\d{1,2})[x×](\\d{1,3})(?![a-z0-9])");
    private static final Pattern SEASON_RANGE = Pattern.compile(
            "(?i)(?:S(?:eason)?\\s*\\d{1,3}\\s*[-~至–—+&、]\\s*(?:S(?:eason)?\\s*)?\\d{1,3}(?!\\d)"
                    + "|第?[一二三四五六七八九十0-9]+季?\\s*[-~至–—+&、]\\s*第?[一二三四五六七八九十0-9]+季)");
    private static final Pattern PACK = Pattern.compile(
            "(?i)(?:全|共)\\s*[0-9一二三四五六七八九十百]+\\s*[集话話]"
                    + "|第?[一二三四五六七八九十百]+[集话話]?\\s*[-~至–—+&、]\\s*第?[一二三四五六七八九十百]+[集话話]"
                    + "|(?:EP?|第)\\s*\\d{1,4}\\s*[集话話]?\\s*[-~至–—+&、]\\s*(?:S\\d+)?(?:EP?|第)?\\s*\\d{1,4}(?!\\d)"
                    + "|(?<![a-z0-9])\\d{1,4}\\s*[-~至–—+&、]\\s*\\d{1,4}\\s*[集话話]");
    private static final Pattern NUMBER_RANGE = Pattern.compile("\\d+\\s*[-~至–—+&、]\\s*\\d+");
    private static final Pattern ATTACHED = Pattern.compile("(?i)(?<=[一-龥])(?=[SE]\\d|EP\\d)");
    private static final Pattern NUMBER = Pattern.compile("[0-9零〇一二兩两三四五六七八九十百千]+");
    final Integer season;
    final Integer episode;

    private SubtitleEpisode(Integer season, Integer episode) {
        this.season = season;
        this.episode = episode;
    }

    private static String normalize(String value) {
        String text = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC);
        return CROSS.matcher(ATTACHED.matcher(text.replace('_', ' ')).replaceAll(" ")).replaceAll("S$1E$2").trim();
    }

    static SubtitleEpisode playback(String title, String label) {
        String name = normalize(title);
        String current = normalize(label);
        Integer season = EpisodeMatcher.seasonNumber(current);
        if (season == null) season = EpisodeMatcher.seasonNumber(name);
        Integer episode = EpisodeMatcher.episodeNumber(current);
        if (episode == null && !NUMBER.matcher(name).matches()) episode = EpisodeMatcher.episodeNumber(name);
        return new SubtitleEpisode(season, episode);
    }

    static SubtitleEpisode candidate(Subtitle item, String archive) {
        String name = METADATA.matcher(normalize(item.getName())).replaceAll(" ").trim();
        Integer foundSeason = EpisodeMatcher.seasonNumber(name);
        String movie = normalize(item.getMovieTitle());
        String pack = normalize(archive);
        if (foundSeason == null && (SEASON_RANGE.matcher(pack).find() || SEASON_RANGE.matcher(movie).find()))
            return new SubtitleEpisode(null, null);
        if (foundSeason == null) foundSeason = EpisodeMatcher.seasonNumber(movie);
        if (foundSeason == null) foundSeason = EpisodeMatcher.seasonNumber(pack);
        Integer foundEpisode = null;
        if (!PACK.matcher(name).find() && !EpisodeMatcher.isPreview(name)) {
            foundEpisode = NUMBER.matcher(name).matches() && archive == null ? null : EpisodeMatcher.episodeNumber(name);
            if (foundEpisode == null && archive != null && !NUMBER_RANGE.matcher(name).find()) {
                Matcher file = FILE_NUMBER.matcher(name);
                if (file.matches()) foundEpisode = Integer.valueOf(file.group(1));
            }
        }
        return new SubtitleEpisode(foundSeason, foundEpisode);
    }

    boolean isCurrent(SubtitleEpisode other) {
        return episode != null && episode.equals(other.episode)
                && (season == null || other.season == null || season.equals(other.season));
    }

    // Lower values sort first. A known season conflict always loses to an unknown season.
    int rank(SubtitleEpisode other) {
        if (season != null && other.season != null && !season.equals(other.season)) return 5;
        boolean sameSeason = season != null && season.equals(other.season);
        if (episode != null && other.episode != null) {
            if (!episode.equals(other.episode)) return 4;
            return sameSeason ? 0 : 1;
        }
        return sameSeason ? 2 : 3;
    }
}
