package com.fongmi.android.tv.model;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.BoundedCache;
import com.fongmi.android.tv.utils.TaskScope;
import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Only bound home cards request artwork. Never write an old progress snapshot back to history. */
public final class HistoryPosters {
    private static final ExecutorService POOL = ThreadPools.newFixed("history-poster", 2);
    private final BoundedCache<String, String> posters = new BoundedCache<>(128);
    private final BoundedCache<String, Long> retryAfter = new BoundedCache<>(128);
    private final Set<String> pending = new HashSet<>();
    private VodConfig owner;
    private TaskScope tasks;

    public void load(History item, Consumer<String> refresh) {
        if (!TextValues.isEmpty(item.getVodPic())) return;
        VodConfig config = VodConfig.get();
        if (owner != config) {
            cancel();
            owner = config;
        }
        String key = item.getKey();
        String poster = posters.get(key);
        if (poster != null) {
            item.setVodPic(poster);
            return;
        }
        Long retry = retryAfter.get(key);
        if (retry != null && android.os.SystemClock.elapsedRealtime() < retry) return;
        String id = item.getVodId();
        String siteKey = item.getSiteKey();
        Site site = config.getSite(siteKey);
        if (id.isEmpty() || site.isEmpty() || !siteKey.equals(site.getKey()) || !pending.add(key)) return;
        if (tasks == null) tasks = new TaskScope(POOL, AppTaskScheduler.get(),
                error -> ThreadPools.log(error, "History poster lookup failed."), false);
        HttpCallScope calls = new HttpCallScope();
        String title = item.getVodName() == null ? "" : item.getVodName().trim();
        tasks.<String>submit(key, () -> calls.call(() -> SpiderRepository.get().historyPoster(site, id, title)),
                15_000, picture -> {
                    pending.remove(key);
                    if (config != VodConfig.get()) return;
                    if (TextValues.isEmpty(picture)) {
                        // Retry on a later bind without polling a broken site in the background.
                        retryAfter.put(key, android.os.SystemClock.elapsedRealtime() + 60_000);
                        return;
                    }
                    retryAfter.remove(key);
                    posters.put(key, picture);
                    refresh.accept(key);
                }, error -> "", calls::close);
    }

    public void cancel() {
        if (tasks != null) tasks.close();
        tasks = null;
        owner = null;
        pending.clear();
        posters.clear();
        retryAfter.clear();
    }
}
