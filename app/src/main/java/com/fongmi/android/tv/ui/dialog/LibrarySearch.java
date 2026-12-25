package com.fongmi.android.tv.ui.dialog;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class LibrarySearch<T> {
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private final List<Row<T>> rows = new ArrayList<>();

    static final class Row<T> {
        final T item;
        private final String label;
        private final String key;

        Row(T item, String label) {
            this.item = item;
            this.label = label;
            key = normalize(label);
        }

        @Override
        public String toString() {
            return label;
        }

        boolean matches(String[] terms) {
            for (String term : terms) if (!key.contains(term)) return false;
            return true;
        }
    }

    void add(T item, String title, String site, String episode) {
        StringBuilder label = new StringBuilder();
        for (String part : new String[]{title, site, episode}) {
            if (part == null || part.trim().isEmpty()) continue;
            if (label.length() > 0) label.append(" · ");
            label.append(part.trim());
        }
        rows.add(new Row<>(item, label.toString()));
    }

    List<Row<T>> find(String query) {
        String[] terms = normalize(query).split(" ");
        List<Row<T>> result = new ArrayList<>();
        for (Row<T> row : rows) if (row.matches(terms)) result.add(row);
        return result;
    }

    private static String normalize(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SPACE.matcher(folded).replaceAll(" ").trim();
    }
}
