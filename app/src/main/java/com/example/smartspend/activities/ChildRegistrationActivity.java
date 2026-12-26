package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.models.User;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.ValidationUtils;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;

public class ChildRegistrationActivity extends AppCompatActivity {
    private TextInputEditText etStudentName;
    private TextInputEditText etChildUsername;
    private TextInputEditText etParentPhone;
    private TextInputEditText etPin;
    private TextInputEditText etConfirmPin;
    private MaterialButton btnRegister;
    private ProgressBar progressBar;
    private TextView tvLoginLink;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_child_register);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        etStudentName = findViewById(R.id.etStudentName);
        etChildUsername = findViewById(R.id.etChildUsername);
        etParentPhone = findViewById(R.id.etParentPhone);
        etPin = findViewById(R.id.etPin);
        etConfirmPin = findViewById(R.id.etConfirmPin);
        btnRegister = findViewById(R.id.btnRegister);
        progressBar = findViewById(R.id.progressBar);
        tvLoginLink = findViewById(R.id.tvLoginLink);

        String phone = getIntent().getStringExtra(Constants.EXTRA_PARENT_PHONE);
        if (phone != null) etParentPhone.setText(phone);
        btnRegister.setOnClickListener(v -> registerChildAccount());

        tvLoginLink.setOnClickListener(v -> {
            startActivity(new Intent(ChildRegistrationActivity.this, ChildLoginActivity.class));
            finish();
        });
    }

    private String getCleanParentPhone() {
        if (etParentPhone.getText() == null) return "";
        return etParentPhone.getText().toString().trim().replaceAll("[^0-9]", "");
    }

    private void registerChildAccount() {
        String studentName = etStudentName.getText() != null ? etStudentName.getText().toString().trim() : "";
        String username = etChildUsername.getText() != null ? etChildUsername.getText().toString().trim().toLowerCase() : "";
        String parentPhone = getCleanParentPhone();
        String pin = etPin.getText() != null ? etPin.getText().toString().trim() : "";
        String confirmPin = etConfirmPin.getText() != null ? etConfirmPin.getText().toString().trim() : "";

        if (!ValidationUtils.isValidName(studentName)) {
            etStudentName.setError(getString(R.string.err_empty_field));
            return;
        }

        if (username.length() < 3) {
            etChildUsername.setError("Username must be at least 3 characters");
            return;
        }

        if (!ValidationUtils.isValidPhone(parentPhone)) {
            etParentPhone.setError(getString(R.string.err_invalid_phone));
            return;
        }

        if (!ValidationUtils.isValidPin(pin)) {
            etPin.setError(getString(R.string.err_invalid_pin));
            return;
        }

        if (!pin.equals(confirmPin)) {
            etConfirmPin.setError(getString(R.string.err_pin_mismatch));
            return;
        }

        progressBar.setVisibility(View.VISIBLE);
        btnRegister.setEnabled(false);

        FirebaseHelper helper = FirebaseHelper.getInstance();

        android.content.SharedPreferences setup = getSharedPreferences(Constants.SETUP_PREFS, MODE_PRIVATE);
        long verified = setup.getLong("time", 0);
        if (!parentPhone.equals(setup.getString("phone", "")) ||
                System.currentTimeMillis() - verified > 30 * 60_000L) {
            progressBar.setVisibility(View.GONE);
            btnRegister.setEnabled(true);
            etParentPhone.setError("Complete Parent Setup on this phone within 30 minutes of registration.");
            return;
        }

        // Register the student, then commit the three linked records together.
        String authEmail = Constants.childEmail(username);
        String authPassword = "SP_" + pin + "_PIN";

        FirebaseAuth auth = helper.getAuth();
        auth.createUserWithEmailAndPassword(authEmail, authPassword).addOnCompleteListener(authTask -> {
            if (authTask.isSuccessful() && authTask.getResult() != null) {
                FirebaseUser fUser = authTask.getResult().getUser();
                if (fUser == null) {
                    progressBar.setVisibility(View.GONE);
                    btnRegister.setEnabled(true);
                    return;
                }
                String uid = fUser.getUid();

                long now = System.currentTimeMillis();
                User newUser = new User(
                        uid,
                        studentName,
                        username,
                        authEmail,
                        Constants.ROLE_CHILD,
                        parentPhone,
                        Constants.parentKey(parentPhone),
                        "ACTIVE",
                        now
                );

                // 3. Save User record in Firestore
                helper.registerFamily(newUser, setup, userTask -> {
                    progressBar.setVisibility(View.GONE);
                    btnRegister.setEnabled(true);

                    if (userTask.isSuccessful()) {
                        setup.edit().clear().apply();
                        Toast.makeText(ChildRegistrationActivity.this, "Account created successfully! Please sign in.", Toast.LENGTH_LONG).show();
                        auth.signOut();

                        Intent intent = new Intent(ChildRegistrationActivity.this, ChildLoginActivity.class);
                        intent.putExtra(Constants.EXTRA_PARENT_PHONE, parentPhone);
                        startActivity(intent);
                        finish();
                    } else {
                        // Undo only the just-created sign-in if Firestore rejected the batch.
                        btnRegister.setEnabled(false);
                        fUser.delete().addOnCompleteListener(rollback -> {
                            auth.signOut();
                            btnRegister.setEnabled(true);
                            Toast.makeText(this, rollback.isSuccessful()
                                    ? "Could not save account. Check connection and parent number, then retry."
                                    : "Registration incomplete. Check Firebase Authentication before retrying.",
                                    Toast.LENGTH_LONG).show();
                        });
                    }
                });
            } else {
                progressBar.setVisibility(View.GONE);
                btnRegister.setEnabled(true);
                String err = (authTask.getException() != null) ? authTask.getException().getMessage() : "Registration failed.";
                Toast.makeText(ChildRegistrationActivity.this, err, Toast.LENGTH_LONG).show();
            }
        });
    }
}
