package com.fongmi.android.tv.ui.custom;

import android.app.AlertDialog;
import android.widget.TextView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.PlaybackMarkers;
import com.fongmi.android.tv.player.vod.VodPlaybackFlow;

import java.util.function.Supplier;

/** Shared marker gestures and series settings for TV and touch controls. */
public final class VodMarkerControls {
    private final Supplier<History> history;
    private final PlaybackController players;
    private final VodPlaybackFlow flow;
    private final Runnable save, interaction;

    public VodMarkerControls(Supplier<History> history, PlaybackController players, VodPlaybackFlow flow,
                             Runnable save, Runnable interaction) {
        this.history = history;
        this.players = players;
        this.flow = flow;
        this.save = save;
        this.interaction = interaction;
    }

    public void bind(TextView view, boolean opening) {
        view.setOnClickListener(v -> {
            long position = players.getPosition(), duration = players.getDuration();
            long value = opening ? PlaybackMarkers.openingAt(position, duration) : PlaybackMarkers.endingAt(position, duration);
            if (value != PlaybackMarkers.INVALID) set(view, opening, value);
        });
        view.setOnLongClickListener(v -> {
            History item = history.get();
            if (item == null) return false;
            long generation = flow.requestGeneration();
            boolean disabled = flow.skipDisabled(opening);
            String[] options = {view.getContext().getString(disabled ? R.string.skip_enable_episode : R.string.skip_disable_episode),
                    view.getContext().getString(R.string.skip_clear_series)};
            new AlertDialog.Builder(view.getContext()).setTitle(opening ? R.string.play_op : R.string.play_ed)
                    .setItems(options, (dialog, index) -> {
                        if (history.get() != item || !flow.acceptsRequest(generation)) return;
                        if (index == 1) set(view, opening, 0);
                        else {
                            flow.setSkipDisabled(opening, !disabled);
                            interaction.run();
                        }
                    }).show();
            return true;
        });
    }

    public boolean adjust(TextView view, boolean opening, int delta) {
        History item = history.get();
        if (item == null) return false;
        long value = opening ? item.getOpening() : item.getEnding();
        long next = delta < 0 ? Math.max(0, value + delta) : Math.min(players.getDuration() / 2, value + delta);
        if (delta < 0 ? next >= value : next <= value) return false;
        set(view, opening, next);
        return true;
    }

    private void set(TextView view, boolean opening, long value) {
        History item = history.get();
        if (item == null) return;
        flow.setSkipDisabled(opening, false);
        if (opening) item.setOpening(value);
        else item.setEnding(value);
        save.run();
        if (value == 0) view.setText(opening ? R.string.play_op : R.string.play_ed);
        else view.setText(players.stringToTime(value));
        interaction.run();
    }
}
