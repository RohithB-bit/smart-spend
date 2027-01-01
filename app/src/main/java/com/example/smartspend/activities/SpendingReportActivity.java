package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.firebase.firestore.DocumentSnapshot;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class SpendingReportActivity extends AppCompatActivity {
    private static final int MODE_MONTH = 0;
    private static final int MODE_YEAR = 1;
    private static final int MODE_ALL = 2;

    private TextView tvPeriodTotalLabel;
    private TextView tvPeriodTotalAmount;
    private TextView tvPeriodSubStat;
    private TextView tvHighlightTitle;
    private TextView tvHighlightDetail;
    private TextView tvBreakdownHeading;
    private TextView tvEmptyBreakdown;
    private LinearLayout layoutBreakdownContainer;
    private ProgressBar reportProgressBar;
    private MaterialButtonToggleGroup toggleReportPeriod;
    private MaterialButton btnShareReport;

    private PreferenceManager prefManager;
    private final List<TxRecord> allTransactions = new ArrayList<>();
    private int currentMode = MODE_MONTH;
    private String shareableSummary = "";

    private static class TxRecord {
        final double amount;
        final String category;
        final long timestamp;

        TxRecord(double amount, String category, long timestamp) {
            this.amount = amount;
            this.category = category;
            this.timestamp = timestamp;
        }
    }

    private static class CategoryTotal {
        final String name;
        final double amount;

        CategoryTotal(String name, double amount) {
            this.name = name;
            this.amount = amount;
        }
    }

    private static class RowStats {
        int count;
        double largest;

        void record(double amount) {
            count++;
            largest = Math.max(largest, amount);
        }
    }

    // Collect details in the same pass as the totals so both use identical period filters.
    private final Map<String, RowStats> categoryStats = new HashMap<>();

    private static class MonthBucket {
        final RowStats stats = new RowStats();
        final int year;
        final int month; // 0-11
        double total = 0.0;
        final Map<String, Double> categoryTotals = new HashMap<>();

        MonthBucket(int year, int month) {
            this.year = year;
            this.month = month;
        }

        int sortKey() {
            return year * 100 + month;
        }

        String label() {
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.YEAR, year);
            cal.set(Calendar.MONTH, month);
            cal.set(Calendar.DAY_OF_MONTH, 1);
            return new SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(cal.getTime());
        }

        CategoryTotal topCategory() {
            CategoryTotal best = null;
            for (Map.Entry<String, Double> e : categoryTotals.entrySet()) {
                if (best == null || e.getValue() > best.amount) {
                    best = new CategoryTotal(e.getKey(), e.getValue());
                }
            }
            return best;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StudentTabs.show(this, R.layout.activity_spending_report, R.id.nav_reports);

        prefManager = new PreferenceManager(this);

        MaterialToolbar toolbar = findViewById(R.id.toolbarReport);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        tvPeriodTotalLabel = findViewById(R.id.tvPeriodTotalLabel);
        tvPeriodTotalAmount = findViewById(R.id.tvPeriodTotalAmount);
        tvPeriodSubStat = findViewById(R.id.tvPeriodSubStat);
        tvHighlightTitle = findViewById(R.id.tvHighlightTitle);
        tvHighlightDetail = findViewById(R.id.tvHighlightDetail);
        tvBreakdownHeading = findViewById(R.id.tvBreakdownHeading);
        tvEmptyBreakdown = findViewById(R.id.tvEmptyBreakdown);
        layoutBreakdownContainer = findViewById(R.id.layoutBreakdownContainer);
        reportProgressBar = findViewById(R.id.reportProgressBar);
        toggleReportPeriod = findViewById(R.id.toggleReportPeriod);
        btnShareReport = findViewById(R.id.btnShareReport);

        toggleReportPeriod.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == R.id.btnTabMonth) {
                currentMode = MODE_MONTH;
            } else if (checkedId == R.id.btnTabYear) {
                currentMode = MODE_YEAR;
            } else if (checkedId == R.id.btnTabAll) {
                currentMode = MODE_ALL;
            }
            renderReport();
        });

        btnShareReport.setOnClickListener(v -> shareCurrentReport());

        loadTransactions();
    }

    private void loadTransactions() {
        reportProgressBar.setVisibility(View.VISIBLE);
        String childId = getIntent().getStringExtra("CHILD_ID");
        if (childId == null || childId.isEmpty()) {
            childId = prefManager.getUserUid();
        }

        var local=com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW && !getIntent().hasExtra("CHILD_ID")
                ? new com.example.smartspend.utils.LocalExpenseDetails(this,childId) : null;
        FirebaseHelper.getInstance().getNetHistory(childId, task -> {
            reportProgressBar.setVisibility(View.GONE);
            allTransactions.clear();

            if (task.isSuccessful() && task.getResult() != null) {
                for (DocumentSnapshot doc : task.getResult().rows().getDocuments()) {
                    Double amt = doc.getDouble("amount");
                    if (amt == null || amt <= 0) continue;
                    amt=task.getResult().repayments().net(doc.getId(),amt);
                    if (amt<=0) continue;

                    String cat = doc.getString("category");
                    if(local!=null) cat=local.category(doc.getId(),cat);
                    if (cat == null || cat.trim().isEmpty()) cat = "Other";

                    Long ts = doc.getLong("transactionDate");
                    if(ts==null) ts=doc.getLong("timestamp");
                    if (ts == null) ts = doc.getLong("createdAt");
                    if (ts == null) ts = doc.getLong("date");
                    long time = (ts != null) ? ts : 0L;

                    allTransactions.add(new TxRecord(amt, cat.trim(), time));
                }
                renderReport();
            } else {
                Toast.makeText(this, "Could not load transactions. Check internet.", Toast.LENGTH_SHORT).show();
                renderReport();
            }
        });
    }

    private void renderReport() {
        categoryStats.clear();
        Calendar now = Calendar.getInstance();
        int currentYear = now.get(Calendar.YEAR);
        int currentMonth = now.get(Calendar.MONTH);
        int dayOfMonth = Math.max(1, now.get(Calendar.DAY_OF_MONTH));
        int monthsElapsed = currentMonth + 1;

        if (currentMode == MODE_MONTH) {
            renderMonthReport(currentYear, currentMonth, dayOfMonth);
        } else if (currentMode == MODE_YEAR) {
            renderYearReport(currentYear, monthsElapsed);
        } else {
            renderAllTimeReport();
        }
    }

    private void renderMonthReport(int year, int month, int dayOfMonth) {
        String monthName = new SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Calendar.getInstance().getTime());
        tvPeriodTotalLabel.setText("Total Spent (" + monthName + ")");
        tvBreakdownHeading.setText("Category Breakdown");

        double total = 0.0;
        int count = 0;
        Map<String, Double> catTotals = new HashMap<>();
        Calendar cal = Calendar.getInstance();

        for (TxRecord tx : allTransactions) {
            if (tx.timestamp <= 0) continue;
            cal.setTimeInMillis(tx.timestamp);
            if (cal.get(Calendar.YEAR) == year && cal.get(Calendar.MONTH) == month) {
                total += tx.amount;
                count++;
                addAmount(catTotals, tx.category, tx.amount);
                categoryStats.computeIfAbsent(tx.category, key -> new RowStats()).record(tx.amount);
            }
        }

        double dailyAvg = total / dayOfMonth;
        tvPeriodTotalAmount.setText(formatRs(total));
        tvPeriodSubStat.setText(String.format(Locale.US, "%d transactions • %s/day avg", count, formatRs(dailyAvg)));

        List<CategoryTotal> sortedCats = sortDescending(catTotals);
        if (sortedCats.isEmpty()) {
            tvHighlightTitle.setText("Monthly Insight");
            tvHighlightDetail.setText("No expenses logged this month yet.");
            showEmptyBreakdown();
            buildShareText("Monthly Report (" + monthName + ")", total, count, "No expenses recorded yet.", sortedCats, null);
            return;
        }

        CategoryTotal top = sortedCats.get(0);
        int topPct = (total > 0) ? (int) Math.round((top.amount / total) * 100.0) : 0;
        String insight = String.format(Locale.US, "Highest spend is on %s (%s — %d%% of this month's total).",
                top.name, formatRs(top.amount), topPct);
        tvHighlightTitle.setText("Top Category This Month");
        tvHighlightDetail.setText(insight);

        populateCategoryBars(sortedCats, total);
        buildShareText("Monthly Report (" + monthName + ")", total, count, insight, sortedCats, null);
    }

    private void renderYearReport(int year, int monthsElapsed) {
        tvPeriodTotalLabel.setText("Total Spent in " + year + " (YTD)");
        tvBreakdownHeading.setText("Month-by-Month Breakdown");

        double total = 0.0;
        int count = 0;
        Map<Integer, MonthBucket> monthMap = new HashMap<>();
        Calendar cal = Calendar.getInstance();

        for (TxRecord tx : allTransactions) {
            if (tx.timestamp <= 0) continue;
            cal.setTimeInMillis(tx.timestamp);
            if (cal.get(Calendar.YEAR) == year) {
                int m = cal.get(Calendar.MONTH);
                total += tx.amount;
                count++;

                MonthBucket bucket = monthMap.get(m);
                if (bucket == null) {
                    bucket = new MonthBucket(year, m);
                    monthMap.put(m, bucket);
                }
                bucket.total += tx.amount;
                bucket.stats.record(tx.amount);
                addAmount(bucket.categoryTotals, tx.category, tx.amount);
            }
        }

        double monthlyAvg = total / monthsElapsed;
        tvPeriodTotalAmount.setText(formatRs(total));
        tvPeriodSubStat.setText(String.format(Locale.US, "%d transactions • %s/month avg", count, formatRs(monthlyAvg)));

        List<MonthBucket> buckets = new ArrayList<>(monthMap.values());
        if (buckets.isEmpty()) {
            tvHighlightTitle.setText("Yearly Insight");
            tvHighlightDetail.setText("No expenses recorded in " + year + " yet.");
            showEmptyBreakdown();
            buildShareText("Yearly Report (" + year + ")", total, count, "No expenses recorded yet.", null, buckets);
            return;
        }

        MonthBucket peak = buckets.get(0);
        for (MonthBucket b : buckets) {
            if (b.total > peak.total) peak = b;
        }
        CategoryTotal peakTopCat = peak.topCategory();
        String insight = (peakTopCat != null)
                ? String.format(Locale.US, "Highest month: %s (%s), mostly on %s (%s).",
                peak.label(), formatRs(peak.total), peakTopCat.name, formatRs(peakTopCat.amount))
                : String.format(Locale.US, "Highest month: %s (%s).", peak.label(), formatRs(peak.total));

        tvHighlightTitle.setText("Peak Month in " + year);
        tvHighlightDetail.setText(insight);

        Collections.sort(buckets, (a, b) -> Integer.compare(b.sortKey(), a.sortKey()));
        populateMonthBars(buckets, peak.total);
        buildShareText("Yearly Report (" + year + ")", total, count, insight, null, buckets);
    }

    private void renderAllTimeReport() {
        tvPeriodTotalLabel.setText("Lifetime Total Spent");
        tvBreakdownHeading.setText("All-Time Category Breakdown");

        double total = 0.0;
        int count = allTransactions.size();
        Map<String, Double> catTotals = new HashMap<>();
        Map<Integer, MonthBucket> monthMap = new HashMap<>();
        Calendar cal = Calendar.getInstance();

        for (TxRecord tx : allTransactions) {
            total += tx.amount;
            addAmount(catTotals, tx.category, tx.amount);
            categoryStats.computeIfAbsent(tx.category, key -> new RowStats()).record(tx.amount);

            if (tx.timestamp > 0) {
                cal.setTimeInMillis(tx.timestamp);
                int y = cal.get(Calendar.YEAR);
                int m = cal.get(Calendar.MONTH);
                int key = y * 100 + m;
                MonthBucket bucket = monthMap.get(key);
                if (bucket == null) {
                    bucket = new MonthBucket(y, m);
                    monthMap.put(key, bucket);
                }
                bucket.total += tx.amount;
                bucket.stats.record(tx.amount);
                addAmount(bucket.categoryTotals, tx.category, tx.amount);
            }
        }

        tvPeriodTotalAmount.setText(formatRs(total));
        tvPeriodSubStat.setText(String.format(Locale.US, "%d total transactions across %d active month(s)",
                count, monthMap.size()));

        List<CategoryTotal> sortedCats = sortDescending(catTotals);
        if (sortedCats.isEmpty()) {
            tvHighlightTitle.setText("All-Time Insight");
            tvHighlightDetail.setText("No expenses logged yet.");
            showEmptyBreakdown();
            buildShareText("All-Time Report", total, count, "No expenses recorded yet.", sortedCats, null);
            return;
        }

        MonthBucket peak = null;
        for (MonthBucket b : monthMap.values()) {
            if (peak == null || b.total > peak.total) peak = b;
        }
        CategoryTotal topCat = sortedCats.get(0);

        String insight = (peak != null)
                ? String.format(Locale.US, "Peak month: %s (%s) • Overall top category: %s (%s).",
                peak.label(), formatRs(peak.total), topCat.name, formatRs(topCat.amount))
                : String.format(Locale.US, "Overall top category: %s (%s).", topCat.name, formatRs(topCat.amount));

        tvHighlightTitle.setText("All-Time Highlights");
        tvHighlightDetail.setText(insight);

        populateCategoryBars(sortedCats, total);
        buildShareText("All-Time Report", total, count, insight, sortedCats, null);
    }

    private void bindBar(View row, LinearProgressIndicator bar, int pct, RowStats stats) {
        bar.post(() -> bar.setProgressCompat(Math.min(100, pct), true));
        if(com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW && getIntent().hasExtra("CHILD_ID")){
            findViewById(R.id.reportInteractionHint).setVisibility(View.GONE);
            return;
        }
        if (stats == null || stats.count == 0) return;
        TextView details = row.findViewById(R.id.rowDetail);
        String amount = formatRs(stats.largest);
        details.setText(stats.count == 1 ? getString(R.string.report_single, amount)
                : getString(R.string.report_details, stats.count, amount));
        row.setOnClickListener(v -> {
            boolean expand = details.getVisibility() != View.VISIBLE;
            details.setVisibility(expand ? View.VISIBLE : View.GONE);
            if (expand) details.announceForAccessibility(details.getText());
        });
    }

    private void populateCategoryBars(List<CategoryTotal> sortedCats, double total) {
        layoutBreakdownContainer.removeAllViews();
        tvEmptyBreakdown.setVisibility(View.GONE);
        findViewById(R.id.reportInteractionHint).setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);

        for (CategoryTotal item : sortedCats) {
            View row = inflater.inflate(R.layout.item_report_bar, layoutBreakdownContainer, false);
            TextView tvTitle = row.findViewById(R.id.tvRowTitle);
            TextView tvAmount = row.findViewById(R.id.tvRowAmount);
            TextView tvSub = row.findViewById(R.id.tvRowSubtitle);
            LinearProgressIndicator bar = row.findViewById(R.id.progressRowBar);

            int pct = (total > 0) ? (int) Math.round((item.amount / total) * 100.0) : 0;
            tvTitle.setText(item.name);
            tvAmount.setText(formatRs(item.amount));
            tvSub.setText(pct + "% of total");
            bar.setIndicatorColor(getColor(com.example.smartspend.models.Category.getCategoryColor(item.name)));
            bindBar(row, bar, pct, categoryStats.get(item.name));

            layoutBreakdownContainer.addView(row);
        }
    }

    private void populateMonthBars(List<MonthBucket> buckets, double peakTotal) {
        layoutBreakdownContainer.removeAllViews();
        tvEmptyBreakdown.setVisibility(View.GONE);
        findViewById(R.id.reportInteractionHint).setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);

        for (MonthBucket bucket : buckets) {
            View row = inflater.inflate(R.layout.item_report_bar, layoutBreakdownContainer, false);
            TextView tvTitle = row.findViewById(R.id.tvRowTitle);
            TextView tvAmount = row.findViewById(R.id.tvRowAmount);
            TextView tvSub = row.findViewById(R.id.tvRowSubtitle);
            LinearProgressIndicator bar = row.findViewById(R.id.progressRowBar);

            CategoryTotal topCat = bucket.topCategory();
            String subText = (topCat != null)
                    ? String.format(Locale.US, "Highest: %s (%s)", topCat.name, formatRs(topCat.amount))
                    : "No category data";

            int pct = (peakTotal > 0) ? (int) Math.round((bucket.total / peakTotal) * 100.0) : 0;
            tvTitle.setText(bucket.label());
            tvAmount.setText(formatRs(bucket.total));
            tvSub.setText(subText);
            bindBar(row, bar, pct, bucket.stats);

            layoutBreakdownContainer.addView(row);
        }
    }

    private void showEmptyBreakdown() {
        layoutBreakdownContainer.removeAllViews();
        tvEmptyBreakdown.setVisibility(View.VISIBLE);
        findViewById(R.id.reportInteractionHint).setVisibility(View.GONE);
    }

    private void buildShareText(String title, double total, int count, String insight,
                                List<CategoryTotal> cats, List<MonthBucket> months) {
        String childName = getIntent().getStringExtra("CHILD_NAME");
        if (childName == null || childName.isEmpty()) {
            childName = prefManager.getChildName();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("SmartSpend ").append(title).append("\n");
        if(com.example.smartspend.BuildConfig.VERIFICATION_PREVIEW) {
            shareableSummary=sb.append("Total spent ").append(formatRs(total)).toString();
            return;
        }
        if (childName != null && !childName.isEmpty()) {
            sb.append("Account: ").append(childName).append("\n");
        }
        sb.append("Total Spent: ").append(formatRs(total)).append(" (").append(count).append(" txns)\n");
        sb.append("Insight: ").append(insight).append("\n\n");

        if (cats != null && !cats.isEmpty()) {
            sb.append("Breakdown:\n");
            for (CategoryTotal item : cats) {
                sb.append("- ").append(item.name).append(": ").append(formatRs(item.amount)).append("\n");
            }
        } else if (months != null && !months.isEmpty()) {
            sb.append("Monthly Breakdown:\n");
            for (MonthBucket b : months) {
                CategoryTotal top = b.topCategory();
                sb.append("- ").append(b.label()).append(": ").append(formatRs(b.total));
                if (top != null) {
                    sb.append(" (Top: ").append(top.name).append(")");
                }
                sb.append("\n");
            }
        }
        shareableSummary = sb.toString().trim();
    }

    private void shareCurrentReport() {
        if (shareableSummary.isEmpty()) {
            Toast.makeText(this, "No report data to share yet.", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent shareIntent = new Intent(Intent.ACTION_SEND);
        shareIntent.setType("text/plain");
        shareIntent.putExtra(Intent.EXTRA_SUBJECT, "SmartSpend Spending Report");
        shareIntent.putExtra(Intent.EXTRA_TEXT, shareableSummary);
        startActivity(Intent.createChooser(shareIntent, "Share Spending Report via"));
    }

    private void addAmount(Map<String, Double> map, String key, double amount) {
        Double existing = map.get(key);
        map.put(key, (existing != null ? existing : 0.0) + amount);
    }

    private List<CategoryTotal> sortDescending(Map<String, Double> map) {
        List<CategoryTotal> list = new ArrayList<>();
        for (Map.Entry<String, Double> e : map.entrySet()) {
            list.add(new CategoryTotal(e.getKey(), e.getValue()));
        }
        Collections.sort(list, (a, b) -> Double.compare(b.amount, a.amount));
        return list;
    }

    private String formatRs(double amount) {
        return String.format(Locale.US, "₹%.2f", amount);
    }
}
