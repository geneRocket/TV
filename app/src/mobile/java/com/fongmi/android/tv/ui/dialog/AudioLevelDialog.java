package com.fongmi.android.tv.ui.dialog;

import android.content.Context;
import android.view.Gravity;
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
        int defaultValue = loudness ? Math.max(0, Setting.LOUDNESS_DEFAULT) : 100;
        int current = loudness ? Math.max(0, Setting.getLoudness()) : Math.round(Setting.getVolumeScale() * 100);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        float density = context.getResources().getDisplayMetrics().density;
        int padding = (int) (24 * density);
        content.setPadding(padding, padding / 2, padding, padding / 4);

        TextView value = new TextView(context);
        value.setGravity(Gravity.CENTER_HORIZONTAL);
        value.setTextSize(16f);
        value.setPadding(0, 0, 0, (int) (12 * density));
        value.setText(formatValue(current, loudness));

        SeekBar slider = new SeekBar(context);
        slider.setMax(loudness ? Math.max(5000, current) : 100);
        slider.setProgress(current);

        content.addView(value);
        content.addView(slider);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                value.setText(formatValue(progress, loudness));
                if (!fromUser) return;
                applyValue(progress, loudness);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });

        new MaterialAlertDialogBuilder(context)
                .setTitle(loudness ? R.string.play_loudness : R.string.play_volume)
                .setView(content)
                .setNeutralButton(R.string.subtitle_reset, (dialog, which) -> applyValue(defaultValue, loudness))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private static String formatValue(int progress, boolean loudness) {
        if (!loudness) return progress + "%";
        return progress == 0 ? "0" : String.valueOf(progress);
    }

    private static void applyValue(int progress, boolean loudness) {
        if (loudness) Setting.putLoudness(progress);
        else Setting.putVolumeScale(progress / 100f);
    }
}
