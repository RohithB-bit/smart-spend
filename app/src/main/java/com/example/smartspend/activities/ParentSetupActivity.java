package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.models.Parent;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.ValidationUtils;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

public class ParentSetupActivity extends AppCompatActivity {
    private TextInputEditText etParentName;
    private TextInputEditText etParentPhone;
    private TextInputEditText etParentEmail;
    private TextInputEditText etLimitAmount;
    private RadioGroup rgLimitPeriod;
    private TextView tvVerificationStatus;
    private MaterialButton btnVerifyPhone;
    private MaterialButton btnSaveSetup;
    private ProgressBar progressBar;

    private boolean isPhoneVerified = false;

    private final ActivityResultLauncher<Intent> otpLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK) {
                    isPhoneVerified = true;
                    tvVerificationStatus.setText(R.string.phone_verified_badge);
                    tvVerificationStatus.setTextColor(getColor(R.color.smartspend_success));
                    etParentPhone.setEnabled(false);
                    btnVerifyPhone.setEnabled(false);
                    Toast.makeText(this, "Mobile number verified successfully!", Toast.LENGTH_SHORT).show();
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_parent_setup);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        etParentName = findViewById(R.id.etParentName);
        etParentPhone = findViewById(R.id.etParentPhone);
        etParentEmail = findViewById(R.id.etParentEmail);
        etLimitAmount = findViewById(R.id.etLimitAmount);
        rgLimitPeriod = findViewById(R.id.rgLimitPeriod);
        tvVerificationStatus = findViewById(R.id.tvVerificationStatus);
        btnVerifyPhone = findViewById(R.id.btnVerifyPhone);
        btnSaveSetup = findViewById(R.id.btnSaveSetup);
        progressBar = findViewById(R.id.progressBar);

        btnVerifyPhone.setOnClickListener(v -> {
            String phone = getCleanPhone();
            if (!ValidationUtils.isValidPhone(phone)) {
                etParentPhone.setError(getString(R.string.err_invalid_phone));
                return;
            }
            Intent intent = new Intent(ParentSetupActivity.this, ParentOtpActivity.class);
            intent.putExtra(Constants.EXTRA_PARENT_PHONE, phone);
            otpLauncher.launch(intent);
        });

        btnSaveSetup.setOnClickListener(v -> saveParentConfiguration());
    }

    private String getCleanPhone() {
        if (etParentPhone.getText() == null) return "";
        return etParentPhone.getText().toString().trim().replaceAll("[^0-9]", "");
    }

    private void saveParentConfiguration() {
        String name = etParentName.getText() != null ? etParentName.getText().toString().trim() : "";
        String phone = getCleanPhone();
        String email = etParentEmail.getText() != null ? etParentEmail.getText().toString().trim() : "";
        String limitStr = etLimitAmount.getText() != null ? etLimitAmount.getText().toString().trim() : "";

        if (!ValidationUtils.isValidName(name)) {
            etParentName.setError(getString(R.string.err_empty_field));
            return;
        }

        if (!ValidationUtils.isValidPhone(phone)) {
            etParentPhone.setError(getString(R.string.err_invalid_phone));
            return;
        }

        if (!isPhoneVerified) {
            Toast.makeText(this, R.string.err_verify_phone_first, Toast.LENGTH_LONG).show();
            return;
        }

        if (!ValidationUtils.isValidEmail(email)) {
            etParentEmail.setError(getString(R.string.err_invalid_email));
            return;
        }

        if (!ValidationUtils.isValidAmount(limitStr)) {
            etLimitAmount.setError(getString(R.string.err_invalid_amount));
            return;
        }

        double limitAmount = Double.parseDouble(limitStr);

        int selectedRadioId = rgLimitPeriod.getCheckedRadioButtonId();
        RadioButton rb = findViewById(selectedRadioId);
        String limitPeriod = (rb != null) ? rb.getText().toString() : SpendingLimit.PERIOD_DAILY;

        progressBar.setVisibility(View.VISIBLE);
        btnSaveSetup.setEnabled(false);

        long now = System.currentTimeMillis();
        Parent parent = new Parent(phone, name, phone, email, true, now);
        SpendingLimit limit = new SpendingLimit(phone, phone, null, limitAmount, limitPeriod, now, now);

        FirebaseHelper helper = FirebaseHelper.getInstance();

        Runnable doSave = () -> {
            helper.saveParent(parent, parentTask -> {
                if (parentTask.isSuccessful()) {
                    helper.saveSpendingLimit(limit, limitTask -> {
                        progressBar.setVisibility(View.GONE);
                        btnSaveSetup.setEnabled(true);
                        if (limitTask.isSuccessful()) {
                            Intent intent = new Intent(ParentSetupActivity.this, ParentConfirmationActivity.class);
                            intent.putExtra(Constants.EXTRA_PARENT_NAME, name);
                            intent.putExtra(Constants.EXTRA_PARENT_PHONE, phone);
                            intent.putExtra(Constants.EXTRA_LIMIT_AMOUNT, limitAmount);
                            intent.putExtra(Constants.EXTRA_LIMIT_PERIOD, limitPeriod);
                            startActivity(intent);
                            finish();
                        } else {
                            String err = (limitTask.getException() != null) ? limitTask.getException().getMessage() : "Error";
                            Toast.makeText(ParentSetupActivity.this, "Limit save error: " + err, Toast.LENGTH_LONG).show();
                        }
                    });
                } else {
                    progressBar.setVisibility(View.GONE);
                    btnSaveSetup.setEnabled(true);
                    String err = (parentTask.getException() != null) ? parentTask.getException().getMessage() : "Error";
                    Toast.makeText(ParentSetupActivity.this, "Parent save error: " + err, Toast.LENGTH_LONG).show();
                }
            });
        };

        if (helper.getAuth().getCurrentUser() == null) {
            helper.getAuth().signInAnonymously().addOnCompleteListener(authTask -> doSave.run());
        } else {
            doSave.run();
        }
    }
}
