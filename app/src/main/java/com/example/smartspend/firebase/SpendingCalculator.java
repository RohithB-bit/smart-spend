package com.example.smartspend.firebase;

import android.content.Context;
import android.util.Log;
import com.example.smartspend.utils.BudgetNudgeHelper;
import com.example.smartspend.models.Alert;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.DateUtils;
import com.google.firebase.firestore.DocumentSnapshot;

public class SpendingCalculator {
    private static final String TAG = "SpendingCalculator";

    public interface OnCalculationCallback {
        void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded);
        void onError(String message);
    }

    public interface OnAlertTriggeredCallback {
        void onAlertProcessed(boolean sent, String message);
    }

    public static void calculateSpending(String childId, SpendingLimit limit, OnCalculationCallback callback) {
        if (limit == null) {
            callback.onError("No spending limit configured.");
            return;
        }

        long currentTime = System.currentTimeMillis();
        String period = limit.getLimitPeriod();

        if (SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period)) {
            long startOfToday = DateUtils.getStartOfDay(currentTime);
            FirebaseHelper.getInstance().getRecentTransactions(childId, 1, task -> {
                if (task.isSuccessful() && task.getResult() != null && !task.getResult().isEmpty()) {
                    SpendTransaction latestTodayTx = null;
                    long latestTime = -1L;

                    for (DocumentSnapshot doc : task.getResult().getDocuments()) {
                        SpendTransaction tx = doc.toObject(SpendTransaction.class);
                        long txTime = extractTimestamp(doc);
                        if (tx != null && txTime >= startOfToday && txTime > latestTime) {
                            latestTime = txTime;
                            latestTodayTx = tx;
                        }
                    }

                    double amount = (latestTodayTx != null) ? latestTodayTx.getAmount() : 0.0;
                    boolean exceeded = amount > limit.getLimitAmount();
                    double diff = exceeded ? (amount - limit.getLimitAmount()) : (limit.getLimitAmount() - amount);
                    callback.onCalculated(amount, limit.getLimitAmount(), diff, exceeded);
                } else {
                    callback.onCalculated(0.0, limit.getLimitAmount(), limit.getLimitAmount(), false);
                }
            });
            return;
        }

        long periodStart = getPeriodStartTime(period, currentTime);

        FirebaseHelper.getInstance().getTransactionsInDateRange(childId, periodStart, currentTime, task -> {
            if (task.isSuccessful() && task.getResult() != null) {
                double total = 0.0;
                for (DocumentSnapshot doc : task.getResult().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    long txTime = extractTimestamp(doc);
                    if (tx != null && txTime >= periodStart && txTime <= currentTime) {
                        total += tx.getAmount();
                    }
                }

                boolean exceeded = total > limit.getLimitAmount();
                double diff = exceeded ? (total - limit.getLimitAmount()) : (limit.getLimitAmount() - total);
                callback.onCalculated(total, limit.getLimitAmount(), diff, exceeded);
            } else {
                callback.onError(task.getException() != null ? task.getException().getMessage() : "Failed to calculate spending.");
            }
        });
    }

    public static void checkAndTriggerAlert(Context context, String childId, String childName, String parentId,
                                            String parentPhone, SpendingLimit limit,
                                            OnAlertTriggeredCallback callback) {
        if (limit == null || parentPhone == null || parentPhone.isEmpty()) {
            if (callback != null) callback.onAlertProcessed(false, "Invalid limit or parent phone.");
            return;
        }

        calculateSpending(childId, limit, new OnCalculationCallback() {
            @Override
            public void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded) {
                if (!isExceeded) {
                    boolean isPerTx = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(limit.getLimitPeriod());
                    if (!isPerTx && context != null && limitAmount > 0 && (totalSpent / limitAmount) >= 0.80) {
                        long periodStart = getPeriodStartTime(limit.getLimitPeriod(), System.currentTimeMillis());
                        BudgetNudgeHelper.show80PercentWarning(context, periodStart, totalSpent, limitAmount, remainingOrExcess);
                    }
                    if (callback != null) callback.onAlertProcessed(false, "Spending is within approved limit.");
                    return;
                }

                long currentTime = System.currentTimeMillis();
                long periodStart = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(limit.getLimitPeriod())
                        ? (currentTime - 60000)
                        : getPeriodStartTime(limit.getLimitPeriod(), currentTime);

                FirebaseHelper.getInstance().checkDuplicateAlert(childId, periodStart, task -> {
                    if (task.isSuccessful() && task.getResult() != null && !task.getResult().isEmpty()) {
                        Log.d(TAG, "Duplicate alert prevented for child " + childId);
                        if (callback != null) callback.onAlertProcessed(false, "Alert already recorded for this period.");
                    } else {
                        Alert alert = new Alert(
                                null,
                                childId,
                                childName,
                                parentId,
                                parentPhone,
                                limitAmount,
                                totalSpent,
                                remainingOrExcess,
                                limit.getLimitPeriod(),
                                Alert.STATUS_SENT,
                                currentTime
                        );

                        FirebaseHelper.getInstance().saveAlert(alert, saveTask -> {
                            if (saveTask.isSuccessful()) {
                                SmsNotificationManager.dispatchAlertSms(context, alert);
                                if (callback != null) callback.onAlertProcessed(true, "SMS alert sent to parent.");
                            } else {
                                if (callback != null) callback.onAlertProcessed(false, "Failed to record alert in database.");
                            }
                        });
                    }
                });
            }

            @Override
            public void onError(String message) {
                if (callback != null) callback.onAlertProcessed(false, message);
            }
        });
    }

    public static void checkAndTriggerAlert(String childId, String childName, String parentId,
                                            String parentPhone, SpendingLimit limit,
                                            OnAlertTriggeredCallback callback) {
        checkAndTriggerAlert(null, childId, childName, parentId, parentPhone, limit, callback);
    }

    private static long getPeriodStartTime(String period, long currentTime) {
        if (SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period)) {
            return DateUtils.getStartOfWeek(currentTime);
        } else if (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)) {
            return DateUtils.getStartOfMonth(currentTime);
        }
        return DateUtils.getStartOfDay(currentTime);
    }

    private static long extractTimestamp(DocumentSnapshot doc) {
        Long ts = doc.getLong("timestamp");
        if (ts == null) ts = doc.getLong("createdAt");
        if (ts == null) ts = doc.getLong("date");
        return (ts != null) ? ts : 0L;
    }
}