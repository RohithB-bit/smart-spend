package com.example.smartspend.adapters;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.models.Category;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.utils.DateUtils;
import com.example.smartspend.utils.DashboardMoney;

import java.util.ArrayList;
import java.util.List;

public class TransactionAdapter extends RecyclerView.Adapter<TransactionAdapter.ViewHolder> {
    private List<SpendTransaction> transactionList = new ArrayList<>();
    private final OnItemClickListener listener;
    private final boolean compact;

    public interface OnItemClickListener {
        void onItemClick(SpendTransaction transaction);
    }

    public TransactionAdapter(OnItemClickListener listener) {
        this(listener, false);
    }

    public TransactionAdapter(OnItemClickListener listener, boolean compact) {
        this.compact = compact;
        this.listener = listener;
    }

    public void setTransactions(List<SpendTransaction> list) {
        this.transactionList = (list != null) ? list : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_transaction, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        SpendTransaction tx = transactionList.get(position);
        String note = tx.getDescription() == null ? "" : tx.getDescription().trim();
        String category = tx.getCategory();
        holder.tvCategory.setText(note.isEmpty() ? category : note);
        holder.tvDescription.setText(category);
        holder.tvDescription.setVisibility(compact || note.isEmpty() || note.equalsIgnoreCase(category) ? View.GONE : View.VISIBLE);
        holder.tvCategory.setContentDescription(note.isEmpty() ? category : note + ", " + category);
        long when = tx.getTransactionDate();
        long today = DateUtils.getStartOfDay(System.currentTimeMillis());
        java.util.Calendar yesterday = java.util.Calendar.getInstance();
        yesterday.setTimeInMillis(today);
        yesterday.add(java.util.Calendar.DATE, -1);
        long day = DateUtils.getStartOfDay(when);
        String date = day == today ? "Today" : day == yesterday.getTimeInMillis() ? "Yesterday" : DateUtils.formatDate(when);
        holder.tvDateTime.setText(date + ", " + DateUtils.formatTime(when));
        holder.tvAmount.setText(DashboardMoney.format(-tx.getAmount()));

        int icon = Category.getCategoryIcon(category);
        int art = icon == R.drawable.ic_food ? R.drawable.clay_food
                : icon == R.drawable.ic_shopping ? R.drawable.clay_shopping
                : icon == R.drawable.ic_education ? R.drawable.clay_education
                : icon == R.drawable.ic_travel ? R.drawable.clay_travel
                : icon == R.drawable.ic_entertainment ? R.drawable.clay_entertainment : icon;
        if (note.toLowerCase(java.util.Locale.ROOT).contains("print shop")) art = R.drawable.clay_printer;
        holder.ivCategoryIcon.setImageResource(art);
        holder.ivCategoryIcon.clearColorFilter();
        if (art == icon) holder.ivCategoryIcon.setColorFilter(ContextCompat.getColor(
                holder.itemView.getContext(), Category.getCategoryColor(category)));

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) listener.onItemClick(tx);
        });
    }

    @Override
    public int getItemCount() {
        return transactionList.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivCategoryIcon;
        final TextView tvCategory;
        final TextView tvDescription;
        final TextView tvDateTime;
        final TextView tvAmount;

        ViewHolder(View itemView) {
            super(itemView);
            ivCategoryIcon = itemView.findViewById(R.id.ivCategoryIcon);
            tvCategory = itemView.findViewById(R.id.tvCategory);
            tvDescription = itemView.findViewById(R.id.tvDescription);
            tvDateTime = itemView.findViewById(R.id.tvDateTime);
            tvAmount = itemView.findViewById(R.id.tvAmount);
        }
    }
}
