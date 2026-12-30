package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.databinding.AdapterVodBinding;
import com.fongmi.android.tv.model.HistoryPosters;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

public class HistoryAdapter extends RecyclerView.Adapter<HistoryAdapter.ViewHolder> {

    private final OnClickListener mListener;
    private final List<History> mItems;
    private int width, height;
    private boolean delete;

    private final HistoryPosters posters = new HistoryPosters();

    public void cancelPosters() {
        posters.cancel();
    }

    public HistoryAdapter(OnClickListener listener) {
        this.mListener = listener;
        this.mItems = new ArrayList<>();
    }

    public interface OnClickListener {

        void onItemClick(History item);

        void onItemDelete(History item);

        boolean onLongClick();
    }

    public void setSize(int[] size) {
        this.width = size[0];
        this.height = size[1];
    }

    public boolean isDelete() {
        return delete;
    }

    public void setDelete(boolean delete) {
        this.delete = delete;
        notifyItemRangeChanged(0, mItems.size());
    }

    public List<History> snapshot() {
        return new ArrayList<>(mItems);
    }

    public void addAll(List<History> items) {
        DiffUtil.DiffResult result = DiffUtil.calculateDiff(diffCallback(mItems, items));
        mItems.clear();
        mItems.addAll(items);
        result.dispatchUpdatesTo(this);
    }

    static DiffUtil.Callback diffCallback(List<History> before, List<History> items) {
        return new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return before.size();
            }

            @Override
            public int getNewListSize() {
                return items.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                return before.get(oldItemPosition).getCid() == items.get(newItemPosition).getCid()
                        && before.get(oldItemPosition).getKey().equals(items.get(newItemPosition).getKey());
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                return before.get(oldItemPosition).equals(items.get(newItemPosition));
            }
        };
    }

    public void clear() {
        mItems.clear();
        setDelete(false);
        notifyDataSetChanged();
    }

    public void remove(History item) {
        int index = mItems.indexOf(item);
        if (index == -1) return;
        mItems.remove(index);
        notifyItemRemoved(index);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ViewHolder holder = new ViewHolder(AdapterVodBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        holder.binding.getRoot().getLayoutParams().width = width;
        holder.binding.getRoot().getLayoutParams().height = height;
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        History item = mItems.get(position);
        holder.binding.name.setText(item.getVodName());
        holder.binding.site.setText(item.getSiteName());
        holder.binding.site.setVisibility(item.getSiteVisible());
        String remark = item.progressRemark();
        String base = remark.isEmpty() ? "" : ResUtil.getString(R.string.vod_last, remark);
        String label = item.formatProgressLabel(base, ResUtil.getString(R.string.vod_finished));
        holder.binding.remark.setText(label);
        holder.binding.remark.setVisibility(delete || label.isEmpty() ? View.GONE : View.VISIBLE);
        holder.binding.delete.setVisibility(delete ? View.VISIBLE : View.GONE);
        int percent = item.getProgressPercent();
        boolean visible = !delete && percent > 0;
        holder.binding.watchProgress.getBackground().setLevel(visible ? percent * 100 : 0);
        holder.binding.watchProgress.setVisibility(visible ? View.VISIBLE : View.GONE);
        posters.bind(item, holder.binding.image);
        setClickListener(holder);
    }

    private void setClickListener(@NonNull ViewHolder holder) {
        View root = holder.binding.getRoot();
        root.setOnLongClickListener(view -> mListener.onLongClick());
        root.setOnClickListener(view -> {
            int index = holder.getBindingAdapterPosition();
            if (index == RecyclerView.NO_POSITION) return;
            History item = mItems.get(index);
            if (isDelete()) mListener.onItemDelete(item);
            else mListener.onItemClick(item);
        });
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        super.onViewRecycled(holder);
        posters.unbind(holder.binding.image);
    }

    static class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterVodBinding binding;

        ViewHolder(@NonNull AdapterVodBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
