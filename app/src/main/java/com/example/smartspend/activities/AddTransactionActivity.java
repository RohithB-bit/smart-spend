package com.example.smartspend.activities;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.BuildConfig;
import com.example.smartspend.models.ExpensePrivacy;
import com.example.smartspend.utils.LocalExpenseDetails;
import com.example.smartspend.adapters.CategoryAdapter;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.Category;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.notifications.SmsNotificationManager;
import com.example.smartspend.utils.DateUtils;
import com.example.smartspend.utils.PreferenceManager;
import com.example.smartspend.utils.ValidationUtils;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.util.Calendar;
import java.util.List;

public class AddTransactionActivity extends AppCompatActivity {
    private TextInputEditText etAmount;
    private TextInputEditText etDescription;
    private RecyclerView rvCategories;
    private TextView tvDateDisplay;
    private TextView tvTimeDisplay;
    private MaterialButton btnChangeDate;
    private MaterialButton btnChangeTime;
    private MaterialButton btnSaveTransaction;
    private ProgressBar progressBar;

    private CategoryAdapter categoryAdapter;
    private Calendar transactionCalendar;
    private PreferenceManager prefManager;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_add_transaction);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        prefManager = new PreferenceManager(this);
        transactionCalendar = Calendar.getInstance();

        if (!SmsNotificationManager.hasSmsPermission(this)
                || !SmsNotificationManager.hasNotificationPermission(this)) {
            SmsNotificationManager.requestSmsPermission(this, SmsNotificationManager.SMS_PERMISSION_REQUEST_CODE);
        }

        etAmount = findViewById(R.id.etAmount);
        etDescription = findViewById(R.id.etDescription);
        if(BuildConfig.VERIFICATION_PREVIEW) {
            com.google.android.material.textfield.TextInputLayout field=findViewById(R.id.tilDescription);
            field.setHint("Private note (optional)");
            field.setHelperText("Notes stay on this phone. Amount and date still sync. Clearing app data removes local details.");
            findViewById(R.id.keepCategoryLocal).setVisibility(View.VISIBLE);
        }
        rvCategories = findViewById(R.id.rvCategories);
        tvDateDisplay = findViewById(R.id.tvDateDisplay);
        tvTimeDisplay = findViewById(R.id.tvTimeDisplay);
        btnChangeDate = findViewById(R.id.btnChangeDate);
        btnChangeTime = findViewById(R.id.btnChangeTime);
        btnSaveTransaction = findViewById(R.id.btnSaveTransaction);
        progressBar = findViewById(R.id.progressBar);

        updateDateTimeDisplays();

        // Setup Category Selector
        rvCategories.setLayoutManager(new GridLayoutManager(this, 3));
        List<Category> categories = Category.getDefaultCategories();
        categoryAdapter = new CategoryAdapter(categories, null);
        rvCategories.setAdapter(categoryAdapter);

        btnChangeDate.setOnClickListener(v -> showDatePicker());
        btnChangeTime.setOnClickListener(v -> showTimePicker());
        btnSaveTransaction.setOnClickListener(v -> saveTransactionRecord());
    }

    private void updateDateTimeDisplays() {
        tvDateDisplay.setText(getString(R.string.date_label, DateUtils.formatDate(transactionCalendar.getTimeInMillis())));
        tvTimeDisplay.setText(getString(R.string.time_label, DateUtils.formatTime(transactionCalendar.getTimeInMillis())));
    }

    private void showDatePicker() {
        DatePickerDialog dialog = new DatePickerDialog(
                this,
                (view, year, month, dayOfMonth) -> {
                    transactionCalendar.set(Calendar.YEAR, year);
                    transactionCalendar.set(Calendar.MONTH, month);
                    transactionCalendar.set(Calendar.DAY_OF_MONTH, dayOfMonth);
                    updateDateTimeDisplays();
                },
                transactionCalendar.get(Calendar.YEAR),
                transactionCalendar.get(Calendar.MONTH),
                transactionCalendar.get(Calendar.DAY_OF_MONTH)
        );
        dialog.show();
    }

    private void showTimePicker() {
        TimePickerDialog dialog = new TimePickerDialog(
                this,
                (view, hourOfDay, minute) -> {
                    transactionCalendar.set(Calendar.HOUR_OF_DAY, hourOfDay);
                    transactionCalendar.set(Calendar.MINUTE, minute);
                    updateDateTimeDisplays();
                },
                transactionCalendar.get(Calendar.HOUR_OF_DAY),
                transactionCalendar.get(Calendar.MINUTE),
                false
        );
        dialog.show();
    }

    private void saveTransactionRecord() {
        String amountStr = etAmount.getText() != null ? etAmount.getText().toString().trim() : "";
        String description = etDescription.getText() != null ? etDescription.getText().toString().trim() : "";
        Category selectedCategory = categoryAdapter.getSelectedCategory();

        if (!ValidationUtils.isValidAmount(amountStr)) {
            etAmount.setError(getString(R.string.err_invalid_amount));
            return;
        }

        if (selectedCategory == null) {
            Toast.makeText(this, R.string.err_no_category, Toast.LENGTH_SHORT).show();
            return;
        }

        double amount = Double.parseDouble(amountStr);
        String categoryName = selectedCategory.getName();
        long txTime = transactionCalendar.getTimeInMillis();
        String childId = prefManager.getUserUid();
        String childName = prefManager.getChildName();
        String parentPhone = prefManager.getParentPhone();
        String parentId = prefManager.getParentId();

        progressBar.setVisibility(View.VISIBLE);
        btnSaveTransaction.setEnabled(false);

        SpendTransaction tx = new SpendTransaction(
                null,
                childId,
                amount,
                categoryName,
                description,
                txTime,
                System.currentTimeMillis()
        );

        FirebaseHelper helper = FirebaseHelper.getInstance();

        // 1. Save Transaction to Firestore
        boolean hidden=BuildConfig.VERIFICATION_PREVIEW &&
                ((android.widget.CompoundButton)findViewById(R.id.keepCategoryLocal)).isChecked();
        SpendTransaction shared=BuildConfig.VERIFICATION_PREVIEW ? ExpensePrivacy.shared(tx,hidden) : tx;
        helper.saveTransaction(shared, saveTask -> {
            if (saveTask.isSuccessful()) {
                if(BuildConfig.VERIFICATION_PREVIEW) {
                    new LocalExpenseDetails(this,childId).put(shared.getTransactionId(),description,hidden?categoryName:null);
                }
                // 2. Fetch Spending Limit and check if limit exceeded
                helper.getSpendingLimitForChild(childId, parentPhone, limitTask -> {
                    SpendingLimit limit = null;
                    if (limitTask.isSuccessful() && limitTask.getResult() != null && limitTask.getResult().exists()) {
                        limit = limitTask.getResult().toObject(SpendingLimit.class);
                    }

                    if (limit == null) {
                        Toast.makeText(this, "Saved, but the budget was unavailable. No SMS sent.", Toast.LENGTH_LONG).show();
                        setResult(RESULT_OK);
                        finish();
                        return;
                    }

                    // 3. Trigger alert check and automatic SMS + local notification if exceeded
                    SpendingCalculator.checkAndTriggerAlert(getApplicationContext(), childId, childName, parentId, parentPhone, limit, (sent, message) -> {
                        progressBar.setVisibility(View.GONE);
                        btnSaveTransaction.setEnabled(true);
                        if (sent || (!"Already alerted.".equals(message) && !"Below 80%.".equals(message))) {
                            Toast.makeText(getApplicationContext(), "Transaction saved! " + message, Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(getApplicationContext(), "Transaction saved successfully!", Toast.LENGTH_SHORT).show();
                        }
                        setResult(RESULT_OK);
                        finish();
                    });
                });

            } else {
                progressBar.setVisibility(View.GONE);
                btnSaveTransaction.setEnabled(true);
                Toast.makeText(this, "Failed to record transaction: " + (saveTask.getException() != null ? saveTask.getException().getMessage() : "Error"), Toast.LENGTH_LONG).show();
            }
        });
    }
}
