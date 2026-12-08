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

import java.util.ArrayList;
import java.util.List;

public class TransactionAdapter extends RecyclerView.Adapter<TransactionAdapter.ViewHolder> {
    private List<SpendTransaction> transactionList = new ArrayList<>();
    private final OnItemClickListener listener;

    public interface OnItemClickListener {
        void onItemClick(SpendTransaction transaction);
    }

    public TransactionAdapter(OnItemClickListener listener) {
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
        holder.tvCategory.setText(tx.getCategory());
        holder.tvDescription.setText(tx.getDescription() != null && !tx.getDescription().isEmpty() ? tx.getDescription() : tx.getCategory());
        holder.tvDateTime.setText(DateUtils.formatDateTime(tx.getTransactionDate()));
        holder.tvAmount.setText(String.format("- ₹%.2f", tx.getAmount()));

        int iconRes = Category.getCategoryIcon(tx.getCategory());
        int colorRes = Category.getCategoryColor(tx.getCategory());

        holder.ivCategoryIcon.setImageResource(iconRes);
        holder.ivCategoryIcon.setColorFilter(ContextCompat.getColor(holder.itemView.getContext(), colorRes));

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
