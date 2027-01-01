package com.example.smartspend;

import android.app.Application;
import com.google.firebase.*;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.firestore.*;
import com.google.firebase.functions.FirebaseFunctions;

public final class UsbApplication extends Application {
    @Override public void onCreate(){
        super.onCreate();
        FirebaseApp app=FirebaseApp.initializeApp(this,new FirebaseOptions.Builder()
                .setProjectId("demo-smartspend-roles").setApplicationId("1:1234567890:android:abcdef1234567890")
                .setApiKey("demo-key").build());
        FirebaseAuth.getInstance(app).useEmulator("127.0.0.1",19099);
        FirebaseFirestore db=FirebaseFirestore.getInstance(app);
        db.setFirestoreSettings(new FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build());
        db.useEmulator("127.0.0.1",18080);
        FirebaseFunctions.getInstance(app).useEmulator("127.0.0.1",15001);
    }
}
