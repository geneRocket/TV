package com.fongmi.android.tv.ui.dialog;

import org.junit.Test;

import static org.junit.Assert.*;

public class LibrarySearchTest {
    @Test
    public void distinguishesDuplicateTitlesAndPreservesOrder() {
        LibrarySearch<Integer> search = new LibrarySearch<>();
        search.add(7, "星球 ＴＶ", "线路甲", null);
        search.add(3, "星球 TV", "线路乙", "第12集");
        assertEquals(2, search.find("tv 星").size());
        assertEquals(Integer.valueOf(7), search.find("星").get(0).item);
        assertEquals(Integer.valueOf(3), search.find("乙　TV  12集").get(0).item);
        assertTrue(search.find("甲 12").isEmpty());
    }

    @Test
    public void clearingQueryRestoresRowsAndPunctuationIsLiteral() {
        LibrarySearch<String> search = new LibrarySearch<>();
        search.add("id", "[A+B]", null, " ");
        search.add("other", null, "站点", null);
        assertEquals("[A+B]", search.find("[a+b]").get(0).toString());
        assertTrue(search.find(".*").isEmpty());
        search.find("").clear();
        assertEquals(2, search.find(" 　").size());
    }
}
