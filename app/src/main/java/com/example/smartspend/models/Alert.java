package com.example.smartspend.models;

import java.util.HashMap;
import java.util.Map;

public class Alert {
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_FAILED = "FAILED";

    private String alertId;
    private String childId;
    private String childName;
    private String parentId;
    private String parentPhone;
    private double limitAmount;
    private double actualSpending;
    private double excessAmount;
    private String alertType;
    private String alertStatus;
    private long createdAt;

    public Alert() {
        // Required for Firestore
    }

    public Alert(String alertId, String childId, String childName, String parentId, String parentPhone,
                 double limitAmount, double actualSpending, double excessAmount,
                 String alertType, String alertStatus, long createdAt) {
        this.alertId = alertId;
        this.childId = childId;
        this.childName = childName;
        this.parentId = parentId;
        this.parentPhone = parentPhone;
        this.limitAmount = limitAmount;
        this.actualSpending = actualSpending;
        this.excessAmount = excessAmount;
        this.alertType = alertType;
        this.alertStatus = alertStatus;
        this.createdAt = createdAt;
    }

    public String getAlertId() {
        return alertId;
    }

    public void setAlertId(String alertId) {
        this.alertId = alertId;
    }

    public String getChildId() {
        return childId;
    }

    public void setChildId(String childId) {
        this.childId = childId;
    }

    public String getChildName() {
        return childName;
    }

    public void setChildName(String childName) {
        this.childName = childName;
    }

    public String getParentId() {
        return parentId;
    }

    public void setParentId(String parentId) {
        this.parentId = parentId;
    }

    public String getParentPhone() {
        return parentPhone;
    }

    public void setParentPhone(String parentPhone) {
        this.parentPhone = parentPhone;
    }

    public double getLimitAmount() {
        return limitAmount;
    }

    public void setLimitAmount(double limitAmount) {
        this.limitAmount = limitAmount;
    }

    public double getActualSpending() {
        return actualSpending;
    }

    public void setActualSpending(double actualSpending) {
        this.actualSpending = actualSpending;
    }

    public double getExcessAmount() {
        return excessAmount;
    }

    public void setExcessAmount(double excessAmount) {
        this.excessAmount = excessAmount;
    }

    public String getAlertType() {
        return alertType;
    }

    public void setAlertType(String alertType) {
        this.alertType = alertType;
    }

    public String getAlertStatus() {
        return alertStatus;
    }

    public void setAlertStatus(String alertStatus) {
        this.alertStatus = alertStatus;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("alertId", alertId);
        map.put("childId", childId);
        map.put("childName", childName);
        map.put("parentId", parentId);
        map.put("parentPhone", parentPhone);
        map.put("limitAmount", limitAmount);
        map.put("actualSpending", actualSpending);
        map.put("excessAmount", excessAmount);
        map.put("alertType", alertType);
        map.put("alertStatus", alertStatus);
        map.put("createdAt", createdAt);
        return map;
    }
}
