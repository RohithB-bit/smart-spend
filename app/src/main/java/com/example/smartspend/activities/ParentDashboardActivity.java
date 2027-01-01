package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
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

import com.example.smartspend.R;
import com.example.smartspend.BuildConfig;
import com.example.smartspend.models.ExpensePrivacy;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.utils.DateUtils;
import com.example.smartspend.utils.DashboardMoney;
import com.example.smartspend.firebase.ParentCodes;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.firebase.PendingCredits;
import com.example.smartspend.models.SpendingLimit;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.Locale;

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

    private com.google.firebase.firestore.ListenerRegistration spendingListener;
    private com.google.firebase.firestore.ListenerRegistration repaymentListener;
    private Object creditEntries;
    private PendingCredits.Summary pendingCredits;
    private boolean creditsCached;
    private SpendingLimit currentLimit;
    private boolean isUnlocked = false;

    private String targetChildId = "";
    private String targetChildName = "";
    private String targetParentPhone = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_parent_dashboard);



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

        btnSendParentOtp.setVisibility(View.GONE);
        btnResendParentOtp.setVisibility(View.GONE);
        btnVerifyParentOtp.setOnClickListener(v -> verifyCode(etParentOtp, false));
        findViewById(R.id.approveExtra).setOnClickListener(v -> {
            EditText input = new EditText(this);
            input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            input.setHint("6-digit allowance OTP");
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Approve extra allowance")
                    .setMessage("Check the amount in the SMS. Extra funds last for this budget period only (today for per-transaction limits). Saving a new regular limit replaces the extra.")
                    .setView(input).setNegativeButton("Cancel", null)
                    .setPositiveButton("Approve", (d, w) -> verifyCode(input, true)).show();
        });
        btnSaveParentLimit.setOnClickListener(v -> saveUpdatedLimit());

        btnParentViewReports.setOnClickListener(v -> {
            Intent intent = new Intent(this, SpendingReportActivity.class);
            intent.putExtra("CHILD_ID", targetChildId);
            intent.putExtra("CHILD_NAME", targetChildName);
            startActivity(intent);
        });
        btnParentViewAlerts.setOnClickListener(v -> {
            Intent intent = new Intent(this, SpendingAlertActivity.class);
            intent.putExtra("PARENT_PHONE", targetParentPhone);
            intent.putExtra("CHILD_ID", targetChildId);
            startActivity(intent);
        });

        if(BuildConfig.VERIFICATION_PREVIEW) btnParentViewHistory.setText("Daily spending totals");
        btnParentViewHistory.setOnClickListener(v -> {
            if(BuildConfig.VERIFICATION_PREVIEW) {
                if(isUnlocked) showDailySpending();
                return;
            }
            Intent intent = new Intent(this, TransactionHistoryActivity.class);
            intent.putExtra("CHILD_ID", targetChildId);
            startActivity(intent);
        });

        targetChildId = getIntent().getStringExtra("CHILD_ID");
        targetParentPhone = getIntent().getStringExtra("PARENT_PHONE");
        targetChildName = getIntent().getStringExtra("CHILD_NAME");
        if (targetChildId == null || targetParentPhone == null) {
            finish();
            return;
        }
        etParentPhoneGate.setText(targetParentPhone);
        etParentPhoneGate.setEnabled(false);
        tvOtpSentInfo.setText("On your student’s phone, open the dashboard menu and tap “Send parent login OTP”. Enter the code here within 5 minutes.");
    }

    private void showDailySpending() {
        btnParentViewHistory.setEnabled(false);
        FirebaseHelper.getInstance().getNetHistory(targetChildId,task->{
            if(isDestroyed() || isFinishing()) return;
            btnParentViewHistory.setEnabled(true);
            if(!isUnlocked || !hasWindowFocus()) return;
            if(!task.isSuccessful()) {
                Toast.makeText(this,"Could not load spending totals.",Toast.LENGTH_SHORT).show();
                return;
            }
            var expenses=new java.util.ArrayList<SpendTransaction>();
            for(var doc:task.getResult().rows().getDocuments()) {
                var amount=doc.getDouble("amount");
                var date=doc.getLong("transactionDate");
                if(date==null) date=doc.getLong("createdAt");
                if(amount!=null && date!=null)
                    expenses.add(new SpendTransaction(doc.getId(),targetChildId,amount,null,null,date,date));
            }
            var days=ExpensePrivacy.daily(expenses,task.getResult().repayments());
            String[] labels=new String[days.size()];
            for(int i=0;i<days.size();i++){
                var day=days.get(i);
                labels[i]=DateUtils.formatDate(day.date())+"   ·   "+DashboardMoney.format(day.net()/100.0)
                        +(day.net()==day.gross()?"":" after repayments");
            }
            var dialog=new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Daily spending totals").setPositiveButton("Close",null);
            if(days.isEmpty()) dialog.setMessage("No recorded expenses yet.");
            else dialog.setItems(labels,null);
            dialog.show();
        });
    }

    private void verifyCode(EditText input, boolean allowance) {
        String code = input.getText().toString().trim();
        if (!code.matches("[0-9]{6}")) {
            Toast.makeText(this, "Enter a six-digit code.", Toast.LENGTH_SHORT).show();
            return;
        }
        btnVerifyParentOtp.setEnabled(false);
        ParentCodes.verify(targetChildId, targetParentPhone, code, allowance).addOnCompleteListener(task -> {
            if (isFinishing() || isDestroyed()) return;
            btnVerifyParentOtp.setEnabled(true);
            if (!task.isSuccessful() || !Boolean.TRUE.equals(task.getResult())) {
                Toast.makeText(this, task.isSuccessful() ? "Code invalid, expired or already used." :
                        "Verification failed. Check the connection.", Toast.LENGTH_LONG).show();
            } else if (allowance) {
                Toast.makeText(this, "Allowance approved.", Toast.LENGTH_SHORT).show();
                loadParentOverview();
            } else {
                unlockDashboard();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (isUnlocked) watchSpending();
    }

    private void watchSpending() {
        if (spendingListener != null) return;
        if (com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW) {
            repaymentListener=FirebaseHelper.getInstance().getDb().collection(Constants.COLLECTION_USERS)
                    .document(targetChildId).addSnapshotListener((snapshot,error)->{
                          if(snapshot!=null && snapshot.exists()) {
                              creditEntries=snapshot.get(Repayments.FIELD);
                              pendingCredits=PendingCredits.summary(snapshot.get(PendingCredits.FIELD),creditEntries);
                              creditsCached=snapshot.getMetadata().isFromCache();
                          } else pendingCredits=null;
                          if(currentLimit!=null) refreshLiveSpending(targetChildId,currentLimit);
                    });
        }
        spendingListener = FirebaseHelper.getInstance().getDb().collection(Constants.COLLECTION_TRANSACTIONS)
                .whereEqualTo("childId", targetChildId).addSnapshotListener((snapshot, error) -> {
                    if (error != null) {
                        Toast.makeText(this, "Live spending unavailable. Sign in again.", Toast.LENGTH_LONG).show();
                    } else if (currentLimit != null) {
                        refreshLiveSpending(targetChildId, currentLimit);
                    }
                });
    }

    @Override
    protected void onStop() {
        if (spendingListener != null) spendingListener.remove();
        if (repaymentListener != null) repaymentListener.remove();
        repaymentListener=null;
        spendingListener = null;
        super.onStop();
    }

    private void unlockDashboard() {
        isUnlocked = true;
        watchSpending();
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
                parentProgressBar.setVisibility(View.GONE);
                Toast.makeText(this, "Budget unavailable. Check your connection.", Toast.LENGTH_LONG).show();
                return;
            }

            populateLimitForm(currentLimit);
            refreshLiveSpending(targetChildId, currentLimit);
        });
    }

    private void populateLimitForm(SpendingLimit limit) {
        etNewLimitAmount.setText(String.format(Locale.US, "%.2f", limit.regularAmount()));
        String period = limit.getLimitPeriod();
        tvParentPeriodBadge.setText(period + " limit");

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
        if(com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW) {
            long now=System.currentTimeMillis();
            String period=limit.getLimitPeriod();
            if(period==null || SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period)) period="Daily";
            long start=SpendingCalculator.getPeriodStartTime(period,now);
            long total=Repayments.income(creditEntries,start,now,period).total();
            TextView income=findViewById(R.id.tvExternalIncome);
            income.setText(pendingCredits==null ? "Credit summary unavailable" :
                    period+" external income  ·  "+DashboardMoney.format(total/100.0)
                    +"\nAwaiting review ("+pendingCredits.count()+")  ·  "+DashboardMoney.format(pendingCredits.amount()/100.0)
                    +(creditsCached ? "\nOffline snapshot" : ""));
            income.setVisibility(View.VISIBLE);
        }
        SpendingCalculator.calculateSpending(childId, limit, new SpendingCalculator.OnCalculationCallback() {
            @Override
            public void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded) {
                if (isFinishing() || isDestroyed()) return;
                parentProgressBar.setVisibility(View.GONE);

                tvParentSpentAmount.setText(DashboardMoney.format(totalSpent) + " / " + DashboardMoney.format(limitAmount));
                int progress = DashboardMoney.percent(totalSpent, limitAmount);
                parentSpendingBar.setProgressCompat(progress, true);

                boolean isNear = progress >= 80;

                if (totalSpent == limitAmount) {
                    tvParentLimitStatus.setText("Full budget used");
                    tvParentLimitStatus.setTextColor(getColor(R.color.budget_over));
                    parentSpendingBar.setIndicatorColor(getColor(R.color.budget_over));
                } else if (isExceeded) {
                    tvParentLimitStatus.setText(String.format(Locale.US, "Limit exceeded by ₹%.2f", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(getColor(R.color.budget_over));
                    parentSpendingBar.setIndicatorColor(getColor(R.color.budget_over));
                } else if (isNear) {
                    int amber = getColor(R.color.budget_warning);
                    tvParentLimitStatus.setText(String.format(Locale.US, "80%% or more used · ₹%,.2f left", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(amber);
                    parentSpendingBar.setIndicatorColor(amber);
                } else {
                    tvParentLimitStatus.setText(String.format(Locale.US, "₹%,.2f left to spend", remainingOrExcess));
                    tvParentLimitStatus.setTextColor(getColor(R.color.smartspend_accent));
                    parentSpendingBar.setIndicatorColor(getColor(R.color.smartspend_accent));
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
                tvParentPeriodBadge.setText(updated.getLimitPeriod() + " limit");
                Toast.makeText(this, "Spending limit updated!", Toast.LENGTH_SHORT).show();
                refreshLiveSpending(targetChildId, updated);
            } else {
                Toast.makeText(this, "Failed to update limit. Check internet.", Toast.LENGTH_SHORT).show();
            }
        });
    }
}
