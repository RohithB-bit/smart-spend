package com.example.smartspend.adapters;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.models.Category;

import java.util.List;

public class CategoryAdapter extends RecyclerView.Adapter<CategoryAdapter.ViewHolder> {
    private final List<Category> categories;
    private int selectedPosition = 0;
    private final OnCategorySelectedListener listener;

    public interface OnCategorySelectedListener {
        void onCategorySelected(Category category);
    }

    public CategoryAdapter(List<Category> categories, OnCategorySelectedListener listener) {
        this.categories = categories;
        this.listener = listener;
    }

    public Category getSelectedCategory() {
        if (selectedPosition >= 0 && selectedPosition < categories.size()) {
            return categories.get(selectedPosition);
        }
        return null;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_category, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Category cat = categories.get(position);
        holder.tvName.setText(cat.getName());
        holder.ivIcon.setImageResource(cat.getIconResId());

        // Dashboard tiles navigate. Only the expense picker retains a selection.
        boolean isSelected = listener == null && position == selectedPosition;
        holder.itemView.setSelected(isSelected);
        if (isSelected) {
            holder.flIconBg.setBackgroundResource(R.drawable.bg_chip_selected);
            holder.ivIcon.setColorFilter(ContextCompat.getColor(holder.itemView.getContext(), R.color.smartspend_white));
            holder.tvName.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.smartspend_primary));
        } else {
            int color = ContextCompat.getColor(holder.itemView.getContext(), cat.getColorResId());
            android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 30));
            holder.flIconBg.setBackground(circle);
            holder.ivIcon.setColorFilter(ContextCompat.getColor(holder.itemView.getContext(), cat.getColorResId()));
            holder.tvName.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.smartspend_text));
        }

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onCategorySelected(cat);
                return;
            }
            int pos = holder.getAdapterPosition();
            if (pos == RecyclerView.NO_POSITION || pos == selectedPosition) return;
            int prevPos = selectedPosition;
            selectedPosition = pos;
            notifyItemChanged(prevPos);
            notifyItemChanged(selectedPosition);
        });
    }

    @Override
    public int getItemCount() {
        return categories.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final FrameLayout flIconBg;
        final ImageView ivIcon;
        final TextView tvName;

        ViewHolder(View itemView) {
            super(itemView);
            flIconBg = itemView.findViewById(R.id.flIconBg);
            ivIcon = itemView.findViewById(R.id.ivCategoryIcon);
            tvName = itemView.findViewById(R.id.tvCategoryName);
        }
    }
}
