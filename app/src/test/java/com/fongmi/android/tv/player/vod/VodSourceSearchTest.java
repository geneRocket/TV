package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class VodSourceSearchTest {

    @Test public void completedManualSearchRetainsCandidatesForRecovery() {
        Port port = new Port();
        Vod first = new Vod();
        Vod backup = new Vod();
        port.candidates.addAll(Arrays.asList(first, backup));
        VodSourceSearch search = new VodSourceSearch(port);
        search.finish();
        assertEquals(2, port.candidates.size());
        search.recover();
        assertSame(first, port.opened);
        assertSame(backup, port.candidates.get(0));
        assertEquals(1, port.cancelled);
        assertEquals(0, port.searches);
    }

    @Test public void failedOrCancelledManualSelectionCanBeRetried() {
        Port port = new Port();
        Vod selected = new Vod();
        port.candidates.add(selected);
        VodSourceSearch search = new VodSourceSearch(port);
        search.select(selected);
        search.finish();
        assertSame(selected, port.candidates.get(0));
        search.select(selected);
        search.playbackReady("other");
        assertSame(selected, port.candidates.get(0));
    }

    @Test public void readyAfterManualSelectionRetainsTheRemainingBackup() {
        Port port = new Port();
        Vod selected = new Vod();
        Vod backup = new Vod();
        port.candidates.addAll(Arrays.asList(selected, backup));
        VodSourceSearch search = new VodSourceSearch(port);
        search.select(selected);
        assertSame(selected, port.opened);
        assertEquals(0, port.markedBroken);
        assertEquals(2, port.candidates.size());
        search.playbackReady("");
        search.finish();
        assertEquals(1, port.candidates.size());
        search.recover();
        assertSame(backup, port.opened);
        assertTrue(port.candidates.isEmpty());
        assertEquals(0, port.searches);
    }

    @Test public void explicitStopStillDiscardsCandidatesAfterSearchHasFinished() {
        Port port = new Port();
        port.candidates.add(new Vod());
        VodSourceSearch search = new VodSourceSearch(port);
        search.finish();
        search.stop();
        assertTrue(port.candidates.isEmpty());
        assertEquals(2, port.cancelled);
    }

    @Test public void exhaustedSwitchFinishesOnceAndRejectsLateCompletion() {
        Port port = new Port();
        VodSourceSearch search = new VodSourceSearch(port, Runnable::run, ArrayList::new);
        search.start("film", true);
        port.switching = true;
        port.completion.run();
        port.completion.run();
        assertEquals(2, port.cancelled); // start discards the previous search
        assertEquals(1, port.cleared);
        assertEquals(1, port.exhausted);
    }

    @Test public void settlementCannotInterruptLoadingDetail() {
        Port port = new Port();
        port.switching = true;
        port.loading = true;
        new VodSourceSearch(port).settled();
        assertEquals(0, port.cancelled);
        assertEquals(0, port.cleared);
        assertEquals(0, port.exhausted);
    }

    @Test public void disabledDuplicateCannotHideAnEligibleAutomaticSource() {
        Site locked = new Site() { @Override public String getKey() { return "same"; } };
        locked.setChangeable(Integer.valueOf(0));
        Site enabled = new Site() { @Override public String getKey() { return "same"; } };
        Port port = new Port();
        VodSourceSearch search = new VodSourceSearch(port, Runnable::run, () -> Arrays.asList(locked, enabled, enabled));
        search.start("film", true);
        assertEquals(1, port.requested.size());
        assertSame(enabled, port.requested.get(0));
        search.start("film", false);
        assertEquals(1, port.requested.size());
        assertSame(locked, port.requested.get(0));
    }

    @Test public void brokenSourcesAreRejectedEvenAfterSearchRestart() {
        Port port = new Port();
        port.broken.add("site-a|1");
        VodSourceSearch search = new VodSourceSearch(port, Runnable::run, ArrayList::new);
        search.start("film", true);
        Vod brokenItem = new Vod() {
            @Override public String getSiteKey() { return "site-a"; }
            @Override public String getVodId() { return "1"; }
            @Override public String getVodName() { return "film"; }
        };
        Vod freshItem = new Vod() {
            @Override public String getSiteKey() { return "site-b"; }
            @Override public String getVodId() { return "2"; }
            @Override public String getVodName() { return "film"; }
        };
        Result result = new Result() {
            @Override public String getKeyword() { return "film"; }
            @Override public String getRequestToken() { return ""; }
        };
        result.setList(Arrays.asList(brokenItem, freshItem));
        search.accept(result);
        assertEquals(1, port.candidates.size());
        assertSame(freshItem, port.candidates.get(0));
    }

    @Test public void speculativeSearchCannotSelectUntilPromoted() {
        Port port = new Port();
        VodSourceSearch search = new VodSourceSearch(port, Runnable::run, ArrayList::new);
        search.warm("film", ignored -> fail());
        Vod item = new Vod();
        port.candidates.add(item);
        port.completion.run();
        assertNull(port.opened);
        assertTrue(search.promoteWarm());
        assertSame(item, port.opened);
        assertFalse(search.promoteWarm());
    }

    @Test public void cancelledSpeculationIgnoresLateCompletion() {
        Port port = new Port();
        VodSourceSearch search = new VodSourceSearch(port, Runnable::run, ArrayList::new);
        search.warm("film", ignored -> fail());
        search.cancelWarm();
        port.completion.run();
        assertFalse(search.promoteWarm());
        assertNull(port.opened);
        assertEquals(0, port.exhausted);
    }

    private static final class Port implements VodSourceSearch.Port {
        final List<Vod> candidates = new ArrayList<>();
        final java.util.Set<String> broken = new java.util.HashSet<>();
        Vod opened;
        int cancelled;
        int searches;
        List<Site> requested;
        int cleared;
        int exhausted;
        int markedBroken;
        boolean loading;
        boolean switching;
        Runnable completion;

        @Override public boolean accepts(Result result) { return true; }
        @Override public String expectedKeyword() { return "film"; }
        @Override public String sourceSwitchKeyword() { return "film"; }
        @Override public boolean automatic() { return false; }
        @Override public String sourceKey(Vod vod) {
            return vod == null || vod.getSiteKey().isEmpty() ? "" : vod.getSiteKey() + "|" + vod.getVodId();
        }
        @Override public boolean isBrokenSource(String key) { return broken.contains(key); }
        @Override public void mergeCandidates(List<Vod> items, String token) { candidates.addAll(items); }
        @Override public void cancelEmptyFallback() {}
        @Override public void removeCandidate(Vod vod) { candidates.remove(vod); }
        @Override public void beginSourceSwitch() {}
        @Override public void markCurrentSourceBroken() { markedBroken++; }
        @Override public void setManual() {}
        @Override public void startSourceLoading() {}
        @Override public void openDetail(Vod vod) { opened = vod; }
        @Override public int candidateCount() { return candidates.size(); }
        @Override public void selectNextCandidate() { opened = candidates.remove(0); }
        @Override public void cancelSearch() { cancelled++; }
        @Override public void clearCandidates() { candidates.clear(); }
        @Override public void setSearchKeyword(String keyword) {}
        @Override public void startSearch(List<Site> sites, String keyword, boolean auto, Runnable settled) { requested = sites; searches++; completion = settled; }
        @Override public boolean loading() { return loading; }
        @Override public boolean hasPending() { return false; }
        @Override public boolean shouldSelectFirst() { return false; }
        @Override public boolean switching() { return switching; }
        @Override public boolean earlyThresholdReached() { return false; }
        @Override public void flushCandidates() {}
        @Override public void clearSourceSwitch() { switching = false; cleared++; }
        @Override public void empty(boolean automatic) { if (automatic) exhausted++; }
    }
}
