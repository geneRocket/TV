package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Url;
import com.fongmi.android.tv.bean.Value;
import org.junit.Test;
import static org.junit.Assert.*;

public class QualitySelectionTest {
    private final QualitySelection quality = new QualitySelection();
    private final ResolveRequest first = new ResolveRequest(1, "a", "line", "ep1");

    private Url urls() {
        Url urls = Url.create();
        for (String label : new String[]{"4K", "720P", "1080P"}) {
            urls.getValues().add(new Value() {
                @Override public String getN() { return label; }
                @Override public String getV() { return "proxy://" + label; }
            });
        }
        return urls;
    }

    @Test public void nearestLowerQualityWinsOnceAndEpisodeRestoresPreference() {
        quality.begin(first);
        quality.apply(first, urls());
        assertTrue(quality.advance());
        ResolveRequest retry = new ResolveRequest(2, "a", "line", "ep1");
        quality.begin(retry);
        Url values = urls();
        quality.apply(retry, values);
        assertEquals("proxy://1080P", values.v());
        assertTrue(quality.advance());
        quality.apply(retry, values);
        assertEquals("proxy://720P", values.v());
        assertFalse(quality.advance());
        ResolveRequest next = new ResolveRequest(3, "a", "line", "ep2");
        quality.begin(next);
        quality.apply(next, values);
        assertEquals("proxy://4K", values.v());
    }

    @Test public void manualChoiceAppliesBeforeExtraction() {
        quality.begin(first);
        quality.choose(1);
        Url values = urls();
        quality.apply(first, values);
        assertEquals("proxy://720P", values.v());
    }

    @Test(expected = java.util.concurrent.CancellationException.class)
    public void cancelledEpisodeCannotReplaceNewSelection() {
        quality.begin(first);
        quality.begin(new ResolveRequest(2, "a", "line", "ep2"));
        quality.apply(first, urls());
    }
}
