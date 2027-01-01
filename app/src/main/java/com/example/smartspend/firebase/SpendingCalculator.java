package com.example.smartspend.firebase;

import android.content.Context;
import android.util.Log;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.BudgetNudgeHelper;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.FirebaseFirestore;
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
        default void onMonthSaved(long monthStart) {}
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

        FirebaseHelper.getInstance().getNetHistory(childId, task -> {
            if (task.isSuccessful() && task.getResult() != null) {
                // Reuse the existing child history. Only celebrate a completed month with a known limit.
                java.util.Calendar previous = java.util.Calendar.getInstance();
                previous.setTimeInMillis(periodStart);
                previous.add(java.util.Calendar.MONTH, -1);
                long previousStart = previous.getTimeInMillis();
                double previousSpent = 0;
                double total = 0.0;
                for (DocumentSnapshot doc : task.getResult().rows().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    long txTime = extractTimestamp(doc);
                    if (tx == null) continue;
                    double net=task.getResult().repayments().net(doc.getId(),tx.getAmount());
                    if (txTime >= periodStart && txTime <= currentTime) {
                        total += net;
                    } else if (txTime >= previousStart && txTime < periodStart) {
                        previousSpent += net;
                    }
                }

                total = Math.round(total * 100) / 100.0;
                boolean exceeded = total > limit.getLimitAmount();
                double diff = exceeded ? (total - limit.getLimitAmount()) : (limit.getLimitAmount() - total);
                callback.onCalculated(total, limit.getLimitAmount(), diff, exceeded);
                if (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)
                        && limit.getCreatedAt() > 0 && limit.getCreatedAt() < periodStart
                        && limit.getUpdatedAt() < periodStart && !task.getResult().rows().getMetadata().isFromCache()
                        && previousSpent > 0 && Math.round(previousSpent * 100) < Math.round(limit.amountAt(periodStart - 1) * 100)) {
                    callback.onMonthSaved(previousStart);
                }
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
                if (BudgetThreshold.next(totalSpent, limitAmount, 0) == 0) {
                    callback.onAlertProcessed(false, "Below 80%.");
                    return;
                }
                BudgetNudgeHelper.notifyChild(context, childId, limit.getLimitPeriod(),
                        getPeriodStartTime(limit.getLimitPeriod(), System.currentTimeMillis()), totalSpent, limitAmount);
                if (context == null || !SmsNotificationManager.hasSmsPermission(context)) {
                    callback.onAlertProcessed(false, "Allow SMS to send budget alerts.");
                    return;
                }
                long now = System.currentTimeMillis();
                String period = limit.getLimitPeriod();
                long start = getPeriodStartTime(period, now);
                // Per-transaction budgets use the largest threshold seen today.
                String key = "budget" + period.replace(" ", "");
                FirebaseFirestore db = FirebaseHelper.getInstance().getDb();
                DocumentReference user = db.collection(Constants.COLLECTION_USERS).document(childId);
                DocumentReference record = db.collection(Constants.COLLECTION_ALERTS).document();
                // Firestore may retry this block. Dispatch the SMS only after it commits.
                db.<Alert>runTransaction(tx -> {
                    DocumentSnapshot profile = tx.get(user);
                    Long last = profile.getLong(key + "Start");
                    Long level = profile.getLong(key + "Level");
                    int previous = last != null && last == start && level != null ? level.intValue() : 0;
                    int next = BudgetThreshold.next(totalSpent, limitAmount, previous);
                    if (next == 0) return null;
                    Alert alert = new Alert(record.getId(), childId, childName, parentId, parentPhone,
                            limitAmount, totalSpent, Math.max(0, totalSpent - limitAmount),
                            period + " " + next + "%", Alert.STATUS_PENDING, now);
                    tx.update(user, key + "Start", start, key + "Level", next);
                    tx.set(record, alert.toMap());
                    return alert;
                }).addOnCompleteListener(task -> {
                    if (!task.isSuccessful()) {
                        callback.onAlertProcessed(false, "Could not save the budget alert. Check connection.");
                    } else if (task.getResult() == null) {
                        callback.onAlertProcessed(false, "Already alerted.");
                    } else {
                        SmsNotificationManager.dispatchAlertSms(context, task.getResult());
                        callback.onAlertProcessed(true, "Budget threshold reached.");
                    }
                });
            }

            @Override
            public void onError(String message) {
                if (callback != null) callback.onAlertProcessed(false, message);
            }
        });
    }

    public static long getPeriodStartTime(String period, long currentTime) {
        if (SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period)) {
            return DateUtils.getStartOfWeek(currentTime);
        } else if (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)) {
            return DateUtils.getStartOfMonth(currentTime);
        }
        return DateUtils.getStartOfDay(currentTime);
    }

    private static long extractTimestamp(DocumentSnapshot doc) {
        Long ts = doc.getLong("transactionDate");
        if (ts == null) ts = doc.getLong("timestamp");
        if (ts == null) ts = doc.getLong("createdAt");
        if (ts == null) ts = doc.getLong("date");
        return (ts != null) ? ts : 0L;
    }
}
