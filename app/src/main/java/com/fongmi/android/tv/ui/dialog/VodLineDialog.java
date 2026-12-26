package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;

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
        boolean single = current.getEpisodes().size() == 1;
        for (Flag flag : health.sortFlags(site, flags)) {
            if (flag == null || flag.equals(current) || flag.isActivated()) continue;
            if (VodSourceMatcher.canResume(flag, episode, single)) choices.add(flag);
        }
        choices.add(0, current);
        String[] labels = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            Flag flag = choices.get(i);
            labels[i] = flag.getShow() + " · " + status(activity, health, site, flag.getFlag());
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(choices.size() == 1 ? activity.getString(R.string.vod_line_only)
                        : activity.getString(R.string.vod_line) + " · " + episode)
                .setSingleChoiceItems(labels, 0, (d, index) -> {
                    d.dismiss();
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
