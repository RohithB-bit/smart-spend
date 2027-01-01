package com.example.smartspend.notifications;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.util.Log;
import android.widget.Toast;

import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.BuildConfig;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.utils.PreferenceManager;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class UpiSmsReceiver extends BroadcastReceiver {
    private static final String TAG = "UpiSmsReceiver";

    // Matches Rs. 450, Rs.1,500.50, INR 250, ₹85.00
    private static final Pattern AMOUNT_PATTERN = Pattern.compile(
            "(?i)(?:rs\\.?|inr|₹)\\s*([0-9,]+(?:\\.[0-9]{1,2})?)"
    );

    @Override
    public void onReceive(Context context, Intent intent) {
        Log.d(TAG, "onReceive triggered! action=" + (intent != null ? intent.getAction() : "null"));

        if (context == null || intent == null) return;
        if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) return;

        SmsMessage[] messages = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (messages == null || messages.length == 0) {
            Log.w(TAG, "No SMS messages found in intent.");
            return;
        }

        StringBuilder fullBody = new StringBuilder();
        String sender = "";
        for (SmsMessage msg : messages) {
            if (msg != null) {
                if (BuildConfig.VERIFICATION_PREVIEW) {
                    String source = msg.getOriginatingAddress();
                    if (source == null || (!sender.isEmpty() && !sender.equals(source))) return;
                    sender = source;
                }
                if (sender.isEmpty() && msg.getDisplayOriginatingAddress() != null) {
                    sender = msg.getDisplayOriginatingAddress();
                }
                if (msg.getMessageBody() != null) {
                    fullBody.append(msg.getMessageBody());
                }
            }
        }

        String smsText = fullBody.toString().trim();
        if (smsText.isEmpty()) return;

        String lower = smsText.toLowerCase(Locale.US);

        // 1. Ignore SmartSpend's own alerts and OTPs to prevent loops or false logs
        if (lower.contains("smartspend")
                || lower.contains("otp")
                || lower.contains("one time password")
                || lower.contains("verification code")
                || lower.contains("do not share")) {
            Log.d(TAG, "Ignored: SmartSpend alert or OTP message.");
            return;
        }

        // 2. Check for debit keywords and ignore pure credit/refund messages
        boolean isDebit = lower.contains("debited")
                || lower.contains("spent")
                || lower.contains("paid")
                || lower.contains("deducted")
                || lower.contains("withdrawn")
                || (lower.contains("sent") && lower.contains("upi"));

        boolean isCreditOnly = (lower.contains("credited")
                || lower.contains("received")
                || lower.contains("refund")
                || lower.contains("cashback")) && !isDebit;

        if (!BuildConfig.VERIFICATION_PREVIEW && (!isDebit || isCreditOnly)) {
            Log.d(TAG, "Ignored: Not a debit transaction SMS.");
            return;
        }

        // 3. Extract transaction amount
        Context appContext = context.getApplicationContext();
        PreferenceManager prefManager = new PreferenceManager(appContext);
        String childId = prefManager.getUserUid();
        PracticePayment.Decision decision = null;
        if (BuildConfig.VERIFICATION_PREVIEW) {
            String allowed = prefManager.practiceSender();
            if (allowed.isEmpty()) return;
            if (!allowed.equals(PracticePayment.number(sender))) {
                if (lower.startsWith("upi ") && lower.contains("ref"))
                    prefManager.smsStatus(childId,"Sender mismatch. Check the sending SIM and Practice SMS sender.");
                return;
            }
            var user = FirebaseHelper.getInstance().getAuth().getCurrentUser();
            if (!prefManager.isLoggedIn() || user == null || !user.getUid().equals(childId)) {
                prefManager.smsStatus(childId,"Student session expired. Sign in again.");
                return;
            }
            decision = PracticePayment.evaluate(childId,allowed,sender,smsText);
            if (decision.action() == PracticePayment.Action.CREDIT) {
                CreditReview.receive(appContext,prefManager,decision);
                PendingResult creditResult=goAsync();
                var completed=new java.util.concurrent.atomic.AtomicBoolean();
                Runnable done=()->{ if(completed.compareAndSet(false,true)) creditResult.finish(); };
                new Handler(Looper.getMainLooper()).postDelayed(done,8000);
                CreditReview.sync(appContext,prefManager,done);
                return;
            }
            if (decision.action() == PracticePayment.Action.SKIP) {
                prefManager.smsStatus(childId, PracticePayment.hasUpi(smsText)
                        ? "Ignored. No successful debit detected." : "Missing UPI keyword.");
                return;
            }
            if (decision.action() == PracticePayment.Action.REVIEW) {
                if (decision.paise()>0) {
                    PaymentReview.enqueue(appContext,childId,decision.paise(),detectCategory(lower));
                    prefManager.smsStatus(childId,"Missing reference. Open Review payments. Nothing added yet.");
                    return;
                }
                PaymentReview.uncertain(appContext,childId,smsText);
                prefManager.smsStatus(childId,"Open Review payments. No amount counted.");
                showToast(appContext,"Check Review payments before recording this message.");
                return;
            }
        }
        double amount = decision == null ? extractAmount(smsText) : decision.paise()/100.0;
        if (amount <= 0) {
            Log.d(TAG, "Debit SMS detected, but no valid amount found.");
            return;
        }

        // 4. Verify a child account is currently logged in
        String childName = prefManager.getChildName();
        String parentPhone = prefManager.getParentPhone();
        String parentId = prefManager.getParentId();

        if (childId == null || childId.isEmpty() || parentPhone == null || parentPhone.isEmpty()) {
            if (BuildConfig.VERIFICATION_PREVIEW && childId != null)
                prefManager.smsStatus(childId,"Parent details missing. Sign in again.");
            Log.w(TAG, "Child session not active; skipping auto-log.");
            return;
        }

        String category = detectCategory(lower);
        String description = decision == null ? buildDescription(sender, smsText) : "Practice UPI payment";
        long now = System.currentTimeMillis();

        SpendTransaction tx = new SpendTransaction(
                decision == null ? null : decision.key(),
                childId,
                amount,
                category,
                description,
                now,
                now
        );

        // Keep receiver alive while Firestore + alert check finish
        final PendingResult pendingResult = goAsync();
        FirebaseHelper helper = FirebaseHelper.getInstance();

        java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable finish = () -> {
            if (finished.compareAndSet(false,true)) pendingResult.finish();
        };
        if (BuildConfig.VERIFICATION_PREVIEW) new Handler(Looper.getMainLooper()).postDelayed(finish,8000);
        java.util.function.BiConsumer<Boolean,String> saved = (success,notice) -> {
            if (!success) {
                showToast(appContext, "SmartSpend auto-log failed: check internet.");
                finish.run();
                return;
            }
            if (!notice.isEmpty() || (BuildConfig.VERIFICATION_PREVIEW && !childId.equals(prefManager.getUserUid()))) {
                if (!notice.isEmpty()) showToast(appContext,notice);
                finish.run();
                return;
            }

            Log.d(TAG, "Auto-logged UPI/Bank expense: Rs." + amount + " (" + category + ")");
            showToast(appContext, "SmartSpend auto-logged Rs." + String.format(Locale.US, "%.0f", amount) + " (" + category + ")");

            helper.getSpendingLimitForChild(childId, parentPhone, limitTask -> {
                SpendingLimit limit = null;
                if (limitTask.isSuccessful() && limitTask.getResult() != null && limitTask.getResult().exists()) {
                    limit = limitTask.getResult().toObject(SpendingLimit.class);
                }
                if (limit == null) {
                    showToast(appContext, "Saved, but budget unavailable. No SMS sent.");
                    finish.run();
                    return;
                }

                SpendingCalculator.checkAndTriggerAlert(
                        appContext,
                        childId,
                        childName,
                        parentId,
                        parentPhone,
                        limit,
                        (sent, message) -> {
                            Log.d(TAG, "Auto-alert check done. Triggered=" + sent + ", msg=" + message);
                            finish.run();
                        }
                );
            });
        };
        if (decision != null) {
            prefManager.smsStatus(childId,"SMS matched. Waiting for Firebase.");
            helper.savePracticePayment(tx, result -> {
                String notice = result.isSuccessful() ? result.getResult() : "";
                String status = notice.isEmpty() ? "Saved to Activity" : notice;
                if (!result.isSuccessful()) {
                    Exception failure = result.getException();
                    status = "Firebase error " + (failure instanceof com.google.firebase.firestore.FirebaseFirestoreException e
                            ? e.getCode().name() : "UNKNOWN");
                }
                prefManager.smsStatus(childId,status);
                saved.accept(result.isSuccessful(),notice);
            });
        } else {
            helper.saveTransaction(tx, result -> saved.accept(result.isSuccessful(),""));
        }
    }

    private void showToast(Context context, String msg) {
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        );
    }

    private double extractAmount(String text) {
        Matcher matcher = AMOUNT_PATTERN.matcher(text);
        if (matcher.find()) {
            String raw = matcher.group(1);
            if (raw != null) {
                try {
                    return Double.parseDouble(raw.replace(",", ""));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    private String detectCategory(String lowerText) {
        if (lowerText.contains("zomato") || lowerText.contains("swiggy") || lowerText.contains("cafe")
                || lowerText.contains("canteen") || lowerText.contains("restaurant") || lowerText.contains("blinkit")
                || lowerText.contains("zepto") || lowerText.contains("dominos") || lowerText.contains("food")) {
            return "Food";
        }
        if (lowerText.contains("uber") || lowerText.contains("ola") || lowerText.contains("rapido")
                || lowerText.contains("metro") || lowerText.contains("irctc") || lowerText.contains("bmtc")
                || lowerText.contains("redbus") || lowerText.contains("petrol") || lowerText.contains("fuel")) {
            return "Travel";
        }
        if (lowerText.contains("amazon") || lowerText.contains("flipkart") || lowerText.contains("myntra")
                || lowerText.contains("ajio") || lowerText.contains("meesho") || lowerText.contains("mall")
                || lowerText.contains("store") || lowerText.contains("mart")) {
            return "Shopping";
        }
        if (lowerText.contains("bookmyshow") || lowerText.contains("netflix") || lowerText.contains("spotify")
                || lowerText.contains("steam") || lowerText.contains("play store") || lowerText.contains("game")
                || lowerText.contains("cinema") || lowerText.contains("movie")) {
            return "Entertainment";
        }
        if (lowerText.contains("college") || lowerText.contains("school") || lowerText.contains("udemy")
                || lowerText.contains("coursera") || lowerText.contains("book") || lowerText.contains("stationery")
                || lowerText.contains("fees") || lowerText.contains("tuition")) {
            return "Education";
        }
        return "Other";
    }

    private String buildDescription(String sender, String smsText) {
        String prefix = (sender != null && !sender.isEmpty()) ? "Auto SMS (" + sender + "): " : "Auto SMS: ";
        String compact = smsText.replaceAll("\\s+", " ").trim();
        if (compact.length() > 60) {
            compact = compact.substring(0, 60) + "...";
        }
        return prefix + compact;
    }
}
