package com.example.smartspend.notifications;

import com.example.smartspend.firebase.BudgetThreshold;

final class ReviewPolicy {
    // Compare confirmed spending against the most we could spend if all pending debits are real.
    static int crossing(long spent,long limit,long pending) {
        if (spent < 0 || limit <= 0 || pending <= 0 || spent >= limit) return 0;
        int prior = BudgetThreshold.next(spent/100.0,limit/100.0,0);
        long high = spent + Math.min(limit-spent,pending);
        return BudgetThreshold.next(high/100.0,limit/100.0,prior);
    }
}
