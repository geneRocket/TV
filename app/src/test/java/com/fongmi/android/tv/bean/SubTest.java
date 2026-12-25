package com.fongmi.android.tv.bean;

import com.google.gson.Gson;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class SubTest {
    private static Sub track(String url) {
        return new Gson().fromJson("{\"url\":\"" + url + "\"}", Sub.class);
    }

    @Test public void selectedTrackWinsAndDifferentLanguageQueriesSurvive() {
        Sub selected = track("https://example.org/caption.vtt?lang=zh");
        Sub english = track("https://example.org/caption.vtt?lang=en");
        List<Sub> result = Sub.withSelected(Arrays.asList(null, new Sub(), track("   "),
                track(" https://example.org/caption.vtt?lang=zh "), english, english), selected);
        assertEquals(2, result.size());
        assertSame(selected, result.get(0));
        assertSame(english, result.get(1));
    }

    @Test public void emptySelectionDoesNotCreateAPhantomTrack() {
        assertTrue(Sub.withSelected(null, new Sub()).isEmpty());
        Sub only = track("https://example.org/sub.srt");
        assertEquals(Arrays.asList(only), Sub.withSelected(Arrays.asList(only, only), null));
    }
}
