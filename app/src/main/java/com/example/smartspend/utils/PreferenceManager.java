package com.example.smartspend.utils;

import android.content.Context;
import android.content.SharedPreferences;

public class PreferenceManager {
    private final SharedPreferences prefs;

    public PreferenceManager(Context context) {
        this.prefs = context.getSharedPreferences(Constants.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public void saveLoginSession(String uid, String childName, String childUsername, String parentPhone, String parentId) {
        prefs.edit()
                .putBoolean(Constants.KEY_IS_LOGGED_IN, true)
                .putString(Constants.KEY_USER_UID, uid)
                .putString(Constants.KEY_CHILD_NAME, childName)
                .putString(Constants.KEY_CHILD_USERNAME, childUsername)
                .putString(Constants.KEY_PARENT_PHONE, parentPhone)
                .putString(Constants.KEY_PARENT_ID, parentId)
                .apply();
    }

    public boolean isLoggedIn() {
        return prefs.getBoolean(Constants.KEY_IS_LOGGED_IN, false);
    }

    public String getUserUid() {
        return prefs.getString(Constants.KEY_USER_UID, "");
    }

    public String getChildName() {
        return prefs.getString(Constants.KEY_CHILD_NAME, "Student");
    }

    public String getChildUsername() {
        return prefs.getString(Constants.KEY_CHILD_USERNAME, "");
    }

    public String getParentPhone() {
        return prefs.getString(Constants.KEY_PARENT_PHONE, "");
    }

    public String getParentId() {
        return prefs.getString(Constants.KEY_PARENT_ID, "");
    }

    public void clearSession() {
        prefs.edit().clear().apply();
    }
}
