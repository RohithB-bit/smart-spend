package com.example.smartspend.lab;

import com.example.smartspend.firebase.BudgetThreshold;

/** A two-message replay in a single account and period. Amounts are integer paise. */
final class Verification {
    static long parseRupees(String input) {
        String amount = input.trim();
        if (!amount.matches("[0-9]{1,8}(\\.[0-9]{1,2})?")) return -1;
        return new java.math.BigDecimal(amount).movePointRight(2).longValueExact();
    }
    enum Answer { UNKNOWN, REPEAT, DISTINCT }
    enum Status { CLEAR, REPEAT, DISTINCT, UNCERTAIN, REVIEW }
    static String reference(String text) {
        return DebitEvidence.reference(text);
    }
    record Decision(Status status, long low, long high, int certainBand, int possibleBand) {
        boolean askNow() { return status == Status.UNCERTAIN && certainBand != possibleBand; }
    }
    private static int band(long total, long limit) {
        return BudgetThreshold.next(total / 100.0, limit / 100.0, 0);
    }
    static Decision assess(long start, long limit, String first, String second, Answer reply) {
        if (start < 0 || limit <= 0) throw new IllegalArgumentException("Invalid budget");
        var a = DebitEvidence.parse(first);
        var b = DebitEvidence.parse(second);
        if (a.state()==DebitEvidence.State.REVIEW || b.state()==DebitEvidence.State.REVIEW)
            return new Decision(Status.REVIEW,0,0,0,0);
        long low = start + a.paise();
        if (low < start || Long.MAX_VALUE - low < b.paise())
            return new Decision(Status.REVIEW,0,0,0,0);
        long high = low + b.paise();
        Status status = Status.CLEAR;
        if (a.paise()>0 && b.paise()>0) {
            String x=reference(first), y=reference(second);
            boolean known = !x.isEmpty() && !y.isEmpty();
            if (known && x.equals(y) && a.paise()!=b.paise())
                return new Decision(Status.REVIEW,0,0,0,0);
            if (a.paise()==b.paise()) {
                if (known) status = x.equals(y) ? Status.REPEAT : Status.DISTINCT;
                else if (reply==Answer.REPEAT) status=Status.REPEAT;
                else if (reply==Answer.DISTINCT) status=Status.DISTINCT;
                else status=Status.UNCERTAIN;
            }
        }
        if (status==Status.REPEAT) high=low;
        else if (status!=Status.UNCERTAIN) low=high;
        return new Decision(status,low,high,band(low,limit),band(high,limit));
    }
}
