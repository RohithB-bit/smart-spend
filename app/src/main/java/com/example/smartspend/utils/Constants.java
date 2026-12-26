package com.example.smartspend.utils;

public final class Constants {
    private Constants() {}

    // Change the debug run name on all demo devices for another clean start.
    public static final String DEMO_RUN = com.example.smartspend.BuildConfig.RUN_NAME;

    public static String parentKey(String phone) {
        return DEMO_RUN.isEmpty() ? phone : DEMO_RUN + "_" + phone;
    }

    public static String childEmail(String username) {
        return username + "@" + (DEMO_RUN.isEmpty() ? "" : DEMO_RUN + ".") + "smartspendapp.com";
    }

    // Firestore Collections
    public static final String COLLECTION_USERS = "users";
    public static final String COLLECTION_PARENTS = "parents";
    public static final String COLLECTION_SPENDING_LIMITS = "spendingLimits";
    public static final String COLLECTION_TRANSACTIONS = "transactions";
    public static final String COLLECTION_ALERTS = "alerts";

    public static final String SETUP_PREFS = "verified_setup_" + DEMO_RUN;

    // Roles
    public static final String ROLE_CHILD = "child";

    // SharedPreferences
    public static final String PREFS_NAME = "SmartSpendPrefs" + DEMO_RUN;
    public static final String KEY_IS_LOGGED_IN = "isLoggedIn";
    public static final String KEY_USER_UID = "userUid";
    public static final String KEY_CHILD_NAME = "childName";
    public static final String KEY_CHILD_USERNAME = "childUsername";
    public static final String KEY_PARENT_PHONE = "parentPhone";
    public static final String KEY_PARENT_ID = "parentId";

    // Intent Extras
    public static final String EXTRA_PARENT_PHONE = "extra_parent_phone";
    public static final String EXTRA_PARENT_NAME = "extra_parent_name";
    public static final String EXTRA_PARENT_EMAIL = "extra_parent_email";
    public static final String EXTRA_LIMIT_AMOUNT = "extra_limit_amount";
    public static final String EXTRA_LIMIT_PERIOD = "extra_limit_period";
    public static final String EXTRA_VERIFICATION_ID = "extra_verification_id";
}
