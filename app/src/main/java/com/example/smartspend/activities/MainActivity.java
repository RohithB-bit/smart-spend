package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.PreferenceManager;
import com.google.android.material.button.MaterialButton;

public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (com.example.smartspend.BuildConfig.PRIVACY_USB) {
            startActivity(new Intent().setClassName(this,"com.example.smartspend.UsbLogin"));
            finish();
            return;
        }

        // Check if user is already logged in
        PreferenceManager prefManager = new PreferenceManager(this);
        if (prefManager.isLoggedIn()) {
            startActivity(new Intent(this, ChildDashboardActivity.class));
            finish();
            return;
        }

        setContentView(R.layout.activity_main);
        if (!Constants.DEMO_RUN.isEmpty()) {
            TextView tagline = findViewById(R.id.tvTagline);
            tagline.setText("practice04".equals(Constants.DEMO_RUN) ? "Practice mode" : "Demo mode");
        }

        MaterialButton btnParentSetup = findViewById(R.id.btnParentSetup);
        MaterialButton btnChildLogin = findViewById(R.id.btnChildLogin);
        TextView tvNewStudentRegister = findViewById(R.id.tvNewStudentRegister);

        btnParentSetup.setOnClickListener(v -> {
            startActivity(new Intent(MainActivity.this, ParentSetupActivity.class));
        });

        MaterialButton btnParentPortal = findViewById(R.id.btnParentPortal);
        btnParentPortal.setOnClickListener(v -> {
            startActivity(new Intent(MainActivity.this, ChildLoginActivity.class).putExtra("parentMode", true));
        });

        btnChildLogin.setOnClickListener(v -> {
            startActivity(new Intent(MainActivity.this, ChildLoginActivity.class));
        });

        tvNewStudentRegister.setOnClickListener(v -> {
            startActivity(new Intent(MainActivity.this, ChildRegistrationActivity.class));
        });
    }
}
