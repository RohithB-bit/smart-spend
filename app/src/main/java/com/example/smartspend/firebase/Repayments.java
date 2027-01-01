package com.example.smartspend.firebase;

import java.util.*;

/** One entry per credit. Offsets belong to the original debit, never the arrival day. */
public final class Repayments {
    public static final String FIELD="practiceRepayments";
    private final Map<String,Long> offsets=new HashMap<>();
    private final Set<String> used=new HashSet<>();
    public Repayments(Object field) {
        if (!(field instanceof Map<?,?> rows)) return;
        for(var row:rows.entrySet()) {
            if(!(row.getKey() instanceof String ref)) continue;
            used.add(ref);
            if(!(row.getValue() instanceof Map<?,?> value)
                    || !(value.get("debit") instanceof String debit)
                    || !(value.get("paise") instanceof Long amount)
                    || amount<=0 || amount>9999999999L) continue;
            offsets.merge(debit,amount,Long::sum);
        }
    }
    public boolean used(String ref) { return used.contains(ref); }
    public record Split(long repayment,long income) {}
    public Split split(String debit,long gross,long credit) {
        if(credit<=0 || gross<0) throw new IllegalArgumentException();
        long repayment=debit==null ? 0 : Math.min(remaining(debit,gross),credit);
        return new Split(repayment,credit-repayment);
    }
    public record Income(long total,int previous) {
        public int crossing(long added,long limit) {
            if(added<=0 || limit<=0 || previous>=100) return 0;
            long next=total+added;
            if(next>=limit) return 100;
            return previous<50 && next>=limit/2+limit%2 ? 50 : 0;
        }
    }
    public static Income income(Object field,long start,long end,String period) {
        long total=0;
        int previous=0;
        if(field instanceof Map<?,?> rows) for(Object item:rows.values()) {
            if(!(item instanceof Map<?,?> row) || !(row.get("received") instanceof Long time)
                    || time<start || time>end || !(row.get("income") instanceof Long amount) || amount<=0) continue;
            total+=amount;
            if(period.equals(row.get("period")) && row.get("incomeAlert") instanceof Number level)
                previous=Math.max(previous,level.intValue());
        }
        return new Income(total,previous);
    }
    public long remaining(String debit,long gross) {
        return Math.max(0,gross-offsets.getOrDefault(debit,0L));
    }
    public double net(String debit,double gross) {
        if (!offsets.containsKey(debit)) return gross;
        return remaining(debit,Math.round(gross*100))/100.0;
    }
    public boolean accepts(String credit,String debit,long amount,long gross,long received,long spent) {
        return !used(credit) && !credit.equals(debit) && amount>0 && amount<=remaining(debit,gross)
                && spent>0 && spent<=received;
    }
}
