package com.fongmi.android.tv.player;

import androidx.media3.common.Metadata;
import androidx.media3.extractor.metadata.id3.ChapterFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses chapter metadata and detects opening/ending segments for automatic skip. */
public final class ChapterDetector {

    private static final Pattern OPENING_PATTERN = Pattern.compile(
            "(?i)(?:^|\\b)(?:intro|opening|op\\s*\\d*|title\\s*sequence|recap|previously\\s+on)(?:\\b|$)|片头|片頭|主题曲|主題曲|开场|開場|前情");
    private static final Pattern ENDING_PATTERN = Pattern.compile(
            "(?i)(?:^|\\b)(?:outro|ending|ed\\s*\\d*|credits|end\\s*credits|preview|next\\s+episode)(?:\\b|$)|片尾|鸣谢|鳴謝|下集预告|下集預告");

    private ChapterDetector() {}

    public static List<MediaChapter> parseMpvChapters(String json, long durationMs) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            JsonArray array = JsonParser.parseString(json).getAsJsonArray();
            List<String> titles = new ArrayList<>();
            List<Long> starts = new ArrayList<>();
            for (JsonElement element : array) {
                if (!element.isJsonObject()) continue;
                JsonObject obj = element.getAsJsonObject();
                double timeSec = obj.has("time") ? obj.get("time").getAsDouble() : -1;
                if (!Double.isFinite(timeSec) || timeSec < 0) continue;
                String title = obj.has("title") && !obj.get("title").isJsonNull() ? obj.get("title").getAsString().trim() : "";
                titles.add(title);
                starts.add((long) (timeSec * 1000.0));
            }
            List<MediaChapter> chapters = new ArrayList<>(starts.size());
            for (int i = 0; i < starts.size(); i++) {
                long start = starts.get(i);
                long end = i + 1 < starts.size() ? starts.get(i + 1) : Math.max(start, durationMs);
                chapters.add(new MediaChapter(titles.get(i), start, end));
            }
            return chapters;
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    public static List<MediaChapter> parseExoChapters(Metadata metadata, long durationMs) {
        if (metadata == null || metadata.length() == 0) return Collections.emptyList();
        List<MediaChapter> chapters = new ArrayList<>();
        for (int i = 0; i < metadata.length(); i++) {
            Metadata.Entry entry = metadata.get(i);
            if (!(entry instanceof ChapterFrame)) continue;
            ChapterFrame frame = (ChapterFrame) entry;
            long start = Math.max(0L, frame.startTimeMs);
            long end = frame.endTimeMs >= start ? frame.endTimeMs : Math.max(start, durationMs);
            String title = extractChapterTitle(frame);
            chapters.add(new MediaChapter(title, start, end));
        }
        if (chapters.size() > 1) {
            chapters.sort(Comparator.comparingLong(MediaChapter::getStartMs));
        }
        return chapters;
    }

    private static String extractChapterTitle(ChapterFrame frame) {
        for (int i = 0; i < frame.getSubFrameCount(); i++) {
            Metadata.Entry sub = frame.getSubFrame(i);
            if (sub instanceof TextInformationFrame) {
                TextInformationFrame text = (TextInformationFrame) sub;
                if (!text.values.isEmpty() && text.values.get(0) != null && !text.values.get(0).trim().isEmpty()) {
                    return text.values.get(0).trim();
                }
            }
        }
        return frame.chapterId == null ? "" : frame.chapterId.trim();
    }

    public static long findOpeningEndMs(List<MediaChapter> chapters) {
        if (chapters == null || chapters.isEmpty()) return 0L;
        for (MediaChapter chapter : chapters) {
            if (chapter.getStartMs() > 5 * 60 * 1000L) break;
            if (isOpeningTitle(chapter.getTitle()) && chapter.getEndMs() > chapter.getStartMs()) {
                return chapter.getEndMs();
            }
        }
        return 0L;
    }

    /** Skip only the chapter currently playing, never the cold open before it. */
    public static long openingAtPosition(List<MediaChapter> chapters, long positionMs, long durationMs) {
        if (chapters == null || positionMs < 0 || durationMs <= 0) return 0L;
        for (int i = 0; i < chapters.size(); i++) {
            MediaChapter chapter = chapters.get(i);
            long start = chapter.getStartMs();
            long end = chapter.getEndMs();
            if (start > positionMs || start > 300_000L || end <= positionMs) continue;
            if (end > durationMs / 2 || end - start > 300_000L || !isOpeningTitle(chapter.getTitle())) continue;
            // A recap immediately followed by the opening needs only one seek.
            while (++i < chapters.size()) {
                MediaChapter next = chapters.get(i);
                if (next.getStartMs() != end || !isOpeningTitle(next.getTitle())
                        || next.getEndMs() > durationMs / 2 || next.getEndMs() - start > 300_000L) break;
                end = next.getEndMs();
            }
            return end;
        }
        return 0L;
    }

    public static long findEndingOffsetMs(List<MediaChapter> chapters, long durationMs) {
        if (chapters == null || durationMs <= 0) return 0L;
        long boundary = durationMs;
        for (int i = chapters.size() - 1; i >= 0; i--) {
            MediaChapter chapter = chapters.get(i);
            long start = chapter.getStartMs();
            if (start >= durationMs) continue;
            // Only a contiguous tail of credits/previews may be skipped. Preserve post-credit scenes.
            if (start >= boundary || start < durationMs - Math.min(600_000L, durationMs / 2)
                    || chapter.getEndMs() < boundary - 1000 || !isEndingTitle(chapter.getTitle())) break;
            boundary = start;
        }
        return durationMs - boundary;
    }

    static boolean isOpeningTitle(String title) {
        return title != null && OPENING_PATTERN.matcher(title.toLowerCase(Locale.ROOT)).find();
    }

    static boolean isEndingTitle(String title) {
        return title != null && ENDING_PATTERN.matcher(title.toLowerCase(Locale.ROOT)).find();
    }
}
