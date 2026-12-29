package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.player.vod.VodSourceMatcher;
import com.fongmi.android.tv.player.vod.VodSourceSwitchState;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.SearchSorter;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Page-owned, one-shot standby results. Never attach a player or wait for a slow speculative call. */
public final class VodBackupResolver implements AutoCloseable {
    private static final long TTL = TimeUnit.SECONDS.toNanos(30);
    private final ExecutorService pool = ThreadPools.newFixed("vod-backup", 2);
    private Slot line, other;

    private static final class Slot {
        final HttpCallScope calls = new HttpCallScope();
        final long created = System.nanoTime();
        final Site site;
        final String id;
        Future<?> task;
        volatile Result detail;
        String flag, url;
        volatile Callable<Result> player;

        Slot(Site site, String id) {
            this.site = site;
            this.id = id;
        }

        boolean current() {
            return System.nanoTime() - created < TTL && VodConfig.get().getSite(site.getKey()) == site;
        }

        void cancel(ExecutorService pool) {
            calls.close();
            ThreadPools.cancel(pool, task);
        }

        boolean select(Flag target, String name) {
            Episode episode = target.find(name, true);
            if (episode == null && target.getEpisodes().size() == 1) episode = target.getEpisodes().get(0);
            if (episode == null) return false;
            flag = target.getFlag();
            url = episode.getUrl();
            return !url.isEmpty();
        }

        void resolve() throws Exception {
            HttpCallScope.throwIfCancelled();
            player = SpiderRepository.get().standbyPlayer(site, flag, url);
        }
    }

    public synchronized void prepare(String key, Flag current, List<Flag> flags, String name, Vod candidate) {
        if (pool.isShutdown() || current == null || name == null || name.isEmpty()) return;
        if (line == null || !line.current()) {
            if (line != null) line.cancel(pool);
            line = null;
            for (Flag flag : flags) {
                if (!VodSourceMatcher.isAlternative(flag, current, name)
                        || SourceHealthRegistry.get().isFlagCircuitOpen(key, flag.getFlag())) continue;
                Slot slot = new Slot(VodConfig.get().getSite(key), "");
                if (!slot.select(flag, name)) continue;
                line = slot;
                slot.task = pool.submit(() -> slot.calls.call(() -> {
                    slot.resolve();
                    return null;
                }));
                break;
            }
        }
        if (candidate == null || other != null && other.current()) return;
        if (other != null) other.cancel(pool);
        Slot slot = new Slot(candidate.getSite(), candidate.getVodId());
        other = slot;
        VodSourceSwitchState match = new VodSourceSwitchState();
        match.search(name, current);
        match.startLoading();
        String title = SearchSorter.matchTitle(candidate.getVodName(), candidate.getVodYear());
        slot.task = pool.submit(() -> slot.calls.call(() -> {
            String site = slot.site.getKey();
            Result result = SpiderRepository.get().standbyDetail(slot.site, slot.id);
            if (result.getList().isEmpty()) return null;
            Vod vod = result.getList().get(0);
            if (!SearchSorter.matchesDetailFallback(title, vod.getVodName(), vod.getVodYear())) return null;
            SourceHealthRegistry health = SourceHealthRegistry.get();
            Flag flag = match.findTargetFlag(health.sortFlags(site, vod.getVodFlags()),
                    f -> health.isFlagCircuitOpen(site, f.getFlag()));
            if (flag == null || !slot.select(flag, name)) return null;
            slot.detail = result;
            slot.resolve();
            return null;
        }));
    }

    public synchronized Result takeDetail(String site, String id, String token) {
        if (other == null || other.detail == null || !other.current()
                || !other.site.getKey().equals(site) || !other.id.equals(id)) return null;
        Result result = other.detail;
        other.detail = null;
        if (other.site.getType() == 3) other.site.recent();
        result.setKey(site);
        result.setRequestId(id);
        result.setRequestToken(token);
        return result;
    }

    synchronized Callable<Result> take(ResolveRequest request) {
        for (Slot slot : new Slot[]{line, other}) {
            if (slot == null || slot.player == null || !slot.current()) continue;
            if (!slot.site.getKey().equals(request.getSiteKey()) || !slot.flag.equals(request.getFlag())
                    || !slot.url.equals(request.getEpisodeUrl())) continue;
            Callable<Result> player = slot.player;
            slot.player = null;
            return player;
        }
        return null;
    }

    public synchronized void cancel() {
        if (line != null) line.cancel(pool);
        if (other != null) other.cancel(pool);
        line = other = null;
    }

    @Override public synchronized void close() {
        cancel();
        pool.shutdownNow();
    }
}
