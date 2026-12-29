package com.fongmi.android.tv.model;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.TaskScope;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Optional artwork belongs to the visible search, independently of search worker completion. */
public final class SearchPosters {
    private static final ExecutorService POOL = ThreadPools.newFixed("search-posters", 3);
    private TaskScope tasks;
    private int sequence;

    public void load(List<Vod> items, Consumer<Set<Vod>> refresh) {
        if (items.isEmpty()) return;
        Site site = items.get(0).getSite();
        if (site == null || site.getType() > 2) return;
        List<String> ids = SpiderRepository.missingPictures(items);
        if (ids.isEmpty()) return;
        List<Vod> batch = new ArrayList<>(items);
        if (tasks == null) tasks = new TaskScope(POOL, AppTaskScheduler.get(),
                error -> ThreadPools.log(error, "Search poster request failed."), false);
        HttpCallScope calls = new HttpCallScope();
        tasks.<List<Vod>>submit(String.valueOf(++sequence), () -> calls.call(() -> SpiderRepository.get().pictures(site, ids)),
                30_000, details -> {
                    Set<Vod> changed = SpiderRepository.mergePictures(batch, details);
                    if (!changed.isEmpty()) refresh.accept(changed);
                }, error -> Collections.emptyList(), calls::close);
    }

    public void cancel() {
        if (tasks != null) tasks.close();
        tasks = null;
    }
}
