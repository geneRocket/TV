package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class PaginationStateTest {

    @Test
    public void emptyFirstPageRemainsFirstAndStops() {
        PaginationState state = PaginationState.complete(1, 0, 0, false);
        assertEquals(1, state.getPage());
        assertFalse(state.canLoadMore());
    }

    @Test
    public void failedPageCanRetryEvenWithoutPageCount() {
        PaginationState state = PaginationState.complete(3, 0, 0, true);
        assertEquals(2, state.getPage());
        assertTrue(state.canLoadMore());
    }

    @Test
    public void unknownPageCountEndsOnlyWhenResponseIsEmpty() {
        assertTrue(PaginationState.complete(2, 0, 20, false).canLoadMore());
        PaginationState state = PaginationState.complete(3, 0, 0, false);
        assertEquals(2, state.getPage());
        assertFalse(state.canLoadMore());
    }

    @Test
    public void knownLastPageStopsAfterNonemptyResponse() {
        assertTrue(PaginationState.complete(1, 2, 20, false).canLoadMore());
        assertFalse(PaginationState.complete(2, 2, 20, false).canLoadMore());
    }

    @Test public void overlapWithinAndAcrossPagesKeepsFirstNewOccurrence() {
        List<String> previous = Arrays.asList("a", "b");
        List<String> page = Arrays.asList("b", null, "c", "c", "d", "a");
        assertEquals(Arrays.asList("c", "d"), PaginationState.newItems(previous, page, item -> item));
        assertEquals(6, page.size());
    }

    @Test public void repeatedPageCannotKeepAnUnknownPageCountOpen() {
        List<String> page = Arrays.asList("a", "b");
        List<String> added = PaginationState.newItems(page, page, item -> item);
        assertFalse(PaginationState.complete(2, 0, added.size(), false).canLoadMore());
    }

    @Test public void missingIdsDoNotCollapseUnrelatedResults() {
        List<String> page = Arrays.asList("", "", "a");
        assertEquals(page, PaginationState.newItems(Collections.emptyList(), page, item -> item));
    }
}
