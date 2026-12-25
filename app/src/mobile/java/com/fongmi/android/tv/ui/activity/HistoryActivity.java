package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.ui.dialog.LibrarySearchDialog;
import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.repository.VodEntryResolver;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.databinding.ActivityHistoryBinding;
import com.fongmi.android.tv.event.RefreshEvent;
import com.fongmi.android.tv.ui.adapter.HistoryAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.dialog.SyncDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.List;

public class HistoryActivity extends BaseActivity implements HistoryAdapter.OnClickListener {

    private ActivityHistoryBinding mBinding;
    private HistoryAdapter mAdapter;
    private int mHistoryRequestId;
    private final VodEntryResolver mEntryResolver = new VodEntryResolver(() -> !isFinishing() && !isDestroyed());

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, HistoryActivity.class));
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityHistoryBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        mBinding.progress.setEmptyText(R.string.empty_history);
        mBinding.progress.showProgress();
        setRecyclerView();
        getHistory();
    }

    @Override
    protected void initEvent() {
        mBinding.sync.setOnClickListener(this::onSync);
        mBinding.librarySearch.setOnClickListener(view -> {
            if (mAdapter.isDelete()) mAdapter.setDelete(false);
            LibrarySearchDialog.history(this, mAdapter.snapshot(), this::onItemClick);
        });
        mBinding.delete.setOnClickListener(this::onDelete);
    }

    private void setRecyclerView() {
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.getItemAnimator().setChangeDuration(0);
        mBinding.recycler.setLayoutManager(new GridLayoutManager(this, Product.getColumn(this)));
        mBinding.recycler.setAdapter(mAdapter = new HistoryAdapter(this));
        mAdapter.setSize(Product.getSpec(getActivity()));
    }

    private void getHistory() {
        int requestId = ++mHistoryRequestId;
        App.execute(() -> {
            List<History> items = HistoryRepository.get().loaded();
            App.post(() -> {
                if (isFinishing() || isDestroyed() || requestId != mHistoryRequestId) return;
                mAdapter.addAll(items);
                updateViews();
            });
        });
    }

    private void updateViews() {
        int count = mAdapter.getItemCount();
        mBinding.librarySearch.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        mBinding.delete.setVisibility(count > 0 ? View.VISIBLE : View.GONE);
        mBinding.progress.showContent(true, count);
    }

    private void onSync(View view) {
        SyncDialog.create().history().show(this);
    }

    private void onDelete(View view) {
        if (mAdapter.isDelete()) {
            new MaterialAlertDialogBuilder(this).setTitle(R.string.dialog_delete_record).setMessage(R.string.dialog_delete_history).setNegativeButton(R.string.dialog_negative, null).setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                mHistoryRequestId++;
                mAdapter.clear();
                updateViews();
                App.execute(HistoryRepository.get().prepareDeleteLoaded());
            }).show();
        } else if (mAdapter.getItemCount() > 0) {
            mAdapter.setDelete(true);
        } else {
            mBinding.delete.setVisibility(View.GONE);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefreshEvent(RefreshEvent event) {
        if (event.getType().equals(RefreshEvent.Type.HISTORY)) getHistory();
    }

    @Override
    public void onItemClick(History item) {
        mEntryResolver.open(item.getCid(), item.getSiteKey(),
                () -> VideoActivity.start(this, item.getSiteKey(), item.getVodId(), item.getVodName(), item.getVodPic()),
                () -> CollectActivity.start(this, item.getVodName()), Notify::show);
    }

    @Override
    protected void onPause() {
        mEntryResolver.cancel();
        super.onPause();
    }

    @Override
    public void onItemDelete(History item) {
        mHistoryRequestId++;
        mAdapter.remove(item);
        App.execute(() -> HistoryRepository.get().delete(item));
        if (mAdapter.getItemCount() == 0) mAdapter.setDelete(false);
        updateViews();
    }

    @Override
    public boolean onLongClick() {
        mAdapter.setDelete(!mAdapter.isDelete());
        return true;
    }

    @Override
    public void onBackPressed() {
        if (mAdapter.isDelete()) mAdapter.setDelete(false);
        else super.onBackPressed();
    }
}
