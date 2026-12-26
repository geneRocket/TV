package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.player.PlaybackController;
import com.fongmi.android.tv.player.session.PlayerSession;
import com.fongmi.android.tv.utils.Notify;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.function.LongConsumer;

public final class SeekTimeDialog {
    private AlertDialog active;

    public void dismiss() {
        if (active != null) active.dismiss();
        active = null;
    }

    public void show(Activity activity, PlaybackController player, LongConsumer seek) {
        if (activity.isFinishing() || activity.isDestroyed() || active != null) return;
        PlayerSession session = player.session();
        long duration = player.getDuration();
        if (session == null || duration <= 0) {
            Notify.show(R.string.seek_unavailable);
            return;
        }
        long sessionId = session.state().getSessionId();
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity);
        EditText input = new EditText(builder.getContext());
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine();
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setHint("12345 → 1:23:45");
        String end = " / " + player.stringToTime(duration);
        String current = player.stringToTime(Math.max(0, player.getPosition())) + end;
        android.widget.FrameLayout container = new android.widget.FrameLayout(builder.getContext());
        int hPad = com.fongmi.android.tv.utils.ResUtil.dp2px(24);
        int tPad = com.fongmi.android.tv.utils.ResUtil.dp2px(8);
        container.setPadding(hPad, tPad, hPad, 0);
        container.addView(input, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = builder.setTitle(R.string.seek_time)
                .setMessage(current)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    if (!player.ownsSession(session, sessionId)) {
                        Notify.show(R.string.seek_unavailable);
                        return;
                    }
                    long target = SeekTime.parse(input.getText(), player.getDuration());
                    if (target >= 0) seek.accept(target);
                    else Notify.show(R.string.seek_invalid);
                }).create();
        active = dialog;
        dialog.setOnDismissListener(d -> {
            if (active == dialog) active = null;
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                long target = SeekTime.parse(s, duration);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(target >= 0);
                if (s.length() == 0) dialog.setMessage(current);
                else if (target < 0) dialog.setMessage(activity.getString(R.string.seek_invalid) + end);
                else dialog.setMessage(player.stringToTime(target) + end);
            }
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            if (SeekTime.parse(input.getText(), duration) >= 0)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        input.requestFocus();
    }
}
