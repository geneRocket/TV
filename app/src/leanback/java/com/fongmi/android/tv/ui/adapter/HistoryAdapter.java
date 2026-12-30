package com.fongmi.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.Product;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.bean.Style;
import com.fongmi.android.tv.databinding.AdapterVodBinding;
import com.fongmi.android.tv.model.HistoryPosters;
import com.fongmi.android.tv.ui.presenter.HistoryCard;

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
        this.mItems = new ArrayList<>();
        this.mListener = listener;
        setLayoutSize();
    }

    private void setLayoutSize() {
        int[] spec = Product.getSpec(Style.rect());
        width = spec[0];
        height = spec[1];
    }

    public interface OnClickListener {

        void onItemClick(History item);

        void onItemDelete(History item);

        boolean onLongClick();
    }

    public boolean isDelete() {
        return delete;
    }

    public void setDelete(boolean delete) {
        if (this.delete == delete) return;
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
                History oldItem = before.get(oldItemPosition);
                History newItem = items.get(newItemPosition);
                return oldItem.getCid() == newItem.getCid() && oldItem.getKey().equals(newItem.getKey());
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

    public int delete(History item) {
        int index = mItems.indexOf(item);
        if (index == -1) return index;
        mItems.remove(index);
        notifyItemRemoved(index);
        return index;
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
        holder.card.bind(item, delete, posters);
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        super.onViewRecycled(holder);
        posters.unbind(holder.binding.image);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterVodBinding binding;
        private final HistoryCard card;

        public ViewHolder(@NonNull AdapterVodBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            this.card = new HistoryCard(binding);
            binding.getRoot().setOnFocusChangeListener((v, hasFocus) -> {
                binding.name.setSelected(hasFocus);
                binding.remark.setSelected(hasFocus);
            });
            itemView.setOnLongClickListener(view -> mListener.onLongClick());
            itemView.setOnClickListener(view -> {
                int index = getBindingAdapterPosition();
                if (index == RecyclerView.NO_POSITION) return;
                History item = mItems.get(index);
                if (isDelete()) mListener.onItemDelete(item);
                else mListener.onItemClick(item);
            });
        }
    }
}
