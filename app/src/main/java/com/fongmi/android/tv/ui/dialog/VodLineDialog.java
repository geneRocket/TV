package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.player.SourceHealthRegistry;
import com.fongmi.android.tv.player.vod.VodSourceMatcher;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class VodLineDialog {
    private AlertDialog active;

    public void dismiss() {
        if (active != null) active.dismiss();
        active = null;
    }

    public void show(Activity activity, String site, List<Flag> flags, Flag current,
                     String episode, Consumer<Flag> select) {
        if (activity.isFinishing() || activity.isDestroyed() || active != null) return;
        if (current == null || episode == null || episode.isEmpty()) {
            Notify.show(R.string.error_play_flag);
            return;
        }
        SourceHealthRegistry health = SourceHealthRegistry.get();
        List<Flag> choices = new ArrayList<>();
        for (Flag flag : health.sortFlags(site, flags)) {
            if (VodSourceMatcher.isAlternative(flag, current, episode)) choices.add(flag);
        }
        choices.add(0, current);
        BaseAdapter adapter = new BaseAdapter() {
            @Override public int getCount() { return choices.size(); }
            @Override public Flag getItem(int position) { return choices.get(position); }
            @Override public long getItemId(int position) { return position; }

            @Override
            public View getView(int position, View row, ViewGroup parent) {
                if (row == null) row = LayoutInflater.from(parent.getContext()).inflate(R.layout.adapter_vod_line, parent, false);
                Flag flag = getItem(position);
                TextView name = row.findViewById(R.id.lineName);
                TextView detail = row.findViewById(R.id.lineStatus);
                name.setText(flag.getShow());
                detail.setText(status(activity, health, site, flag.getFlag()));
                row.findViewById(R.id.lineCurrent).setVisibility(position == 0 ? View.VISIBLE : View.GONE);
                return row;
            }
        };
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(choices.size() == 1 ? activity.getString(R.string.vod_line_only)
                        : activity.getString(R.string.vod_line) + " · " + episode)
                .setAdapter(adapter, (d, index) -> {
                    if (index > 0 && !activity.isFinishing() && !activity.isDestroyed())
                        select.accept(choices.get(index));
                })
                .setNegativeButton(android.R.string.cancel, null).create();
        active = dialog;
        dialog.setOnDismissListener(d -> {
            if (active == dialog) active = null;
        });
        dialog.show();
    }

    private String status(Activity activity, SourceHealthRegistry health, String site, String line) {
        long cooldown = health.flagCooldownMs(site, line);
        if (cooldown > 0) return activity.getString(R.string.vod_line_cooldown, (cooldown + 59999) / 60000);
        String key = SourceHealthRegistry.flagKey(site, line);
        int failures = health.failures(key);
        if (failures > 0) return activity.getString(R.string.vod_line_failed, failures);
        long latency = health.latencyMs(key);
        return latency < 0 ? activity.getString(R.string.player_health_empty)
                : activity.getString(R.string.vod_line_cost, latency);
    }
}
