package com.fongmi.android.tv.player.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.media3.common.C;

import org.junit.Test;

public class MyOkhttpDataSourceTest {

    @Test
    public void wholeResourceRequestHasNoRange() {
        assertNull(MyOkhttpDataSource.buildRangeRequestHeader(0, C.LENGTH_UNSET));
    }

    @Test
    public void partialRequestsKeepTheirRange() {
        assertEquals("bytes=10-", MyOkhttpDataSource.buildRangeRequestHeader(10, C.LENGTH_UNSET));
        assertEquals("bytes=0-99", MyOkhttpDataSource.buildRangeRequestHeader(0, 100));
        assertEquals("bytes=10-14", MyOkhttpDataSource.buildRangeRequestHeader(10, 5));
    }
}
