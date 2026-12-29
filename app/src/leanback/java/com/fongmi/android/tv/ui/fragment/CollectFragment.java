package com.fongmi.android.tv.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.ItemBridgeAdapter;
import androidx.leanback.widget.ListRow;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentVodBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.ui.activity.CollectActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.activity.VodActivity;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.base.VodDiff;
import com.fongmi.android.tv.ui.custom.CustomRowPresenter;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.ui.custom.CustomSelector;
import com.fongmi.android.tv.ui.presenter.VodPresenter;
import com.fongmi.android.tv.utils.PaginationState;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class CollectFragment extends BaseFragment implements CustomScroller.Callback, VodPresenter.OnClickListener {

    private FragmentVodBinding mBinding;
    private ArrayObjectAdapter mAdapter;
    private ArrayObjectAdapter mLast;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private String mKeyword;
    private String mPageToken;
    private String mSiteKey;

    public static CollectFragment newInstance(String keyword, String siteKey) {
        Bundle args = new Bundle();
        args.putString("keyword", keyword);
        args.putString("siteKey", siteKey);
        CollectFragment fragment = new CollectFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private String getKeyword() {
        return mKeyword = mKeyword == null ? Objects.toString(getArguments() == null ? null : getArguments().getString("keyword"), "") : mKeyword;
    }

    public String getSiteKey() {
        return mSiteKey = mSiteKey == null ? Objects.toString(getArguments() == null ? null : getArguments().getString("siteKey"), "") : mSiteKey;
    }

    private Collect getCollect() {
        if (!(getActivity() instanceof CollectActivity)) return null;
        return ((CollectActivity) getActivity()).getCollect(getSiteKey());
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentVodBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        setRecyclerView();
        setViewModel();
    }

    private void setRecyclerView() {
        CustomSelector selector = new CustomSelector();
        selector.addPresenter(ListRow.class, new CustomRowPresenter(16), VodPresenter.class);
        mBinding.recycler.setAdapter(new ItemBridgeAdapter(mAdapter = new ArrayObjectAdapter(selector)));
        mBinding.recycler.setSaveEnabled(false);
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setItemAnimator(null);
        mBinding.recycler.setItemViewCacheSize(20);
        mBinding.recycler.setHeader(getActivity().findViewById(R.id.result), getActivity().findViewById(R.id.recycler));
        mBinding.recycler.addOnScrollListener(mScroller = new CustomScroller(this));
        mBinding.recycler.setVerticalSpacing(ResUtil.dp2px(16));
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.result().observe(getViewLifecycleOwner(), result -> {
            if (!isCurrentResult(result) || mPageToken == null
                    || !mPageToken.equals(result.getRequestToken())) return;
            mPageToken = null;
            if (result.isRequestFailed()) {
                mScroller.restore(Math.max(1, mScroller.getPage() - 1), true);
                com.fongmi.android.tv.utils.Notify.show(R.string.vod_load_failed);
                return;
            }
            Collect collect = getCollect();
            List<Vod> items = PaginationState.newItems(collect.getList(), result.getList(), Vod::getVodId);
            // Some Spiders ignore the requested page and keep returning page one.
            PaginationState next = PaginationState.complete(mScroller.getPage(), result.getPageCount(), items.size(), false);
            mScroller.restore(next.getPage(), next.canLoadMore());
            savePagination(collect, mScroller, result.getPageCount());
            if (items.isEmpty()) return;
            collect.getList().addAll(items);
            addVideo(items);
            syncAllCollect(items);
            if (getActivity() instanceof CollectActivity) ((CollectActivity) getActivity()).loadPosters(items);
        });
    }

    private boolean isCurrentResult(Result result) {
        return result != null
                && getKeyword().trim().equals(result.getKeyword())
                && getCollect() != null
                && getCollect().getSite().getKey().equals(result.getKey());
    }

    @Override
    protected void initData() {
        syncRows();
    }

    private boolean checkLastSize(List<Vod> items) {
        if (mLast == null || items.size() == 0) return false;
        int column = Product.getColumn();
        int size = column - mLast.size();
        if (size == 0) return false;
        int count = Math.min(size, items.size());
        mLast.addAll(mLast.size(), new ArrayList<>(items.subList(0, count)));
        addVideo(new ArrayList<>(items.subList(count, items.size())));
        return true;
    }

    public void addVideo(List<Vod> items) {
        addRows(items);
    }

    public void refreshPosters(java.util.Set<Vod> changed) {
        if (!isViewReady() || mAdapter == null) return;
        for (int i = 0; i < mAdapter.size(); i++) {
            ArrayObjectAdapter row = (ArrayObjectAdapter) ((ListRow) mAdapter.get(i)).getAdapter();
            for (int j = 0; j < row.size(); j++) {
                if (changed.contains(row.get(j))) row.notifyArrayItemRangeChanged(j, 1);
            }
        }
    }

    public void appendRows(List<Vod> items) {
        if (!isViewReady() || mAdapter == null || getCollect() == null) return;
        if ("all".equals(getSiteKey())) {
            updateRows(new ArrayList<>(getCollect().getList()));
        } else {
            if (items.isEmpty()) return;
            addRows(items);
        }
    }

    private void updateRows(List<Vod> items) {
        if (!isViewReady() || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) return;
        int column = Product.getColumn();
        int rowCount = (int) Math.ceil((double) items.size() / column);
        if (rowCount == 0) mLast = null;
        while (mAdapter.size() > rowCount) {
            Object item = mAdapter.get(mAdapter.size() - 1);
            if (item != null) mAdapter.remove(item);
            else break;
        }
        for (int i = 0; i < rowCount; i++) {
            int start = i * column;
            int end = Math.min(start + column, items.size());
            List<Vod> subList = new ArrayList<>(items.subList(start, end));
            if (i < mAdapter.size()) {
                ArrayObjectAdapter adapter = (ArrayObjectAdapter) ((ListRow) mAdapter.get(i)).getAdapter();
                if (adapter != null) adapter.setItems(subList, VodDiff.ITEM);
                if (i == rowCount - 1) mLast = adapter;
            } else {
                mLast = new ArrayObjectAdapter(new VodPresenter(this));
                mLast.setItems(subList, VodDiff.ITEM);
                mAdapter.add(new ListRow(mLast));
            }
        }
    }

    private void addRows(List<Vod> items) {
        if (!isViewReady() || checkLastSize(items) || getActivity() == null || getActivity().isFinishing() || getActivity().isDestroyed()) return;
        List<ListRow> rows = new ArrayList<>();
        int column = Product.getColumn();
        for (int i = 0; i < items.size(); i += column) {
            int end = Math.min(i + column, items.size());
            mLast = new ArrayObjectAdapter(new VodPresenter(this));
            mLast.setItems(new ArrayList<>(items.subList(i, end)), null);
            rows.add(new ListRow(mLast));
        }
        mAdapter.addAll(mAdapter.size(), rows);
    }

    static void savePagination(Collect collect, CustomScroller scroller, int pageCount) {
        collect.setPage(scroller.getPage());
        collect.setPageCount(scroller.isDisable() ? scroller.getPage() : pageCount);
    }

    private void syncRows() {
        if (mAdapter == null || mAdapter.size() > 0 || getCollect() == null) return;
        mScroller.restore(getCollect().getPage(), true);
        if ("all".equals(getSiteKey())) mScroller.restore(1, false);
        else mScroller.setEnable(getCollect().getPageCount());
        if ("all".equals(getSiteKey())) {
            appendRows(Collections.emptyList());
        } else {
            addRows(new ArrayList<>(getCollect().getList()));
        }
    }

    private boolean isViewReady() {
        return isAdded() && getView() != null;
    }

    private void syncAllCollect(List<Vod> items) {
        if (items.isEmpty()) return;
        if (!(getActivity() instanceof CollectActivity)) return;
        if ("all".equals(getSiteKey())) return;
        ((CollectActivity) getActivity()).appendAllCollect(items);
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isFolder()) VodActivity.start(getActivity(), item.getSiteKey(), Result.folder(item));
        else VideoActivity.collect(getActivity(), item.getSiteKey(), item.getVodId(), item.getVodName(), item.getVodPic());
    }

    @Override
    public boolean onLongClick(Vod item) {
        return false;
    }

    @Override
    public void onLoadMore(String page) {
        if (mPageToken != null || !isViewReady() || getCollect() == null || "all".equals(getSiteKey())) return;
        mPageToken = com.fongmi.android.tv.model.SearchRequestToken.next("collect-page");
        mScroller.setLoading(true);
        mViewModel.searchContent(getCollect().getSite(), getKeyword(), page, mPageToken);
    }

    @Override
    public void onDestroyView() {
        String token = mPageToken;
        mPageToken = null;
        if (token != null) mViewModel.cancelSearchPage(token);
        if (mBinding != null && mScroller != null) mBinding.recycler.removeOnScrollListener(mScroller);
        mLast = null;
        mAdapter = null;
        mScroller = null;
        mBinding = null;
        super.onDestroyView();
    }

    @Override
    public void onResume() {
        super.onResume();
        syncRows();
    }
}
