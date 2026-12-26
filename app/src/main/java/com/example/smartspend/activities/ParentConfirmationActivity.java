package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.utils.Constants;
import com.google.android.material.button.MaterialButton;

public class ParentConfirmationActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_parent_confirmation);

        String name = getIntent().getStringExtra(Constants.EXTRA_PARENT_NAME);
        String phone = getIntent().getStringExtra(Constants.EXTRA_PARENT_PHONE);
        double limit = getIntent().getDoubleExtra(Constants.EXTRA_LIMIT_AMOUNT, 0.0);
        String period = getIntent().getStringExtra(Constants.EXTRA_LIMIT_PERIOD);

        TextView tvSummaryName = findViewById(R.id.tvSummaryName);
        TextView tvSummaryPhone = findViewById(R.id.tvSummaryPhone);
        TextView tvSummaryLimit = findViewById(R.id.tvSummaryLimit);
        MaterialButton btnDone = findViewById(R.id.btnDone);

        tvSummaryName.setText(getString(R.string.summary_parent_name, (name != null ? name : "Parent")));
        tvSummaryPhone.setText(getString(R.string.summary_phone, "+91 " + (phone != null ? phone : "")));
        tvSummaryLimit.setText(getString(R.string.summary_limit, String.format("%.2f", limit), (period != null ? period : "Daily")));

        btnDone.setText("Register student on this phone");
        btnDone.setOnClickListener(v -> {
            Intent intent = new Intent(this, ChildRegistrationActivity.class);
            intent.putExtra(Constants.EXTRA_PARENT_PHONE, phone);
            startActivity(intent);
            finish();
        });
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        finish();
    }
}
