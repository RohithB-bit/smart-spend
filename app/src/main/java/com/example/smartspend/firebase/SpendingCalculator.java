package com.example.smartspend.firebase;

import android.content.Context;
import android.util.Log;

import com.example.smartspend.models.Alert;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.DateUtils;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.QuerySnapshot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
        long periodStart;

        String period = limit.getLimitPeriod();
        if (SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period)) {
            // For per-transaction, get the latest transaction
            FirebaseHelper.getInstance().getRecentTransactions(childId, 1, task -> {
                if (task.isSuccessful() && task.getResult() != null && !task.getResult().isEmpty()) {
                    DocumentSnapshot doc = task.getResult().getDocuments().get(0);
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    double amount = (tx != null) ? tx.getAmount() : 0.0;
                    boolean exceeded = amount > limit.getLimitAmount();
                    double diff = exceeded ? (amount - limit.getLimitAmount()) : (limit.getLimitAmount() - amount);
                    callback.onCalculated(amount, limit.getLimitAmount(), diff, exceeded);
                } else {
                    callback.onCalculated(0.0, limit.getLimitAmount(), limit.getLimitAmount(), false);
                }
            });
            return;
        } else if (SpendingLimit.PERIOD_DAILY.equalsIgnoreCase(period)) {
            periodStart = DateUtils.getStartOfDay(currentTime);
        } else if (SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period)) {
            periodStart = DateUtils.getStartOfWeek(currentTime);
        } else if (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)) {
            periodStart = DateUtils.getStartOfMonth(currentTime);
        } else {
            periodStart = DateUtils.getStartOfDay(currentTime);
        }

        FirebaseHelper.getInstance().getTransactionsInDateRange(childId, periodStart, currentTime, task -> {
            if (task.isSuccessful() && task.getResult() != null) {
                double total = 0.0;
                for (DocumentSnapshot doc : task.getResult().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    if (tx != null) {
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
                    if (callback != null) callback.onAlertProcessed(false, "Spending is within approved limit.");
                    return;
                }

                // Check for duplicate alert in the current window to prevent spamming
                long currentTime = System.currentTimeMillis();
                long periodStart = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(limit.getLimitPeriod())
                        ? (currentTime - 60000) // 1 minute window for per-tx
                        : DateUtils.getStartOfDay(currentTime);

                FirebaseHelper.getInstance().checkDuplicateAlert(childId, periodStart, task -> {
                    if (task.isSuccessful() && task.getResult() != null && !task.getResult().isEmpty()) {
                        // Duplicate alert already recorded in this period
                        Log.d(TAG, "Duplicate alert prevented for child " + childId);
                        if (callback != null) callback.onAlertProcessed(false, "Alert already recorded for this period.");
                    } else {
                        // Create and record alert in Firestore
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
                                // Invoke direct SMS Notification Manager via SmsManager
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
}
