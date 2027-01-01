package com.example.smartspend.firebase;

import com.example.smartspend.models.Alert;
import com.example.smartspend.models.Parent;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.models.User;
import com.example.smartspend.utils.Constants;
import com.google.android.gms.tasks.OnCompleteListener;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Query;
import com.google.firebase.firestore.QuerySnapshot;
import com.google.firebase.functions.FirebaseFunctions;

import java.util.ArrayList;
import java.util.List;

public class FirebaseHelper {
    private static FirebaseHelper instance;
    private final FirebaseAuth auth;
    private final FirebaseFirestore db;
    private final FirebaseFunctions functions;

    private FirebaseHelper() {
        auth = FirebaseAuth.getInstance();
        db = FirebaseFirestore.getInstance();
        functions = FirebaseFunctions.getInstance();
    }

    public static synchronized FirebaseHelper getInstance() {
        if (instance == null) {
            instance = new FirebaseHelper();
        }
        return instance;
    }

    public FirebaseAuth getAuth() {
        return auth;
    }

    public FirebaseFirestore getDb() {
        return db;
    }

    public FirebaseFunctions getFunctions() {
        return functions;
    }

    public void registerFamily(User user, android.content.SharedPreferences setup,
                               OnCompleteListener<Void> listener) {
        String uid = user.getUid();
        String phone = setup.getString("phone", "");
        long now = System.currentTimeMillis();
        Parent parent = new Parent(phone, setup.getString("name", ""), phone,
                setup.getString("email", ""), true, now);
        SpendingLimit budget = new SpendingLimit(uid, phone, uid,
                Double.parseDouble(setup.getString("amount", "0")),
                setup.getString("period", SpendingLimit.PERIOD_DAILY), now, now);
        java.util.Map<String, Object> contact = parent.toMap();
        contact.put("childId", uid);
        db.batch().set(db.collection(Constants.COLLECTION_USERS).document(uid), user.toMap())
                .set(db.collection(Constants.COLLECTION_PARENTS).document(user.getParentPhone()), contact)
                .set(db.collection(Constants.COLLECTION_SPENDING_LIMITS).document(uid), budget.toMap())
                .commit().addOnCompleteListener(listener);
    }

    public void getUserByUid(String uid, OnCompleteListener<DocumentSnapshot> listener) {
        db.collection(Constants.COLLECTION_USERS)
                .document(uid)
                .get()
                .addOnCompleteListener(listener);
    }

    public void saveSpendingLimit(SpendingLimit limit, OnCompleteListener<Void> listener) {
        // Document ID is parentPhone or childId
        String docId = (limit.getChildId() != null && !limit.getChildId().isEmpty())
                ? limit.getChildId()
                : Constants.parentKey(limit.getParentId());

        db.collection(Constants.COLLECTION_SPENDING_LIMITS)
                .document(docId)
                .set(limit.toMap())
                .addOnCompleteListener(listener);
    }

    public void getSpendingLimitForChild(String childId, String parentPhone, OnCompleteListener<DocumentSnapshot> listener) {
        db.collection(Constants.COLLECTION_SPENDING_LIMITS).document(childId)
                .get().addOnCompleteListener(listener);
    }

    // --- Transactions Collection ---
    // The rules allow creation but deny updates. A missing document cannot be
    // read directly, so query within the student's permitted scope first.
    public void savePracticePayment(SpendTransaction payment, OnCompleteListener<String> listener) {
        var collection = db.collection(Constants.COLLECTION_TRANSACTIONS);
        var doc = collection.document(payment.getTransactionId());
        collection.whereEqualTo("childId",payment.getChildId())
                .whereEqualTo("transactionId",doc.getId()).limit(1)
                .get(com.google.firebase.firestore.Source.SERVER)
                .onSuccessTask(rows -> {
                    if (!rows.isEmpty()) {
                        Double amount = rows.getDocuments().get(0).getDouble("amount");
                        boolean same = amount != null && Math.round(amount*100)==Math.round(payment.getAmount()*100);
                        return com.google.android.gms.tasks.Tasks.forResult(same ?
                                "Duplicate skipped" : "Reference conflict. Check Activity. No expense added.");
                    }
                    return doc.set(payment.toMap()).onSuccessTask(unused ->
                            com.google.android.gms.tasks.Tasks.forResult(""));
                }).addOnCompleteListener(listener);
    }

    public void saveTransaction(SpendTransaction transaction, OnCompleteListener<Void> listener) {
        String docId = db.collection(Constants.COLLECTION_TRANSACTIONS).document().getId();
        transaction.setTransactionId(docId);
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .document(docId)
                .set(transaction.toMap())
                .addOnCompleteListener(listener);
    }

    public void getTransactionsForChild(String childId, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .whereEqualTo("childId", childId)
                .get()
                .addOnCompleteListener(listener);
    }

    public void getRecentTransactions(String childId, int limit, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .whereEqualTo("childId", childId)
                .get()
                .addOnCompleteListener(listener);
    }

    public record History(QuerySnapshot rows,Repayments repayments) {}
    public void getNetHistory(String childId, OnCompleteListener<History> listener) {
        var rows=db.collection(Constants.COLLECTION_TRANSACTIONS).whereEqualTo("childId",childId).get();
        if (!com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW) {
            rows.onSuccessTask(data -> com.google.android.gms.tasks.Tasks.forResult(
                    new History(data,new Repayments(null)))).addOnCompleteListener(listener);
            return;
        }
        var user=db.collection(Constants.COLLECTION_USERS).document(childId).get();
        com.google.android.gms.tasks.Tasks.whenAll(rows,user).onSuccessTask(done ->
                com.google.android.gms.tasks.Tasks.forResult(new History(rows.getResult(),
                        new Repayments(user.getResult().get(Repayments.FIELD))))).addOnCompleteListener(listener);
    }

    public void deleteTransaction(String transactionId, OnCompleteListener<Void> listener) {
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .document(transactionId)
                .delete()
                .addOnCompleteListener(listener);
    }

    // --- Alerts Collection ---
    public void getAlertsForChild(String childId, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_ALERTS)
                .whereEqualTo("childId", childId)
                .get()
                .addOnCompleteListener(listener);
    }
}
