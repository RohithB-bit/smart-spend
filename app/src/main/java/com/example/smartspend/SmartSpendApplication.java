package com.example.smartspend;

import android.app.Application;

import androidx.appcompat.app.AppCompatDelegate;

import com.google.firebase.FirebaseApp;

public class SmartSpendApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();

        // Keep app in Light Mode so dark text stays readable on white cards
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);

        // FirebaseApp is available after google-services.json is added.
        if (FirebaseApp.initializeApp(this) != null) {
            try {
                AppCheckInstaller.install();
            } catch (Exception ignored) {
            }
        }
    }
}