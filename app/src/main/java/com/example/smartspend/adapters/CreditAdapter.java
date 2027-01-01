package com.example.smartspend.adapters;

import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.RecyclerView;
import com.example.smartspend.R;
import com.example.smartspend.models.CreditHistory.Row;
import com.example.smartspend.utils.DashboardMoney;
import com.example.smartspend.utils.DateUtils;
import java.util.List;
import java.util.function.Consumer;

public final class CreditAdapter extends RecyclerView.Adapter<CreditAdapter.Holder> {
    private final Consumer<String> review;
    private List<Row> rows=java.util.Collections.emptyList();
    public CreditAdapter(Consumer<String> review){ this.review=review; }
    public void update(List<Row> data){ rows=data; notifyDataSetChanged(); }
    public static String money(long paise){ return DashboardMoney.format(paise/100.0); }
    @Override public int getItemCount(){ return rows.size(); }
    static final class Holder extends RecyclerView.ViewHolder {
        final TextView title,amount,date,detail;
        final ImageView icon;
        Holder(View view){
            super(view);
            title=view.findViewById(R.id.tvCategory);
            amount=view.findViewById(R.id.tvAmount);
            date=view.findViewById(R.id.tvDateTime);
            detail=view.findViewById(R.id.tvDescription);
            icon=view.findViewById(R.id.ivCategoryIcon);
            detail.setMaxLines(3);
        }
    }
    @Override public Holder onCreateViewHolder(ViewGroup parent,int type){
        return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_transaction,parent,false));
    }
    @Override public void onBindViewHolder(Holder h,int position){
        Row row=rows.get(position);
        var context=h.itemView.getContext();
        boolean pending=row.pending()>0;
        int color=context.getColor(pending?R.color.smartspend_warning:R.color.smartspend_success);
        h.title.setText(row.title());
        h.date.setText(DateUtils.formatDateTime(row.received()));
        h.amount.setText("+"+money(row.total()));
        h.amount.setTextColor(color);
        h.icon.setImageResource(pending?R.drawable.ic_warning:R.drawable.ic_check_circle);
        h.icon.setColorFilter(color);
        boolean split=row.repaid()>0 && row.income()>0;
        h.detail.setVisibility(pending || split?View.VISIBLE:View.GONE);
        h.detail.setText(pending?"Tap to review":money(row.repaid())+" repaid · "+money(row.income())+" income");
        h.itemView.setOnClickListener(v->{
            if(pending) { review.accept(row.id()); return; }
            new AlertDialog.Builder(context).setTitle(row.title())
                    .setMessage(DateUtils.formatDateTime(row.received())+"\n\nReceived   "+money(row.total())+
                        "\nRepayment   "+money(row.repaid())+"\nExternal income   "+money(row.income())+
                        "\n\nYour approved budget stays unchanged.")
                    .setPositiveButton("Close",null).show();
        });
    }
}
