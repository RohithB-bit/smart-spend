package com.example.smartspend.models;

import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.utils.DateUtils;
import java.util.*;

public final class ExpensePrivacy {
    private ExpensePrivacy() {}

    /** Return a separate object so the note never enters the Firestore payload. */
    public static SpendTransaction shared(SpendTransaction original,boolean hideCategory) {
        return new SpendTransaction(original.getTransactionId(),original.getChildId(),original.getAmount(),
                hideCategory ? "Private" : original.getCategory(),"",
                original.getTransactionDate(),original.getCreatedAt());
    }

    public record Day(long date,long gross,long net) {}
    public static List<Day> daily(List<SpendTransaction> expenses,Repayments repayments) {
        Map<Long,Day> totals=new TreeMap<>(Collections.reverseOrder());
        for(SpendTransaction item:expenses) {
            long day=DateUtils.getStartOfDay(item.getTransactionDate());
            long amount=Math.round(item.getAmount()*100);
            if(amount<=0) continue;
            long net=repayments.remaining(item.getTransactionId(),amount);
            Day prior=totals.getOrDefault(day,new Day(day,0,0));
            totals.put(day,new Day(day,prior.gross()+amount,prior.net()+net));
        }
        return new ArrayList<>(totals.values());
    }
}
