package com.example.smartspend.activities;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.adapters.CategoryAdapter;
import com.example.smartspend.adapters.TransactionAdapter;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.Category;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.BudgetNudgeHelper;
import com.example.smartspend.utils.DateUtils;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.ArrayList;
import java.util.List;

public class ChildDashboardActivity extends AppCompatActivity {
    private TextView tvGreeting;
    private TextView tvLimitPeriodBadge;
    private TextView tvTotalSpent;
    private TextView tvRemainingAllowance;
    private TextView tvCurrentLimit;
    private TextView tvCurrentLimitLabel;
    private LinearProgressIndicator spendingProgressBar;
    private MaterialCardView cardAlertBanner;
    private MaterialButton btnRequestExtraBudget;
    private TextView tvExcessNotice;
    private RecyclerView rvCategorySummary;
    private RecyclerView rvRecentTransactions;
    private TextView tvEmptyRecent;
    private TextView tvViewAllHistory;
    private ExtendedFloatingActionButton fabAddTransaction;
    private ProgressBar progressBar;

    private PreferenceManager prefManager;
    private TransactionAdapter transactionAdapter;
    private CategoryAdapter categoryAdapter;
    private SpendingLimit currentLimit;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_child_dashboard);

        prefManager = new PreferenceManager(this);
        if (!prefManager.isLoggedIn()) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        tvGreeting = findViewById(R.id.tvGreeting);
        tvLimitPeriodBadge = findViewById(R.id.tvLimitPeriodBadge);
        tvTotalSpent = findViewById(R.id.tvTotalSpent);
        tvRemainingAllowance = findViewById(R.id.tvRemainingAllowance);
        tvCurrentLimit = findViewById(R.id.tvCurrentLimit);
        tvCurrentLimitLabel = findViewById(R.id.tvCurrentLimitLabel);
        spendingProgressBar = findViewById(R.id.spendingProgressBar);
        cardAlertBanner = findViewById(R.id.cardAlertBanner);
        btnRequestExtraBudget = findViewById(R.id.btnRequestExtraBudget);
        tvExcessNotice = findViewById(R.id.tvExcessNotice);
        rvCategorySummary = findViewById(R.id.rvCategorySummary);
        rvRecentTransactions = findViewById(R.id.rvRecentTransactions);
        tvEmptyRecent = findViewById(R.id.tvEmptyRecent);
        tvViewAllHistory = findViewById(R.id.tvViewAllHistory);
        fabAddTransaction = findViewById(R.id.fabAddTransaction);
        progressBar = findViewById(R.id.progressBar);

        tvGreeting.setText(getString(R.string.greeting_format, prefManager.getChildName()));

        setupRecyclerViews();

        if (!SmsNotificationManager.hasSmsPermission(this)) {
            SmsNotificationManager.requestSmsPermission(this, SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE);
        }

        fabAddTransaction.setOnClickListener(v -> {
            startActivity(new Intent(ChildDashboardActivity.this, AddTransactionActivity.class));
        });

        tvViewAllHistory.setOnClickListener(v -> {
            startActivity(new Intent(ChildDashboardActivity.this, TransactionHistoryActivity.class));
        });

        cardAlertBanner.setOnClickListener(v -> {
            startActivity(new Intent(ChildDashboardActivity.this, SpendingAlertActivity.class));
        });

        btnRequestExtraBudget.setOnClickListener(v -> showRequestBudgetDialog());
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadDashboardData();
    }

    private void setupRecyclerViews() {
        // Category Grid (3 columns)
        rvCategorySummary.setLayoutManager(new GridLayoutManager(this, 3));
        List<Category> categories = Category.getDefaultCategories();
        categoryAdapter = new CategoryAdapter(categories, category -> {
            Intent intent = new Intent(ChildDashboardActivity.this, TransactionHistoryActivity.class);
            intent.putExtra("FILTER_CATEGORY", category.getName());
            startActivity(intent);
        });
        rvCategorySummary.setAdapter(categoryAdapter);

        // Recent Transactions List
        rvRecentTransactions.setLayoutManager(new LinearLayoutManager(this));
        transactionAdapter = new TransactionAdapter(transaction -> {
            Intent intent = new Intent(ChildDashboardActivity.this, TransactionHistoryActivity.class);
            startActivity(intent);
        });
        rvRecentTransactions.setAdapter(transactionAdapter);
    }

    private void loadDashboardData() {
        progressBar.setVisibility(View.VISIBLE);
        String childId = prefManager.getUserUid();
        String parentPhone = prefManager.getParentPhone();

        FirebaseHelper helper = FirebaseHelper.getInstance();

        // 1. Fetch Spending Limit
        helper.getSpendingLimitForChild(childId, parentPhone, limitTask -> {
            if (limitTask.isSuccessful() && limitTask.getResult() != null && limitTask.getResult().exists()) {
                currentLimit = limitTask.getResult().toObject(SpendingLimit.class);
            }

            if (currentLimit == null) {
                currentLimit = new SpendingLimit(childId, parentPhone, childId, 1000.0, SpendingLimit.PERIOD_DAILY, System.currentTimeMillis(), System.currentTimeMillis());
            }

            updateSpendingSummary();

            // 2. Fetch Recent Transactions
            helper.getRecentTransactions(childId, 5, txTask -> {
                progressBar.setVisibility(View.GONE);
                if (txTask.isSuccessful() && txTask.getResult() != null && !txTask.getResult().isEmpty()) {
                    List<SpendTransaction> txList = new ArrayList<>();
                    for (DocumentSnapshot doc : txTask.getResult().getDocuments()) {
                        SpendTransaction tx = doc.toObject(SpendTransaction.class);
                        if (tx != null) txList.add(tx);
                    }
                    transactionAdapter.setTransactions(txList);
                    tvEmptyRecent.setVisibility(View.GONE);
                    rvRecentTransactions.setVisibility(View.VISIBLE);
                } else {
                    transactionAdapter.setTransactions(new ArrayList<>());
                    tvEmptyRecent.setVisibility(View.VISIBLE);
                    rvRecentTransactions.setVisibility(View.GONE);
                }
            });
        });
    }

    private void updateSpendingSummary() {
        if (currentLimit == null) return;

        String period = currentLimit.getLimitPeriod();
        tvLimitPeriodBadge.setText(period + " Budget");
        tvCurrentLimit.setText(String.format("₹%.2f", currentLimit.getLimitAmount()));
        tvCurrentLimitLabel.setText(getString(R.string.dashboard_limit, period));

        SpendingCalculator.calculateSpending(prefManager.getUserUid(), currentLimit, new SpendingCalculator.OnCalculationCallback() {
            @Override
            public void onCalculated(double totalSpent, double limitAmount, double remainingOrExcess, boolean isExceeded) {
                tvTotalSpent.setText(String.format("₹%.2f", totalSpent));

                int progress = (limitAmount > 0) ? (int) Math.min(100, (totalSpent / limitAmount) * 100) : 0;
                spendingProgressBar.setProgress(progress);

                boolean isPerTx = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period);
                boolean isNearLimit = !isExceeded && !isPerTx && limitAmount > 0 && (totalSpent / limitAmount) >= 0.80;

                if (isExceeded) {
                    cardAlertBanner.setVisibility(View.VISIBLE);
                    btnRequestExtraBudget.setVisibility(View.VISIBLE);
                    tvExcessNotice.setText(String.format("Exceeded by ₹%.2f! Parent alert SMS sent.", remainingOrExcess));
                    tvRemainingAllowance.setText(String.format("- ₹%.2f (Excess)", remainingOrExcess));
                    tvRemainingAllowance.setTextColor(getColor(R.color.smartspend_error));
                    spendingProgressBar.setIndicatorColor(getColor(R.color.smartspend_error));
                } else if (isNearLimit) {
                    int amberColor = Color.parseColor("#D97706");
                    cardAlertBanner.setVisibility(View.VISIBLE);
                    btnRequestExtraBudget.setVisibility(View.VISIBLE);
                    tvExcessNotice.setText(String.format("Heads up: 80%%+ of budget used. Only ₹%.2f left.", remainingOrExcess));
                    tvRemainingAllowance.setText(String.format("₹%.2f (Low)", remainingOrExcess));
                    tvRemainingAllowance.setTextColor(amberColor);
                    spendingProgressBar.setIndicatorColor(amberColor);

                    long now = System.currentTimeMillis();
                    long periodStart = SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period)
                            ? DateUtils.getStartOfWeek(now)
                            : (SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period)
                            ? DateUtils.getStartOfMonth(now)
                            : DateUtils.getStartOfDay(now));
                    BudgetNudgeHelper.show80PercentWarning(ChildDashboardActivity.this, periodStart, totalSpent, limitAmount, remainingOrExcess);
                } else {
                    cardAlertBanner.setVisibility(View.GONE);
                    btnRequestExtraBudget.setVisibility(View.GONE);
                    tvRemainingAllowance.setText(String.format("₹%.2f", remainingOrExcess));
                    tvRemainingAllowance.setTextColor(getColor(R.color.smartspend_success));
                    spendingProgressBar.setIndicatorColor(getColor(R.color.smartspend_primary));
                }
            }

            @Override
            public void onError(String message) {
                // Keep default display
            }
        });
    }

    private void showRequestBudgetDialog() {
        String parentPhone = prefManager.getParentPhone();
        if (parentPhone == null || parentPhone.trim().isEmpty()) {
            Toast.makeText(this, "Parent phone number not configured.", Toast.LENGTH_SHORT).show();
            return;
        }

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 2, pad, 0);

        EditText etAmount = new EditText(this);
        etAmount.setHint("Extra amount needed (e.g. 300)");
        etAmount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        container.addView(etAmount);

        EditText etReason = new EditText(this);
        etReason.setHint("Reason (e.g. College textbook / Cab)");
        etReason.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        container.addView(etReason);

        new AlertDialog.Builder(this)
                .setTitle("Request Extra Allowance")
                .setMessage("Send an SMS request to your parent (" + parentPhone + ").")
                .setView(container)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send Request", (dialog, which) -> {
                    String amtStr = etAmount.getText().toString().trim();
                    String reason = etReason.getText().toString().trim();
                    if (amtStr.isEmpty()) {
                        Toast.makeText(this, "Please enter an amount.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        double amount = Double.parseDouble(amtStr);
                        if (amount <= 0) {
                            Toast.makeText(this, "Enter a valid amount.", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        boolean sent = BudgetNudgeHelper.sendExtraBudgetRequest(
                                this, parentPhone, prefManager.getChildName(), amount, reason);
                        if (sent) {
                            Toast.makeText(this, "Request SMS sent to parent!", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(this, "Could not send SMS. Check SMS permission.", Toast.LENGTH_SHORT).show();
                        }
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "Invalid amount.", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_dashboard, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_parent_dashboard) {
            startActivity(new Intent(this, ParentDashboardActivity.class));
            return true;
        } else if (id == R.id.action_reports) {
            startActivity(new Intent(this, SpendingReportActivity.class));
            return true;
        } else if (id == R.id.action_alerts) {
            startActivity(new Intent(this, SpendingAlertActivity.class));
            return true;
        } else if (id == R.id.action_history) {
            startActivity(new Intent(this, TransactionHistoryActivity.class));
            return true;
        } else if (id == R.id.action_logout) {
            prefManager.clearSession();
            FirebaseHelper.getInstance().getAuth().signOut();
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}