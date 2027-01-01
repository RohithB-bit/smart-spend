package com.example.smartspend.activities;

import android.content.Intent;
import com.example.smartspend.utils.DashboardMoney;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import com.example.smartspend.BuildConfig;
import com.example.smartspend.notifications.PracticePayment;
import com.example.smartspend.notifications.PaymentReview;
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
import com.example.smartspend.firebase.ParentCodes;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.adapters.CategoryAdapter;
import com.example.smartspend.adapters.TransactionAdapter;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.Category;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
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

    private LinearProgressIndicator spendingProgressBar;
    private MaterialCardView cardAlertBanner;
    private MaterialButton btnRequestExtraBudget;
    private TextView tvExcessNotice;
    private RecyclerView rvCategorySummary;
    private RecyclerView rvRecentTransactions;
    private TextView tvEmptyRecent;
    private TextView tvViewAllHistory;
    private MaterialButton fabAddTransaction;
    private ProgressBar progressBar;

    private PreferenceManager prefManager;
    private PaymentReview reviews;
    private void updateReviewCount(){
        if(reviews==null)return;
        MaterialButton queue=findViewById(R.id.reviewQueue);
        int count=reviews.count();
        queue.setVisibility(count==0?View.GONE:View.VISIBLE);
        queue.setText("Review payments ("+count+")");
        queue.setOnClickListener(v->reviews.showList());
    }
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener smsUpdates =
            (prefs,key) -> {
                if(reviews!=null && reviews.queueChanged(key) && !isDestroyed())updateReviewCount();
                if (reviews!=null && reviews.isPending(key) && !isDestroyed()) {
                    updateSpendingSummary();
                }
                if (("smsStatus:" + prefManager.getUserUid()).equals(key)
                          && (prefManager.smsStatus().endsWith("Saved to Activity")
                          || prefManager.smsStatus().endsWith("Repayment applied")) && !isDestroyed()) {
                    refreshSmsExpenses();
                }
            };

    private void refreshSmsExpenses() {
        loadDashboardData();
        if (currentLimit != null && !justSaved) updateSpendingSummary();
    }
    private TransactionAdapter transactionAdapter;
    private CategoryAdapter categoryAdapter;
    private SpendingLimit currentLimit;
    private com.google.firebase.firestore.ListenerRegistration budgetWatch;

    @Override
    protected void onStart() {
        super.onStart();
        if (!prefManager.isLoggedIn()) return;
        updateReviewCount();
        if (BuildConfig.VERIFICATION_PREVIEW) {
            getSharedPreferences(Constants.PREFS_NAME,MODE_PRIVATE).registerOnSharedPreferenceChangeListener(smsUpdates);
            com.example.smartspend.notifications.CreditReview.sync(this,prefManager,()->{});
        }
        budgetWatch = FirebaseHelper.getInstance().getDb().collection(Constants.COLLECTION_SPENDING_LIMITS)
                .document(prefManager.getUserUid()).addSnapshotListener((doc, error) -> {
                    if (isDestroyed() || isFinishing()) return;
                    if (doc != null && doc.exists()) {
                        currentLimit = doc.toObject(SpendingLimit.class);
                        updateSpendingSummary();
                    } else {
                        currentLimit = null;
                        showUnavailable();
                    }
                });
    }

    @Override
    protected void onStop() {
        if (BuildConfig.VERIFICATION_PREVIEW)
            getSharedPreferences(Constants.PREFS_NAME,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(smsUpdates);
        ++summaryVersion;
        currentLimit = null;
        if (budgetWatch != null) budgetWatch.remove();
        super.onStop();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StudentTabs.show(this, R.layout.activity_child_dashboard, R.id.nav_home);

        prefManager = new PreferenceManager(this);
        if (BuildConfig.VERIFICATION_PREVIEW) reviews=new PaymentReview(this,prefManager);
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
        finn = new Finn(findViewById(R.id.finn));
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

        String name = prefManager.getChildName().trim();
        tvGreeting.setText(name.isEmpty() ? "S" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT));
        tvGreeting.setContentDescription(getString(R.string.greeting_format, name));

        setupRecyclerViews();

        if (!SmsNotificationManager.hasSmsPermission(this) || !SmsNotificationManager.hasNotificationPermission(this)
                || (BuildConfig.VERIFICATION_PREVIEW && !SmsNotificationManager.hasReceiveSmsPermission(this))) {
            SmsNotificationManager.requestSmsPermission(this, SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE);
        }

        fabAddTransaction.setOnClickListener(v -> {
            addExpense.launch(new Intent(ChildDashboardActivity.this, AddTransactionActivity.class));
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
        if (finn == null) return;
        finn.resume();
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
        androidx.recyclerview.widget.DividerItemDecoration lines = new androidx.recyclerview.widget.DividerItemDecoration(
                this, LinearLayoutManager.VERTICAL);
        android.graphics.drawable.GradientDrawable divider = new android.graphics.drawable.GradientDrawable();
        divider.setSize(1, 1);
        divider.setColor(getColor(R.color.smartspend_divider));
        lines.setDrawable(divider);
        rvRecentTransactions.addItemDecoration(lines);
        transactionAdapter = new TransactionAdapter(transaction -> {
            Intent intent = new Intent(ChildDashboardActivity.this, TransactionHistoryActivity.class);
            startActivity(intent);
        }, true);
        rvRecentTransactions.setAdapter(transactionAdapter);
    }

    private void loadDashboardData() {
        progressBar.setVisibility(View.VISIBLE);
        String childId = prefManager.getUserUid();
        // onStart already listens for budget changes. Refresh after a save even if the limit is unchanged.
        if (justSaved && currentLimit != null) updateSpendingSummary();
        FirebaseHelper.getInstance().getRecentTransactions(childId, 5, txTask -> {
            progressBar.setVisibility(View.GONE);
            if (txTask.isSuccessful() && txTask.getResult() != null && !txTask.getResult().isEmpty()) {
                List<SpendTransaction> txList = new ArrayList<>();
                  var local=BuildConfig.VERIFICATION_PREVIEW ?
                          new com.example.smartspend.utils.LocalExpenseDetails(this,childId) : null;
                for (DocumentSnapshot doc : txTask.getResult().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                      if(tx!=null && local!=null) local.restore(doc.getId(),tx);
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
    }

    private void showUnavailable() {
        ++summaryVersion;
        tvLimitPeriodBadge.setText(R.string.budget_unavailable);
        tvRemainingAllowance.setText("—");
        tvCurrentLimit.setText("");
        findViewById(R.id.meterGroup).setVisibility(View.GONE);
        cardAlertBanner.setVisibility(View.GONE);
        finn.update(false, false);
    }

    private Finn finn;
    private int summaryVersion;
    private long previewStart, previewLimit;
    private long advisorPeriodStart;
    private int previewVersion = -1;
    private boolean justSaved;
    private final androidx.activity.result.ActivityResultLauncher<Intent> addExpense =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
                    result -> justSaved = result.getResultCode() == RESULT_OK);

    @Override
    protected void onPause() {
        if (finn != null) finn.pause();
        super.onPause();
    }

    private void updateSpendingSummary() {
        if (currentLimit == null) return;
        int version = ++summaryVersion;
        String period = currentLimit.getLimitPeriod();
        final long periodStart = BuildConfig.ADAPTIVE_REVIEW
                ? SpendingCalculator.getPeriodStartTime(period,System.currentTimeMillis()) : 0;
        boolean perPurchase = SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period);
        int heading = perPurchase ? R.string.left_tx
                : SpendingLimit.PERIOD_MONTHLY.equalsIgnoreCase(period) ? R.string.left_month
                : SpendingLimit.PERIOD_WEEKLY.equalsIgnoreCase(period) ? R.string.left_week : R.string.left_day;

        SpendingCalculator.calculateSpending(prefManager.getUserUid(), currentLimit, new SpendingCalculator.OnCalculationCallback() {
            @Override
            public void onCalculated(double spent, double limit, double difference, boolean over) {
                if (version != summaryVersion || isDestroyed()) return;
                int percent = DashboardMoney.percent(spent, limit);
                if (BuildConfig.VERIFICATION_PREVIEW && !perPurchase && spent >= 0 && limit > 0) {
                    previewStart = Math.round(spent * 100);
                    previewLimit = Math.round(limit * 100);
                    previewVersion = version;
                    advisorPeriodStart = periodStart;
                    reviews.consider(previewStart,previewLimit,period);
                }
                boolean exhausted = over || percent == 100;
                boolean near = !exhausted && percent >= 80;
                int ink = getColor(exhausted ? R.color.smartspend_error : near
                        ? R.color.smartspend_warning : R.color.smartspend_primary);
                tvLimitPeriodBadge.setText(heading);
                tvRemainingAllowance.setText(DashboardMoney.format(over ? -difference : difference));
                tvRemainingAllowance.setTextColor(near || exhausted ? ink : getColor(R.color.smartspend_text));
                String label = perPurchase ? "per-transaction" : period == null ? "daily" : period.toLowerCase(java.util.Locale.ROOT);
                tvCurrentLimit.setText(getString(R.string.limit_line, DashboardMoney.format(limit), label));
                tvTotalSpent.setText(getString(R.string.spent_line, DashboardMoney.format(spent)));
                findViewById(R.id.meterGroup).setVisibility(View.VISIBLE);
                TextView usage = findViewById(R.id.tvBudgetPercent);
                usage.setText(over ? getString(R.string.over_label) : getString(R.string.percent_used, percent));
                usage.setTextColor(ink);
                spendingProgressBar.setIndicatorColor(near || exhausted ? ink : getColor(R.color.meter_fill));
                spendingProgressBar.setProgressCompat(percent, true);
                cardAlertBanner.setVisibility(near || exhausted ? View.VISIBLE : View.GONE);
                if (near || exhausted) {
                    int fill = getColor(exhausted ? R.color.smartspend_error_light : R.color.smartspend_warning_light);
                    cardAlertBanner.setCardBackgroundColor(fill);
                    cardAlertBanner.setStrokeColor(fill);
                    TextView title = findViewById(R.id.budgetStatusTitle);
                    title.setText(over ? R.string.past_budget : exhausted ? R.string.at_budget : R.string.near_budget);
                    title.setTextColor(ink);
                    android.widget.ImageView icon = findViewById(R.id.budgetStatusIcon);
                    icon.setColorFilter(ink);
                    tvExcessNotice.setText(over ? DashboardMoney.format(difference) + " over the limit."
                            : exhausted ? "Limit reached." : DashboardMoney.format(difference) + " left.");
                }
                finn.update(exhausted, near);
                if (justSaved) {
                    justSaved = false;
                    finn.saved();
                }
            }

            @Override
            public void onMonthSaved(long monthStart) {
                if (version != summaryVersion || isDestroyed()) return;
                String key = "celebrated_" + prefManager.getUserUid();
                android.content.SharedPreferences prefs = getPreferences(MODE_PRIVATE);
                if (prefs.getLong(key, 0) < monthStart && finn.celebrate()) {
                    prefs.edit().putLong(key, monthStart).apply();
                }
            }

            @Override
            public void onError(String message) {
                if (version != summaryVersion || isDestroyed()) return;
                showUnavailable();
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
                        if (!(amount >= 0.01 && amount <= 1000000) || Math.abs(amount * 100 - Math.round(amount * 100)) > 0.000001) {
                            Toast.makeText(this, "Enter a valid amount.", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        ParentCodes.send(this, prefManager, amount, reason);
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "Invalid amount.", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_dashboard, menu);
        if (BuildConfig.VERIFICATION_PREVIEW) {
            menu.add("Review credits").setOnMenuItemClickListener(item -> {
                new com.example.smartspend.notifications.CreditReview(this,prefManager).show();
                return true;
            });
            if(BuildConfig.PRIVACY_USB)menu.add("Try a review example").setOnMenuItemClickListener(item->{
                reviews.sample();
                return true;
            });
            menu.add("Review payments").setOnMenuItemClickListener(item -> {
                reviews.showList();
                return true;
            });
            if (BuildConfig.ADAPTIVE_REVIEW && android.os.Build.VERSION.SDK_INT >= 26) {
                menu.add("Estimate pending spending").setOnMenuItemClickListener(item -> {
                    int revision = previewVersion;
                    if (currentLimit == null || revision < 0 || revision != summaryVersion ||
                            advisorPeriodStart != SpendingCalculator.getPeriodStartTime(
                                    currentLimit.getLimitPeriod(), System.currentTimeMillis())) {
                        android.widget.Toast.makeText(this, "Refresh a daily, weekly or monthly budget first.",
                                android.widget.Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    reviews.estimate(previewStart, previewLimit, advisorPeriodStart,
                            () -> revision == summaryVersion && currentLimit != null &&
                                    advisorPeriodStart == SpendingCalculator.getPeriodStartTime(
                                            currentLimit.getLimitPeriod(), System.currentTimeMillis()));
                    return true;
                });
            }
            menu.add("Practice SMS sender").setOnMenuItemClickListener(item -> {
                android.widget.EditText input = new android.widget.EditText(this);
                input.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
                input.setHint("10-digit Indian mobile number");
                input.setText(prefManager.practiceSender());
                var dialog = new androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("Practice SMS sender")
                        .setMessage("Use a teammate’s phone. Matching messages add practice expenses and may send real budget alerts. Send by SMS, not RCS.\n\nUPI Rs.10 debited Ref 501")
                        .setView(input).setPositiveButton("Enable", null)
                        .setNeutralButton("Disable", (d, w) -> prefManager.setPracticeSender(""))
                        .setNegativeButton("Cancel", null).show();
                dialog.getButton(-1).setOnClickListener(v -> {
                    String number = PracticePayment.number(input.getText().toString());
                    if (number.isEmpty()) {
                        input.setError("Enter a valid Indian mobile number");
                        return;
                    }
                    prefManager.setPracticeSender(number);
                    dialog.dismiss();
                    android.widget.Toast.makeText(this,"Practice sender enabled",android.widget.Toast.LENGTH_SHORT).show();
                });
                return true;
            });
            menu.add("SMS status").setOnMenuItemClickListener(item -> {
                boolean permission = SmsNotificationManager.hasReceiveSmsPermission(this);
                boolean enabled = !prefManager.practiceSender().isEmpty();
                var status = new AlertDialog.Builder(this).setTitle("Practice SMS status")
                        .setMessage("Receive SMS permission  ·  " + (permission ? "Allowed" : "Missing")
                                + "\nPractice sender  ·  " + (enabled ? "Enabled" : "Disabled")
                                + "\n\n" + prefManager.smsStatus())
                        .setPositiveButton("Close",null);
                if (!permission) status.setNeutralButton("App settings",(d,w) ->
                        startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + getPackageName()))));
                status.show();
                return true;
            });
            menu.add("Test duplicate payments").setOnMenuItemClickListener(item -> {
                if (previewVersion != summaryVersion || currentLimit == null || previewLimit <= 0) {
                    android.widget.Toast.makeText(this, "Wait for a daily, weekly or monthly budget.",
                            android.widget.Toast.LENGTH_LONG).show();
                    return true;
                }
                startActivity(new Intent().setClassName(this, "com.example.smartspend.lab.LabActivity")
                        .putExtra("startPaise", previewStart).putExtra("limitPaise", previewLimit));
                return true;
            });
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_parent_dashboard) {
            ParentCodes.send(this, prefManager, 0, "");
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
