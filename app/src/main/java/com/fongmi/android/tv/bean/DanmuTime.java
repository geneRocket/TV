package com.fongmi.android.tv.bean;

import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts structured danmu timestamps to seconds. A missing or invalid timestamp is not zero. */
final class DanmuTime {
    private static final String[] SECONDS = {"time", "stime", "showTime", "show_time", "playTime", "play_time",
            "timepoint", "timePoint", "videoTime", "at", "ts"};
    private static final String[] MILLIS = {"time_offset", "timeOffset", "position", "pos", "progress", "vpos"};
    private static final Pattern CLOCK = Pattern.compile("(?:(\\d{1,6}):)?(\\d{1,6}):([0-5]?\\d(?:[.,]\\d+)?)");

    private DanmuTime() {}

    static float first(Function<String, String> read) {
        for (String key : SECONDS) {
            float seconds = parse(read.apply(key), false);
            if (seconds >= 0) return seconds;
        }
        for (String key : MILLIS) {
            float seconds = parse(read.apply(key), true);
            if (seconds >= 0) return seconds;
        }
        return -1;
    }

    static float parse(String raw, boolean millis) {
        if (raw == null || raw.isEmpty()) return -1;
        String value = raw.trim();
        if (value.isEmpty()) return -1;
        try {
            double seconds;
            if (value.indexOf(':') >= 0) {
                Matcher clock = CLOCK.matcher(value);
                if (!clock.matches()) return -1;
                int minutes = Integer.parseInt(clock.group(2));
                int hours = 0;
                if (clock.group(1) != null) {
                    if (minutes >= 60) return -1;
                    hours = Integer.parseInt(clock.group(1));
                }
                seconds = hours * 3600d + minutes * 60d + Double.parseDouble(clock.group(3).replace(',', '.'));
            } else {
                seconds = Double.parseDouble(value);
                if (millis) seconds /= 1000d;
            }
            return seconds >= 0 && seconds <= Long.MAX_VALUE / 1000d ? (float) seconds : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
