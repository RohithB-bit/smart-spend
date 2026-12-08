package com.example.smartspend.utils;

import android.text.TextUtils;
import android.util.Patterns;

public final class ValidationUtils {
    private ValidationUtils() {}

    public static boolean isValidName(String name) {
        return !TextUtils.isEmpty(name) && name.trim().length() >= 2;
    }

    public static boolean isValidPhone(String phone) {
        if (TextUtils.isEmpty(phone)) return false;
        String clean = phone.replaceAll("[^0-9]", "");
        // Accept 10 digits (standard Indian number format without prefix)
        return clean.length() == 10 && (clean.startsWith("6") || clean.startsWith("7") || clean.startsWith("8") || clean.startsWith("9"));
    }

    public static boolean isValidEmail(String email) {
        return !TextUtils.isEmpty(email) && Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches();
    }

    public static boolean isValidPin(String pin) {
        return !TextUtils.isEmpty(pin) && pin.length() >= 4 && pin.length() <= 6 && TextUtils.isDigitsOnly(pin);
    }

    public static boolean isValidAmount(String amountStr) {
        if (TextUtils.isEmpty(amountStr)) return false;
        try {
            double val = Double.parseDouble(amountStr.trim());
            return val > 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
