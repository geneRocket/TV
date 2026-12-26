package com.fongmi.android.tv.ui.dialog;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;

import androidx.appcompat.app.AlertDialog;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Keep;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;
import java.util.function.Consumer;

public final class LibrarySearchDialog {

    public static void keep(Activity activity, List<Keep> items, Consumer<Keep> open) {
        LibrarySearch<Keep> search = new LibrarySearch<>();
        for (Keep item : items) search.add(item, item.getVodName(), item.getSiteName(), null);
        show(activity, search, open);
    }

    public static void history(Activity activity, List<History> items, Consumer<History> open) {
        LibrarySearch<History> search = new LibrarySearch<>();
        String finished = activity.getString(R.string.vod_finished);
        for (History item : items) {
            String site = item.getSiteName();
            search.add(item, item.getVodName(), item.formatProgressLabel(site, finished), item.getVodRemarks());
        }
        show(activity, search, open);
    }

    private static <T> void show(Activity activity, LibrarySearch<T> search, Consumer<T> open) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity);
        View content = View.inflate(builder.getContext(), R.layout.dialog_library_search, null);
        EditText input = content.findViewById(R.id.query);
        ListView list = content.findViewById(R.id.results);
        list.setEmptyView(content.findViewById(R.id.noMatches));
        ArrayAdapter<LibrarySearch.Row<T>> adapter = new ArrayAdapter<>(builder.getContext(),
                android.R.layout.simple_list_item_1, search.find(""));
        list.setAdapter(adapter);
        AlertDialog dialog = builder.setView(content).setNegativeButton(android.R.string.cancel, null).create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            LibrarySearch.Row<T> row = adapter.getItem(position);
            if (row == null) return;
            dialog.dismiss();
            open.accept(row.item);
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                adapter.setNotifyOnChange(false);
                adapter.clear();
                adapter.addAll(search.find(s.toString()));
                adapter.notifyDataSetChanged();
                list.setSelection(0);
            }
        });
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH || adapter.isEmpty()) return false;
            list.requestFocus();
            list.setSelection(0);
            return false;
        });
        dialog.show();
        input.requestFocus();
    }
}
