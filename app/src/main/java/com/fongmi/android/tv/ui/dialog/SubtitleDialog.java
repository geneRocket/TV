package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.accessibility.CaptioningManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.media3.ui.SubtitleView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.databinding.DialogSubtitleBinding;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.utils.ResUtil;
import com.github.bassaer.library.MDColor;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.color.MaterialColors;

public final class SubtitleDialog extends BaseDialog {

    private DialogSubtitleBinding binding;
    private SubtitleView subtitleView;
    private PlaybackController player;
    private SearchSubtitleDialog.Listener listener;
    private boolean full;
    private String name;

    public static SubtitleDialog create() {
        return new SubtitleDialog();
    }

    public SubtitleDialog view(SubtitleView subtitleView) {
        this.subtitleView = subtitleView;
        return this;
    }

    public SubtitleDialog player(PlaybackController player) {
        this.player = player;
        return this;
    }

    public SubtitleDialog listener(SearchSubtitleDialog.Listener listener) {
        this.listener = listener;
        return this;
    }

    public SubtitleDialog full(boolean full) {
        this.full = full;
        return this;
    }

    public SubtitleDialog name(String name) {
        this.name = name;
        return this;
    }

    public void show(FragmentActivity activity) {
        // Allow search dialog to open even if this dialog is present
        show(activity.getSupportFragmentManager(), null);
    }

    @Override
    protected boolean transparent() {
        return full;
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = DialogSubtitleBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initView() {
        if (subtitleView == null) { dismiss(); return; }
        int tint = full ? MDColor.WHITE : MaterialColors.getColor(binding.search, androidx.appcompat.R.attr.colorControlNormal);
        for (int i = 0; i < binding.iconRow.getChildCount(); i++) {
            View child = binding.iconRow.getChildAt(i);
            if (child instanceof ImageView) ((ImageView) child).getDrawable().mutate().setTint(tint);
        }
        for (int i = 0; i < binding.delayRow.getChildCount(); i++) {
            View child = binding.delayRow.getChildAt(i);
            if (child instanceof TextView) ((TextView) child).setTextColor(tint);
        }
        boolean showDelay = player != null && player.supportsSubtitleDelay();
        binding.delayRow.setVisibility(showDelay ? View.VISIBLE : View.GONE);
        if (showDelay) updateDelayText(player.getSubtitleDelay());
    }

    @Override
    protected void initEvent() {
        binding.up.setOnClickListener(this::onUp);
        binding.down.setOnClickListener(this::onDown);
        binding.large.setOnClickListener(this::onLarge);
        binding.small.setOnClickListener(this::onSmall);
        binding.reset.setOnClickListener(this::onReset);
        binding.search.setOnClickListener(this::onSearch);
        binding.delayMinus.setOnClickListener(v -> adjustDelay(-500));
        binding.delayPlus.setOnClickListener(v -> adjustDelay(500));
        binding.delayMinus.setOnLongClickListener(v -> { adjustDelay(-2000); return true; });
        binding.delayPlus.setOnLongClickListener(v -> { adjustDelay(2000); return true; });
        binding.delayValue.setOnClickListener(v -> {
            if (player == null || !player.supportsSubtitleDelay()) return;
            player.resetSubtitleDelay();
            updateDelayText(0L);
        });
    }

    private void adjustDelay(long deltaMs) {
        if (player == null || !player.supportsSubtitleDelay()) return;
        long next = player.addSubtitleDelay(deltaMs);
        updateDelayText(next);
    }

    private void updateDelayText(long delayMs) {
        binding.delayValue.setText(delayMs == 0 ? "0.0s" : String.format(java.util.Locale.US, "%+.1fs", delayMs / 1000.0));
    }

    private void onUp(View view) {
        float padding = currentPadding();
        padding = Math.min(padding + 0.01f, 0.5f);
        Setting.putSubtitleBottomPadding(padding);
        subtitleView.setBottomPaddingFraction(padding);
    }

    private void onDown(View view) {
        float padding = currentPadding();
        padding = Math.max(padding - 0.01f, 0f);
        Setting.putSubtitleBottomPadding(padding);
        subtitleView.setBottomPaddingFraction(padding);
    }

    private void onLarge(View view) {
        float size = currentTextSize();
        size = Math.min(size + 0.01f, 0.2f);
        Setting.putSubtitleTextSize(size);
        subtitleView.setFractionalTextSize(size);
    }

    private void onSmall(View view) {
        float size = currentTextSize();
        size = Math.max(size - 0.01f, 0.02f);
        Setting.putSubtitleTextSize(size);
        subtitleView.setFractionalTextSize(size);
    }

    private void onReset(View view) {
        Setting.putSubtitleTextSize(0);
        Setting.resetSubtitleBottomPadding();
        if (player != null && player.supportsSubtitleDelay()) {
            player.resetSubtitleDelay();
            updateDelayText(0L);
        }
        subtitleView.setUserDefaultTextSize();
        subtitleView.setBottomPaddingFraction(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION);
    }

    private float currentPadding() {
        return Setting.hasSubtitleBottomPadding() ? Setting.getSubtitleBottomPadding() : SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION;
    }

    private float currentTextSize() {
        float size = Setting.getSubtitleTextSize();
        if (size != 0) return size;
        CaptioningManager captions = (CaptioningManager) subtitleView.getContext().getSystemService(Context.CAPTIONING_SERVICE);
        float scale = captions != null && captions.isEnabled() ? captions.getFontScale() : 1f;
        return SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale;
    }

    private void onSearch(View view) {
        String videoTitle = "";
        // 优先使用传入的名称，其次从Activity的Intent中获取，最后使用Activity标题
        if (name != null && !name.isEmpty()) {
            videoTitle = name;
        } else if (getActivity() != null && getActivity().getIntent() != null) {
            // 尝试从Activity的Intent中获取name参数
            String intentName = getActivity().getIntent().getStringExtra("name");
            if (intentName != null && !intentName.isEmpty()) {
                videoTitle = intentName;
            } else if (getActivity().getTitle() != null && !getActivity().getTitle().toString().isEmpty()) {
                videoTitle = getActivity().getTitle().toString();
            }
        }
        SearchSubtitleDialog.create().title(videoTitle).listener(listener).show(getActivity());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (full) setDimAmount(0.5f);
        resize();
    }

    @Override public void onConfigurationChanged(@NonNull android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        resize();
    }

    private void resize() {
        if (getDialog() != null && getDialog().getWindow() != null) {
            int available = getResources().getDisplayMetrics().widthPixels - ResUtil.dp2px(16);
            getDialog().getWindow().setLayout(Math.max(1, Math.min(ResUtil.dp2px(304), available)), -1);
        }
    }
}
