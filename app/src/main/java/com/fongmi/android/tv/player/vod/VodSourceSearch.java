package com.fongmi.android.tv.player.vod;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.player.resolver.VodBackupResolver;
import com.fongmi.android.tv.utils.SearchRecords;
import com.fongmi.android.tv.utils.SearchSorter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Owns cross-site source discovery and candidate selection. */
public final class VodSourceSearch implements AutoCloseable {

    private static final double MIN_SCORE = 0.5;

    public interface Port {
        boolean accepts(Result result);
        String expectedKeyword();
        String sourceSwitchKeyword();
        default String sourceYear() { return ""; }
        boolean automatic();
        String sourceKey(Vod vod);
        default String currentSourceKey() { return ""; }
        default boolean isBrokenSource(String key) { return false; }
        void mergeCandidates(List<Vod> items, String requestToken);
        void cancelEmptyFallback();
        void removeCandidate(Vod vod);
        void beginSourceSwitch();
        void markCurrentSourceBroken();
        void setManual();
        void startSourceLoading();
        void openDetail(Vod vod);
        int candidateCount();
        default List<Vod> candidates() { return java.util.Collections.emptyList(); }
        void selectNextCandidate();
        void cancelSearch();
        void clearCandidates();
        void setSearchKeyword(String keyword);
        void startSearch(List<Site> sites, String keyword, boolean automatic, Runnable settled);
        boolean loading();
        boolean hasPending();
        boolean shouldSelectFirst();
        boolean switching();
        boolean earlyThresholdReached();
        void flushCandidates();
        void clearSourceSwitch();
        void empty(boolean automatic);
    }

    private Vod manualCandidate;
    private final Set<String> candidateKeys = new HashSet<>();
    private final Port port;
    private final Executor callbackDelivery;
    private final Supplier<List<Site>> sites;
    private boolean closed;
    private java.util.function.Consumer<Vod> standby;
    private long generation;

    public VodSourceSearch(Port port) {
        this(port, Runnable::run, () -> VodConfig.get().getSites());
    }

    public VodSourceSearch(Port port, Executor delivery) {
        this(port, delivery, () -> VodConfig.get().getSites());
    }

    public VodSourceSearch(Port port, Executor delivery, Supplier<List<Site>> sites) {
        this.port = port;
        callbackDelivery = delivery;
        this.sites = sites;
    }

    public void accept(Result result) {
        if (closed) return;
        if (!port.accepts(result) || !java.util.Objects.equals(result.getKeyword(), port.expectedKeyword())) return;
        List<Vod> items = result.getList();
        if (items.isEmpty()) return;
        List<Vod> accepted = new ArrayList<>();
        String keyword = port.sourceSwitchKeyword();
        String matchTitle = port.automatic() ? SearchSorter.matchTitle(keyword, port.sourceYear()) : keyword;
        String current = port.currentSourceKey();
        for (Vod item : items) {
            if (item == null) continue;
            if (!SearchSorter.isSourceCandidate(item, matchTitle, port.automatic(), MIN_SCORE)) continue;
            String sourceKey = port.sourceKey(item);
            if (sourceKey != null && !sourceKey.isEmpty() && !sourceKey.equals(current) && !port.isBrokenSource(sourceKey) && candidateKeys.add(sourceKey)) accepted.add(item);
        }
        if (accepted.isEmpty()) return;
        port.mergeCandidates(accepted, result.getRequestToken());
        if (standby != null) {
            accepted.sort(SearchSorter.comparator(keyword, ""));
            for (Vod item : accepted) {
                if (!eligible(item)) continue;
                standby.accept(item);
            }
            return;
        }
        port.cancelEmptyFallback();
        selectReady(false);
    }

    public void select(Vod item) {
        if (closed || item == null) return;
        String key = port.sourceKey(item);
        if (key != null && !key.isEmpty() && key.equals(port.currentSourceKey())) return;
        manualCandidate = item;
        port.beginSourceSwitch();
        port.setManual();
        port.startSourceLoading();
        port.openDetail(item);
    }

    void playbackReady(String site) {
        Vod item = manualCandidate;
        manualCandidate = null;
        if (item != null && java.util.Objects.equals(site, item.getSiteKey())
                && java.util.Objects.equals(port.currentSourceKey(), port.sourceKey(item))) port.removeCandidate(item);
    }

    public boolean hasStandby(VodBackupResolver backups, String episode) {
        if (closed || port.switching() || !backups.ready(episode)) return false;
        for (Vod item : port.candidates()) {
            if (backups.ready(episode, item) && eligible(item)) return true;
        }
        return false;
    }

