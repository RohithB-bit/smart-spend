package com.example.smartspend.utils;

import android.content.Context;
import android.content.SharedPreferences;
import com.example.smartspend.firebase.BudgetThreshold;
import com.example.smartspend.notifications.SmsNotificationManager;

public final class BudgetNudgeHelper {
    private BudgetNudgeHelper() {}

    // The child is already on the sending device. No carrier or self-SMS required.
    public static synchronized void notifyChild(Context context, String uid, String period,
                                                 long start, double spent, double limit) {
        if (context == null || !SmsNotificationManager.hasNotificationPermission(context)) return;
        SharedPreferences prefs = context.getSharedPreferences("smartspend_nudges" + Constants.DEMO_RUN,
                Context.MODE_PRIVATE);
        String key = uid + "_" + period;
        int last = prefs.getLong(key, -1) == start ? prefs.getInt(key + "_level", 0) : 0;
        int level = BudgetThreshold.next(spent, limit, last);
        if (level == 0) return;
        String status = level == 100 ? "Budget exhausted" : "80% of budget reached";
        SmsNotificationManager.showLocalNotification(context, String.format(java.util.Locale.US,
                "%s. You spent Rs.%.2f of Rs.%.2f.", status, spent, limit));
        prefs.edit().putLong(key, start).putInt(key + "_level", level).apply();
    }
}
