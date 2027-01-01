package com.example.smartspend.notifications;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SmsManager;
import android.util.Log;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.example.smartspend.R;
import com.example.smartspend.models.Alert;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class SmsNotificationManager {
    private static final String TAG = "SmsNotificationManager";
    public static final boolean TEST_MODE = false; // Set true to skip carrier SMS while testing
    public static final int SMS_PERMISSION_REQUEST_CODE = 1001;
    private static final String ACTION_SMS_SENT = "com.example.smartspend.SMS_SENT";
    private static final String CHANNEL_ID = "smartspend_alerts_channel";
    private static final String CHANNEL_NAME = "Spending Limit Alerts";

    private static boolean isReceiverRegistered = false;

    public static String buildSmsMessage(String childName, double limitAmount, double actualSpending, double excessAmount) {
        String name = childName == null ? "" : childName.replaceAll("[^a-zA-Z0-9 ]", "").trim();
        if (name.isEmpty()) name = "Student";
        String level = Math.round(actualSpending * 100) >= Math.round(limitAmount * 100)
                ? "100% used. Budget exhausted." : "80% threshold reached.";
        return String.format(Locale.US, "SmartSpend: %s - %s Spent Rs.%.2f of Rs.%.2f.",
                name.substring(0, Math.min(24, name.length())), level, actualSpending, limitAmount);
    }

    public static boolean hasSmsPermission(Context context) {
        return context != null && ContextCompat.checkSelfPermission(
                context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasNotificationPermission(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true;
        }
        return context != null && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasReceiveSmsPermission(Context context) {
        return context != null && ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    public static void requestSmsPermission(Activity activity, int requestCode) {
        if (com.example.smartspend.BuildConfig.PRIVACY_USB) return;
        if (activity == null) return;
        List<String> permissionsToRequest = new ArrayList<>();
        if (!hasSmsPermission(activity)) {
            permissionsToRequest.add(Manifest.permission.SEND_SMS);
        }
        if (!hasReceiveSmsPermission(activity)) {
            permissionsToRequest.add(Manifest.permission.RECEIVE_SMS);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission(activity)) {
            permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!permissionsToRequest.isEmpty()) {
            ActivityCompat.requestPermissions(
                    activity,
                    permissionsToRequest.toArray(new String[0]),
                    requestCode
            );
        }
    }
    @SuppressWarnings("deprecation")
    public static void dispatchAlertSms(Context context, Alert alert) {
        if (alert == null || alert.getParentPhone() == null || alert.getParentPhone().trim().isEmpty()) {
            Log.e(TAG, "Cannot dispatch alert: Invalid alert or missing parent phone.");
            return;
        }

        String messageBody = buildSmsMessage(
                alert.getChildName(),
                alert.getLimitAmount(),
                alert.getActualSpending(),
                alert.getExcessAmount()
        );

        sendParentMessage(context,alert.getParentPhone(),messageBody);
    }

    static void sendParentMessage(Context context,String phone,String messageBody) {
        Context appContext = context != null ? context.getApplicationContext() : null;
        String destination = phone.replaceAll("[\\s-]", "");

        if (TEST_MODE) {
            Log.d(TAG, "[TEST MODE] SMS Payload for " + destination + ": " + messageBody);
            return;
        }

        if (appContext != null && !hasSmsPermission(appContext)) {
            Log.w(TAG, "SEND_SMS permission not granted; SMS aborted.");
            showToast(appContext, "SMS permission denied. Alert shown in notification bar only.");
            return;
        }

        // 2. Send single-part standard SMS via carrier
        try {
            SmsManager smsManager;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && appContext != null) {
                smsManager = appContext.getSystemService(SmsManager.class);
            } else {
                smsManager = SmsManager.getDefault();
            }

            if (smsManager == null) {
                Log.e(TAG, "SmsManager unavailable on this device.");
                showToast(appContext, "SMS service unavailable on this device.");
                return;
            }

            ArrayList<String> parts = smsManager.divideMessage(messageBody);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

            if (appContext != null) {
                registerSmsStatusReceiver(appContext);
            }

            if (parts.size() == 1) {
                PendingIntent sentPi = null;
                if (appContext != null) {
                    Intent sentIntent = new Intent(ACTION_SMS_SENT);
                    sentIntent.setPackage(appContext.getPackageName());
                    sentPi = PendingIntent.getBroadcast(appContext, 0, sentIntent, flags);
                }
                smsManager.sendTextMessage(destination, null, messageBody, sentPi, null);
                Log.d(TAG, "Single-part SMS dispatched to: " + destination);
            } else {
                ArrayList<PendingIntent> sentIntents = null;
                if (appContext != null) {
                    sentIntents = new ArrayList<>();
                    for (int i = 0; i < parts.size(); i++) {
                        Intent sentIntent = new Intent(ACTION_SMS_SENT);
                        sentIntent.setPackage(appContext.getPackageName());
                        sentIntents.add(PendingIntent.getBroadcast(appContext, i, sentIntent, flags));
                    }
                }
                smsManager.sendMultipartTextMessage(destination, null, parts, sentIntents, null);
                Log.d(TAG, "Multipart SMS dispatched (" + parts.size() + " parts) to: " + destination);
            }
        } catch (Exception e) {
            Log.e(TAG, "Direct SMS dispatch error: " + e.getMessage(), e);
            showToast(appContext, "SMS error: " + e.getMessage());
        }
    }

    public static void showLocalNotification(Context context, String messageBody) {
        if (!hasNotificationPermission(context)) {
            Log.w(TAG, "POST_NOTIFICATIONS permission not granted; local notification skipped.");
            return;
        }

        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("Alerts when child spending exceeds the parent-approved limit.");
            manager.createNotificationChannel(channel);
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle("SmartSpend budget alert")
                .setContentText(messageBody)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(messageBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);

        manager.notify(8080, builder.build());
    }

    private static void showToast(Context context, String text) {
        if (context == null) return;
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        );
    }

    private static synchronized void registerSmsStatusReceiver(Context context) {
        if (isReceiverRegistered || context == null) return;
        Context appContext = context.getApplicationContext();
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                int resultCode = getResultCode();
                switch (resultCode) {
                    case Activity.RESULT_OK:
                        Log.d(TAG, "SMS sent successfully by carrier (RESULT_OK).");
                        showToast(appContext, "SMS alert sent to parent!");
                        break;
                    case SmsManager.RESULT_ERROR_NO_SERVICE:
                        Log.e(TAG, "SMS failed: No service.");
                        showToast(appContext, "SMS failed: No mobile network.");
                        break;
                    case SmsManager.RESULT_ERROR_RADIO_OFF:
                        Log.e(TAG, "SMS failed: Airplane mode / Radio off.");
                        showToast(appContext, "SMS failed: Turn off Airplane mode.");
                        break;
                    default:
                        Log.e(TAG, "SMS send failed with result code: " + resultCode);
                        showToast(appContext, "SMS failed (code " + resultCode + "). Check SIM/SMS pack.");
                        break;
                }
            }
        };

        IntentFilter filter = new IntentFilter(ACTION_SMS_SENT);
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        isReceiverRegistered = true;
    }
}

