package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.Html;
import android.view.View;
import android.widget.TextView;

import androidx.lifecycle.ViewModelProvider;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.ActivityDetailBinding;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.ui.adapter.EpisodeAdapter;
import com.fongmi.android.tv.ui.adapter.FlagAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.base.ViewType;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.ui.presenter.VodEpisodeSelection;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.TaskScope;
import com.fongmi.android.tv.utils.ThreadPools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class DetailActivity extends BaseActivity implements FlagAdapter.OnClickListener, EpisodeAdapter.OnClickListener {

    private static final String HISTORY_TASK = "history";

    private final VodEpisodeSelection mSelection = new VodEpisodeSelection();
    private final TaskScope mTasks = new TaskScope(ThreadPools.newSingle("detail-history"), AppTaskScheduler.get(),
            error -> ThreadPools.log(error, "Detail history load failed."));

    private ActivityDetailBinding mBinding;
    private EpisodeAdapter mEpisodeAdapter;
    private SiteViewModel mViewModel;
    private FlagAdapter mFlagAdapter;

    public static void start(Activity activity, String key, String id, String name) {
        start(activity, key, id, name, null, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic) {
        start(activity, key, id, name, pic, null);
    }

    public static void start(Activity activity, String key, String id, String name, String pic, String mark) {
        Intent intent = new Intent(activity, DetailActivity.class);
        intent.putExtra("mark", mark);
        intent.putExtra("name", name);
        intent.putExtra("pic", pic);
        intent.putExtra("key", key);
        intent.putExtra("id", id);
        activity.startActivity(intent);
    }

    private String getName() {
        return getIntent().getStringExtra("name");
    }

    private String getPic() {
        return getIntent().getStringExtra("pic");
    }

    private String getMark() {
        return getIntent().getStringExtra("mark");
    }

    private String getKey() {
        return getIntent().getStringExtra("key");
    }

    private String getId() {
        return getIntent().getStringExtra("id");
    }

    private int getSiteCid() {
        return VodConfig.siteCid(getKey(), VodConfig.getCid());
    }

    private Site getSite() {
        return VodConfig.get().getSite(getKey());
    }

    private Flag getFlag() {
        return mSelection.flag();
    }

    private Episode getEpisode() {
        return mEpisodeAdapter.getActivated();
    }

    private boolean isFromCollect() {
        return getCallingActivity() != null && getCallingActivity().getShortClassName().contains(CollectActivity.class.getSimpleName());
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityDetailBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        mBinding.progressLayout.showProgress();
        setRecyclerView();
        setViewModel();
        getDetail();
    }

    @Override
    protected void initEvent() {
    }

    private void setRecyclerView() {
        mBinding.flag.setHasFixedSize(true);
        mBinding.flag.setItemAnimator(null);
        mBinding.flag.addItemDecoration(new SpaceItemDecoration(8));
        mBinding.flag.setAdapter(mFlagAdapter = new FlagAdapter(this));
        mBinding.episode.setHasFixedSize(true);
        mBinding.episode.setItemAnimator(null);
        mBinding.episode.setAdapter(mEpisodeAdapter = new EpisodeAdapter(this, ViewType.VERT));
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class);
        mViewModel.result().observe(this, this::setDetail);
    }

    private void getDetail() {
        mTasks.cancel(HISTORY_TASK);
        mViewModel.detailContent(getKey(), getId());
    }

    private void setDetail(Result result) {
        if (isFinishing() || isDestroyed()) return;
        if (result.getList().isEmpty()) setEmpty();
        else setDetail(result.getList().get(0));
        Notify.show(result.getMsg());
    }

    private void setEmpty() {
        mTasks.cancel(HISTORY_TASK);
        if (isFromCollect()) {
            finish();
        } else {
            showEmpty();
        }
    }

    private void showEmpty() {
        mBinding.progressLayout.showEmpty();
    }

    private void setDetail(Vod item) {
        mBinding.progressLayout.showContent();
        mBinding.name.setText(item.getVodName(getName()));
        setText(mBinding.site, R.string.detail_site, getSite().getName());
        setText(mBinding.content, 0, Html.fromHtml(item.getVodContent()).toString());
        setText(mBinding.director, R.string.detail_director, Html.fromHtml(item.getVodDirector()).toString());
        ImgUtil.rect(item.getVodName(), item.getVodPic(getPic()), getSite(), mBinding.pic);
        mBinding.flag.setVisibility(View.GONE);
        setEpisodeAdapter(Collections.emptyList());
        mSelection.detail(item);
        if (mSelection.flags().isEmpty()) {
            mTasks.cancel(HISTORY_TASK);
            mFlagAdapter.addAll(mSelection.flags());
            Notify.show(R.string.error_play_flag);
        } else {
            loadHistory(item);
        }
    }

    private void setText(TextView view, int resId, String text) {
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        view.setText(resId > 0 ? getString(resId, text) : text);
        view.setTag(text);
    }

    private void loadHistory(Vod item) {
        int cid = getSiteCid();
        String key = History.historyKey(getKey(), getId(), getName(), cid);
        String mark = getMark();
        Vod detail = copyForHistory(item, mSelection.flags());
        HistoryRepository repository = HistoryRepository.get();
        mTasks.submit(HISTORY_TASK, () -> repository.loadDetail(key, cid, detail, mark), Constant.TIMEOUT_VOD, history -> {
            if (isFinishing() || isDestroyed()) return;
            mFlagAdapter.addAll(mSelection.flags());
            mBinding.flag.setVisibility(View.VISIBLE);
            onItemClick(history.getFlag());
            if (history.isRevSort()) reverseEpisode(true);
        }, error -> repository.prepareDefault(key, cid, detail, 1, mark), null);
    }

    private static Vod copyForHistory(Vod item, List<Flag> playableFlags) {
        // Selection can change flag positions and reverse episode lists on the main thread.
        List<Flag> flags = new ArrayList<>(playableFlags.size());
        for (Flag flag : playableFlags) {
            Flag copy = new Flag();
            copy.setFlag(flag.getFlag());
            copy.setPosition(flag.getPosition());
            copy.getEpisodes().addAll(flag.getEpisodes());
            flags.add(copy);
        }
        Vod detail = new Vod();
        detail.setVodName(item.getVodName());
        detail.setVodPic(item.getVodPic());
        detail.setVodFlags(flags);
        return detail;
    }

    private void reverseEpisode(boolean scroll) {
        mSelection.reverseEpisodes();
        setEpisodeAdapter(getFlag().getEpisodes());
        if (scroll) mBinding.episode.scrollToPosition(mEpisodeAdapter.getPosition());
    }

    private void setEpisodeAdapter(List<Episode> items) {
        mBinding.episode.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        mEpisodeAdapter.addAll(items);
    }

    @Override
    public void onItemClick(Flag item) {
        if (item.isActivated()) return;
        int previous = mSelection.flagIndex();
        if (!mSelection.selectFlag(item, true)) return;
        item = mSelection.flag();
        mFlagAdapter.selectionChanged(previous, mSelection.flagIndex());
        mBinding.flag.scrollToPosition(mFlagAdapter.getPosition());
        setEpisodeAdapter(item.getEpisodes());
    }

    @Override
    public void onItemClick(Episode item) {

    }

    @Override
    protected void onDestroy() {
        mTasks.close();
        super.onDestroy();
    }
}
