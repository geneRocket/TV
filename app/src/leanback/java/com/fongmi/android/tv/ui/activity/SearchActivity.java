package com.fongmi.android.tv.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Hot;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Suggest;
import com.fongmi.android.tv.bean.SuggestTwo;
import com.fongmi.android.tv.databinding.ActivitySearchBinding;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.impl.SiteCallback;
import com.fongmi.android.tv.ui.adapter.RecordAdapter;
import com.fongmi.android.tv.ui.adapter.WordAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.ui.custom.CustomKeyboard;
import com.fongmi.android.tv.ui.custom.CustomTextListener;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.ui.dialog.SiteDialog;
import com.fongmi.android.tv.utils.KeyUtil;
import com.fongmi.android.tv.utils.SearchRecords;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Trans;
import com.google.common.net.HttpHeaders;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.Response;

public class SearchActivity extends BaseActivity implements WordAdapter.OnClickListener, RecordAdapter.OnClickListener, CustomKeyboard.Callback, SiteCallback {

    private static final String EXTRA_KEYWORD = "keyword";
    private static final String EXTRA_AUTO = "auto";
    private static final int SEARCH_HINT_TIMEOUT = 5000;
    private static final int SEARCH_DEBOUNCE_MS = 800;

    private ActivitySearchBinding mBinding;
    private RecordAdapter mRecordAdapter;
    private WordAdapter mWordAdapter;
    private final Runnable mFocusTask = this::focusDefaultSearchAction;
    private final Runnable mAutoSearchTask = this::onSearch;
    private volatile Call mHotCall;
    private volatile Call mSuggestOneCall;
    private volatile Call mSuggestTwoCall;
    private volatile String mSuggestKeyword = "";
    private String mLastSearchKeyword;
    private long mLastSearchAt;
    private final Runnable mSuggestTask = new Runnable() {
        @Override
        public void run() {
            if (TextUtils.isEmpty(mSuggestKeyword)) return;
            getSuggest(mSuggestKeyword);
        }
    };

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, SearchActivity.class));
    }

    public static void start(Activity activity, String keyword, boolean autoSearch) {
        Intent intent = new Intent(activity, SearchActivity.class);
        intent.putExtra(EXTRA_KEYWORD, keyword);
        intent.putExtra(EXTRA_AUTO, autoSearch);
        activity.startActivity(intent);
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivitySearchBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView() {
        CustomKeyboard.init(this, mBinding);
        setRecyclerView();
        getHot();
    }

    @Override
    protected void initEvent() {
        mBinding.keyword.setOnEditorActionListener((textView, actionId, event) -> {
            if (event != null) {
                int key = event.getKeyCode();
                if (key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) onSearch();
                return true;
            }
            if (actionId != EditorInfo.IME_ACTION_DONE && actionId != EditorInfo.IME_ACTION_SEARCH && actionId != EditorInfo.IME_ACTION_GO) return false;
            onSearch();
            return true;
        });
        mBinding.keyword.addTextChangedListener(new CustomTextListener() {
            @Override
            public void afterTextChanged(Editable s) {
                App.removeCallbacks(mAutoSearchTask);
                String keyword = SearchRecords.trimKeyword(s);
                if (keyword.isEmpty()) {
                    cancelSuggestTask();
                    mSuggestKeyword = "";
                    getHot();
                } else {
                    cancelHotRequest();
                    cancelSuggestTask();
                    cancelSuggestRequest();
                    mSuggestKeyword = keyword;
                    if (Setting.isIncognito()) {
                        mWordAdapter.clear();
                        return;
                    }
                    App.post(mSuggestTask, 250);
                }
            }
        });
        mBinding.mic.setListener(this, new CustomTextListener() {
            @Override
            public void onEndOfSpeech() {
                mBinding.keyword.requestFocus();
                mBinding.mic.stop();
            }

            @Override
            public void onResults(String result) {
                mBinding.keyword.setText(result);
                mBinding.keyword.setSelection(mBinding.keyword.length());
            }
        });
        initKeyword();
    }

    private void initKeyword() {
        String keyword = getIntent().getStringExtra(EXTRA_KEYWORD);
        boolean auto = getIntent().getBooleanExtra(EXTRA_AUTO, false);
        if (TextUtils.isEmpty(keyword)) return;
        mBinding.keyword.setText(keyword);
        mBinding.keyword.setSelection(mBinding.keyword.length());
        if (auto) App.post(mAutoSearchTask, 200);
    }

    private void setRecyclerView() {
        mBinding.wordRecycler.setHasFixedSize(true);
        mBinding.wordRecycler.setItemAnimator(null);
        mBinding.wordRecycler.setItemViewCacheSize(12);
        mBinding.wordRecycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        mBinding.wordRecycler.setAdapter(mWordAdapter = new WordAdapter(this));
        mBinding.recordRecycler.setHasFixedSize(true);
        mBinding.recordRecycler.setItemAnimator(null);
        mBinding.recordRecycler.setItemViewCacheSize(8);
        mBinding.recordRecycler.addItemDecoration(new SpaceItemDecoration(1, 16));
        mBinding.recordRecycler.setAdapter(mRecordAdapter = new RecordAdapter(this));
    }

    private void getHot() {
        cancelHotRequest();
        cancelSuggestRequest();
        mBinding.hint.setText(R.string.search_hot);
        List<String> items = Hot.get(Setting.getHot());
        mWordAdapter.addAll(items);
        if (!items.isEmpty()) return;
        mHotCall = OkHttp.client(SEARCH_HINT_TIMEOUT).newCall(new okhttp3.Request.Builder().url("https://api.web.360kan.com/v1/rank?cat=1").headers(Headers.of(HttpHeaders.REFERER, "https://www.360kan.com/rank/general")).build());
        mHotCall.enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response res = response) {
                    if (!isHotRequestValid(call) || res.body() == null) return;
                    List<String> remote = Hot.get(res.body().string());
                    App.post(() -> {
                        if (!isHotRequestValid(call) || isFinishing() || isDestroyed()) return;
                        mWordAdapter.addAll(remote);
                    });
                }
            }
        });
    }

    private void getSuggest(String text) {
        cancelSuggestRequest();
        if (Setting.isIncognito()) return;
        mBinding.hint.setText(R.string.search_suggest);
        mWordAdapter.addAll(Collections.emptyList());
        mSuggestOneCall = OkHttp.newCall(OkHttp.client(SEARCH_HINT_TIMEOUT), "https://tv.aiseet.atianqi.com/i-tvbin/qtv_video/search/get_search_smart_box?format=json&page_num=0&page_size=10&key=" + encodeKeyword(text));
        mSuggestOneCall.enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response res = response) {
                    if (!isSuggestRequestValid(call, text) || res.body() == null) return;
                    List<String> items = SuggestTwo.get(res.body().string());
                    App.post(() -> {
                        if (!isSuggestRequestValid(call, text) || isFinishing() || isDestroyed()) return;
                        mWordAdapter.appendAll(items);
                    });
                }
            }
        });
        mSuggestTwoCall = OkHttp.newCall(OkHttp.client(SEARCH_HINT_TIMEOUT), "https://suggest.video.iqiyi.com/?if=mobile&key=" + encodeKeyword(text));
        mSuggestTwoCall.enqueue(new Callback() {
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                try (Response res = response) {
                    if (!isSuggestRequestValid(call, text) || res.body() == null) return;
                    List<String> items = Suggest.get(res.body().string());
                    App.post(() -> {
                        if (!isSuggestRequestValid(call, text) || isFinishing() || isDestroyed()) return;
                        mWordAdapter.appendAll(items);
                    });
                }
            }
        });
    }

    private String encodeKeyword(String text) {
        try {
            return URLEncoder.encode(Trans.z2p(text), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void cancelSuggestTask() {
        App.removeCallbacks(mSuggestTask);
    }

    private void cancelSuggestRequest() {
        if (mSuggestOneCall != null) mSuggestOneCall.cancel();
        if (mSuggestTwoCall != null) mSuggestTwoCall.cancel();
        mSuggestOneCall = null;
        mSuggestTwoCall = null;
    }

    private void cancelHotRequest() {
        if (mHotCall != null) mHotCall.cancel();
        mHotCall = null;
    }

    private String getKeyword() {
        return SearchRecords.trimKeyword(mBinding.keyword.getText());
    }

    private boolean isSuggestRequestValid(Call call, String requestKeyword) {
        boolean currentCall = call == mSuggestOneCall || call == mSuggestTwoCall;
        return currentCall && !Setting.isIncognito() && requestKeyword.equals(mSuggestKeyword);
    }

    private boolean isHotRequestValid(Call call) {
        return call == mHotCall && TextUtils.isEmpty(mSuggestKeyword);
    }

    @Override
    public void onItemClick(String text) {
        mBinding.keyword.setText(text);
        onSearch();
    }

    @Override
    public void onDataChanged(int size) {
        boolean refocusKeyword = size == 0 && mBinding.recordLayout.hasFocus();
        mBinding.recordLayout.setVisibility(size == 0 ? View.GONE : View.VISIBLE);
        mBinding.mic.setNextFocusLeftId(size == 0 ? mBinding.mic.getId() : mBinding.recordRecycler.getId());
        if (refocusKeyword) mBinding.keyword.requestFocus();
    }

    @Override
    public void onSearch() {
        App.removeCallbacks(mAutoSearchTask);
        if (isFinishing() || isDestroyed()) return;
        String keyword = getKeyword();
        mBinding.keyword.setSelection(mBinding.keyword.length());
        Util.hideKeyboard(mBinding.keyword);
        if (TextUtils.isEmpty(keyword)) return;
        if (isDuplicateSearch(keyword)) return;
        cancelHotRequest();
        cancelSuggestTask();
        cancelSuggestRequest();
        CollectActivity.start(this, keyword);
        if (Setting.isIncognito()) return;
        App.post(() -> {
            if (!Setting.isIncognito() && !isFinishing() && !isDestroyed()) mRecordAdapter.add(keyword);
        }, 250);
    }

    private boolean isDuplicateSearch(String keyword) {
        long now = SystemClock.elapsedRealtime();
        if (keyword.equals(mLastSearchKeyword) && now - mLastSearchAt < SEARCH_DEBOUNCE_MS) return true;
        mLastSearchKeyword = keyword;
        mLastSearchAt = now;
        return false;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) App.removeCallbacks(mFocusTask);
        if (KeyUtil.isMenuKey(event)) {
            if (!event.isCanceled()) showDialog();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void showDialog() {
        SiteDialog.create(this).search().show();
    }

    @Override
    public void onRemote() {
        PushActivity.start(this, 1);
    }

    @Override
    public void setSite(Site item) {
    }

    @Override
    public void onChanged() {
    }

    @Override
    protected void onPause() {
        App.removeCallbacks(mFocusTask);
        App.removeCallbacks(mAutoSearchTask);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Returning from results starts a new interaction, even for the same query.
        mLastSearchKeyword = null;
        if (Setting.isIncognito() && !TextUtils.isEmpty(getKeyword())) {
            cancelSuggestTask();
            cancelSuggestRequest();
            mWordAdapter.clear();
        }
        App.post(mFocusTask, 100);
    }

    private void focusDefaultSearchAction() {
        if (isFinishing() || isDestroyed()) return;
        if (!TextUtils.isEmpty(getKeyword()) || mRecordAdapter.getItemCount() == 0) {
            mBinding.keyword.requestFocus();
            return;
        }
        RecyclerView.ViewHolder holder = mBinding.recordRecycler.findViewHolderForAdapterPosition(0);
        if (holder != null) holder.itemView.requestFocus();
        else mBinding.recordRecycler.requestFocus();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cancelHotRequest();
        cancelSuggestTask();
        cancelSuggestRequest();
        mBinding.mic.release();
    }
}
