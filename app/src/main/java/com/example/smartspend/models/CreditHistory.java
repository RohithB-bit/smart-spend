package com.example.smartspend.models;

import com.example.smartspend.firebase.PendingCredits;
import com.example.smartspend.firebase.Repayments;
import java.util.*;

/** A split payment is one receipt with two components. Amounts are in paise. */
public record CreditHistory(List<Row> rows,long income,long repaid,long pending) {
    public record Row(String id,long received,long income,long repaid,long pending) {
        public long total() { return income+repaid+pending; }
        public String title() {
            if (pending>0) return "Awaiting review";
            if (repaid==0) return "External income";
            return income>0 ? "Repayment + income" : "Repayment";
        }
    }
    public static CreditHistory read(Object ledger,Object open,Map<String,PendingCredits.Entry> local) {
        List<Row> rows=new ArrayList<>();
        long income=0,repaid=0,pending=0;
        if(ledger instanceof Map<?,?> data) for(var item:data.entrySet()) {
            if(!(item.getKey() instanceof String id) || !(item.getValue() instanceof Map<?,?> entry)
                    || !(entry.get("received") instanceof Long time) || time<=0) continue;
            long extra=entry.get("income") instanceof Long n ? n : 0;
            long returned=entry.get("paise") instanceof Long n ? n : 0;
            if(extra<0 || returned<0 || extra>9999999999L || returned>9999999999L
                    || extra+returned==0) continue;
            rows.add(new Row(id,time,extra,returned,0));
            income+=extra;
            repaid+=returned;
        }
        Repayments resolved=new Repayments(ledger);
        var waiting=PendingCredits.read(open,resolved);
        for(var item:local.entrySet()) {
            if(!resolved.used(item.getKey())) waiting.putIfAbsent(item.getKey(),item.getValue());
        }
        for(var item:waiting.entrySet()) {
            var credit=item.getValue();
            rows.add(new Row(item.getKey(),credit.received(),0,0,credit.amount()));
            pending+=credit.amount();
        }
        rows.sort(Comparator.comparingLong(Row::received).reversed().thenComparing(Row::id));
        return new CreditHistory(rows,income,repaid,pending);
    }
}
