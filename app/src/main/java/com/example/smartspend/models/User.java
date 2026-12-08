package com.example.smartspend.models;

import java.util.HashMap;
import java.util.Map;

public class User {
    private String uid;
    private String name;
    private String username;
    private String email;
    private String role; // "child"
    private String parentId;
    private String parentPhone;
    private String accountStatus; // "ACTIVE"
    private long createdAt;

    public User() {
        // Required for Firestore deserialization
    }

    public User(String uid, String name, String username, String email, String role,
                String parentId, String parentPhone, String accountStatus, long createdAt) {
        this.uid = uid;
        this.name = name;
        this.username = username;
        this.email = email;
        this.role = role;
        this.parentId = parentId;
        this.parentPhone = parentPhone;
        this.accountStatus = accountStatus;
        this.createdAt = createdAt;
    }

    public String getUid() {
        return uid;
    }

    public void setUid(String uid) {
        this.uid = uid;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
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

    public String getAccountStatus() {
        return accountStatus;
    }

    public void setAccountStatus(String accountStatus) {
        this.accountStatus = accountStatus;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(long createdAt) {
        this.createdAt = createdAt;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> map = new HashMap<>();
        map.put("uid", uid);
        map.put("name", name);
        map.put("username", username);
        map.put("email", email);
        map.put("role", role);
        map.put("parentId", parentId);
        map.put("parentPhone", parentPhone);
        map.put("accountStatus", accountStatus);
        map.put("createdAt", createdAt);
        return map;
    }
}
