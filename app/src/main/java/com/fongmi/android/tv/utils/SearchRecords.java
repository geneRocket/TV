package com.fongmi.android.tv.utils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;

import java.util.ArrayList;
import java.util.List;

/** Shared rules for the most recent submitted searches on TV and mobile. */
public final class SearchRecords {
    public static final int LIMIT = 8;

    private SearchRecords() {}

    public static List<String> load() {
        String saved = Setting.getKeyword();
        if (saved == null || saved.isEmpty()) return new ArrayList<>();
        try {
            return clean(App.gson().fromJson(saved, String[].class));
        } catch (RuntimeException ignored) {
            return new ArrayList<>();
        }
    }

    static List<String> clean(String[] items) {
        List<String> result = new ArrayList<>(LIMIT);
        if (items == null) return result;
        for (String item : items) {
            String keyword = trimKeyword(item);
            if (!keyword.isEmpty() && !result.contains(keyword)) result.add(keyword);
            if (result.size() == LIMIT) break;
        }
        return result;
    }

    public static String trimKeyword(CharSequence text) {
        if (text == null) return "";
        int start = 0;
        int end = text.length();
        while (start < end && isKeywordSpace(text.charAt(start))) start++;
        while (end > start && isKeywordSpace(text.charAt(end - 1))) end--;
        return text.toString().substring(start, end);
    }

    private static boolean isKeywordSpace(char c) {
        return c <= ' ' || Character.isSpaceChar(c) || Character.isWhitespace(c);
    }
}
