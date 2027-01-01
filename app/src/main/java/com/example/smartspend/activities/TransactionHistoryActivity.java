package com.example.smartspend.activities;

import android.os.Bundle;
import android.content.SharedPreferences;
import android.widget.TextView;
import com.example.smartspend.BuildConfig;
import com.example.smartspend.adapters.CreditAdapter;
import com.example.smartspend.firebase.PendingCredits;
import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.models.CreditHistory;
import com.example.smartspend.notifications.CreditReview;
import com.example.smartspend.utils.Constants;
import com.google.android.material.tabs.TabLayout;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import static com.example.smartspend.adapters.CreditAdapter.money;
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
    private CreditAdapter credits;
    private PreferenceManager session;
    private String uid;
    private ListenerRegistration watch;
    private DocumentSnapshot profile;
    private boolean showingCredits,started,failed;
    private final SharedPreferences.OnSharedPreferenceChangeListener localChanges=(prefs,key)->{
        if(key!=null && key.startsWith("received:credit:"+uid+":")) renderCredits();
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if(BuildConfig.VERIFICATION_PREVIEW && getIntent().hasExtra("CHILD_ID")) {
            finish();
            return;
        }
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
        if(BuildConfig.VERIFICATION_PREVIEW && !getIntent().hasExtra("CHILD_ID")) {
            session=new PreferenceManager(this);
            uid=session.getUserUid();
            if(!session.isLoggedIn() || uid.isEmpty()) return;
            getSupportActionBar().setTitle("Activity");
            RecyclerView list=findViewById(R.id.creditRows);
            list.setLayoutManager(new LinearLayoutManager(this));
            credits=new CreditAdapter(new CreditReview(this,session)::review);
            list.setAdapter(credits);
            TabLayout tabs=findViewById(R.id.historyTabs);
            tabs.setVisibility(View.VISIBLE);
            tabs.addTab(tabs.newTab().setText("Expenses"));
            tabs.addTab(tabs.newTab().setText("Credits"));
            tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener(){
                public void onTabSelected(TabLayout.Tab tab){
                    showingCredits=tab.getPosition()==1;
                    findViewById(R.id.expenseFilters).setVisibility(showingCredits?View.GONE:View.VISIBLE);
                    findViewById(R.id.expensePanel).setVisibility(showingCredits?View.GONE:View.VISIBLE);
                    findViewById(R.id.creditPanel).setVisibility(showingCredits?View.VISIBLE:View.GONE);
                    if(showingCredits) startCredits();
                    else { stopCredits(); loadHistory(); }
                }
                public void onTabUnselected(TabLayout.Tab tab){}
                public void onTabReselected(TabLayout.Tab tab){}
            });
            if(savedInstanceState!=null && savedInstanceState.getBoolean("credits")) tabs.getTabAt(1).select();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("credits",showingCredits);
        super.onSaveInstanceState(state);
    }
    @Override protected void onStart(){
        super.onStart();
        started=true;
        if(showingCredits) startCredits();
    }
    @Override protected void onStop(){
        started=false;
        stopCredits();
        super.onStop();
    }
    private void stopCredits(){
        if(watch==null) return;
        watch.remove();
        watch=null;
        profile=null;
        getSharedPreferences(Constants.PREFS_NAME,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(localChanges);
    }
    private void startCredits(){
        if(!started || watch!=null) return;
        if(!uid.equals(session.getUserUid())) { finish(); return; }
        failed=false;
        getSharedPreferences(Constants.PREFS_NAME,MODE_PRIVATE).registerOnSharedPreferenceChangeListener(localChanges);
        renderCredits();
        watch=FirebaseHelper.getInstance().getDb().collection(Constants.COLLECTION_USERS).document(uid)
                .addSnapshotListener(MetadataChanges.INCLUDE,(doc,error)->{
                    if(!started || !showingCredits) return;
                    profile=doc;
                    failed=error!=null;
                    renderCredits();
                });
    }
    private void renderCredits(){
        if(!started || !showingCredits || !uid.equals(session.getUserUid())) return;
        var local=CreditReview.localEntries(getSharedPreferences(Constants.PREFS_NAME,MODE_PRIVATE),uid);
        var history=CreditHistory.read(profile==null?null:profile.get(Repayments.FIELD),
                profile==null?null:profile.get(PendingCredits.FIELD),local);
        credits.update(history.rows());
        TextView summary=findViewById(R.id.creditSummary);
        String status=failed?"Sync unavailable. Showing local records.":profile==null?"Loading credit history…":
                profile.getMetadata().isFromCache()?"Showing cached records":"";
        String totals="External income   "+money(history.income())+"\nRepayments   "+money(history.repaid())
                +"    ·    Pending   "+money(history.pending());
        summary.setText(history.rows().isEmpty() ?
                (status.isEmpty()?"No credits yet. Incoming practice payments will appear here.":status) :
                (status.isEmpty()?"All time":status)+"\n"+totals);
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
                if(BuildConfig.VERIFICATION_PREVIEW)
                    new com.example.smartspend.utils.LocalExpenseDetails(this,tx.getChildId()).forget(tx.getTransactionId());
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

        var local=BuildConfig.VERIFICATION_PREVIEW ?
                new com.example.smartspend.utils.LocalExpenseDetails(this,childId) : null;
        FirebaseHelper.getInstance().getTransactionsForChild(childId, task -> {
            progressBar.setVisibility(View.GONE);
            allTransactions.clear();
            if (task.isSuccessful() && task.getResult() != null) {
                for (DocumentSnapshot doc : task.getResult().getDocuments()) {
                    SpendTransaction tx = doc.toObject(SpendTransaction.class);
                    if (tx != null) {
                        if(local!=null) local.restore(doc.getId(),tx);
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
