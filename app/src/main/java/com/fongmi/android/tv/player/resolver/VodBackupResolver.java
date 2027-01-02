package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.player.vod.VodSourceSwitchState;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.SearchSorter;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.TaskScope;
import com.fongmi.android.tv.utils.TaskScheduler;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.github.catvod.net.HttpCallScope;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** Page-owned, one-shot standby results. Never attach a player or wait for a slow speculative call. */
public final class VodBackupResolver implements AutoCloseable {
    private static final long TTL = TimeUnit.SECONDS.toNanos(30);
    private final ExecutorService pool;
    private Slot line;
    private TaskScope selection;
    private Slot selected;
    private final List<Slot> others = new ArrayList<>();
    private final ArrayDeque<Slot> pending = new ArrayDeque<>();

    interface Backend {
        Site site(String key);
        default boolean usableMedia(Site site, String url, SpiderRepository.PreparedPlayer player) { return true; }
        Result detail(Site site, String id) throws Exception;
        SpiderRepository.PreparedPlayer player(Site site, String flag, String url) throws Exception;
    }

    private final Backend backend;
    private final TaskScheduler scheduler;
    private final BiFunction<String, Integer, ExecutorService> pools;

    public VodBackupResolver() {
        this(new Backend() {
            @Override public boolean usableMedia(Site site, String url, SpiderRepository.PreparedPlayer player) {
                return VodMediaProbe.usable(site, url, player);
            }
            public Site site(String key) { return VodConfig.get().getSite(key); }
            public Result detail(Site site, String id) throws Exception {
                return SpiderRepository.get().standbyDetail(site, id);
            }
            public SpiderRepository.PreparedPlayer player(Site site, String flag, String url) throws Exception {
                return SpiderRepository.get().standbyPlayer(site, flag, url);
            }
        }, AppTaskScheduler.get(), ThreadPools::newFixed);
    }

    VodBackupResolver(Backend backend, TaskScheduler scheduler, BiFunction<String, Integer, ExecutorService> pools) {
        this.pools = pools;
        this.pool = pools.apply("vod-backup", 3);
        this.backend = backend;
        this.scheduler = scheduler;
    }

    private final class Slot {
        final HttpCallScope calls = new HttpCallScope();
        final long created = System.nanoTime();
        final Site site;
        final String id, episode;
        Future<?> task;
        java.util.concurrent.Callable<Result> work;
        volatile Result detail;
        String flag, url;
        volatile SpiderRepository.PreparedPlayer player;

        Slot(Site site, String id, String episode) {
            this.episode = episode;
            this.site = site;
            this.id = id;
        }

        boolean current() {
            return System.nanoTime() - created < TTL && backend.site(site.getKey()) == site;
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
            return url != null && !url.trim().isEmpty();
        }

        void resolve() throws Exception {
            HttpCallScope.throwIfCancelled();
            player = backend.player(site, flag, url);
        }
    }

    public synchronized void prepare(String key, Flag current, Flag alternate, String name, Vod candidate) {
        if (pool.isShutdown() || current == null || name == null || name.isEmpty()) return;
        if (line != null && (alternate == null || !line.current() || !line.site.getKey().equals(key)
                || !line.episode.equals(name) || !line.flag.equals(alternate.getFlag()))) {
            line.cancel(pool);
            line = null;
        }
        if (line == null && alternate != null) {
            Slot slot = new Slot(backend.site(key), "", name);
            if (slot.select(alternate, name)) {
                line = slot;
                slot.task = pool.submit(() -> slot.calls.call(() -> {
                    slot.resolve();
                    return null;
                }));
            }
        }
        prepareOther(current, name, candidate);
    }

    public synchronized void prepareOther(Flag current, String name, Vod candidate) {
        if (pool.isShutdown()) return;
        pending.removeIf(slot -> !slot.episode.equals(name) || !slot.current());
        others.removeIf(slot -> {
            if (slot.episode.equals(name) && slot.current()) return false;
            slot.cancel(pool);
            return true;
        });
        fill();
        if (candidate == null) return;
        for (Slot slot : others) if (matches(slot, candidate)) return;
        for (Slot slot : pending) if (matches(slot, candidate)) return;
        if (pending.size() >= 4) return;
        pending.add(candidateSlot(current, name, candidate, false));
        fill();
    }

    /** Keep the active player untouched until detail, episode and required spider output are available. */
    public synchronized void stage(Flag current, String name, Vod candidate, java.util.function.Consumer<Boolean> done) {
        cancelSelection();
        if (pool.isShutdown()) return;
        if (ready(name, candidate)) {
            for (Slot slot : others) {
                if (matches(slot, candidate) && slot.detail != null && slot.episode.equals(name) && slot.current()) {
                    selected = slot;
                    break;
                }
            }
            if (selected != null) {
                others.remove(selected);
                fill();
                done.accept(true);
                return;
            }
        }
        // Speculative lookups can occupy all three workers. Leave room for a new selection
        // even when a cancelled plugin is slow to return.
        if (selection == null) selection = new TaskScope(pools.apply("vod-selection", 2), scheduler,
                error -> ThreadPools.log(error, "Source preflight failed."));
        Slot slot = candidateSlot(current, name, candidate, true);
        selection.<Result>submit("selection", () -> slot.calls.call(slot.work), 12_000, result -> {
            synchronized (VodBackupResolver.this) {
                slot.work = null;
                if (result != null && slot.current()) {
                    slot.detail = result;
                    selected = slot;
                }
            }
            done.accept(slot.detail != null);
        }, error -> null, slot.calls::close);
    }

