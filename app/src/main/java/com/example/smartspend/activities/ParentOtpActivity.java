package com.example.smartspend.activities;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.telephony.SmsManager;
import android.util.Log;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationCompat;

import com.example.smartspend.R;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.Constants;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.security.SecureRandom;
import java.util.Locale;

public class ParentOtpActivity extends AppCompatActivity {
    private static final String TAG = "ParentOtpActivity";
    private static final long OTP_EXPIRY_MS = 5 * 60 * 1000; // 5 minutes
    private static final String OTP_CHANNEL_ID = "smartspend_otp_channel";

    private TextInputEditText etOtp;
    private TextView tvPhoneNumberDisplay;
    private TextView tvTimer;
    private TextView tvResendOtp;
    private MaterialButton btnVerifyOtp;
    private ProgressBar progressBar;
    private CountDownTimer countDownTimer;

    private String phoneNumber = "";
    private String generatedOtp = "";
    private long otpGeneratedTime = 0L;
    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_parent_otp);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        phoneNumber = getIntent().getStringExtra(Constants.EXTRA_PARENT_PHONE);
        if (phoneNumber == null) phoneNumber = "";

        etOtp = findViewById(R.id.etOtp);
        tvPhoneNumberDisplay = findViewById(R.id.tvPhoneNumberDisplay);
        tvTimer = findViewById(R.id.tvTimer);
        tvResendOtp = findViewById(R.id.tvResendOtp);
        btnVerifyOtp = findViewById(R.id.btnVerifyOtp);
        progressBar = findViewById(R.id.progressBar);

        tvPhoneNumberDisplay.setText(String.format("+91 %s", phoneNumber));

        if (!SmsNotificationManager.hasSmsPermission(this)
                || !SmsNotificationManager.hasNotificationPermission(this)) {
            SmsNotificationManager.requestSmsPermission(this, SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE);
        } else {
            generateAndSendOtp();
        }

        tvResendOtp.setOnClickListener(v -> {
            tvResendOtp.setVisibility(View.GONE);
            tvTimer.setVisibility(View.VISIBLE);
            generateAndSendOtp();
        });

        btnVerifyOtp.setOnClickListener(v -> verifyOtpCode());
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE) {
            generateAndSendOtp();
        }
    }

    @SuppressWarnings("deprecation")
    private void generateAndSendOtp() {
        int otpNumber = 100000 + secureRandom.nextInt(900000);
        generatedOtp = String.format(Locale.US, "%06d", otpNumber);
        otpGeneratedTime = System.currentTimeMillis();

        String smsText = "Your SmartSpend verification OTP is " + generatedOtp
                + ". Valid for 5 minutes. Do not share this code.";

        boolean smsDispatched = false;
        if (SmsNotificationManager.hasSmsPermission(this) && !phoneNumber.isEmpty()) {
            try {
                SmsManager smsManager;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    smsManager = getSystemService(SmsManager.class);
                } else {
                    smsManager = SmsManager.getDefault();
                }

                if (smsManager != null) {
                    smsManager.sendTextMessage(phoneNumber.trim(), null, smsText, null, null);
                    smsDispatched = true;
                    Log.d(TAG, "OTP SMS sent to " + phoneNumber);
                }
            } catch (Exception e) {
                Log.e(TAG, "Failed to send OTP SMS: " + e.getMessage(), e);
            }
        }

        if (smsDispatched) {
            Toast.makeText(this, "OTP sent via SMS to +91 " + phoneNumber, Toast.LENGTH_SHORT).show();
        } else {
            // Fallback notification if SMS permission was denied or SIM unavailable
            showFallbackOtpNotification(generatedOtp);
            Toast.makeText(this, "SMS unavailable. Check notification bar for OTP.", Toast.LENGTH_LONG).show();
        }

        startResendTimer();
    }

    private void showFallbackOtpNotification(String otp) {
        if (!SmsNotificationManager.hasNotificationPermission(this)) return;
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    OTP_CHANNEL_ID,
                    "OTP Verification",
                    NotificationManager.IMPORTANCE_HIGH
            );
            manager.createNotificationChannel(channel);
        }

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, OTP_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle("SmartSpend Verification OTP")
                .setContentText("Your OTP is: " + otp)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);

        manager.notify(2001, builder.build());
    }

    private void startResendTimer() {
        if (countDownTimer != null) {
            countDownTimer.cancel();
        }

        countDownTimer = new CountDownTimer(30000, 1000) {
            @Override
            public void onTick(long millisUntilFinished) {
                tvTimer.setText(getString(R.string.resend_otp_in, millisUntilFinished / 1000));
            }

            @Override
            public void onFinish() {
                tvTimer.setVisibility(View.GONE);
                tvResendOtp.setVisibility(View.VISIBLE);
            }
        }.start();
    }

    private void verifyOtpCode() {
        String code = (etOtp.getText() != null) ? etOtp.getText().toString().trim() : "";
        if (code.length() != 6) {
            etOtp.setError("Please enter a 6-digit OTP");
            return;
        }

        if (generatedOtp.isEmpty()) {
            Toast.makeText(this, "No OTP generated yet. Tap Resend OTP.", Toast.LENGTH_SHORT).show();
            return;
        }

        if (System.currentTimeMillis() - otpGeneratedTime > OTP_EXPIRY_MS) {
            etOtp.setError("OTP expired. Please tap Resend OTP.");
            return;
        }

        if (!code.equals(generatedOtp)) {
            etOtp.setError("Invalid OTP. Please check the SMS and try again.");
            return;
        }

        progressBar.setVisibility(View.VISIBLE);
        btnVerifyOtp.setEnabled(false);

        btnVerifyOtp.postDelayed(() -> {
            progressBar.setVisibility(View.GONE);
            btnVerifyOtp.setEnabled(true);
            setResult(RESULT_OK);
            finish();
        }, 500);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (countDownTimer != null) {
            countDownTimer.cancel();
        }
    }
}