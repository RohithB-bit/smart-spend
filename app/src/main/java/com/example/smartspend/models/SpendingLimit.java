package com.example.smartspend.models;

import com.example.smartspend.utils.DateUtils;
import java.util.HashMap;
import java.util.Map;

public class SpendingLimit {
    public static final String PERIOD_PER_TRANSACTION = "Per Transaction";
    public static final String PERIOD_DAILY = "Daily";
    public static final String PERIOD_WEEKLY = "Weekly";
    public static final String PERIOD_MONTHLY = "Monthly";

    private String limitId;
    private String parentId;
    private String childId;
    private double limitAmount;
    private double extraAmount;
    private long extraPeriodStart;
    private String limitPeriod;
    private long createdAt;
    private long updatedAt;

    public SpendingLimit() {
        // Required for Firestore
    }

    public SpendingLimit(String limitId, String parentId, String childId, double limitAmount,
                         String limitPeriod, long createdAt, long updatedAt) {
        this.limitId = limitId;
        this.parentId = parentId;
        this.childId = childId;
        this.limitAmount = limitAmount;
        this.limitPeriod = limitPeriod;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public String getLimitId() {
        return limitId;
    }

    public void setLimitId(String limitId) {
        this.limitId = limitId;
    }

    public String getParentId() {
        return parentId;
    }

    public void setParentId(String parentId) {
        this.parentId = parentId;
    }

    public String getChildId() {
        return childId;
    }

    public void setChildId(String childId) {
        this.childId = childId;
    }

    public double getLimitAmount() {
        return amountAt(System.currentTimeMillis());
    }

    public double regularAmount() { return limitAmount; }

    private long periodStart(long when) {
        if (PERIOD_WEEKLY.equals(limitPeriod)) return DateUtils.getStartOfWeek(when);
        if (PERIOD_MONTHLY.equals(limitPeriod)) return DateUtils.getStartOfMonth(when);
        return DateUtils.getStartOfDay(when);
    }

    public double amountAt(long when) {
        return limitAmount + (extraPeriodStart == periodStart(when) ? extraAmount : 0);
    }

    public void approveExtra(double extra, long now) {
        extraAmount = Math.round((amountAt(now) - limitAmount + extra) * 100) / 100.0;
        extraPeriodStart = periodStart(now);
        updatedAt = now;
    }

    public double getExtraAmount() { return extraAmount; }
    public void setExtraAmount(double value) { extraAmount = value; }
    public long getExtraPeriodStart() { return extraPeriodStart; }
    public void setExtraPeriodStart(long value) {
        extraPeriodStart = value;
    }

    public void setLimitAmount(double limitAmount) {
        this.limitAmount = limitAmount;
    }

    public String getLimitPeriod() {
        return limitPeriod;
    }

    public void setLimitPeriod(String limitPeriod) {
        this.limitPeriod = limitPeriod;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public long getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(long updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("limitId", limitId);
        map.put("parentId", parentId);
        map.put("childId", childId);
        map.put("limitAmount", limitAmount);
        map.put("extraAmount", extraAmount);
        map.put("extraPeriodStart", extraPeriodStart);
        map.put("limitPeriod", limitPeriod);
        map.put("createdAt", createdAt);
        map.put("updatedAt", updatedAt);
        return map;
    }
}
