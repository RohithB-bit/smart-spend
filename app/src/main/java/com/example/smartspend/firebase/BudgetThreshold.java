package com.example.smartspend.firebase;

public final class BudgetThreshold {
    private BudgetThreshold() {}

    // Compare in paise so a total like 0.1 + 0.7 reaches 80% of one rupee.
    public static int next(double spent, double limit, int previous) {
        long total = Math.round(spent * 100);
        long budget = Math.round(limit * 100);
        if (budget <= 0 || previous >= 100) return 0;
        if (total >= budget) return 100;
        if (previous < 80 && total >= Math.ceil(budget * 0.8)) return 80;
        return 0;
    }
}
