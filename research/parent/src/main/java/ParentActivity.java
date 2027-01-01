package com.example.smartspend.parentpreview;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.*;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.functions.FirebaseFunctions;
import java.util.*;
import java.net.*;
import java.io.*;
import org.json.JSONObject;

public class ParentActivity extends Activity {
    private LinearLayout panel;
    private FirebaseAuth auth;
    private FirebaseFunctions functions;
    private int session;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView page=new ScrollView(this);
        panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);
        panel.setPadding(pad,2*pad,pad,2*pad);
        page.addView(panel);
        setContentView(page);
        String project=getString(R.string.preview_project_id);
        if(BuildConfig.LOCAL_ROLES){
            FirebaseApp app=FirebaseApp.getApps(this).isEmpty()?FirebaseApp.initializeApp(this,new FirebaseOptions.Builder()
                .setProjectId("demo-smartspend-roles").setApplicationId("1:1234567890:android:abcdef1234567890")
                .setApiKey("demo-key").build()):FirebaseApp.getInstance();
            auth=FirebaseAuth.getInstance(app);
            auth.useEmulator("127.0.0.1",19099);
            functions=FirebaseFunctions.getInstance(app);
            functions.useEmulator("127.0.0.1",15001);
        } else if(project.startsWith("smartspend-staging-") && !getString(R.string.preview_google_app_id).isEmpty()
                && !getString(R.string.preview_google_api_key).isEmpty()){
            FirebaseApp app=FirebaseApp.getApps(this).isEmpty()?FirebaseApp.initializeApp(this,new FirebaseOptions.Builder()
                .setProjectId(project).setApplicationId(getString(R.string.preview_google_app_id))
                .setApiKey(getString(R.string.preview_google_api_key)).build()):FirebaseApp.getInstance();
            auth=FirebaseAuth.getInstance(app);
            functions=FirebaseFunctions.getInstance(app);
        }
        home("");
    }
    private void line(String value,int size){
        TextView t=new TextView(this);
        t.setText(value); t.setTextSize(size); t.setTextColor(0xff104e39);
        t.setPadding(0,16,0,24); panel.addView(t);
    }
    private Button button(String label,Runnable click){
        Button b=new Button(this);
        b.setAllCaps(false); b.setText(label); b.setOnClickListener(v->click.run());
        panel.addView(b); return b;
    }
    private EditText field(String hint,int type){
        EditText e=new EditText(this);
        e.setHint(hint); e.setInputType(type); e.setSingleLine(); e.setSaveEnabled(false);
        panel.addView(e); return e;
    }
    private void home(String message){
        session++;
        if(auth!=null)auth.signOut();
        panel.removeAllViews();
        line("SmartSpend",30); line("Parent preview",22);
        if(BuildConfig.LOCAL_ROLES)line("USB test only. Use sample accounts only.",16);
        if(!message.isEmpty())line(message,16);
        if(auth==null) line("Offline sample only. No account or SMS access.",17);
        else {
            EditText email=field("Parent email",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            EditText password=field("Parent password",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            Button login=button("Sign in",()->{
                String address=email.getText().toString().trim(), secret=password.getText().toString();
                if(address.isEmpty()||secret.isEmpty()){password.setError("Enter email and password");return;}
                password.setText("");
                int current=++session;
                panel.removeAllViews();line("Signing in…",20);
                auth.signInWithEmailAndPassword(address,secret).addOnCompleteListener(this,t->{
                    if(current!=session)return;
                    if(t.isSuccessful())load();else home("Sign-in failed. Check the USB test server and account.");
                });
            });
            if(BuildConfig.LOCAL_ROLES)button("Sign in as test parent 1",()->{
                email.setText("parent1@example.test");
                password.setText("Sample-Only-7521");
                login.performClick();
            });
        }
        button("Try a sample budget",()->{
            Map<String,Object> m=new HashMap<>();
            m.put("period","Daily");m.put("budgetPaise",100000);m.put("spentPaise",7500);
            m.put("incomePaise",5000);m.put("pendingPaise",55000);m.put("pendingCount",1);
            show(m,true);
        });
    }
    private void load(){
        int current=++session;
        panel.removeAllViews();line("Checking parent access…",20);
        button("Sign out",()->home(""));
        if(BuildConfig.LOCAL_ROLES){
            if(auth.getCurrentUser()==null){home("Sign in again.");return;}
            auth.getCurrentUser().getIdToken(false).addOnCompleteListener(this,token->{
                if(current!=session)return;
                if(!token.isSuccessful()){home("Please sign in again.");return;}
                String jwt=token.getResult().getToken();
                new Thread(()->usbOverview(current,jwt)).start();
            });
            return;
        }
        functions.getHttpsCallable("parentOverview").call(Collections.singletonMap("action","overview"))
            .addOnCompleteListener(this,t->{
                if(current!=session)return;
                if(t.isSuccessful() && t.getResult().getData() instanceof Map){
                    try{show((Map<?,?>)t.getResult().getData(),false);return;}
                    catch(RuntimeException ignored){ /* Discard incomplete summaries. */ }
                }
                home("Summary unavailable. Check your connection and verified parent link.");
            });
    }
    private void usbOverview(int current,String jwt){
        HttpURLConnection connection=null;
        try{
            URL endpoint=new URL("http://127.0.0.1:15001/demo-smartspend-roles/us-central1/parentOverview");
            connection=(HttpURLConnection)endpoint.openConnection(Proxy.NO_PROXY);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(9000);
            connection.setDoOutput(true);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type","application/json");
            connection.setRequestProperty("Authorization","Bearer "+jwt);
            try(OutputStream out=connection.getOutputStream()){
                out.write("{\"data\":{\"action\":\"overview\"}}".getBytes("UTF-8"));
            }
            int code=connection.getResponseCode();
            if(code==401 || code==403){
                runOnUiThread(()->{if(current==session)home("Parent access denied. Check your test link.");});
                return;
            }
            if(code!=200)throw new IOException("Summary response "+code);
            StringBuilder body=new StringBuilder();
            try(BufferedReader r=new BufferedReader(new InputStreamReader(connection.getInputStream(),"UTF-8"))){
                String line;
                while((line=r.readLine())!=null)body.append(line);
            }
            JSONObject result=new JSONObject(body.toString()).getJSONObject("result");
            Map<String,Object> values=new HashMap<>();
            values.put("period",result.getString("period"));
            for(String k:new String[]{"budgetPaise","spentPaise","incomePaise","pendingPaise","pendingCount"})
                values.put(k,result.getLong(k));
            runOnUiThread(()->{
                if(current!=session)return;
                show(values,false);
                android.util.Log.i("ParentUsb","Authenticated summary rendered");
            });
        }catch(Exception e){
            android.util.Log.w("ParentUsb",e.getClass().getSimpleName());
            runOnUiThread(()->{
                if(current!=session)return;
                panel.removeAllViews();
                line("Cannot load summary. Check the USB cable and test window.",18);
                button("Retry",this::load);
                button("Sign out",()->home(""));
            });
        }finally{if(connection!=null)connection.disconnect();}
    }
    private String money(Map<?,?> m,String key){
        return String.format(Locale.forLanguageTag("en-IN"),"₹%,.2f",((Number)m.get(key)).longValue()/100.0);
    }
    private void show(Map<?,?> m,boolean sample){
        panel.removeAllViews();
        line(sample?"Sample family":"Parent overview",27);
        line(m.get("period")+" budget",18);line(money(m,"budgetPaise"),34);
        line("Spent   "+money(m,"spentPaise"),21);
        line("External income   "+money(m,"incomePaise"),19);
        line("Pending credits ("+m.get("pendingCount")+")   "+money(m,"pendingPaise"),19);
        line("External income does not raise the approved budget.",16);
        if(!sample)button("Refresh",this::load);
        button(sample?"Back":"Sign out",()->home(""));
    }
    @Override protected void onStop(){
        super.onStop();
        home("");
    }
}



