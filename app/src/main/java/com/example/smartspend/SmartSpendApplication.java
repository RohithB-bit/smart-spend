package com.example.smartspend;

import android.app.Application;
import android.content.IntentFilter;
import android.provider.Telephony;
import android.util.Log;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;

import com.example.smartspend.notifications.UpiSmsReceiver;
import com.google.firebase.FirebaseApp;

public class SmartSpendApplication extends Application {
    private UpiSmsReceiver upiSmsReceiver;

    @Override
    public void onCreate() {
        super.onCreate();

        // Respect the device theme, including scheduled changes.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);

        // Practice already has a manifest receiver. Never process a broadcast twice.
        if (!BuildConfig.VERIFICATION_PREVIEW) try {
            upiSmsReceiver = new UpiSmsReceiver();
            IntentFilter filter = new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION);
            filter.setPriority(IntentFilter.SYSTEM_HIGH_PRIORITY);
            ContextCompat.registerReceiver(this, upiSmsReceiver, filter, ContextCompat.RECEIVER_EXPORTED);
            Log.d("UpiSmsReceiver", "Dynamic SMS receiver registered successfully.");
        } catch (Exception e) {
            Log.e("UpiSmsReceiver", "Failed to register dynamic SMS receiver", e);
        }

        // FirebaseApp is available after google-services.json is added.
        if (FirebaseApp.initializeApp(this) != null) {
            try {
                AppCheckInstaller.install();
            } catch (Exception ignored) {
            }
        }
    }
}
