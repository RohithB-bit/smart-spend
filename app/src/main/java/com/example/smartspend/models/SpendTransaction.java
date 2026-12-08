package com.example.smartspend.models;

import java.util.HashMap;
import java.util.Map;

public class SpendTransaction {
    private String transactionId;
    private String childId;
    private double amount;
    private String category;
    private String description;
    private long transactionDate;
    private long createdAt;

    public SpendTransaction() {
        // Required for Firestore
    }

    public SpendTransaction(String transactionId, String childId, double amount,
                            String category, String description, long transactionDate, long createdAt) {
        this.transactionId = transactionId;
        this.childId = childId;
        this.amount = amount;
        this.category = category;
        this.description = description;
        this.transactionDate = transactionDate;
        this.createdAt = createdAt;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public void setTransactionId(String transactionId) {
        this.transactionId = transactionId;
    }

    public String getChildId() {
        return childId;
    }

    public void setChildId(String childId) {
        this.childId = childId;
    }

    public double getAmount() {
        return amount;
    }

    public void setAmount(double amount) {
        this.amount = amount;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public long getTransactionDate() {
        return transactionDate;
    }

    public void setTransactionDate(long transactionDate) {
        this.transactionDate = transactionDate;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("transactionId", transactionId);
        map.put("childId", childId);
        map.put("amount", amount);
        map.put("category", category);
        map.put("description", description);
        map.put("transactionDate", transactionDate);
        map.put("createdAt", createdAt);
        return map;
    }
}
