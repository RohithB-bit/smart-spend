package com.example.smartspend.firebase;

import java.util.HashMap;
import java.util.Map;

/** Unresolved credits remain visible across budget periods, separate from confirmed income. */
public final class PendingCredits {
    public static final String FIELD = "practicePendingCredits";
    public record Entry(long amount, long received) {
        public Map<String,Long> fields() {
            Map<String,Long> row=new HashMap<>();
            row.put("amount",amount);
            row.put("received",received);
            return row;
        }
    }
    public static Map<String,Entry> read(Object data, Repayments resolved) {
        Map<String,Entry> result=new HashMap<>();
        if(data instanceof Map<?,?> rows) for(var item:rows.entrySet()) {
            if(item.getKey() instanceof String id && id.matches("sms_[0-9a-f]{64}") && !resolved.used(id)
                    && item.getValue() instanceof Map<?,?> row
                    && row.get("amount") instanceof Long amount && amount>0 && amount<=9999999999L
                    && row.get("received") instanceof Long received && received>0)
                result.put(id,new Entry(amount,received));
        }
        return result;
    }
    public record Summary(int count,long amount) {}
    public static Summary summary(Object data,Object ledger) {
        var open=read(data,new Repayments(ledger));
        long sum=0;
        for(Entry credit:open.values()) sum+=credit.amount();
        return new Summary(open.size(),sum);
    }
}
