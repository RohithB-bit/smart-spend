package com.example.smartspend.activities;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.telephony.SmsManager;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.example.smartspend.R;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.models.User;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.Locale;
import java.util.Random;

public class ParentDashboardActivity extends AppCompatActivity {
    private ProgressBar parentProgressBar;
    private LinearLayout layoutOtpGate;
    private TextView tvOtpSentInfo;
    private EditText etParentPhoneGate;
    private MaterialButton btnSendParentOtp;
    private EditText etParentOtp;
    private MaterialButton btnVerifyParentOtp;
    private MaterialButton btnResendParentOtp;

    private ScrollView scrollParentContent;
    private TextView tvParentChildName;
    private TextView tvParentPeriodBadge;
    private TextView tvParentSpentAmount;
    private TextView tvParentLimitStatus;
    private LinearProgressIndicator parentSpendingBar;

    private EditText etNewLimitAmount;
    private RadioGroup rgParentLimitPeriod;
    private RadioButton rbParentPerTx;
    private RadioButton rbParentDaily;
    private RadioButton rbParentWeekly;
    private RadioButton rbParentMonthly;
    private MaterialButton btnSaveParentLimit;

    private MaterialButton btnParentViewReports;
    private MaterialButton btnParentViewAlerts;
    private MaterialButton btnParentViewHistory;

    private PreferenceManager prefManager;
    private SpendingLimit currentLimit;
    private String generatedOtp = "";
    private boolean isUnlocked = false;

