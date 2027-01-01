package com.example.smartspend;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import com.example.smartspend.activities.ChildDashboardActivity;
import com.example.smartspend.utils.PreferenceManager;
import com.google.firebase.auth.FirebaseAuth;

public final class UsbLogin extends AppCompatActivity {
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        findViewById(R.id.btnParentSetup).setVisibility(View.GONE);
        findViewById(R.id.tvNewStudentRegister).setVisibility(View.GONE);
        TextView status=findViewById(R.id.tvTagline);
        status.setText("USB test only · Sample family 1 · SMS disabled");
        Button student=findViewById(R.id.btnChildLogin);
        student.setText("Sign in as test student 1");
        student.setOnClickListener(v->{
            student.setEnabled(false);
            FirebaseAuth.getInstance().signInWithEmailAndPassword("child1@example.test","Sample-Only-7521")
                .addOnCompleteListener(this,t->{
                    student.setEnabled(true);
                    if(!t.isSuccessful() || !"child1".equals(t.getResult().getUser().getUid())){
                        status.setText("Check the USB connection and test server.");
                        return;
                    }
                    new PreferenceManager(this).saveLoginSession("child1","Student 1","child1","","parent1");
                    startActivity(new Intent(this,ChildDashboardActivity.class));
                    finish();
                });
        });
        findViewById(R.id.btnParentPortal).setOnClickListener(v->{
            try {
                startActivity(new Intent().setClassName("com.example.smartspend.parentpreview.local",
                        "com.example.smartspend.parentpreview.ParentActivity"));
            } catch(android.content.ActivityNotFoundException e){
                status.setText("Open the USB parent preview on the parent phone.");
            }
        });
    }
}