    /** Prefer a verified player response over a higher-ranked but untested hit. */
    public Vod pollStandby(VodBackupResolver backups, String episode, String title) {
        if (closed || !backups.ready(episode)) return null;
        String expected = SearchSorter.matchTitle(title, port.sourceYear());
        for (Vod item : port.candidates()) {
            if (!eligible(item) || !backups.ready(episode, item)) continue;
            if (!SearchSorter.matchesDetailFallback(expected, item.getVodName(), item.getVodYear())) continue;
            port.removeCandidate(item);
            return item;
        }
        return null;
    }

    private boolean eligible(Vod item) {
        if (item.getSite() == null || !item.getSite().isChangeable() || !item.getSite().isSearchable()) return false;
        String key = port.sourceKey(item);
        return key != null && !key.isEmpty() && !key.equals(port.currentSourceKey()) && !port.isBrokenSource(key)
                && !SourceHealthRegistry.get().isCircuitOpen(item.getSiteKey());
    }

    public void prepareBackups(VodBackupResolver backups, String site, Flag current, Flag alternate,
                               String episode, String title, boolean allowOtherSites, boolean exhausted) {
        if (closed || current == null || episode == null || episode.isEmpty()) return;
        List<Vod> ranked = new ArrayList<>();
        if (allowOtherSites && !port.switching()) {
            String expected = SearchSorter.matchTitle(title, port.sourceYear());
            for (Vod item : port.candidates()) {
                if (!eligible(item)) continue;
                if (!SearchSorter.matchesDetailFallback(expected, item.getVodName(), item.getVodYear())) continue;
                ranked.add(item);
            }
            if (ranked.isEmpty() && !exhausted) {
                warm(title, item -> backups.prepareOther(current, episode, item));
            }
        }
        ranked.sort(SearchSorter.comparator(title, ""));
        backups.prepare(site, current, alternate, episode, null);
        for (Vod item : ranked) backups.prepareOther(current, episode, item);
    }

    /** Discover alternatives without letting arrival of a result replace a playing video. */
    public void warm(String keyword, java.util.function.Consumer<Vod> prepare) {
        if (closed || standby != null || port.switching() || port.loading() || port.hasPending()
                || port.candidateCount() != 0 || keyword == null || keyword.trim().isEmpty()) return;
        start(keyword, true, prepare);
    }

    public void cancelWarm() {
        if (standby != null) {
            port.flushCandidates();
            finish();
        }
    }

    public boolean promoteWarm() {
        if (standby == null) return false;
        standby = null;
        port.flushCandidates();
        if (port.candidateCount() > 0) port.selectNextCandidate();
        else if (!port.hasPending()) selectReady(true);
        return true;
    }

    public void recover() {
        if (closed) return;
        if (promoteWarm()) return;
        if (port.candidateCount() == 0) start(port.sourceSwitchKeyword(), true);
        else port.selectNextCandidate();
    }

    public void start(String keyword, boolean automatic) {
        start(keyword, automatic, null);
    }

    private void start(String keyword, boolean automatic, java.util.function.Consumer<Vod> prepare) {
        if (closed) return;
        stop();
        standby = prepare;
        String query = SearchRecords.trimKeyword(keyword);
        port.setSearchKeyword(query);
        List<Site> sites = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Site site : this.sites.get()) {
            if (site == null || !site.isSearchable() || (automatic && !site.isChangeable())) continue;
            String key = site.getKey();
            if (key != null && !key.isEmpty() && keys.add(key)) sites.add(site);
        }
        long expected = generation;
        port.startSearch(sites, query, automatic, () -> callbackDelivery.execute(() -> {
            if (!closed && expected == generation) settled();
        }));
    }

    public void settled() { if (!closed) selectReady(true); }

    private void selectReady(boolean settled) {
        if (standby != null) return;
        if (settled && !port.loading() && !port.hasPending()) port.flushCandidates();
        switch (VodSourcePolicy.decide(settled, port.loading(), port.hasPending(), port.shouldSelectFirst(),
                port.automatic(), port.switching(), port.candidateCount(), port.earlyThresholdReached())) {
            case SELECT:
                port.flushCandidates();
                port.selectNextCandidate();
                break;
            case CLEAR_SWITCH:
                // A failed detail can leave the switch waiting for the last search worker.
                finish();
                port.clearSourceSwitch();
                port.empty(true);
                break;
            case FINISH_MANUAL:
                finish();
                if (port.candidateCount() == 0) port.empty(false);
                break;
            case EMPTY_AUTOMATIC: finish(); port.empty(true); break;
            default: break;
        }
    }

    public boolean cancelAutoSelection() {
        if (closed || !port.shouldSelectFirst()) return false;
        finish();
        return true;
    }

    /** Stops result delivery while retaining discovered sources for later recovery. */
    public void finish() {
        manualCandidate = null;
        standby = null;
        generation++;
        port.cancelSearch();
    }

    public void stop() {
        finish();
        port.clearCandidates();
        candidateKeys.clear();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        finish();
        candidateKeys.clear();
    }
}
