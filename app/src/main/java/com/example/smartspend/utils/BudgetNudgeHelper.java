package com.example.smartspend.utils;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telephony.SmsManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.Locale;

public final class BudgetNudgeHelper {
    private static final String TAG = "BudgetNudgeHelper";
    private static final String PREF_NAME = "smartspend_nudges";
    private static final String KEY_LAST_WARNED_PERIOD = "last_warned_period_start";
    private static final String CHANNEL_ID = "smartspend_budget_nudges";
    private static final int NOTIFICATION_ID = 8080;

    private BudgetNudgeHelper() {}

    /**
     * Fires a local 80% budget warning notification once per active period (Daily/Weekly/Monthly).
     */
    public static void show80PercentWarning(Context context, long periodStart,
                                            double totalSpent, double limitAmount, double remaining) {
        if (context == null || limitAmount <= 0) return;

        // Avoid spamming: fire only once for the current period window
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        long lastWarned = prefs.getLong(KEY_LAST_WARNED_PERIOD, -1L);
        if (lastWarned == periodStart) {
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Budget Warnings",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("Proactive nudges when spending reaches 80% of the limit");
            nm.createNotificationChannel(channel);
        }

        int pct = (int) Math.round((totalSpent / limitAmount) * 100.0);
        String title = String.format(Locale.US, "Heads up: %d%% of budget used", pct);
        String body = String.format(Locale.US,
                "You've spent Rs.%.0f of Rs.%.0f. Only Rs.%.0f left for this period.",
                totalSpent, limitAmount, Math.max(0.0, remaining));

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);

        nm.notify(NOTIFICATION_ID, builder.build());
        prefs.edit().putLong(KEY_LAST_WARNED_PERIOD, periodStart).apply();
    }

    /**
     * Sends a single-part pure ASCII SMS to the parent requesting extra allowance.
     * Includes "SmartSpend" so UpiSmsReceiver's anti-loop filter ignores it if tested on one phone.
     */
    public static boolean sendExtraBudgetRequest(Context context, String parentPhone,
                                                 String childName, double extraAmount, String reason) {
        if (context == null || parentPhone == null || parentPhone.trim().isEmpty()) {
            return false;
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }

        String safeName = sanitizeAscii(childName != null && !childName.trim().isEmpty() ? childName.trim() : "Child", 20);
        String safeReason = sanitizeAscii(reason != null ? reason.trim() : "", 60);
        if (safeReason.isEmpty()) {
            safeReason = "Urgent expense";
        }

        String smsText = String.format(Locale.US,
                "SmartSpend Request: %s asks for extra Rs.%.0f. Reason: %s",
                safeName, extraAmount, safeReason);

        if (smsText.length() > 155) {
            smsText = smsText.substring(0, 155);
        }

        try {
            SmsManager smsManager = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                    ? context.getSystemService(SmsManager.class)
                    : SmsManager.getDefault();

            if (smsManager == null) return false;
            smsManager.sendTextMessage(parentPhone.trim(), null, smsText, null, null);
            Log.d(TAG, "Extra budget request SMS sent: " + smsText);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to send extra budget request SMS", e);
            return false;
        }
    }

    private static String sanitizeAscii(String input, int maxLen) {
        String clean = input.replaceAll("[^\\x20-\\x7E]", "").replaceAll("\\s+", " ").trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) : clean;
    }
}