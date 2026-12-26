package com.example.smartspend.firebase;

import android.content.Context;
import android.os.Build;
import android.telephony.SmsManager;
import android.widget.Toast;

import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.gms.tasks.Task;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.UUID;

// Demo only. Both devices use the same Firebase UID. Production approval
// requires distinct roles and server-side verification.
public final class ParentCodes {
    private static final long VALID_MS = 300_000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static String digest(String id, String code) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest((id + ":" + code).getBytes(StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void send(Context context, PreferenceManager prefs, double extra, String reason) {
        Context app = context.getApplicationContext();
        if (!SmsNotificationManager.hasSmsPermission(app)) {
            Toast.makeText(app, "Allow SMS on the child phone first.", Toast.LENGTH_LONG).show();
            return;
        }
        String phone = prefs.getParentPhone();
        String uid = prefs.getUserUid();
        String key = extra > 0 ? "allowance" : "login";
        String code = String.valueOf(100000 + RANDOM.nextInt(900000));
        String id = UUID.randomUUID().toString();
        String note = reason.replaceAll("[^A-Za-z0-9 .,!?-]", "").trim();
        String text = extra > 0
                ? String.format(Locale.US, "SmartSpend: Extra Rs.%.2f requested. %s Approve in parent panel with OTP %s within 5 min. Do not share.",
                        extra, note.substring(0, Math.min(35, note.length())), code)
                : "SmartSpend parent login OTP: " + code + ". Valid 5 min. Enter on parent phone only.";
        FirebaseFirestore db = FirebaseHelper.getInstance().getDb();
        DocumentReference user = db.collection(Constants.COLLECTION_USERS).document(uid);
        db.runTransaction(tx -> {
            DocumentSnapshot data = tx.get(user);
            long now = System.currentTimeMillis();
            Long last = data.getLong(key + "Time");
            if (last != null && now - last < (extra > 0 ? VALID_MS : 60_000L)) return false;
            tx.update(user, key + "Time", now, key + "Id", id, key + "Hash", digest(id, code),
                    key + "Tries", 0, key + "Extra", extra);
            return true;
        }).addOnCompleteListener(result -> {
            String message;
            if (!result.isSuccessful()) message = "Could not create code. Check the internet connection.";
            else if (!Boolean.TRUE.equals(result.getResult())) {
                message = extra > 0 ? "Only one request every 5 minutes." : "Wait one minute before resending.";
            } else {
                try {
                    SmsManager sms = Build.VERSION.SDK_INT >= 31 ? app.getSystemService(SmsManager.class) : SmsManager.getDefault();
                    sms.sendTextMessage(phone, null, text, null, null);
                    message = "OTP submitted to the SIM for delivery.";
                } catch (RuntimeException e) {
                    message = "SMS unavailable. Check your default SIM and permissions.";
                    db.runTransaction(tx -> {
                        if (id.equals(tx.get(user).getString(key + "Id"))) {
                            tx.update(user, key + "Hash", FieldValue.delete(), key + "Time", FieldValue.delete());
                        }
                        return null;
                    });
                }
            }
            Toast.makeText(app, message, Toast.LENGTH_LONG).show();
        });
    }

    public static Task<Boolean> verify(String uid, String phone, String code, boolean allowance) {
        FirebaseFirestore db = FirebaseHelper.getInstance().getDb();
        DocumentReference user = db.collection(Constants.COLLECTION_USERS).document(uid);
        String key = allowance ? "allowance" : "login";
        return db.runTransaction(tx -> {
            DocumentSnapshot data = tx.get(user);
            Long time = data.getLong(key + "Time");
            Long tries = data.getLong(key + "Tries");
            String hash = data.getString(key + "Hash");
            if (hash == null || time == null || tries == null || tries >= 5
                    || System.currentTimeMillis() - time > VALID_MS
                    || !Constants.parentKey(phone).equals(data.getString("parentPhone"))) return false;
            if (!hash.equals(digest(data.getString(key + "Id"), code))) {
                tx.update(user, key + "Tries", tries + 1);
                return false;
            }
            if (allowance) {
                DocumentReference budget = db.collection(Constants.COLLECTION_SPENDING_LIMITS).document(uid);
                DocumentSnapshot source = tx.get(budget);
                if (!source.exists()) return false;
                SpendingLimit limit = source.toObject(SpendingLimit.class);
                Double extra = data.getDouble(key + "Extra");
                if (limit == null || extra == null || !(extra > 0)) return false;
                limit.setChildId(uid);
                limit.setLimitId(uid);
                limit.approveExtra(extra, System.currentTimeMillis());
                tx.set(budget, limit.toMap());
            }
            tx.update(user, key + "Hash", FieldValue.delete());
            return true;
        });
    }
}
