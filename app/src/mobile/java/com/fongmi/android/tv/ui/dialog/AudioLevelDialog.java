package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.Setting;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Live adjustment of the shared player volume and loudness settings. */
public final class AudioLevelDialog {
    private AudioLevelDialog() {}

    public static void show(Context context, boolean loudness) {
        int current = loudness ? Math.max(0, Setting.getLoudness()) : Math.round(Setting.getVolumeScale() * 100);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * context.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding / 2, padding, 0);
        TextView value = new TextView(context);
        SeekBar slider = new SeekBar(context);
        slider.setMax(loudness ? Math.max(5000, current) : 100);
        slider.setProgress(current);
        value.setText(Integer.toString(current));
        content.addView(value);
        content.addView(slider);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                value.setText(Integer.toString(progress));
                if (!fromUser) return;
                if (loudness) Setting.putLoudness(progress);
                else Setting.putVolumeScale(progress / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        new MaterialAlertDialogBuilder(context).setTitle(loudness ? R.string.play_loudness : R.string.play_volume)
                .setView(content).setPositiveButton(android.R.string.ok, null).show();
    }
}
