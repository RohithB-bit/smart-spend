package com.example.smartspend.activities;

import android.content.Intent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.IdRes;
import androidx.annotation.LayoutRes;
import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.google.android.material.bottomnavigation.BottomNavigationView;

/** Keep one dashboard beneath the current student tab. Parent drill-downs retain their own Back path. */
final class StudentTabs {
    private StudentTabs() {}

    static void show(AppCompatActivity screen, @LayoutRes int layout, @IdRes int active) {
        if (screen.getIntent().hasExtra("CHILD_ID")) {
            screen.setContentView(layout);
            return;
        }

        screen.setContentView(R.layout.student_shell);
        FrameLayout content = screen.findViewById(R.id.tabContent);
        View page = screen.getLayoutInflater().inflate(layout, content, false);
        page.setFitsSystemWindows(false);
        content.addView(page);

        BottomNavigationView tabs = screen.findViewById(R.id.studentTabs);
        tabs.setSelectedItemId(active);
        tabs.setOnItemReselectedListener(item -> { });
        tabs.setOnItemSelectedListener(item -> {
            int next = item.getItemId();
            if (next == active || screen.isFinishing()) return false;
            if (next != R.id.nav_home) {
                Class<?> destination = next == R.id.nav_expenses ? TransactionHistoryActivity.class
                        : next == R.id.nav_reports ? SpendingReportActivity.class : SpendingAlertActivity.class;
                screen.startActivity(new Intent(screen, destination).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            if (active != R.id.nav_home) screen.finish();
            // Selection belongs to the destination. Keep Home selected when this screen resumes.
            return false;
        });
    }
}
