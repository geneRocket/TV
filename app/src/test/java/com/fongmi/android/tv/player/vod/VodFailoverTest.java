package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.engine.EnginePhase;
import com.fongmi.android.tv.player.resolver.PlaybackResolver;
import com.fongmi.android.tv.player.resolver.ResolveFailure;
import com.fongmi.android.tv.player.resolver.ResolveResult;
import com.fongmi.android.tv.utils.SearchSorter;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.Assert.*;

public class VodFailoverTest {
    private final Map<String, Site> sites = new LinkedHashMap<>();

    private Vod film(String key, String title, String year) {
        Vod vod = new Vod();
        vod.setSite(sites.computeIfAbsent(key, name -> new Site() {
            @Override public String getKey() { return name; }
        }));
        vod.setVodId("123");
        vod.setVodName(title);
        vod.setVodYear(year);
        return vod;
    }

    private Vod film(String key) { return film(key, "film", "2024"); }

    private List<Vod> alternatives(Vod vod) {
        return VodAggregationService.alternatives(vod.getSiteKey(), vod.getVodId(), vod, sites::get);
    }

    @Test public void adjacentSeasonCodeAggregatesAcrossSitesWithoutMixingRemakes() {
        Vod a = film("season-a", "测试剧第二季", "2024");
        Vod b = film("season-b", "测试剧S02", "2024");
        Vod remake = film("season-c", "测试剧S02", "2025");
        Vod earlier = film("season-d", "测试剧S01", "2024");
        assertEquals(Arrays.asList(a, remake, earlier), VodAggregationService.collapse(Arrays.asList(a, b, remake, earlier)));
        assertEquals(Collections.singletonList(b), alternatives(a));
        assertFalse(SearchSorter.matchesTitle("NEWS02", "NEW第二季"));
    }

    @Test public void duplicatesCannotConsumeAllBackupSlots() {
        Vod a = film("duplicates-a"), b = film("duplicates-b");
        List<Vod> ranked = new ArrayList<>(Collections.nCopies(40, a));
        ranked.add(b);
        assertEquals(Collections.singletonList(a), VodAggregationService.collapse(ranked));
        assertEquals(Collections.singletonList(b), alternatives(a));
    }

    @Test public void incrementalResultsKeepPreviousAlternativesButRejectReplacedConfig() {
        Vod a = film("batch-a"), b = film("batch-b"), c = film("batch-c");
        List<Vod> batch = VodAggregationService.collapse(Arrays.asList(a, b));
        batch.add(c);
        Vod selected = VodAggregationService.collapse(batch).get(0);
        assertEquals(new HashSet<>(Arrays.asList(b, c)), new HashSet<>(alternatives(selected)));
        sites.put(b.getSiteKey(), new Site());
        assertEquals(Collections.singletonList(c), alternatives(selected));
        sites.put(a.getSiteKey(), new Site());
        assertTrue(alternatives(selected).isEmpty());
    }

    @Test public void manualResultsCannotBypassAutomaticSwitchSetting() {
        Vod locked = film("locked"), allowed = film("allowed");
        locked.getSite().setChangeable(false);
        assertTrue(SearchSorter.isSourceCandidate(locked, "film", false, 0.5));
        Vod disabled = film("disabled");
        disabled.getSite().setSearchable(0);
        Queue<Vod> queue = new ArrayDeque<>(Arrays.asList(locked, disabled, allowed));
        assertSame(allowed, SearchSorter.pollMatchingSource(queue::poll, "film"));
    }

    @Test public void frozenPlaybackPromotesSearchSkipsFailedBackupAndResumesOnce() {
        Vod first = film("backup-1"), second = film("backup-2");
        Chain chain = new Chain();
        chain.player.start();
        chain.tick(0, 5);
        assertEquals(1, chain.searches);
        chain.search.accept(result("stale", first));
        assertTrue(chain.candidates.isEmpty());
        chain.search.accept(result("film", film("remake", "film", "2023"), first, first, second));
        assertEquals(Arrays.asList(first, second), chain.candidates);
        chain.completion.run();
        assertNull(chain.opened);
        chain.tick(6, 10);
        assertSame(first, chain.opened);
        PlaybackResolver.Callback obsolete = chain.player.callback;
        long oldId = chain.player.requestId;
        obsolete.onFailure(new ResolveFailure(oldId, new IllegalStateException("bad route")));
        assertSame(second, chain.opened);
        obsolete.onResolved(new ResolveResult(oldId, Result.empty()));
        assertEquals(VodPlaybackPhase.RESOLVING, chain.player.flow.state().getPhase());
        chain.player.resolve();
        assertEquals(40000, chain.player.engine.request.getStartPosition());
        chain.player.engine.emit(EnginePhase.READY, 40000);
        assertFalse(chain.player.flow.recovery().isRecovering());
        assertEquals(2, chain.advances);
        assertEquals(1, chain.searches);
    }

