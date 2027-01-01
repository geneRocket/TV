package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.model.SiteSearchSession;
import com.fongmi.android.tv.player.PlaybackInput;
import com.fongmi.android.tv.player.engine.EngineSnapshot;
import com.fongmi.android.tv.player.engine.EngineEvent;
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

    @Test public void identicalSiteAndVideoIdsAcrossSubscriptionsRemainIndependentOnFailover() {
        Vod home = film("71@shared"), backup = film("72@shared"), disabled = film("73@shared");
        disabled.getSite().setSearchable(0);
        List<Site> ordered = SiteSearchSession.searchSites(
                Arrays.asList(backup.getSite(), disabled.getSite(), home.getSite(), backup.getSite()), home.getSite());
        assertEquals(Arrays.asList(home.getSite(), backup.getSite()), ordered);
        List<Vod> matches = SearchSorter.merge(Collections.singletonList(home), Arrays.asList(home, backup), "film");
        assertEquals(2, matches.size());
        assertNotEquals(SearchSorter.key(home), SearchSorter.key(backup));
        assertEquals(1, VodAggregationService.collapse(matches).size());
        Chain chain = new Chain();
        chain.candidates.addAll(alternatives(home));
        chain.opened = home;
        chain.player.coordinator.setEpisodes(Collections.singletonList(
                new VodEpisode("home", home.getSiteKey(), "flag", "one", "one")));
        chain.player.start();
        chain.player.flow.onError(ErrorEvent.extract("unavailable"));
        assertSame(backup, chain.opened);
        chain.ready(40000);
        assertEquals("72@shared", chain.player.flow.state().getEpisode().getSiteKey());
        assertEquals(40000, chain.player.engine.request.getStartPosition());
        assertEquals(0, chain.searches);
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

    @Test public void manualSwitchResolutionTimeoutAdvancesWithoutRetryingTheSelectedRoute() {
        Vod manual = film("manual-timeout"), backup = film("other-route");
        Chain chain = new Chain();
        chain.player.start();
        chain.candidates.addAll(Arrays.asList(manual, backup));
        chain.search.select(manual);
        assertSame(manual, chain.opened);
        chain.failResolution(new java.util.concurrent.TimeoutException());
        assertSame(backup, chain.opened);
        assertEquals(1, chain.advances);
        assertEquals(0, chain.searches);
        chain.ready(40000);
        assertEquals(40000, chain.player.engine.request.getStartPosition());
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void manualSourceThatPlayedThenLostItsResourceKeepsLatestPosition() {
        Vod manual = film("manual-played"), backup = film("next-route");
        Chain chain = new Chain();
        chain.player.start();
        chain.candidates.addAll(Arrays.asList(manual, backup));
        chain.search.select(manual);
        chain.ready(42000);
        assertEquals(Collections.singletonList(backup), chain.candidates);
        long old = chain.player.engine.request.getSessionId();
        chain.player.engine.emit(EnginePhase.READY, 51000);
        assertTrue(chain.player.coordinator.confirmResume(100000));
        chain.player.engine.listener.onEngineEvent(EngineEvent.error(old, new java.io.IOException("expired"), 51000, 100000));
        assertSame(backup, chain.opened);
        chain.ready(51000);
        assertEquals(51000, chain.player.engine.request.getStartPosition());
        chain.player.engine.listener.onEngineEvent(EngineEvent.error(old, new java.io.IOException("late"), 51000, 100000));
        assertEquals(1, chain.advances);
        assertEquals(VodPlaybackPhase.READY, chain.player.flow.state().getPhase());
    }

    @Test public void manualSourceFailureRespectsDisabledAutomaticSwitching() {
        Chain chain = new Chain();
        chain.allowChange = false;
        chain.player.start();
        Vod selected = film("manual-only");
        chain.candidates.add(film("not-allowed"));
        chain.search.select(selected);
        chain.failResolution(new java.io.IOException("offline"));
        assertSame(selected, chain.opened);
        assertEquals(1, chain.errors);
        assertEquals(0, chain.searches);
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void missingResourceThenTwoFailedResolversCanStillReachFourthSource() {
        Chain chain = new Chain();
        chain.player.start();
        Vod first = film("bad-address"), second = film("timeout"), last = film("healthy");
        chain.candidates.addAll(Arrays.asList(first, second, last));
        chain.player.flow.onError(ErrorEvent.url(0, androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertSame(first, chain.opened);
        chain.failResolution(new IllegalStateException("missing URL"));
        assertSame(second, chain.opened);
        chain.failResolution(new java.util.concurrent.TimeoutException());
        assertSame(last, chain.opened);
        chain.ready(40000);
        assertEquals(3, chain.advances);
        assertEquals(0, chain.errors);
        assertEquals(40000, chain.player.engine.request.getStartPosition());
    }

    @Test public void cancelledManualAttemptCannotAdvanceOnLateFailure() {
        Chain chain = new Chain();
        chain.player.start();
        chain.candidates.add(film("unused"));
        chain.search.select(film("cancelled"));
        chain.player.flow.recovery().cancel();
        chain.failResolution(new java.io.IOException("late"));
        assertEquals(0, chain.advances);
        assertEquals(0, chain.searches);
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void supersededManualSelectionCannotTriggerAutomaticHandoff() {
        Chain chain = new Chain();
        chain.player.start();
        chain.candidates.add(film("unused-backup"));
        chain.search.select(film("slow-manual"));
        PlaybackResolver.Callback late = chain.player.callback;
        long id = chain.player.requestId;
        Vod chosen = film("new-manual");
        chain.search.select(chosen);
        late.onFailure(new ResolveFailure(id, new java.io.IOException("old failure")));
        chain.ready(40000);
        assertSame(chosen, chain.opened);
        assertEquals(0, chain.advances);
        assertEquals(0, chain.errors);
        assertEquals(0, chain.searches);
    }

    @Test public void onlyFailedManualCandidateIsNotSelectedAgain() {
        Chain chain = new Chain();
        chain.player.start();
        Vod selected = film("only-route");
        chain.candidates.add(selected);
        chain.search.select(selected);
        chain.failResolution(new java.io.IOException("unavailable"));
        assertEquals(1, chain.advances);
        assertEquals(1, chain.errors);
        assertTrue(chain.candidates.isEmpty());
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    private Result result(String keyword, Vod... items) {
        Result result = new Result() {
            @Override public String getKeyword() { return keyword; }
            @Override public String getRequestToken() { return "active"; }
        };
        result.setList(Arrays.asList(items));
        return result;
    }

    private Chain switchingAfterStall() {
        Chain chain = new Chain();
        chain.player.start();
        chain.tick(0, 5);
        Vod backup = film("backup");
        chain.search.accept(result("film", backup));
        chain.completion.run();
        chain.tick(6, 10);
        assertSame(backup, chain.opened);
        return chain;
    }

    @Test public void resumedProgressRestartsStallClockAndUsesNewPosition() {
        Chain chain = new Chain();
        Vod backup = film("after-resume");
        chain.candidates.add(backup);
        chain.player.start();
        chain.tick(0, 8);
        chain.player.engine.emit(EnginePhase.READY, 42000);
        chain.tick(9, 18);
        assertEquals(0, chain.advances);
        chain.tick(19, 19);
        assertSame(backup, chain.opened);
        chain.ready(42000);
        assertEquals(42000, chain.player.engine.request.getStartPosition());
        assertEquals(1, chain.advances);
    }

    @Test public void failedBackupAfterStallIgnoresBothOldEngineAndOldResolver() {
        Chain chain = new Chain();
        Vod first = film("expired"), second = film("valid"), spare = film("spare");
        chain.candidates.addAll(Arrays.asList(first, second, spare));
        chain.player.start();
        long original = chain.player.engine.request.getSessionId();
        chain.tick(0, 10);
        assertSame(first, chain.opened);
        PlaybackResolver.Callback stale = chain.player.callback;
        ResolveFailure failure = new ResolveFailure(chain.player.requestId, new java.util.concurrent.TimeoutException());
        stale.onFailure(failure);
        assertSame(second, chain.opened);
        chain.player.engine.listener.onEngineEvent(EngineEvent.error(original, new java.io.IOException("late"), 41000, 100000));
        stale.onFailure(failure);
        chain.ready(40000);
        assertEquals(40000, chain.player.engine.request.getStartPosition());
        assertEquals(2, chain.advances);
        assertEquals(Collections.singletonList(spare), chain.candidates);
        assertEquals(0, chain.errors);
    }

    @Test public void autoSelectedBackupCanStallAgainAfterPlaybackProgress() {
        Chain chain = switchingAfterStall();
        chain.ready(40000);
        Vod next = film("second-backup");
        chain.candidates.add(next);
        chain.player.engine.emit(EnginePhase.READY, 48000);
        chain.tick(11, 20);
        assertEquals(1, chain.advances);
        chain.tick(21, 21);
        assertSame(next, chain.opened);
        chain.ready(48000);
        assertEquals(48000, chain.player.engine.request.getStartPosition());
        assertEquals(2, chain.advances);
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void disablingAutoSwitchDuringManualPlaybackStopsOnStall() {
        Chain chain = new Chain();
        chain.player.start();
        Vod manual = film("manual"), spare = film("unused");
        chain.candidates.addAll(Arrays.asList(manual, spare));
        chain.search.select(manual);
        chain.ready(40000);
        chain.allowChange = false;
        chain.tick(0, 25);
        assertSame(manual, chain.opened);
        assertEquals(1, chain.errors);
        assertEquals(Collections.singletonList(spare), chain.candidates);
        assertFalse(chain.player.flow.recovery().isRecovering());
    }

    @Test public void backupStallingBeforeResumePointPreservesOriginalTarget() {
        Chain chain = switchingAfterStall();
        chain.ready(2000);
        Vod next = film("accurate-seek");
        chain.candidates.add(next);
        chain.player.engine.emit(EnginePhase.READY, 3000);
        chain.tick(11, 21);
        assertSame(next, chain.opened);
        chain.ready(40000);
        assertEquals(40000, chain.player.engine.request.getStartPosition());
        assertEquals(2, chain.advances);
    }

    @Test public void resourceFailureThenTimeoutAndMissingUrlKeepOneResumePoint() {
        Chain chain = new Chain();
        chain.player.start();
        Vod first = film("slow"), second = film("empty"), third = film("working");
        chain.candidates.addAll(Arrays.asList(first, second, third));
        chain.player.engine.emit(EnginePhase.READY, 57000);
        long session = chain.player.engine.request.getSessionId();
        chain.player.engine.listener.onEngineEvent(EngineEvent.error(session, new java.io.IOException("expired"), 57000, 100000));
        assertSame(first, chain.opened);
        chain.failResolution(new java.util.concurrent.TimeoutException());
        assertSame(second, chain.opened);
        chain.failResolution(new IllegalArgumentException("no URL"));
        assertSame(third, chain.opened);
        chain.ready(57000);
        assertEquals(57000, chain.player.engine.request.getStartPosition());
        assertEquals(3, chain.advances);
        assertEquals(0, chain.errors);
        assertEquals(0, chain.searches);
    }

    @Test public void failureAfterAutoSwitchKeepsConfirmedProgressAndIgnoresDuplicateError() {
        Chain chain = switchingAfterStall();
        chain.ready(40000);
        chain.player.engine.emit(EnginePhase.READY, 52000);
        chain.tick(11, 11);
        Vod next = film("fallback");
        chain.candidates.add(next);
        long session = chain.player.engine.request.getSessionId();
        EngineEvent failure = EngineEvent.error(session, new java.io.IOException("lost connection"), 52000, 100000);
        chain.player.engine.listener.onEngineEvent(failure);
        assertSame(next, chain.opened);
        chain.ready(52000);
        chain.player.engine.listener.onEngineEvent(failure);
        assertEquals(52000, chain.player.engine.request.getStartPosition());
        assertEquals(2, chain.advances);
        assertEquals(VodPlaybackPhase.READY, chain.player.flow.state().getPhase());
    }

    @Test public void seekOverridesAutomaticHandoffPosition() {
        Chain chain = switchingAfterStall();
        chain.player.flow.dispatch(PlaybackInput.seek(64000));
        chain.player.resolve();
        assertEquals(64000, chain.player.engine.request.getStartPosition());
    }

    @Test public void episodeSelectionSupersedesAutomaticHandoff() {
        Chain chain = switchingAfterStall();
        PlaybackResolver.Callback stale = chain.player.callback;
        long id = chain.player.requestId;
        chain.player.coordinator.setEpisodes(Collections.singletonList(new VodEpisode("ep2","site","line","two","url2")));
        chain.player.flow.playEpisode(0, StartPolicy.FRESH);
        stale.onResolved(new ResolveResult(id, Result.empty()));
        chain.player.resolve();
        assertEquals("ep2", chain.player.flow.state().getEpisode().getIdentity());
        assertEquals(0, chain.player.engine.request.getStartPosition());
    }

    @Test public void leavingDuringAutomaticHandoffIgnoresLateErrors() {
        Chain chain = switchingAfterStall();
        chain.player.flow.close();
        chain.failResolution(new IllegalStateException("late"));
        assertEquals(0, chain.errors);
        assertEquals(VodPlaybackPhase.RELEASED, chain.player.flow.state().getPhase());
    }

    @Test public void frozenVideoCannotHideBehindAdvancingAudioClock() {
        Chain chain = new Chain();
        chain.player.start();
        for (int second = 0; second <= 17; second++) {
            long position = 40000 + second * 1000L;
            chain.player.engine.snapshot = new EngineSnapshot(chain.player.engine.request.getSessionId(),
                    EnginePhase.READY, position, 100000, position + 5000, true, 1f, 1920, 1080,
                    Math.min(second, 4) * 24);
            chain.tick(second, second);
        }
        assertEquals(1, chain.searches);
        assertTrue(chain.advances > 0 || chain.player.flow.recovery().isRecovering());
    }

    @Test public void backgroundOrAudioOnlyDoesNotRequireVideoFrames() {
        for (int width : new int[]{0, 1920}) {
            Chain chain = new Chain();
            chain.player.start();
            for (int second = 0; second <= 30; second++) {
                long position = 40000 + second * 1000L;
                chain.player.engine.snapshot = new EngineSnapshot(chain.player.engine.request.getSessionId(),
                        EnginePhase.READY, position, 100000, position, true, 1f, width, 1080, width == 0 ? 0 : -1);
                chain.tick(second, second);
            }
            assertEquals(0, chain.searches);
        }
    }

    private final class Chain extends VodSourceSearchTest.Port implements VodRecoveryFlow.Port {
        final VodPlaybackFlowTest.Fixture player = new VodPlaybackFlowTest.Fixture();
        final VodSourceSearch search = new VodSourceSearch(this, Runnable::run, () -> new ArrayList<>(sites.values()));
        int advances, errors;
        boolean allowChange = true;

        void failResolution(Throwable error) {
            player.callback.onFailure(new ResolveFailure(player.requestId, error));
        }

        void ready(long position) {
            player.resolve();
            player.engine.emit(EnginePhase.READY, position);
            loading = false;
            assertEquals(VodPlaybackPhase.READY, player.flow.state().getPhase());
            player.coordinator.confirmResume(100000);
            search.playbackReady(opened.getSiteKey());
        }

        Chain() { player.flow.installRecovery(this, null); }
        void tick(int start, int end) {
            for (int i = start; i <= end; i++) {
                // VodHistorySession.tick confirms a moving resume point before sampling stalls.
                player.coordinator.confirmResume(player.coordinator.checkpoint().getDuration());
                player.flow.monitor(player.coordinator.checkpoint(), i * 1000L);
            }
        }
        @Override public String sourceYear() { return "2024"; }
        @Override public boolean automatic() { return true; }
        @Override public boolean shouldSelectFirst() { return true; }
        @Override public void prepareBackups() { search.warm("film", ignored -> {}); }
        @Override public void cancelBackups() { search.cancelWarm(); }
        @Override public void recoverSource() { search.recover(); }
        @Override public void selectNextCandidate() {
            Vod next = SearchSorter.pollMatchingSource(() -> {
                while (!candidates.isEmpty()) {
                    Vod item = candidates.remove(0);
                    if (!sourceKey(item).equals(currentSourceKey())) return item;
                }
                return null;
            }, SearchSorter.matchTitle(sourceSwitchKeyword(), sourceYear()));
            if (next != null) openDetail(next);
        }
        @Override public String currentSourceKey() { return sourceKey(opened); }
        @Override public void openDetail(Vod item) {
            super.openDetail(item);
            loading = true;
            String site = opened.getSiteKey();
            player.coordinator.setEpisodes(Collections.singletonList(new VodEpisode(site, site, "flag", "one", "one")));
            player.flow.playEpisode(0, StartPolicy.KEEP_CURRENT_POSITION);
        }
        @Override public void stopWithError(ErrorEvent error, boolean advancing) { advances++; loading = false; }
        @Override public boolean hasRecoveryWork() { return loading; }
        @Override public boolean mayRecover() { return true; }
        @Override public boolean mayChangeSource() { return allowChange; }
        @Override public void showError(ErrorEvent error) { errors++; }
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
