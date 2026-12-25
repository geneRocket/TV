package com.fongmi.android.tv.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Pagination after a completed category or search request. */
public final class PaginationState {

    private final int page;
    private final boolean more;

    private PaginationState(int page, boolean more) {
        this.page = page;
        this.more = more;
    }

    public static PaginationState complete(int requestedPage, int pageCount, int itemCount, boolean failed) {
        int page = Math.max(1, requestedPage);
        if (failed) return new PaginationState(Math.max(1, page - 1), true);
        if (itemCount == 0) return new PaginationState(Math.max(1, page - 1), false);
        return new PaginationState(page, pageCount <= 0 || page < pageCount);
    }

    /** Compare IDs within one source only. Missing IDs cannot safely identify duplicates. */
    public static <T> List<T> newItems(List<T> existing, List<T> incoming, Function<T, String> id) {
        List<T> added = new ArrayList<>();
        if (incoming == null || incoming.isEmpty()) return added;
        Set<String> seen = new HashSet<>();
        for (T item : existing) {
            if (item != null) seen.add(id.apply(item));
        }
        for (T item : incoming) {
            if (item == null) continue;
            String key = id.apply(item);
            if (key == null || key.isEmpty() || seen.add(key)) added.add(item);
        }
        return added;
    }

    public int getPage() {
        return page;
    }

    public boolean canLoadMore() {
        return more;
    }
}