    @Test public void frequentBufferingUsesAggregatedBackupWithoutAnotherSearch() {
        Vod a = film("burst-a"), b = film("burst-b");
        Vod selected = VodAggregationService.collapse(Arrays.asList(a, b)).get(0);
        Chain chain = new Chain();
        chain.candidates.addAll(alternatives(selected));
        chain.player.start();
        long position = 40000;
        for (int i = 0; i < 55 && chain.opened == null; i++) {
            boolean waiting = i % 9 >= 5;
            if (!waiting && i > 0) position += 1750;
            chain.player.engine.emit(waiting ? EnginePhase.BUFFERING : EnginePhase.READY, position);
            chain.tick(i, i);
            if (i < 45) assertNull(chain.opened);
        }
        assertSame(b, chain.opened);
        assertEquals(0, chain.searches);
        assertEquals(1, chain.advances);
        chain.player.resolve();
        assertEquals(position, chain.player.engine.request.getStartPosition());
    }

    @Test public void exhaustedWarmSearchStopsOnceAndIgnoresLateCompletion() {
        film("empty-source");
        Chain chain = new Chain();
        chain.player.start();
        chain.tick(0, 5);
        Runnable completion = chain.completion;
        completion.run();
        assertEquals(0, chain.exhausted);
        chain.tick(6, 10);
        completion.run();
        chain.tick(11, 30);
        assertEquals(1, chain.exhausted);
        assertEquals(1, chain.searches);
        assertEquals(1, chain.advances);
        assertNull(chain.opened);
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void resumedPlaybackDisarmsSpeculativeSelection() {
        film("resume-source");
        Chain chain = new Chain();
        chain.player.start();
        chain.tick(0, 5);
        chain.search.accept(result("film", film("resume-source")));
        chain.player.engine.emit(EnginePhase.READY, 42000);
        chain.tick(6, 6);
        chain.completion.run();
        assertFalse(chain.search.promoteWarm());
        assertNull(chain.opened);
        assertEquals(0, chain.advances);
    }

    private Result result(String keyword, Vod... items) {
        Result result = new Result() {
            @Override public String getKeyword() { return keyword; }
            @Override public String getRequestToken() { return "active"; }
        };
        result.setList(Arrays.asList(items));
        return result;
    }

    private final class Chain extends VodSourceSearchTest.Port implements VodRecoveryFlow.Port {
        final VodPlaybackFlowTest.Fixture player = new VodPlaybackFlowTest.Fixture();
        final VodSourceSearch search = new VodSourceSearch(this, Runnable::run, () -> new ArrayList<>(sites.values()));
        int advances;

        Chain() { player.flow.installRecovery(this, null); }
        void tick(int start, int end) {
            for (int i = start; i <= end; i++) player.flow.monitor(player.coordinator.checkpoint(), i * 1000L);
        }
        @Override public String sourceYear() { return "2024"; }
        @Override public boolean automatic() { return true; }
        @Override public boolean shouldSelectFirst() { return true; }
        @Override public void prepareBackups() { search.warm("film", ignored -> {}); }
        @Override public void cancelBackups() { search.cancelWarm(); }
        @Override public void recoverSource() { search.recover(); }
        @Override public void selectNextCandidate() {
            super.selectNextCandidate();
            loading = true;
            String site = opened.getSiteKey();
            player.coordinator.setEpisodes(Collections.singletonList(new VodEpisode(site, site, "flag", "one", "one")));
            player.flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
        }
        @Override public void stopWithError(ErrorEvent error, boolean advancing) { advances++; loading = false; }
        @Override public boolean hasRecoveryWork() { return loading; }
        @Override public boolean mayRecover() { return true; }
        @Override public boolean mayChangeSource() { return true; }
        @Override public boolean isSourceSwitching() { return loading; }
        @Override public boolean selectNextFlag() { return false; }
        @Override public boolean usesParse() { return false; }
        @Override public boolean selectNextParse() { return false; }
        @Override public int playerType() { return 2; }
        @Override public void started() {}
        @Override public void capturePosition() {}
        @Override public void cancelSourceWork() { search.stop(); }
        @Override public void cancelled() {}
        @Override public void retry() { fail(); }
        @Override public void toggleDecode() { fail(); }
        @Override public void reloadExo(ErrorEvent error) { fail(); }
        @Override public void switchPlayer(ErrorEvent error) { fail(); }
        @Override public void resetParse() { fail(); }
        @Override public void continueSourceSwitch() { fail(); }
    }
}
