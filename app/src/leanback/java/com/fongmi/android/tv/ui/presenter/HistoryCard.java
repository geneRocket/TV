package com.fongmi.android.tv.ui.presenter;

import android.view.View;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.databinding.AdapterVodBinding;
import com.fongmi.android.tv.utils.ImgUtil;
import com.fongmi.android.tv.utils.ResUtil;

/** Shared by the home rail and full history grid. Other poster cards stay unchanged. */
public final class HistoryCard {
    private final AdapterVodBinding binding;

    public HistoryCard(AdapterVodBinding binding) {
        this.binding = binding;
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
        binding.watchProgress.getBackground().setLevel(visible ? percent * 100 : 0);
        binding.watchProgress.setVisibility(visible ? View.VISIBLE : View.GONE);
        ImgUtil.loadVod(item.getVodName(), item.getVodPic(), binding.image);
    }
}
