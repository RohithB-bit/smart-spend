package com.example.smartspend.firebase;

import com.example.smartspend.models.Alert;
import com.example.smartspend.models.Parent;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.models.User;
import com.example.smartspend.utils.Constants;
import com.google.android.gms.tasks.OnCompleteListener;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.DocumentSnapshot;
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

    // --- Parents Collection ---
    public void saveParent(Parent parent, OnCompleteListener<Void> listener) {
        db.collection(Constants.COLLECTION_PARENTS)
                .document(parent.getPhoneNumber())
                .set(parent.toMap())
                .addOnCompleteListener(listener);
    }

    public void getParentByPhone(String phone, OnCompleteListener<DocumentSnapshot> listener) {
        db.collection(Constants.COLLECTION_PARENTS)
                .document(phone)
                .get()
                .addOnCompleteListener(listener);
    }

    // --- Users Collection ---
    public void saveUser(User user, OnCompleteListener<Void> listener) {
        db.collection(Constants.COLLECTION_USERS)
                .document(user.getUid())
                .set(user.toMap())
                .addOnCompleteListener(listener);
    }

    public void getUserByUid(String uid, OnCompleteListener<DocumentSnapshot> listener) {
        db.collection(Constants.COLLECTION_USERS)
                .document(uid)
                .get()
                .addOnCompleteListener(listener);
    }

    public void getUserByUsername(String username, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_USERS)
                .whereEqualTo("username", username)
                .limit(1)
                .get()
                .addOnCompleteListener(listener);
    }

    public void getChildByParentPhone(String parentPhone, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_USERS)
                .whereEqualTo("parentPhone", parentPhone)
                .limit(1)
                .get()
                .addOnCompleteListener(listener);
    }

    // --- Spending Limits Collection ---
    public void saveSpendingLimit(SpendingLimit limit, OnCompleteListener<Void> listener) {
        // Document ID is parentPhone or childId
        String docId = (limit.getChildId() != null && !limit.getChildId().isEmpty())
                ? limit.getChildId()
                : limit.getParentId();

        db.collection(Constants.COLLECTION_SPENDING_LIMITS)
                .document(docId)
                .set(limit.toMap())
                .addOnCompleteListener(listener);
    }

    public void getSpendingLimitForChild(String childId, String parentPhone, OnCompleteListener<DocumentSnapshot> listener) {
        // First check by childId, fallback to parentPhone
        db.collection(Constants.COLLECTION_SPENDING_LIMITS)
                .document(childId)
                .get()
                .addOnCompleteListener(task -> {
                    if (task.isSuccessful() && task.getResult() != null && task.getResult().exists()) {
                        listener.onComplete(task);
                    } else if (parentPhone != null && !parentPhone.isEmpty()) {
                        db.collection(Constants.COLLECTION_SPENDING_LIMITS)
                                .document(parentPhone)
                                .get()
                                .addOnCompleteListener(listener);
                    } else {
                        listener.onComplete(task);
                    }
                });
    }

    // --- Transactions Collection ---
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

    public void getTransactionsInDateRange(String childId, long startTime, long endTime, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .whereEqualTo("childId", childId)
                .get()
                .addOnCompleteListener(listener);
    }

    public void deleteTransaction(String transactionId, OnCompleteListener<Void> listener) {
        db.collection(Constants.COLLECTION_TRANSACTIONS)
                .document(transactionId)
                .delete()
                .addOnCompleteListener(listener);
    }

    // --- Alerts Collection ---
    public void saveAlert(Alert alert, OnCompleteListener<Void> listener) {
        String docId = db.collection(Constants.COLLECTION_ALERTS).document().getId();
        alert.setAlertId(docId);
        db.collection(Constants.COLLECTION_ALERTS)
                .document(docId)
                .set(alert.toMap())
                .addOnCompleteListener(listener);
    }

    public void getAlertsForChild(String childId, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_ALERTS)
                .whereEqualTo("childId", childId)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .get()
                .addOnCompleteListener(listener);
    }

    public void checkDuplicateAlert(String childId, long periodStartTime, OnCompleteListener<QuerySnapshot> listener) {
        db.collection(Constants.COLLECTION_ALERTS)
                .whereEqualTo("childId", childId)
                .whereGreaterThanOrEqualTo("createdAt", periodStartTime)
                .limit(1)
                .get()
                .addOnCompleteListener(listener);
    }
}