    private String targetChildId = "";
    private String targetChildName = "";
    private String targetParentPhone = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_parent_dashboard);

        prefManager = new PreferenceManager(this);

        MaterialToolbar toolbar = findViewById(R.id.toolbarParent);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        parentProgressBar = findViewById(R.id.parentProgressBar);
        layoutOtpGate = findViewById(R.id.layoutOtpGate);
        tvOtpSentInfo = findViewById(R.id.tvOtpSentInfo);
        etParentPhoneGate = findViewById(R.id.etParentPhoneGate);
        btnSendParentOtp = findViewById(R.id.btnSendParentOtp);
        etParentOtp = findViewById(R.id.etParentOtp);
        btnVerifyParentOtp = findViewById(R.id.btnVerifyParentOtp);
        btnResendParentOtp = findViewById(R.id.btnResendParentOtp);

        scrollParentContent = findViewById(R.id.scrollParentContent);
        tvParentChildName = findViewById(R.id.tvParentChildName);
        tvParentPeriodBadge = findViewById(R.id.tvParentPeriodBadge);
        tvParentSpentAmount = findViewById(R.id.tvParentSpentAmount);
        tvParentLimitStatus = findViewById(R.id.tvParentLimitStatus);
        parentSpendingBar = findViewById(R.id.parentSpendingBar);

        etNewLimitAmount = findViewById(R.id.etNewLimitAmount);
        rgParentLimitPeriod = findViewById(R.id.rgParentLimitPeriod);
        rbParentPerTx = findViewById(R.id.rbParentPerTx);
        rbParentDaily = findViewById(R.id.rbParentDaily);
        rbParentWeekly = findViewById(R.id.rbParentWeekly);
        rbParentMonthly = findViewById(R.id.rbParentMonthly);
        btnSaveParentLimit = findViewById(R.id.btnSaveParentLimit);

        btnParentViewReports = findViewById(R.id.btnParentViewReports);
        btnParentViewAlerts = findViewById(R.id.btnParentViewAlerts);
        btnParentViewHistory = findViewById(R.id.btnParentViewHistory);

        btnSendParentOtp.setOnClickListener(v -> lookupChildAndSendOtp());
        btnVerifyParentOtp.setOnClickListener(v -> verifyOtp());
        btnResendParentOtp.setOnClickListener(v -> lookupChildAndSendOtp());
        btnSaveParentLimit.setOnClickListener(v -> saveUpdatedLimit());

        btnParentViewReports.setOnClickListener(v -> {
            Intent intent = new Intent(this, SpendingReportActivity.class);
            intent.putExtra("CHILD_ID", targetChildId);
            intent.putExtra("CHILD_NAME", targetChildName);
            startActivity(intent);
        });
        btnParentViewAlerts.setOnClickListener(v -> {
            Intent intent = new Intent(this, SpendingAlertActivity.class);
            intent.putExtra("CHILD_ID", targetChildId);
            startActivity(intent);
        });

        btnParentViewHistory.setOnClickListener(v -> {
            Intent intent = new Intent(this, TransactionHistoryActivity.class);
            intent.putExtra("CHILD_ID", targetChildId);
            startActivity(intent);
        });

        if (!SmsNotificationManager.hasSmsPermission(this)) {
            SmsNotificationManager.requestSmsPermission(this, SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE);
        }

        // Pre-fill if opened from an active child session
        String savedParentPhone = prefManager.getParentPhone();
        String savedChildId = prefManager.getUserUid();
        if (savedParentPhone != null && !savedParentPhone.trim().isEmpty()
                && savedChildId != null && !savedChildId.trim().isEmpty()) {
            targetParentPhone = savedParentPhone.trim();
            targetChildId = savedChildId.trim();
            targetChildName = prefManager.getChildName();
            etParentPhoneGate.setText(targetParentPhone);
            sendParentAccessOtp(targetParentPhone);
        } else {
            tvOtpSentInfo.setText("Enter your registered parent mobile number to receive a 6-digit verification OTP.");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isUnlocked) {
            loadParentOverview();
        }
    }

    private void lookupChildAndSendOtp() {
        String enteredPhone = etParentPhoneGate.getText().toString().trim();
        if (enteredPhone.length() < 10) {
            Toast.makeText(this, "Enter a valid 10-digit parent mobile number.", Toast.LENGTH_SHORT).show();
            return;
        }

        parentProgressBar.setVisibility(View.VISIBLE);
        btnSendParentOtp.setEnabled(false);

        FirebaseHelper.getInstance().getChildByParentPhone(enteredPhone, task -> {
            if (isFinishing() || isDestroyed()) return;
            parentProgressBar.setVisibility(View.GONE);
            btnSendParentOtp.setEnabled(true);

            if (task.isSuccessful() && task.getResult() != null && !task.getResult().isEmpty()) {
                DocumentSnapshot doc = task.getResult().getDocuments().get(0);
                User child = doc.toObject(User.class);
                if (child != null && child.getUid() != null) {
                    targetChildId = child.getUid();
                    targetChildName = child.getName() != null ? child.getName() : "Child";
                    targetParentPhone = enteredPhone;
                    sendParentAccessOtp(targetParentPhone);
                    return;
                }
            }

            // Fallback if opened from an active session with matching phone
            if (enteredPhone.equals(prefManager.getParentPhone()) && prefManager.getUserUid() != null) {
                targetChildId = prefManager.getUserUid();
                targetChildName = prefManager.getChildName();
                targetParentPhone = enteredPhone;
                sendParentAccessOtp(targetParentPhone);
            } else {
                Toast.makeText(this, "No linked student found for this parent mobile number.", Toast.LENGTH_LONG).show();
            }
        });
    }

    private void sendParentAccessOtp(String phone) {
        int code = 100000 + new Random().nextInt(900000);
        generatedOtp = String.valueOf(code);
        tvOtpSentInfo.setText("A 6-digit verification OTP was sent to " + phone + ".");

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "SMS permission missing. Please allow SMS permission and tap Send OTP again.", Toast.LENGTH_LONG).show();
            return;
        }

        try {
            SmsManager smsManager = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                    ? getSystemService(SmsManager.class)
                    : SmsManager.getDefault();

            if (smsManager != null) {
                String msg = "SmartSpend Parent Access OTP: " + generatedOtp + ". Do not share.";
                smsManager.sendTextMessage(phone, null, msg, null, null);
                Toast.makeText(this, "Parent OTP sent via SMS.", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Failed to send OTP SMS: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void verifyOtp() {
        String entered = etParentOtp.getText().toString().trim();
        if (generatedOtp.isEmpty()) {
            Toast.makeText(this, "Tap 'Send Verification OTP' first.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (entered.isEmpty()) {
            Toast.makeText(this, "Enter the 6-digit OTP.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (entered.equals(generatedOtp)) {
            unlockDashboard();
        } else {
            Toast.makeText(this, "Invalid OTP. Please try again.", Toast.LENGTH_SHORT).show();
        }
    }

    private void unlockDashboard() {
        isUnlocked = true;
        layoutOtpGate.setVisibility(View.GONE);
        scrollParentContent.setVisibility(View.VISIBLE);

        tvParentChildName.setText((targetChildName != null && !targetChildName.isEmpty())
                ? targetChildName + "'s Spending"
                : "Child Spending");

        loadParentOverview();
    }

    private void loadParentOverview() {
        if (targetChildId == null || targetChildId.isEmpty()) return;

        parentProgressBar.setVisibility(View.VISIBLE);

        FirebaseHelper.getInstance().getSpendingLimitForChild(targetChildId, targetParentPhone, task -> {
            if (isFinishing() || isDestroyed()) return;

            if (task.isSuccessful() && task.getResult() != null && task.getResult().exists()) {
                currentLimit = task.getResult().toObject(SpendingLimit.class);
            }

            if (currentLimit == null) {
                currentLimit = new SpendingLimit(
                        targetChildId, targetParentPhone, targetChildId, 1000.0,
                        SpendingLimit.PERIOD_DAILY, System.currentTimeMillis(), System.currentTimeMillis()
                );
            }

            populateLimitForm(currentLimit);
            refreshLiveSpending(targetChildId, currentLimit);
        });
    }

    private void populateLimitForm(SpendingLimit limit) {
        etNewLimitAmount.setText(String.format(Locale.US, "%.0f", limit.getLimitAmount()));
        String period = limit.getLimitPeriod();
        tvParentPeriodBadge.setText(period + " Limit");

        if (SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period)) {
            rbParentPerTx.setChecked(true);
        } else if (SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period)) {
            rbParentWeekly.setChecked(true);
        } else if (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)) {
            rbParentMonthly.setChecked(true);
        } else {
            rbParentDaily.setChecked(true);
        }
    }

    private void refreshLiveSpending(String childId, SpendingLimit limit) {
        SpendingCalculator.calculateSpending(childId, limit, new SpendingCalculator.OnCalculationCallback() {
            @Override
            public void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded) {
                if (isFinishing() || isDestroyed()) return;
                parentProgressBar.setVisibility(View.GONE);

                tvParentSpentAmount.setText(String.format(Locale.US, "₹%.2f / ₹%.2f", totalSpent, limitAmount));
                int progress = (limitAmount > 0) ? (int) Math.min(100, (totalSpent / limitAmount) * 100) : 0;
                parentSpendingBar.setProgress(progress);

                boolean isPerTx = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(limit.getLimitPeriod());
                boolean isNear = !isExceeded && !isPerTx && limitAmount > 0 && (totalSpent / limitAmount) >= 0.80;

                if (isExceeded) {
                    tvParentLimitStatus.setText(String.format(Locale.US, "Limit exceeded by ₹%.2f", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(getColor(R.color.smartspend_error));
                    parentSpendingBar.setIndicatorColor(getColor(R.color.smartspend_error));
                } else if (isNear) {
                    int amber = Color.parseColor("#D97706");
                    tvParentLimitStatus.setText(String.format(Locale.US, "Near limit (80%%+) — ₹%.2f left", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(amber);
                    parentSpendingBar.setIndicatorColor(amber);
                } else {
                    tvParentLimitStatus.setText(String.format(Locale.US, "Within budget — ₹%.2f remaining", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(getColor(R.color.smartspend_success));
                    parentSpendingBar.setIndicatorColor(getColor(R.color.smartspend_primary));
                }
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) return;
                parentProgressBar.setVisibility(View.GONE);
                Toast.makeText(ParentDashboardActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void saveUpdatedLimit() {
        String amtStr = etNewLimitAmount.getText().toString().trim();
        if (amtStr.isEmpty()) {
            Toast.makeText(this, "Enter a spending limit amount.", Toast.LENGTH_SHORT).show();
            return;
        }

        double newAmount;
        try {
            newAmount = Double.parseDouble(amtStr);
            if (newAmount <= 0) {
                Toast.makeText(this, "Limit must be greater than 0.", Toast.LENGTH_SHORT).show();
                return;
            }
        } catch (NumberFormatException e) {
            Toast.makeText(this, "Invalid amount.", Toast.LENGTH_SHORT).show();
            return;
        }

        String selectedPeriod = SpendingLimit.PERIOD_DAILY;
        int checkedId = rgParentLimitPeriod.getCheckedRadioButtonId();
        if (checkedId == R.id.rbParentPerTx) {
            selectedPeriod = SpendingLimit.PERIOD_PER_TRANSACTION;
        } else if (checkedId == R.id.rbParentWeekly) {
            selectedPeriod = SpendingLimit.PERIOD_WEEKLY;
        } else if (checkedId == R.id.rbParentMonthly) {
            selectedPeriod = SpendingLimit.PERIOD_MONTHLY;
        }

        long now = System.currentTimeMillis();
        long createdAt = (currentLimit != null && currentLimit.getCreatedAt() > 0) ? currentLimit.getCreatedAt() : now;

        SpendingLimit updated = new SpendingLimit(
                targetChildId,
                targetParentPhone,
                targetChildId,
                newAmount,
                selectedPeriod,
                createdAt,
                now
        );

        btnSaveParentLimit.setEnabled(false);
        parentProgressBar.setVisibility(View.VISIBLE);

        FirebaseHelper.getInstance().saveSpendingLimit(updated, task -> {
            if (isFinishing() || isDestroyed()) return;
            btnSaveParentLimit.setEnabled(true);
            parentProgressBar.setVisibility(View.GONE);

            if (task.isSuccessful()) {
                currentLimit = updated;
                tvParentPeriodBadge.setText(updated.getLimitPeriod() + " Limit");
                Toast.makeText(this, "Spending limit updated!", Toast.LENGTH_SHORT).show();
                refreshLiveSpending(targetChildId, updated);
            } else {
                Toast.makeText(this, "Failed to update limit. Check internet.", Toast.LENGTH_SHORT).show();
            }
        });
    }
}