    public synchronized ResolveRequest selectedRoute() {
        if (selected == null || !selected.current() || selected.detail == null) return null;
        return new ResolveRequest(1, selected.site.getKey(), selected.flag, selected.url);
    }

    public synchronized void cancelSelection() {
        if (selection != null) selection.cancel("selection");
        selected = null;
    }

    private Slot candidateSlot(Flag current, String name, Vod candidate, boolean explicit) {
        Slot slot = new Slot(candidate.getSite(), candidate.getVodId(), name);
        VodSourceSwitchState match = new VodSourceSwitchState();
        match.search(name, current);
        match.startLoading();
        String title = SearchSorter.matchTitle(candidate.getVodName(), candidate.getVodYear());
        slot.work = () -> {
            String site = slot.site.getKey();
            Result result = backend.detail(slot.site, slot.id);
            if (result.getList().isEmpty()) return null;
            Vod vod = result.getList().get(0);
            if (!SearchSorter.matchesDetailFallback(title, vod.getVodName(), vod.getVodYear())) return null;
            SourceHealthRegistry health = SourceHealthRegistry.get();
            Flag flag = match.findTargetFlag(health.sortFlags(site, vod.getVodFlags()),
                    f -> health.isFlagCircuitOpen(site, f.getFlag()));
            if (flag == null || !slot.select(flag, name)) return null;
            slot.resolve();
            if (explicit) return hasMedia(slot.site, slot.player != null) ? result : null;
            if (!usable(slot.site, slot.flag, slot.player != null, health)) return null;
            return backend.usableMedia(slot.site, slot.url, slot.player) ? result : null;
        };
        return slot;
    }

    private void fill() {
        while (others.size() < 2 && !pending.isEmpty()) {
            Slot slot = pending.remove();
            if (!slot.current()) continue;
            others.add(slot);
            slot.task = pool.submit(() -> {
                Result detail = null;
                try {
                    detail = slot.calls.call(slot.work);
                    return null;
                } finally {
                    synchronized (VodBackupResolver.this) {
                        slot.work = null;
                        slot.detail = detail;
                        if (detail == null && others.remove(slot)) fill();
                    }
                }
            });
        }
    }

    public synchronized boolean ready(String episode) {
        return ready(episode, null);
    }

    public synchronized boolean ready(String episode, Vod item) {
        for (Slot slot : others) {
            if (item != null && !matches(slot, item)) continue;
            if (slot.detail != null && slot.episode.equals(episode) && slot.current()
                    && usable(slot.site, slot.flag, slot.player != null, SourceHealthRegistry.get())) return true;
        }
        return false;
    }

    static boolean usable(Site site, String flag, boolean hasPlayerResult, SourceHealthRegistry health) {
        String key = site.getKey();
        if (!site.isChangeable() || health.isCircuitOpen(key) || health.isFlagCircuitOpen(key, flag)) return false;
        return hasMedia(site, hasPlayerResult);
    }

    private static boolean hasMedia(Site site, boolean hasPlayerResult) {
        // API types 3 and 4 need spider output. Other sites supply the URL in the episode list.
        return hasPlayerResult || (site.getType() != 3 && site.getType() != 4);
    }

    private static boolean matches(Slot slot, Vod item) {
        return slot.site == item.getSite() && slot.id.equals(item.getVodId());
    }

    private List<Slot> candidates() {
        List<Slot> slots = new ArrayList<>();
        if (selected != null) slots.add(selected);
        slots.addAll(others);
        return slots;
    }

    private void retireConsumed(Slot slot) {
        if (slot.work != null || slot.detail != null || slot.player != null) return;
        if (selected == slot) selected = null;
        if (line == slot) line = null;
        if (others.remove(slot)) fill();
    }

    public synchronized Result takeDetail(String site, String id, String token) {
        for (Slot slot : candidates()) {
            if (slot.detail == null || !slot.current() || !slot.site.getKey().equals(site) || !slot.id.equals(id)) continue;
            Result result = slot.detail;
            slot.detail = null;
            retireConsumed(slot);
            if (slot.site.getType() == 3) slot.site.recent();
            result.setKey(site);
            result.setRequestId(id);
            result.setRequestToken(token);
            return result;
        }
        return null;
    }

    synchronized SpiderRepository.PreparedPlayer take(ResolveRequest request) {
        List<Slot> slots = candidates();
        if (line != null) slots.add(line);
        for (Slot slot : slots) {
            if (slot == null || slot.player == null || !slot.current()) continue;
            if (!slot.site.getKey().equals(request.getSiteKey()) || !slot.flag.equals(request.getFlag())
                    || !slot.url.equals(request.getEpisodeUrl())) continue;
            SpiderRepository.PreparedPlayer player = slot.player;
            slot.player = null;
            retireConsumed(slot);
            return player;
        }
        return null;
    }

    public synchronized void cancel() {
        if (line != null) line.cancel(pool);
        pending.clear();
        for (Slot slot : others) slot.cancel(pool);
        others.clear();
        line = null;
    }

    @Override public synchronized void close() {
        cancel();
        if (selection != null) selection.close();
        selected = null;
        pool.shutdownNow();
    }
}
