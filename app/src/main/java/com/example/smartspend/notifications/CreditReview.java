package com.example.smartspend.notifications;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.firebase.PendingCredits;
import com.google.firebase.firestore.FieldValue;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.DashboardMoney;
import com.example.smartspend.utils.PreferenceManager;
import java.util.*;

public final class CreditReview {
    private record Credit(String ref,long amount,long time) {
        String label() {
            return DashboardMoney.format(amount/100.0)+" · "+
                    new java.text.SimpleDateFormat("dd MMM HH:mm:ss",Locale.US).format(new Date(time));
        }
    }
    private static String prefix(String uid) { return "credit:"+uid+":"; }
    public static Map<String,PendingCredits.Entry> localEntries(SharedPreferences prefs,String uid) {
        String prefix=prefix(uid);
        Map<String,PendingCredits.Entry> local=new HashMap<>();
        for(var entry:prefs.getAll().entrySet()) {
            String key=entry.getKey();
            if(!key.startsWith(prefix) || !(entry.getValue() instanceof Long amount)) continue;
            long time=prefs.getLong("received:"+key,0);
            if(time>0) local.put(key.substring(prefix.length()),new PendingCredits.Entry(amount,time));
        }
        return local;
    }
    // Synchronize the queue without transmitting SMS text, sender, merchant or raw reference.
    public static void sync(Context context,PreferenceManager session,Runnable done) {
        String uid=session.getUserUid();
        if(uid.isEmpty() || !session.isLoggedIn()) { done.run(); return; }
        SharedPreferences prefs=context.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE);
        String prefix=prefix(uid);
        var local=localEntries(prefs,uid);
        var db=FirebaseHelper.getInstance().getDb();
        var profile=db.collection(Constants.COLLECTION_USERS).document(uid);
        db.runTransaction(tx->{
            var snapshot=tx.get(profile);
            var ledger=new Repayments(snapshot.get(Repayments.FIELD));
            var open=PendingCredits.read(snapshot.get(PendingCredits.FIELD),ledger);
            Map<String,Object> changes=new HashMap<>();
            for(var item:local.entrySet()) {
                String id=item.getKey();
                if(ledger.used(id) || open.containsKey(id)) continue;
                changes.put(PendingCredits.FIELD+"."+id,item.getValue().fields());
                open.put(id,item.getValue());
            }
            if(!changes.isEmpty()) tx.update(profile,changes);
            return open;
        }).addOnCompleteListener(task->{
            try {
                if(!uid.equals(session.getUserUid())) return;
                if(!task.isSuccessful()) {
                    if(!local.isEmpty()) session.smsStatus(uid,"Credit saved locally. Reopen Home online to sync.");
                    return;
                }
                var edit=prefs.edit();
                var open=task.getResult();
                for(String id:local.keySet()) if(!open.containsKey(id))
                    edit.remove("received:"+prefix+id);
                for(var item:open.entrySet()) {
                    String key=prefix+item.getKey();
                    // A later confirmation on this device may already have closed this entry.
                    if(prefs.contains(key) && !prefs.contains("received:"+key)) continue;
                    edit.putLong(key,item.getValue().amount()).putLong("received:"+key,item.getValue().received());
                }
                edit.apply();
            } finally { done.run(); }
        });
    }
    static void receive(Context context,PreferenceManager session,PracticePayment.Decision payment) {
        receive(context,session,payment,System.currentTimeMillis());
    }
    static boolean receive(Context context,PreferenceManager session,PracticePayment.Decision payment,long received) {
        String uid=session.getUserUid();
        SharedPreferences prefs=context.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE);
        String key=prefix(uid)+payment.key();
        if (prefs.contains(key)) {
            session.smsStatus(uid,prefs.getLong(key,0)==payment.paise() ?
                    "Duplicate credit skipped." : "Conflicting credit ignored. Check the original message.");
            return prefs.getLong(key,0)==payment.paise();
        }
        prefs.edit().putLong(key,payment.paise()).putLong("received:"+key,received).apply();
        session.smsStatus(uid,"Credit received. Open Review credits. Budget unchanged.");
        Toast.makeText(context,"Credit received · Review credits",Toast.LENGTH_SHORT).show();
        return true;
    }
    private final AppCompatActivity screen;
    private final PreferenceManager session;
    private final SharedPreferences prefs;
    private final String uid;
    private final FirebaseHelper helper=FirebaseHelper.getInstance();
    public CreditReview(AppCompatActivity screen,PreferenceManager session) {
        this.screen=screen;
        this.session=session;
        uid=session.getUserUid();
        prefs=screen.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE);
    }
    private String key(Credit credit) { return prefix(uid)+credit.ref; }
    private void close(Credit credit) {
        prefs.edit().remove("received:"+key(credit)).apply();
    }
    private void notifyUser(String text) {
        session.smsStatus(uid,text);
        Toast.makeText(screen,text,Toast.LENGTH_LONG).show();
    }
    public void show() {
        List<Credit> list=new ArrayList<>();
        for(var entry:prefs.getAll().entrySet()) {
            String k=entry.getKey();
            if(!k.startsWith(prefix(uid))) continue;
            long time=prefs.getLong("received:"+k,0);
            if(time>0) list.add(new Credit(k.substring(prefix(uid).length()),prefs.getLong(k,0),time));
        }
        if(list.isEmpty()) {
            Toast.makeText(screen,"No credits waiting for review",Toast.LENGTH_SHORT).show();
            return;
        }
        list.sort(Comparator.comparingLong(Credit::time));
        String[] labels=new String[list.size()];
        for(int i=0;i<labels.length;i++) labels[i]=list.get(i).label();
        new AlertDialog.Builder(screen).setTitle("Review credits")
                .setItems(labels,(d,i)->choose(list.get(i))).setNegativeButton("Close",null).show();
    }
    public void review(String ref) {
        var entry=localEntries(prefs,uid).get(ref);
        if(entry!=null) choose(new Credit(ref,entry.amount(),entry.received()));
        else sync(screen,session,()->{
            if(screen.isDestroyed() || screen.isFinishing() || !uid.equals(session.getUserUid())) return;
            var synced=localEntries(prefs,uid).get(ref);
            if(synced!=null) choose(new Credit(ref,synced.amount(),synced.received()));
            else Toast.makeText(screen,"Credit unavailable. Check sync and try again.",Toast.LENGTH_SHORT).show();
        });
    }
    private void choose(Credit credit) {
        EditText input=new EditText(screen);
        input.setHint("Original debit reference");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        var dialog=new AlertDialog.Builder(screen).setTitle(credit.label())
                .setMessage("For a repayment, enter the original debit Ref. Any extra counts as external income. For a gift or new income, tap Other income. Your budget stays unchanged. A parent SMS may be sent at 50% and 100%.")
                .setView(input).setNegativeButton("Later",null)
                .setNeutralButton("Other income",(d,w)->{
                    apply(credit,null,0,0);
                }).setPositiveButton("Find debit",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            String ref=input.getText().toString().trim();
            if(!ref.matches("[0-9]{1,24}")) { input.setError("Enter the debit Ref number"); return; }
            dialog.dismiss();
            String id=PracticePayment.key(uid,ref);
            helper.getDb().collection(Constants.COLLECTION_TRANSACTIONS).whereEqualTo("childId",uid)
                    .whereEqualTo("transactionId",id).limit(1).get(com.google.firebase.firestore.Source.SERVER)
                    .addOnCompleteListener(screen,task->{
                        if(!uid.equals(session.getUserUid())) return;
                        if(!task.isSuccessful()) { notifyUser("Could not check debit. Try again online."); return; }
                        if(task.getResult().isEmpty()) { notifyUser("No matching practice debit."); return; }
                        var row=task.getResult().getDocuments().get(0);
                        Double gross=row.getDouble("amount");
                        Long date=row.getLong("transactionDate");
                        if(gross==null || date==null || date>credit.time || !id.equals(row.getId()) || id.equals(credit.ref)) {
                            notifyUser("Choose an earlier debit with a separate reference."); return;
                        }
                        new AlertDialog.Builder(screen).setTitle("Confirm repayment")
                                .setMessage("Apply "+DashboardMoney.format(credit.amount/100.0)+" to the "+
                                        DashboardMoney.format(gross)+" debit (Ref "+ref+")? Only the outstanding amount reduces spending. The rest counts as external income.")
                                .setNegativeButton("Cancel",null)
                                .setPositiveButton("Apply",(d,w)->apply(credit,id,date,Math.round(gross*100))).show();
                    });
        });
    }
    private record Outcome(String message,boolean done,int alert,long total,long budget,String period) {
        Outcome(String message,boolean done) { this(message,done,0,0,0,""); }
    }
    private void apply(Credit credit,String debit,long date,long gross) {
        if(!uid.equals(session.getUserUid()) || !prefs.contains("received:"+key(credit))) return;
        var db=helper.getDb();
        var profile=db.collection(Constants.COLLECTION_USERS).document(uid);
        var budget=db.collection(Constants.COLLECTION_SPENDING_LIMITS).document(uid);
        long now=System.currentTimeMillis();
        String phone=session.getParentPhone();
        boolean canSend=!phone.isEmpty() && SmsNotificationManager.hasSmsPermission(screen);
        db.runTransaction(tx->{
            var snapshot=tx.get(profile);
            Object entries=snapshot.get(Repayments.FIELD);
            var ledger=new Repayments(entries);
            if(ledger.used(credit.ref)) return new Outcome("Already applied",true);
            var original=PendingCredits.read(snapshot.get(PendingCredits.FIELD),ledger).get(credit.ref);
            if(original!=null && (original.amount()!=credit.amount || original.received()!=credit.time))
                return new Outcome("Credit details changed. Reopen Home to sync.",false);
            if(debit!=null) {
                var row=tx.get(db.collection(Constants.COLLECTION_TRANSACTIONS).document(debit));
                Double value=row.getDouble("amount");
                if(!uid.equals(row.getString("childId")) || value==null || Math.round(value*100)!=gross
                        || !Long.valueOf(date).equals(row.getLong("transactionDate")) || date>credit.time
                        || debit.equals(credit.ref)) return new Outcome("Debit changed. Check Activity.",false);
            }
            var split=ledger.split(debit,gross,credit.amount);
            SpendingLimit limit=tx.get(budget).toObject(SpendingLimit.class);
            String period=limit==null?null:limit.getLimitPeriod();
            if(period==null || SpendingLimit.PERIOD_PER_TRANSACTION.equalsIgnoreCase(period)) period="Daily";
            long start=SpendingCalculator.getPeriodStartTime(period,now);
            long approved=limit==null?0:Math.round(limit.getLimitAmount()*100);
            var income=Repayments.income(entries,start,now,period);
            int level=credit.time>=start && credit.time<=now ? income.crossing(split.income(),approved) : 0;
            Map<String,Object> entry=new HashMap<>();
            if(debit!=null) entry.put("debit",debit);
            entry.put("paise",split.repayment());
            entry.put("income",split.income());
            entry.put("period",period);
            entry.put("incomeAlert",canSend?level:0);
            entry.put("received",credit.time);
            tx.update(profile,Repayments.FIELD+"."+credit.ref,entry,
                    PendingCredits.FIELD+"."+credit.ref,FieldValue.delete());
            String summary=DashboardMoney.format(split.income()/100.0)+" external income";
            if(debit!=null) summary=DashboardMoney.format(split.repayment()/100.0)+" repaid. "+
                    DashboardMoney.format((ledger.remaining(debit,gross)-split.repayment())/100.0)+" outstanding. "+summary;
            if(level>0 && !canSend) summary+=". Parent SMS unavailable";
            return new Outcome(summary,true,canSend?level:0,income.total()+split.income(),approved,period);
        }).addOnCompleteListener(task->{
            if(task.isSuccessful() && task.getResult().alert>0) {
                Outcome r=task.getResult();
                String sms=String.format(Locale.US,
                        "SmartSpend: %s external income reached %d%%. Total Rs.%.2f. Approved budget Rs.%.2f unchanged.",
                        r.period,r.alert,r.total/100.0,r.budget/100.0);
                SmsNotificationManager.sendParentMessage(screen.getApplicationContext(),phone,sms);
            }
            if(!uid.equals(session.getUserUid())) return;
            if(!task.isSuccessful()) { notifyUser("Could not apply credit. Check connection and retry."); return; }
            Outcome result=task.getResult();
            if(result.done) close(credit);
            notifyUser(result.message+(result.done && debit!=null ? ". Repayment applied" : ""));
        });
    }
}
