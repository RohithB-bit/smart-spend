package com.example.smartspend.lab;

import com.example.smartspend.firebase.BudgetThreshold;
import java.util.HashMap;
import java.util.Map;

/** One account and budget period per instance. No message text is retained. */
final class PaymentStream {
    enum Outcome { COUNTED, DUPLICATE, IGNORED, REVIEW }
    record Result(Outcome outcome, long total, int newAlert) {}
    private final Map<String, Long> posted = new HashMap<>();
    private final long limit;
    private long total;
    private int lastAlert;

    PaymentStream(long start, long limit) {
        if (start < 0 || limit <= 0) throw new IllegalArgumentException();
        this.limit = limit;
        total = start;
        lastAlert = threshold();
    }
    private int threshold() {
        return BudgetThreshold.next(total / 100.0,limit / 100.0,lastAlert);
    }
    Result accept(String body) {
        var evidence = DebitEvidence.parse(body);
        if (evidence.state() == DebitEvidence.State.IGNORE)
            return new Result(Outcome.IGNORED,total,0);
        String ref = Verification.reference(body);
        long amount = evidence.paise();
        if (evidence.state() != DebitEvidence.State.DEBIT || ref.isEmpty()
                || amount > Long.MAX_VALUE - total)
            return new Result(Outcome.REVIEW,total,0);
        Long prior = posted.get(ref);
        if (prior != null)
            return new Result(prior == amount ? Outcome.DUPLICATE : Outcome.REVIEW,total,0);
        posted.put(ref,amount);
        total += amount;
        int alert = threshold();
        if (alert != 0) lastAlert = alert;
        return new Result(Outcome.COUNTED,total,alert);
    }
}
