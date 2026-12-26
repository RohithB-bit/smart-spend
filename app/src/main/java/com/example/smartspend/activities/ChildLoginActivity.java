package com.example.smartspend.activities;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.example.smartspend.R;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.models.User;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.PreferenceManager;
import com.example.smartspend.utils.ValidationUtils;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.firebase.auth.FirebaseAuth;

public class ChildLoginActivity extends AppCompatActivity {
    private TextInputEditText etParentPhone;
    private TextInputEditText etUsername;
    private TextInputEditText etPin;
    private MaterialButton btnLogin;
    private ProgressBar progressBar;
    private TextView tvForgotPin;
    private TextView tvRegisterLink;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_child_login);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        toolbar.setNavigationOnClickListener(v -> finish());

        etParentPhone = findViewById(R.id.etParentPhone);
        etUsername = findViewById(R.id.etUsername);
        etPin = findViewById(R.id.etPin);
        btnLogin = findViewById(R.id.btnLogin);
        progressBar = findViewById(R.id.progressBar);
        tvForgotPin = findViewById(R.id.tvForgotPin);
        tvRegisterLink = findViewById(R.id.tvRegisterLink);

        if (getIntent().getBooleanExtra("parentMode", false)) {
            toolbar.setTitle(R.string.parent_login_title);
            ((TextView) findViewById(R.id.loginHint)).setText(R.string.parent_login_subtitle);
            ((android.widget.ImageView) findViewById(R.id.loginIcon)).setImageResource(R.drawable.ic_family);
            btnLogin.setText("Continue to verification");
            tvRegisterLink.setVisibility(View.GONE);
        }

        String prefillPhone = getIntent().getStringExtra(Constants.EXTRA_PARENT_PHONE);
        if (prefillPhone != null && !prefillPhone.isEmpty()) {
            etParentPhone.setText(prefillPhone);
        }

        btnLogin.setOnClickListener(v -> loginChildUser());

        tvForgotPin.setOnClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.forgot_pin)
                    .setMessage("To reset your PIN, please request your parent to re-verify contact details or contact SmartSpend administrator.")
                    .setPositiveButton("OK", null)
                    .show();
        });

        tvRegisterLink.setOnClickListener(v -> {
            startActivity(new Intent(ChildLoginActivity.this, ChildRegistrationActivity.class));
            finish();
        });
    }

    private String getCleanParentPhone() {
        if (etParentPhone.getText() == null) return "";
        return etParentPhone.getText().toString().trim().replaceAll("[^0-9]", "");
    }

    private void loginChildUser() {
        String parentPhone = getCleanParentPhone();
        String username = etUsername.getText() != null ? etUsername.getText().toString().trim().toLowerCase() : "";
        String pin = etPin.getText() != null ? etPin.getText().toString().trim() : "";

        if (!ValidationUtils.isValidPhone(parentPhone)) {
            etParentPhone.setError(getString(R.string.err_invalid_phone));
            return;
        }

        if (username.isEmpty()) {
            etUsername.setError(getString(R.string.err_empty_field));
            return;
        }

        if (!ValidationUtils.isValidPin(pin)) {
            etPin.setError(getString(R.string.err_invalid_pin));
            return;
        }

        progressBar.setVisibility(View.VISIBLE);
        btnLogin.setEnabled(false);

        String authEmail = Constants.childEmail(username);
        String authPassword = "SP_" + pin + "_PIN";

        FirebaseHelper helper = FirebaseHelper.getInstance();
        FirebaseAuth auth = helper.getAuth();

        auth.signInWithEmailAndPassword(authEmail, authPassword).addOnCompleteListener(authTask -> {
            if (authTask.isSuccessful() && authTask.getResult() != null && authTask.getResult().getUser() != null) {
                String uid = authTask.getResult().getUser().getUid();

                // Retrieve user doc to ensure parent phone matches
                helper.getUserByUid(uid, userTask -> {
                    progressBar.setVisibility(View.GONE);
                    btnLogin.setEnabled(true);

                    if (userTask.isSuccessful() && userTask.getResult() != null && userTask.getResult().exists()) {
                        User user = userTask.getResult().toObject(User.class);
                        if (user != null && uid.equals(user.getUid()) && Constants.parentKey(parentPhone).equals(user.getParentPhone())) {
                            if (getIntent().getBooleanExtra("parentMode", false)) {
                                startActivity(new Intent(this, ParentDashboardActivity.class)
                                        .putExtra("CHILD_ID", uid).putExtra("CHILD_NAME", user.getName())
                                        .putExtra("PARENT_PHONE", parentPhone));
                                finish();
                                return;
                            }
                            // Save session
                            PreferenceManager pref = new PreferenceManager(ChildLoginActivity.this);
                            pref.saveLoginSession(user.getUid(), user.getName(), user.getUsername(), parentPhone, user.getParentId());

                            Intent intent = new Intent(ChildLoginActivity.this, ChildDashboardActivity.class);
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            startActivity(intent);
                            finish();
                        } else {
                            auth.signOut();
                            Toast.makeText(this, "Parent phone number does not match registered account.", Toast.LENGTH_LONG).show();
                        }
                    } else {
                        auth.signOut();
                        Toast.makeText(this, "Could not verify the student profile. Check your connection and try again.", Toast.LENGTH_LONG).show();
                    }
                });
            } else {
                progressBar.setVisibility(View.GONE);
                btnLogin.setEnabled(true);
                String err = (authTask.getException() != null) ? authTask.getException().getMessage() : "Invalid credentials";
                Toast.makeText(ChildLoginActivity.this, "Login Failed: " + err, Toast.LENGTH_LONG).show();
            }
        });
    }
}
