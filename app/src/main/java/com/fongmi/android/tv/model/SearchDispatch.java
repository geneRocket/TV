package com.fongmi.android.tv.model;

import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.utils.PauseExecutor;

import java.util.List;
import java.util.concurrent.Future;

/** Reserve dispatch capacity for HTTP even when every plugin is waiting on a deadline. */
public final class SearchDispatch {
    private final PauseExecutor http;
    private final PauseExecutor plugins;

    public SearchDispatch(int limit, List<Site> sites) {
        int count = 0;
        for (Site site : sites) if (site.getType() == 3) count++;
        int direct = sites.size() - count;
        int reserved = httpWorkers(limit, direct, count);
        http = new PauseExecutor(Math.max(1, reserved), direct);
        plugins = new PauseExecutor(Math.max(1, limit - reserved), count);
    }

    static int httpWorkers(int limit, int direct, int plugins) {
        if (direct == 0) return 0;
        if (plugins == 0) return Math.min(limit, direct);
        return Math.min(direct, Math.max(limit - plugins, Math.max(1, limit / 2)));
    }

    public Future<?> submit(Site site, Runnable task) {
        return (site.getType() == 3 ? plugins : http).submit(task);
    }

    public void pause() { http.pause(); plugins.pause(); }
    public void resume() { http.resume(); plugins.resume(); }
    public void shutdownNow() { http.shutdownNow(); plugins.shutdownNow(); }
}
