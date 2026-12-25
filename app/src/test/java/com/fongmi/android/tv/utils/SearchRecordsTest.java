package com.fongmi.android.tv.utils;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class SearchRecordsTest {
    @Test public void ignoresNullsAndDuplicatesWithoutChangingInnerSpaces() {
        String[] input = {null, "", "　 ", "　流浪地球", "流浪地球\u00a0", "A  B", "A B"};
        assertEquals(Arrays.asList("流浪地球", "A  B", "A B"), SearchRecords.clean(input));
    }

    @Test public void keepsTheFirstEightDistinctRecordsInOrder() {
        String[] input = {"1", "1", "２", "3", "4", "5", "6", "7", "8", "9"};
        assertEquals(Arrays.asList("1", "２", "3", "4", "5", "6", "7", "8"), SearchRecords.clean(input));
    }

    @Test public void emptyHistoryCanAcceptTheNextSearch() {
        List<String> items = SearchRecords.clean(null);
        items.add("new");
        assertEquals("new", items.get(0));
        assertEquals("", SearchRecords.trimKeyword(null));
    }
}
