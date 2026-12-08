package com.example.smartspend.adapters;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.models.Alert;
import com.example.smartspend.utils.DateUtils;

import java.util.ArrayList;
import java.util.List;

public class AlertAdapter extends RecyclerView.Adapter<AlertAdapter.ViewHolder> {
    private List<Alert> alertList = new ArrayList<>();

    public void setAlerts(List<Alert> list) {
        this.alertList = (list != null) ? list : new ArrayList<>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_alert, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Alert alert = alertList.get(position);
        holder.tvAlertDate.setText(DateUtils.formatDate(alert.getCreatedAt()));
        holder.tvLimitAmount.setText(String.format("₹%.0f", alert.getLimitAmount()));
        holder.tvActualSpent.setText(String.format("₹%.0f", alert.getActualSpending()));
        holder.tvExcessAmount.setText(String.format("+₹%.0f", alert.getExcessAmount()));

        String statusText = "SMS Alert Sent to " + alert.getParentPhone();
        holder.tvAlertStatus.setText(statusText);
    }

    @Override
    public int getItemCount() {
        return alertList.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final TextView tvAlertDate;
        final TextView tvLimitAmount;
        final TextView tvActualSpent;
        final TextView tvExcessAmount;
        final TextView tvAlertStatus;

        ViewHolder(View itemView) {
            super(itemView);
            tvAlertDate = itemView.findViewById(R.id.tvAlertDate);
            tvLimitAmount = itemView.findViewById(R.id.tvLimitAmount);
            tvActualSpent = itemView.findViewById(R.id.tvActualSpent);
            tvExcessAmount = itemView.findViewById(R.id.tvExcessAmount);
            tvAlertStatus = itemView.findViewById(R.id.tvAlertStatus);
        }
    }
}
