package com.fongmi.android.tv.ui.presenter;

import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.databinding.AdapterVodBinding;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;

/** Shared by the home rail and full history grid. Other poster cards stay unchanged. */
public final class HistoryCard {
    private final AdapterVodBinding binding;
    private final LayerDrawable progress;

    public HistoryCard(AdapterVodBinding binding) {
        this.binding = binding;
        ColorDrawable track = new ColorDrawable(0x55FFFFFF);
        ColorDrawable fill = new ColorDrawable(binding.name.getContext().getColor(R.color.blue_500));
        progress = new LayerDrawable(new android.graphics.drawable.Drawable[]{
                track, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)
        });
        int height = Math.max(1, ResUtil.dp2px(3));
        for (int i = 0; i < progress.getNumberOfLayers(); i++) {
            progress.setLayerHeight(i, height);
            progress.setLayerGravity(i, Gravity.TOP | Gravity.FILL_HORIZONTAL);
        }
    }

    public void bind(History item, boolean delete) {
        binding.name.setText(item.getVodName());
        binding.site.setText(item.getSiteName());
        binding.site.setVisibility(item.getSiteVisible());
        binding.remark.setVisibility(delete ? View.GONE : View.VISIBLE);
        binding.delete.setVisibility(delete ? View.VISIBLE : View.GONE);
        binding.remark.setText(item.formatProgressLabel(ResUtil.getString(R.string.vod_last, item.getVodRemarks()),
                ResUtil.getString(R.string.vod_finished)));
        int percent = item.getProgressPercent();
        boolean visible = !delete && percent > 0;
        progress.setLevel(visible ? percent * 100 : 0);
        binding.name.setForeground(visible ? progress : null);
        ImgUtil.loadVod(item.getVodName(), item.getVodPic(), binding.image);
    }
}
