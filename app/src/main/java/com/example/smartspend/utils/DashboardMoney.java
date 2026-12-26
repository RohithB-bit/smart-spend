package com.example.smartspend.utils;

import java.util.Locale;

public final class DashboardMoney {
    private DashboardMoney() {}

    public static String format(double value) {
        long paise = Math.round(Math.abs(value) * 100);
        String amount = String.format(Locale.US, "%,d", paise / 100);
        if (paise % 100 != 0) amount += String.format(Locale.US, ".%02d", paise % 100);
        return (value < 0 ? "−₹" : "₹") + amount;
    }

    public static int percent(double spent, double limit) {
        long budget = Math.round(limit * 100);
        long used = Math.round(spent * 100);
        if (budget <= 0 || used <= 0) return 0;
        return used >= budget ? 100 : (int) (used * 100 / budget);
    }
}
