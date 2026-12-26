package com.fongmi.android.tv.ui.dialog;

import android.view.LayoutInflater;

import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;

import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.databinding.DialogDanmuAlphaBinding;
import com.fongmi.android.tv.impl.DanmuAlphaCallback;
import com.fongmi.android.tv.utils.KeyUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class DanmuAlphaDialog {

    private final DialogDanmuAlphaBinding binding;
    private final DanmuAlphaCallback callback;
    private final AlertDialog dialog;

    public static DanmuAlphaDialog create(FragmentActivity activity) {
        return new DanmuAlphaDialog(activity);
    }

    public DanmuAlphaDialog(FragmentActivity activity) {
        this.callback = (DanmuAlphaCallback) activity;
        this.binding = DialogDanmuAlphaBinding.inflate(LayoutInflater.from(activity));
        this.dialog = new MaterialAlertDialogBuilder(activity).setView(binding.getRoot()).create();
    }

    public void show() {
        initDialog();
        initView();
        initEvent();
    }

    private void initDialog() {
        if (dialog.getWindow() != null) dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.show();
    }

    private void initView() {
        float clamped = Setting.clampSliderValue(Setting.getDanmuAlpha(), binding.slider.getValueFrom(), binding.slider.getValueTo(), binding.slider.getStepSize());
        binding.slider.setValue(clamped);
    }

    private void initEvent() {
        binding.slider.addOnChangeListener((slider, value, fromUser) -> callback.setDanmuAlpha((int) value));
        binding.slider.setOnKeyListener((view, keyCode, event) -> {
            boolean enter = KeyUtil.isEnterKey(event);
            if (enter) dialog.dismiss();
            return enter;
        });
    }
}
