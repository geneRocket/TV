package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentStatePagerAdapter;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.OnChildViewHolderSelectedListener;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;
import androidx.viewpager.widget.ViewPager;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.vod.VodAggregationService;
import com.fongmi.android.tv.databinding.ActivityCollectBinding;
import com.fongmi.android.tv.model.SearchRequestToken;
import com.fongmi.android.tv.model.SearchPosters;
import com.fongmi.android.tv.utils.SearchRecords;
import com.fongmi.android.tv.model.SiteSearchSession;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.fragment.CollectFragment;
import com.fongmi.android.tv.ui.presenter.CollectPresenter;
import com.fongmi.android.tv.utils.PaginationState;
import com.fongmi.android.tv.utils.PauseExecutor;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.Util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public class CollectActivity extends BaseActivity {

    private static final long FIRST_RESULT_DELAY = 50;
    private static final long RESULT_FLUSH_DELAY = 200;

    private ActivityCollectBinding mBinding;
    private ArrayObjectAdapter mAdapter;
    private PageAdapter mPageAdapter;
    private SiteViewModel mViewModel;
    private final SearchPosters mPosters = new SearchPosters();
    private PauseExecutor mExecutor;
    private List<Site> mSites;
    private final Set<String> mCollectKeys = new HashSet<>();
    private final Map<String, Collect> mCollectMap = new LinkedHashMap<>();
    private final List<Result> mPendingResults = new ArrayList<>();
    private final Set<Future<?>> mSearchTasks = new HashSet<>();
    private View mOldView;
    private String mSearchToken;
    private boolean mPagerDirty;
    private boolean mFlushScheduled;
    private boolean mResumed;
    private boolean mSearchFinished;
    private final Runnable mSearchTimeout = () -> finishSearch(mSearchToken, true);
    private final Observer<Result> mSearchObserver = result -> {
        if (!isFinishing() && !isDestroyed() && isCurrentSearchResult(result)) enqueueResult(result);
    };
    private static final int ALL_LIMIT = 50;
    private final Runnable mFlushResults = this::flushResults;

    public static void start(Activity activity, String keyword) {
        start(activity, keyword, false);
    }

    public static void start(Activity activity, String keyword, boolean clear) {
        Intent intent = new Intent(activity, CollectActivity.class);
        if (clear) intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra("keyword", keyword);
        activity.startActivityForResult(intent, 1000);
    }

    private String getKeyword() {
        return SearchRecords.trimKeyword(getIntent().getStringExtra("keyword"));
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityCollectBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView() {
        setRecyclerView();
        setViewModel();
        setPager();
        setSite();
        search();
    }

    @Override
    protected void initEvent() {
        mBinding.pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                mBinding.recycler.setSelectedPosition(position);
            }
        });
        mBinding.recycler.addOnChildViewHolderSelectedListener(new OnChildViewHolderSelectedListener() {
            @Override
            public void onChildViewHolderSelected(@NonNull RecyclerView parent, @Nullable RecyclerView.ViewHolder child, int position, int subposition) {
                onChildSelected(child);
            }
        });
    }

    private void setRecyclerView() {
        mBinding.recycler.setSaveEnabled(false);
        mBinding.recycler.setHorizontalSpacing(ResUtil.dp2px(16));
        mBinding.recycler.setRowHeight(ViewGroup.LayoutParams.WRAP_CONTENT);
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setItemAnimator(null);
        mBinding.recycler.setItemViewCacheSize(12);
        mBinding.recycler.setAdapter(new ItemBridgeAdapter(mAdapter = new ArrayObjectAdapter(new CollectPresenter())));
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
    }

    private boolean isCurrentSearchResult(Result result) {
        return !mSearchFinished && mSearchToken != null && result != null
                && TextUtils.equals(result.getKeyword(), getKeyword())
                && TextUtils.equals(result.getRequestToken(), mSearchToken);
    }

    private void setPager() {
        mBinding.pager.setSaveEnabled(false);
        mBinding.pager.setAdapter(mPageAdapter = new PageAdapter(getSupportFragmentManager()));
    }

    private void setSite() {
        VodConfig config = VodConfig.get();
        mSites = SiteSearchSession.searchSites(config.getSites(), config.getHome());
    }

    private void search() {
        stop();
        if (mOldView != null) {
            mOldView.setActivated(false);
            mOldView = null;
        }
        mAdapter.clear();
        mCollectMap.clear();
        mPendingResults.clear();
        App.removeCallbacks(mFlushResults);
        mSearchToken = SearchRequestToken.next("collect");
        mSearchFinished = false;
        mPagerDirty = false;
        mFlushScheduled = false;
        Collect all = Collect.all();
        mCollectKeys.clear();
        mCollectKeys.add(all.getSite().getKey());
        mCollectMap.put(all.getSite().getKey(), all);
        mAdapter.add(all);
        syncPager();
        mBinding.recycler.setSelectedPosition(0);
        mBinding.pager.setCurrentItem(0, false);
        mBinding.result.setText(getString(R.string.collect_result, getKeyword()));
        if (TextUtils.isEmpty(getKeyword()) || mSites.isEmpty()) {
            mSearchFinished = true;
            showEmptyIfFinished();
            return;
        }
        // LiveData replays only the last value after STOP. Buffer every in-flight batch
        // until the result page resumes, and detach the observer in stop().
        mViewModel.search().observeForever(mSearchObserver);
        mExecutor = new PauseExecutor(Math.min(10, ThreadPools.searchConcurrency()), Math.max(1, mSites.size()));
        String keyword = getKeyword();
        String token = mSearchToken;
        AtomicInteger remaining = new AtomicInteger(mSites.size());
        for (Site site : mSites) mSearchTasks.add(mExecutor.submit(() -> {
            try {
                search(site, keyword, token);
            } finally {
                // Search results are posted to the same main queue before this completion.
                if (remaining.decrementAndGet() == 0) App.post(() -> finishSearch(token, false));
            }
        }));
        scheduleSearchTimeout();
    }

    private void addCollect(List<Vod> items, int pageCount) {
        if (items.isEmpty()) return;
        Collect collect = Collect.create(items, pageCount);
        if (!mCollectKeys.add(collect.getSite().getKey())) return;
        mCollectMap.put(collect.getSite().getKey(), collect);
        mAdapter.add(collect);
        mPagerDirty = true;
    }

    private void enqueueResult(Result result) {
        if (result.getList().isEmpty()) return;
        mPendingResults.add(result);
        scheduleSearchTimeout();
        if (!mResumed || mFlushScheduled) return;
        mFlushScheduled = true;
        App.post(mFlushResults, mCollectMap.size() == 1 ? FIRST_RESULT_DELAY : RESULT_FLUSH_DELAY);
    }

    private void flushResults() {
        mFlushScheduled = false;
        if (!mResumed || isFinishing() || isDestroyed() || mPendingResults.isEmpty()) return;
        List<Result> batches = new ArrayList<>(mPendingResults);
        mPendingResults.clear();
        List<Vod> allAdded = new ArrayList<>();
        Map<String, List<Vod>> siteAdded = new LinkedHashMap<>();
        String allKey = Collect.all().getSite().getKey();
        Map<String, Integer> pageCounts = new HashMap<>();
        for (Result batch : batches) {
            pageCounts.put(batch.getKey(), batch.getPageCount());
            for (Vod item : batch.getList()) {
                if (item == null || TextUtils.isEmpty(item.getSiteKey()) || allKey.equals(item.getSiteKey())) continue;
                siteAdded.computeIfAbsent(item.getSiteKey(), k -> new ArrayList<>()).add(item);
            }
        }
        for (Map.Entry<String, List<Vod>> entry : siteAdded.entrySet()) {
            String key = entry.getKey();
            Collect existing = getCollect(key);
            List<Vod> items = PaginationState.newItems(existing == null ? Collections.emptyList() : existing.getList(),
                    entry.getValue(), Vod::getVodId);
            entry.setValue(items);
            if (items.isEmpty()) continue;
            allAdded.addAll(items);
            if (existing == null) addCollect(items, pageCounts.getOrDefault(key, 0));
            else appendCollect(key, items);
            loadPosters(items);
        }
        boolean allChanged = !allAdded.isEmpty() && appendCollect(allKey, allAdded);
        for (Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (!(fragment instanceof CollectFragment)) continue;
            CollectFragment target = (CollectFragment) fragment;
            String key = target.getSiteKey();
            if ("all".equals(key)) {
                if (allChanged) target.appendRows(allAdded);
            } else if (siteAdded.containsKey(key)) {
                target.appendRows(siteAdded.get(key));
            }
        }
        if (mPagerDirty) {
            mPagerDirty = false;
            syncPager();
        }
    }

    private boolean appendCollect(String key, List<Vod> items) {
        Collect collect = getCollect(key);
        if (collect == null || items.isEmpty()) return false;
        if ("all".equals(key)) {
            if (mSearchToken == null) return false;
            // A previous batch's heap may no longer be ordered after a health update.
            Map<String, Long> ranks = new HashMap<>();
            Comparator<Vod> order = (left, right) -> compareAllForDisplay(left, right, ranks);
            List<Vod> all = new ArrayList<>(collect.getList());
            String keyword = Util.normalize(getKeyword());
            for (Vod item : items) {
                item.setScore(Util.similarity(Util.normalize(item.getVodName()), keyword));
                item.setInsertTimestamp(System.nanoTime());
                all.add(item);
            }
            all.sort(order);
            all = VodAggregationService.collapse(all);
            if (all.size() > ALL_LIMIT) all = all.subList(0, ALL_LIMIT);
            if (all.size() == collect.getList().size()) {
                int i = 0;
                while (i < all.size() && all.get(i) == collect.getList().get(i)) i++;
                if (i == all.size()) return false;
            }
            collect.getList().clear();
            collect.getList().addAll(all);
            return true;
        } else {
            collect.getList().addAll(items);
            return true;
        }
    }

    private int compareAllForDisplay(Vod o1, Vod o2, Map<String, Long> ranks) {
        int byScore = Double.compare(o2.getScore(), o1.getScore());
        if (byScore != 0) return byScore;
        com.fongmi.android.tv.player.SourceHealthRegistry health = com.fongmi.android.tv.player.SourceHealthRegistry.get();
        int byHealth = Long.compare(ranks.computeIfAbsent(o1.getSiteKey(), health::playbackRank),
                ranks.computeIfAbsent(o2.getSiteKey(), health::playbackRank));
        if (byHealth != 0) return byHealth;
        return Long.compare(o1.getInsertTimestamp(), o2.getInsertTimestamp());
    }

    public Collect getCollect(String key) {
        return key == null ? null : mCollectMap.get(key);
    }

    public void appendAllCollect(List<Vod> items) {
        if (isFinishing() || isDestroyed()) return;
        if (items.isEmpty()) return;
        if (!appendCollect(Collect.all().getSite().getKey(), items)) return;
        for (Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (!(fragment instanceof CollectFragment)) continue;
            CollectFragment target = (CollectFragment) fragment;
            if ("all".equals(target.getSiteKey())) target.appendRows(items);
        }
    }

    private void syncPager() {
        if (mPageAdapter == null) return;
        mPageAdapter.submit(new ArrayList<>(mCollectMap.keySet()));
    }

    private void search(Site site, String keyword, String token) {
        if (Thread.currentThread().isInterrupted()) return;
        try {
            mViewModel.searchContent(site, keyword, false, token);
        } catch (Throwable e) {
            ThreadPools.log(e, "Collect search failed for " + site.getName());
        }
    }

    private void scheduleSearchTimeout() {
        App.removeCallbacks(mSearchTimeout);
        if (mResumed && !mSearchFinished && mSearchToken != null) App.post(mSearchTimeout, 2L * Constant.TIMEOUT_VOD);
    }

    private void finishSearch(String token, boolean expired) {
        if (token == null || !token.equals(mSearchToken) || mSearchFinished) return;
        mSearchFinished = true;
        App.removeCallbacks(mSearchTimeout);
        mViewModel.search().removeObserver(mSearchObserver);
        if (expired) mViewModel.cancelSearch(token);
        else mViewModel.finishSearch(token);
        releaseWorkers();
        App.removeCallbacks(mFlushResults);
        flushResults();
        showEmptyIfFinished();
    }

    private void showEmptyIfFinished() {
        if (mResumed && mSearchFinished && mCollectMap.size() == 1 && !isFinishing() && !isDestroyed()) {
            mBinding.result.setText(getString(R.string.collect_result, getKeyword()) + " · " + getString(R.string.no_results));
        }
    }

    public void loadPosters(List<Vod> items) {
        mPosters.load(items, changed -> {
            if (isFinishing() || isDestroyed()) return;
            for (Fragment fragment : getSupportFragmentManager().getFragments()) {
                if (fragment instanceof CollectFragment) ((CollectFragment) fragment).refreshPosters(changed);
            }
        });
    }

    private void stop() {
        mPosters.cancel();
        App.removeCallbacks(mSearchTimeout);
        App.removeCallbacks(mFlushResults);
        mPendingResults.clear();
        mFlushScheduled = false;
        if (mViewModel != null) {
            mViewModel.search().removeObserver(mSearchObserver);
            mViewModel.cancelSearch(mSearchToken);
        }
        mSearchToken = null;
        releaseWorkers();
    }

    private void releaseWorkers() {
        for (Future<?> task : mSearchTasks) task.cancel(true);
        mSearchTasks.clear();
        if (mExecutor == null) return;
        mExecutor.shutdownNow();
        mExecutor = null;
    }

    private void onChildSelected(@Nullable RecyclerView.ViewHolder child) {
        if (mOldView != null) mOldView.setActivated(false);
        if (child == null) return;
        mOldView = child.itemView;
        mOldView.setActivated(true);
        App.removeCallbacks(mRunnable);
        App.post(mRunnable, 100);
    }

    private final Runnable mRunnable = new Runnable() {
        @Override
        public void run() {
            int position = mBinding.recycler.getSelectedPosition();
            if (position < 0 || position >= mPageAdapter.getCount()) return;
            mBinding.pager.setCurrentItem(position);
        }
    };

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) return;
        setResult(RESULT_OK);
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mResumed = true;
        if (!mPendingResults.isEmpty()) flushResults();
        showEmptyIfFinished();
        scheduleSearchTimeout();
        if (mExecutor != null) mExecutor.resume();
    }

    @Override
    protected void onPause() {
        mResumed = false;
        App.removeCallbacks(mSearchTimeout);
        App.removeCallbacks(mFlushResults);
        mFlushScheduled = false;
        super.onPause();
        if (mExecutor != null) mExecutor.pause();
    }

    @Override
    public void onBackPressed() {
        stop();
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        App.removeCallbacks(mRunnable);
        super.onDestroy();
        stop();
    }

    class PageAdapter extends FragmentStatePagerAdapter {

        private final List<String> mKeys = new ArrayList<>();

        public PageAdapter(@NonNull FragmentManager fm) {
            super(fm, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
        }

        public void submit(List<String> keys) {
            if (mKeys.equals(keys)) return;
            mKeys.clear();
            mKeys.addAll(keys);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Fragment getItem(int position) {
            return CollectFragment.newInstance(getKeyword(), mKeys.get(position));
        }

        @Override
        public int getItemPosition(@NonNull Object object) {
            if (!(object instanceof CollectFragment)) return POSITION_NONE;
            String key = ((CollectFragment) object).getSiteKey();
            int index = mKeys.indexOf(key);
            return index == -1 ? POSITION_NONE : index;
        }

        @Override
        public int getCount() {
            return mKeys.size();
        }
    }
}
