package com.example.smartspend.activities;

import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.adapters.AlertAdapter;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.Alert;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.ArrayList;
import java.util.List;

public class SpendingAlertActivity extends AppCompatActivity {
    private ImageView ivStatusIcon;
    private TextView tvStatusHeader;
    private TextView tvCurrentLimitStatus;
    private TextView tvCurrentSpendingStatus;
    private TextView tvCurrentExcessStatus;
    private TextView tvCurrentAlertDelivery;
    private RecyclerView rvAlertHistory;
    private TextView tvEmptyAlerts;
    private ProgressBar progressBar;

    private AlertAdapter alertAdapter;
    private PreferenceManager prefManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StudentTabs.show(this, R.layout.activity_spending_alert, R.id.nav_alerts);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        prefManager = new PreferenceManager(this);

        ivStatusIcon = findViewById(R.id.ivStatusIcon);
        tvStatusHeader = findViewById(R.id.tvStatusHeader);
        tvCurrentLimitStatus = findViewById(R.id.tvCurrentLimitStatus);
        tvCurrentSpendingStatus = findViewById(R.id.tvCurrentSpendingStatus);
        tvCurrentExcessStatus = findViewById(R.id.tvCurrentExcessStatus);
        tvCurrentAlertDelivery = findViewById(R.id.tvCurrentAlertDelivery);
        rvAlertHistory = findViewById(R.id.rvAlertHistory);
        tvEmptyAlerts = findViewById(R.id.tvEmptyAlerts);
        progressBar = findViewById(R.id.progressBar);

        rvAlertHistory.setLayoutManager(new LinearLayoutManager(this));
        alertAdapter = new AlertAdapter();
        rvAlertHistory.setAdapter(alertAdapter);

        loadAlertData();
    }

    private void loadAlertData() {
        progressBar.setVisibility(View.VISIBLE);
        String passedChildId = getIntent().getStringExtra("CHILD_ID");
        String passedParentPhone = getIntent().getStringExtra("PARENT_PHONE");

        String childId = (passedChildId != null && !passedChildId.isEmpty())
                ? passedChildId : prefManager.getUserUid();
        String parentPhone = (passedParentPhone != null && !passedParentPhone.isEmpty())
                ? passedParentPhone : prefManager.getParentPhone();

        if (childId == null || childId.isEmpty()) {
            progressBar.setVisibility(View.GONE);
            tvEmptyAlerts.setVisibility(View.VISIBLE);
            rvAlertHistory.setVisibility(View.GONE);
            return;
        }

        FirebaseHelper helper = FirebaseHelper.getInstance();

        // 1. Get Spending Limit and calculate status
        helper.getSpendingLimitForChild(childId, parentPhone, limitTask -> {
            SpendingLimit limit = null;
            if (limitTask.isSuccessful() && limitTask.getResult() != null && limitTask.getResult().exists()) {
                limit = limitTask.getResult().toObject(SpendingLimit.class);
            }

            if (limit == null) {
                progressBar.setVisibility(View.GONE);
                tvStatusHeader.setText("Budget unavailable. Check connection.");
                return;
            }

            SpendingLimit finalLimit = limit;
            SpendingCalculator.calculateSpending(childId, finalLimit, new SpendingCalculator.OnCalculationCallback() {
                @Override
                public void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded) {
                    tvCurrentLimitStatus.setText(String.format("Approved Limit: ₹%.2f (%s)", limitAmount, finalLimit.getLimitPeriod()));
                    tvCurrentSpendingStatus.setText(String.format("Current Spending: ₹%.2f", totalSpent));

                    if (isExceeded || totalSpent == limitAmount) {
                        ivStatusIcon.setImageResource(R.drawable.ic_warning);
                        tvStatusHeader.setText(isExceeded ? "Limit exceeded" : "Budget exhausted");
                        tvStatusHeader.setTextColor(getColor(R.color.smartspend_error));
                        tvCurrentExcessStatus.setVisibility(View.VISIBLE);
                        tvCurrentExcessStatus.setText(String.format("Excess Amount: ₹%.2f", remainingOrExcess));
                        tvCurrentAlertDelivery.setText("Budget alerts are listed below.");
                    } else {
                        ivStatusIcon.setImageResource(R.drawable.ic_check_circle);
                        tvStatusHeader.setText("Status: Within Budget");
                        tvStatusHeader.setTextColor(getColor(R.color.smartspend_success));
                        tvCurrentExcessStatus.setVisibility(View.VISIBLE);
                        tvCurrentExcessStatus.setTextColor(getColor(R.color.smartspend_success));
                        tvCurrentExcessStatus.setText(String.format("Remaining Allowance: ₹%.2f", remainingOrExcess));
                        tvCurrentAlertDelivery.setText("No excess alerts triggered.");
                    }
                }

                @Override
                public void onError(String message) {
                    // Ignore
                }
            });

            // 2. Load historical alerts from Firestore
            helper.getAlertsForChild(childId, alertTask -> {
                progressBar.setVisibility(View.GONE);
                if (alertTask.isSuccessful() && alertTask.getResult() != null && !alertTask.getResult().isEmpty()) {
                    List<Alert> alerts = new ArrayList<>();
                    for (DocumentSnapshot doc : alertTask.getResult().getDocuments()) {
                        Alert a = doc.toObject(Alert.class);
                        if (a != null) alerts.add(a);
                    }
                    java.util.Collections.sort(alerts, (a, b) -> Long.compare(b.getCreatedAt(), a.getCreatedAt()));
                    alertAdapter.setAlerts(alerts);
                    tvEmptyAlerts.setVisibility(View.GONE);
                    rvAlertHistory.setVisibility(View.VISIBLE);
                } else {
                    alertAdapter.setAlerts(new ArrayList<>());
                    tvEmptyAlerts.setVisibility(View.VISIBLE);
                    rvAlertHistory.setVisibility(View.GONE);
                }
            });
        });
    }
}
