package com.fongmi.android.tv.model;

import android.os.SystemClock;
import android.widget.ImageView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.repository.RecentHistory;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.BoundedCache;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.TaskScope;
import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.net.HttpCallScope;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/** One instance per screen. All binding state is owned by the main thread. */
public final class HistoryPosters {
    private static final ExecutorService POOL = ThreadPools.newFixed("history-poster", 2);
    private final BoundedCache<String, String> posters = new BoundedCache<>(128);
    private final BoundedCache<String, Long> retryAfter = new BoundedCache<>(128);
    private final Set<String> pending = new HashSet<>();
    private VodConfig owner;
    private TaskScope tasks;

    private final Map<ImageView, Request> bindings = new IdentityHashMap<>();

    public void bind(History item, ImageView view) {
        VodConfig config = VodConfig.get();
        if (owner != config) {
            cancel();
            owner = config;
        }
        Request previous = bindings.get(view);
        if (previous != null && previous.matches(item)) return;
        Request request = new Request(item, view);
        bindings.put(view, request);
        request.next();
    }

    public void unbind(ImageView view) {
        bindings.remove(view);
        ImgUtil.clear(view);
    }

    private final class Request {
        final History item;
        final List<RecentHistory.Poster> alternatives;
        final ImageView view;
        final String key;
        final String title;
        final Set<String> tried = new HashSet<>();
        int index = -1;
        boolean waiting, exhausted;
        final int quality = Setting.getQuality();

        boolean matches(History next) {
            if (exhausted || quality != Setting.getQuality() || !item.getKey().equals(next.getKey())
                    || !java.util.Objects.equals(item.getVodPic(), next.getVodPic())
                    || !java.util.Objects.equals(item.getVodName(), next.getVodName())) return false;
            if (waiting && item.getCreateTime() != next.getCreateTime()) return false;
            return alternatives.equals(RecentHistory.alternatives(next));
        }

        Request(History item, ImageView view) {
            this.item = item;
            alternatives = RecentHistory.alternatives(item);
            this.view = view;
            key = item.getKey() + "@" + item.getCreateTime();
            title = item.getVodName() == null ? "" : item.getVodName().trim();
        }

        boolean active() {
            return bindings.get(view) == this && owner == VodConfig.get();
        }

        void next() {
            while (index < alternatives.size()) {
                RecentHistory.Poster alternative = index < 0 ? null : alternatives.get(index);
                index++;
                if (alternative == null) {
                    if (load(item.getVodPic(), item.getSiteKey(), false)) return;
                } else if (load(alternative.url, alternative.siteKey, false)) return;
            }
            exhausted = true;
            Long retry = retryAfter.get(key);
            if (retry != null && SystemClock.elapsedRealtime() < retry) {
                ImgUtil.rect(title, "", view);
                return;
            }
            String cached = posters.get(key);
            if (cached != null) {
                detail(cached);
                return;
            }
            String id = item.getVodId();
            Site site = owner.getSite(item.getSiteKey());
            if (id.isEmpty() || site.isEmpty() || !item.getSiteKey().equals(site.getKey())) {
                ImgUtil.rect(title, "", view);
                return;
            }
            ImgUtil.clear(view);
            view.setImageResource(R.drawable.ic_img_loading);
            exhausted = false;
            waiting = true;
            if (pending.add(key)) lookup(key, site, id, title);
        }

        boolean load(String url, String siteKey, boolean recovered) {
            if (TextValues.isEmpty(url) || !tried.add(siteKey + "\n" + url)) return false;
            Site site = owner.getSite(siteKey);
            ImgUtil.historyPoster(url, siteKey.equals(site.getKey()) ? site : new Site(), view, success -> {
                if (!active()) return;
                if (!recovered) {
                    if (!success) next();
                } else if (success) {
                    exhausted = false;
                    if (!url.equals(posters.get(key))) {
                        posters.put(key, url);
                        HistoryRepository.get().updatePoster(item, url);
                    }
                } else {
                    unavailable();
                }
            });
            return true;
        }

        void detail(String picture) {
            waiting = false;
            exhausted = true;
            if (!load(picture, item.getSiteKey(), true)) unavailable();
        }

        void unavailable() {
            ImgUtil.rect(title, "", view);
            failed(key);
        }
    }

    private void failed(String key) {
        posters.remove(key);
        retryAfter.put(key, SystemClock.elapsedRealtime() + 60_000);
    }

    private void lookup(String key, Site site, String id, String title) {
        VodConfig config = owner;
        if (tasks == null) tasks = new TaskScope(POOL, AppTaskScheduler.get(),
                error -> ThreadPools.log(error, "History poster lookup failed."), false);
        HttpCallScope calls = new HttpCallScope();
        tasks.<String>submit(key, () -> calls.call(() -> SpiderRepository.get().historyPoster(site, id, title)),
                15_000, picture -> {
                    pending.remove(key);
                    if (config != VodConfig.get() || config != owner) return;
                    for (Request request : new ArrayList<>(bindings.values())) {
                        if (request.waiting && key.equals(request.key)) request.detail(picture);
                    }
                }, error -> "", calls::close);
    }

    public void cancel() {
        if (tasks != null) tasks.close();
        tasks = null;
        owner = null;
        bindings.clear();
        pending.clear();
        posters.clear();
        retryAfter.clear();
    }
}
