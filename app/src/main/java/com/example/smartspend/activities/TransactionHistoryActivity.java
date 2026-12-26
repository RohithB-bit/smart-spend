package com.example.smartspend.activities;

import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.smartspend.R;
import com.example.smartspend.adapters.TransactionAdapter;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.utils.DateUtils;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.ArrayList;
import java.util.List;

public class TransactionHistoryActivity extends AppCompatActivity {
    private RecyclerView rvTransactionHistory;
    private ChipGroup chipGroupCategories;
    private LinearLayout llEmptyHistory;
    private ProgressBar progressBar;

    private TransactionAdapter transactionAdapter;
    private final List<SpendTransaction> allTransactions = new ArrayList<>();
    private String currentCategoryFilter = "All";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StudentTabs.show(this, R.layout.activity_transaction_history, R.id.nav_expenses);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        rvTransactionHistory = findViewById(R.id.rvTransactionHistory);
        chipGroupCategories = findViewById(R.id.chipGroupCategories);
        llEmptyHistory = findViewById(R.id.llEmptyHistory);
        progressBar = findViewById(R.id.progressBar);

        rvTransactionHistory.setLayoutManager(new LinearLayoutManager(this));
        transactionAdapter = new TransactionAdapter(this::showTransactionOptionsDialog);
        rvTransactionHistory.setAdapter(transactionAdapter);

        setupFilterChips();
        loadHistory();
    }

    private void showTransactionOptionsDialog(SpendTransaction tx) {
        String details = "Category: " + tx.getCategory() + "\n" +
                String.format(java.util.Locale.getDefault(), "Amount: ₹%.2f\n", tx.getAmount()) +
                "Date: " + DateUtils.formatDateTime(tx.getTransactionDate()) + "\n" +
                "Description: " + (tx.getDescription() != null && !tx.getDescription().isEmpty() ? tx.getDescription() : "None");

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Transaction Details")
                .setMessage(details)
                .setPositiveButton("Close", null)
                .setNegativeButton("Delete", (dialog, which) -> new androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("Delete Transaction")
                        .setMessage("Are you sure you want to delete this transaction? Spending totals will be recalculated.")
                        .setPositiveButton("Yes, Delete", (d, w) -> deleteTransactionRecord(tx))
                        .setNegativeButton("Cancel", null)
                        .show())
                .show();
    }

    private void deleteTransactionRecord(SpendTransaction tx) {
        progressBar.setVisibility(View.VISIBLE);
        FirebaseHelper.getInstance().deleteTransaction(tx.getTransactionId(), task -> {
            progressBar.setVisibility(View.GONE);
            if (task.isSuccessful()) {
                Toast.makeText(this, "Transaction deleted. Spending recalculated.", Toast.LENGTH_SHORT).show();
                loadHistory();
            } else {
                Toast.makeText(this, "Failed to delete: " + (task.getException() != null ? task.getException().getMessage() : "Error"), Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void setupFilterChips() {
        chipGroupCategories.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) {
                currentCategoryFilter = "All";
            } else {
                int chipId = checkedIds.get(0);
                Chip chip = findViewById(chipId);
                currentCategoryFilter = (chip != null) ? chip.getText().toString() : "All";
            }
            applyFilter();
        });
    }

    private void loadHistory() {
        progressBar.setVisibility(View.VISIBLE);
        String childId = getIntent().getStringExtra("CHILD_ID");
        if (childId == null || childId.isEmpty()) {
            PreferenceManager pref = new PreferenceManager(this);
            childId = pref.getUserUid();
        }

        FirebaseHelper.getInstance().getTransactionsForChild(childId, task -> {
            progressBar.setVisibility(View.GONE);
            allTransactions.clear();
            if (task.isSuccessful() && task.getResult() != null) {
                for (DocumentSnapshot doc : task.getResult().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    if (tx != null) {
                        allTransactions.add(tx);
                    }
                }
            }
            applyFilter();
        });
    }

    private void applyFilter() {
        List<SpendTransaction> filtered = new ArrayList<>();
        if ("All".equalsIgnoreCase(currentCategoryFilter)) {
            filtered.addAll(allTransactions);
        } else {
            for (SpendTransaction tx : allTransactions) {
                if (currentCategoryFilter.equalsIgnoreCase(tx.getCategory())) {
                    filtered.add(tx);
                }
            }
        }

        transactionAdapter.setTransactions(filtered);
        if (filtered.isEmpty()) {
            llEmptyHistory.setVisibility(View.VISIBLE);
            rvTransactionHistory.setVisibility(View.GONE);
        } else {
            llEmptyHistory.setVisibility(View.GONE);
            rvTransactionHistory.setVisibility(View.VISIBLE);
        }
    }
}
