package com.example.smartspend.models;

import java.util.HashMap;
import java.util.Map;

public class Parent {
    private String parentId;
    private String parentName;
    private String phoneNumber;
    private String email;
    private boolean phoneVerified;
    private long createdAt;

    public Parent() {
        // Required for Firestore
    }

    public Parent(String parentId, String parentName, String phoneNumber, String email,
                  boolean phoneVerified, long createdAt) {
        this.parentId = parentId;
        this.parentName = parentName;
        this.phoneNumber = phoneNumber;
        this.email = email;
        this.phoneVerified = phoneVerified;
        this.createdAt = createdAt;
    }

    public String getParentId() {
        return parentId;
    }

    public void setParentId(String parentId) {
        this.parentId = parentId;
    }

    public String getParentName() {
        return parentName;
    }

    public void setParentName(String parentName) {
        this.parentName = parentName;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public void setPhoneNumber(String phoneNumber) {
        this.phoneNumber = phoneNumber;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public boolean isPhoneVerified() {
        return phoneVerified;
    }

    public void setPhoneVerified(boolean phoneVerified) {
        this.phoneVerified = phoneVerified;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("parentId", parentId);
        map.put("parentName", parentName);
        map.put("phoneNumber", phoneNumber);
        map.put("email", email);
        map.put("phoneVerified", phoneVerified);
        map.put("createdAt", createdAt);
        return map;
    }
}
