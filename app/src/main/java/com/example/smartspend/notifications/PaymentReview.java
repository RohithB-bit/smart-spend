package com.example.smartspend.notifications;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;
import com.example.smartspend.firebase.FirebaseHelper;
import com.example.smartspend.firebase.SpendingCalculator;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.models.SpendingLimit;
import com.example.smartspend.utils.Constants;
import com.example.smartspend.utils.DashboardMoney;
import com.example.smartspend.utils.PreferenceManager;
import java.util.*;

/** Local practice queue. Never persist the SMS, sender or account number here. */
public final class PaymentReview {
    private record Item(String key,String id,long time,String category,long amount) {
        String label() {
            if(category.startsWith("?"))return category.substring(1)+"  ·  "+
                    (amount>0?DashboardMoney.format(amount/100.0)+"?":"Check amount")+"\n"+
                    new java.text.SimpleDateFormat("dd MMM HH:mm:ss",Locale.US).format(new Date(time));
            return DashboardMoney.format(amount/100.0)+" · "+category+" · "+
                    new java.text.SimpleDateFormat("dd MMM HH:mm:ss",Locale.US).format(new Date(time));
        }
    }
    private static final Set<String> saving=new HashSet<>();
    private static String prefix(String uid) { return "pending:"+uid+":"; }
    static void uncertain(Context context,String uid,String body) {
        var clue=UncertainPayment.inspect(uid,body);
        var prefs=context.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE);
        String id=clue.id().isEmpty()?UUID.randomUUID().toString():clue.id();
        for(String key:prefs.getAll().keySet()){
            if(key.startsWith(prefix(uid)) && key.endsWith(":"+id)){
                if(prefs.getLong(key,0)!=clue.hint())prefs.edit().putLong(key,0).apply();
                return;
            }
        }
        String key=prefix(uid)+System.currentTimeMillis()+":?"+clue.direction()+":"+id;
        prefs.edit().putLong(key,clue.hint()).apply();
    }
    public int count(){return items().size();}
    public boolean queueChanged(String key){return key!=null && key.startsWith(prefix(uid));}
    public void sample(){
        if(com.example.smartspend.BuildConfig.PRIVACY_USB)
            uncertain(activity,uid,"UPI INR 85 credited to A/c XX12 via UPI Ref 876501 pending");
    }
    static void enqueue(Context context,String uid,long amount,String category) {
        String key=prefix(uid)+System.currentTimeMillis()+":"+category+":"+UUID.randomUUID();
        context.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE)
                .edit().putLong(key,amount).apply();
    }
    private final AppCompatActivity activity;
    private final SharedPreferences prefs;
    private final PreferenceManager session;
    private final String uid;
    private AlertDialog open;

    public PaymentReview(AppCompatActivity activity,PreferenceManager session) {
        this.activity=activity;
        this.session=session;
        uid=session.getUserUid();
        prefs=activity.getSharedPreferences(Constants.PREFS_NAME,Context.MODE_PRIVATE);
    }
    public boolean isPending(String key) {
        return key!=null && key.startsWith(prefix(uid)) && prefs.contains(key);
    }
    public interface Advisor {
        void show(AppCompatActivity activity, long spent, long limit, long[] amounts,
                  String[] labels, java.util.function.BooleanSupplier current);
    }
    public void estimate(long spent, long limit, long start, java.util.function.BooleanSupplier sameBudget) {
        if (!com.example.smartspend.BuildConfig.ADAPTIVE_REVIEW || android.os.Build.VERSION.SDK_INT < 26 ||
                uid == null || uid.isEmpty() || !uid.equals(session.getUserUid()) || !session.isLoggedIn()) return;
        try {
            List<Item> snapshot = items();
            List<Item> debits = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (Item item : snapshot) {
                if (item.time < start || item.time > now || item.category.startsWith("?") || item.amount <= 0) continue;
                if (saving.contains(item.id)) { toast("Wait for the payment to finish saving."); return; }
                debits.add(item);
            }
            if (debits.isEmpty()) { toast("No pending debits with a known amount this period."); return; }
            if (debits.size() > 6) { toast("Review payments first. The estimate supports up to six debits."); return; }
            long[] amounts = new long[debits.size()];
            String[] labels = new String[debits.size()];
            for (int i=0; i<debits.size(); i++) {
                amounts[i] = debits.get(i).amount;
                labels[i] = debits.get(i).label();
            }
            // The implementation exists only in the opt-in practice source set.
            Advisor advisor = (Advisor) Class.forName("com.example.smartspend.advisor.AdvisorDialog")
                    .getDeclaredConstructor().newInstance();
            advisor.show(activity, spent, limit, amounts, labels, () ->
                    session.isLoggedIn() && uid.equals(session.getUserUid()) && sameBudget.getAsBoolean()
                    && snapshot.equals(items()) && debits.stream().noneMatch(i -> saving.contains(i.id)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            toast("Estimate unavailable. Use Review payments.");
        }
    }
    private List<Item> items() {
        List<Item> list=new ArrayList<>();
        for(var entry:prefs.getAll().entrySet()) {
            String key=entry.getKey();
            if(!isPending(key) || !(entry.getValue() instanceof Long amount)) continue;
            String[] parts=key.substring(prefix(uid).length()).split(":");
            if(parts.length==3) list.add(new Item(key,parts[2],Long.parseLong(parts[0]),parts[1],amount));
        }
        list.sort(Comparator.comparingLong(Item::time));
        return list;
    }
    public void consider(long spent,long limit,String period) {
        if(!activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                || (open!=null && open.isShowing()) || !uid.equals(session.getUserUid())) return;
        long start=SpendingCalculator.getPeriodStartTime(period,System.currentTimeMillis());
        long pending=0;
        Item largest=null;
        for(Item item:items()) {
            if(item.category.startsWith("?") || item.time<start || saving.contains(item.id)) continue;
            pending+=item.amount;
            if(!prefs.getBoolean("asked:"+item.id,false) &&
                    (largest==null || item.amount>largest.amount)) largest=item;
        }
        int crossing=ReviewPolicy.crossing(spent,limit,pending);
        if(crossing>0 && largest!=null) {
            prefs.edit().putBoolean("asked:"+largest.id,true).apply();
            confirm(largest,"Pending payments could bring you to "+crossing+"% of your budget.\n\n");
        }
    }
    public void showList() {
        List<Item> list=items();
        if(list.isEmpty()) { toast("No payments waiting for review"); return; }
        String[] labels=new String[list.size()];
        for(int i=0;i<labels.length;i++) labels[i]=list.get(i).label();
        open=new AlertDialog.Builder(activity).setTitle("Review payments")
                .setItems(labels,(d,i)->confirm(list.get(i),"")).setNegativeButton("Close",null).show();
    }
    private void confirm(Item item,String reason) {
        if(saving.contains(item.id)) { toast("Saving payment"); return; }
        if(item.category.startsWith("?")){ inspect(item);return; }
        open=new AlertDialog.Builder(activity).setTitle("Did you make this payment?")
                .setMessage(reason+item.label()+"\n\nNo payment reference was found. Check Activity before adding it. Adding may trigger a budget SMS.")
                .setPositiveButton("Add expense",(d,w)->save(item))
                .setNegativeButton("Dismiss",(d,w)->{
                    remove(item);
                    session.smsStatus(uid,"Dismissed. No expense added.");
                }).setNeutralButton("Later",null).show();
    }
    private void inspect(Item item) {
        var fields=new android.widget.LinearLayout(activity);
        fields.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad=(int)(20*activity.getResources().getDisplayMetrics().density);
        fields.setPadding(pad,0,pad,0);
        var scroll=new android.widget.ScrollView(activity);
        scroll.addView(fields);
        var details=new android.widget.TextView(activity);
        details.setText(item.label()+"\nCheck your bank history. Only confirm a completed transaction.");
        fields.addView(details);
        var choices=new android.widget.RadioGroup(activity);
        String[] actions={"Expense","Credit","Dismiss without counting"};
        for(String label:actions){
            var option=new android.widget.RadioButton(activity);
            option.setId(android.view.View.generateViewId());
            option.setText(label);
            choices.addView(option);
        }
        fields.addView(choices);
        var amount=new android.widget.EditText(activity);
        amount.setHint("Confirmed amount in rupees");
        amount.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        fields.addView(amount);
        var ref=new android.widget.EditText(activity);
        boolean known=item.id.startsWith("sms_");
        ref.setHint("Payment reference number");
        ref.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        ref.setSaveEnabled(false);
        if(!known)fields.addView(ref);
        choices.setOnCheckedChangeListener((group,id)->{
            boolean hide=group.indexOfChild(group.findViewById(id))==2;
            amount.setVisibility(hide?android.view.View.GONE:android.view.View.VISIBLE);
            ref.setVisibility(hide?android.view.View.GONE:android.view.View.VISIBLE);
        });
        open=new AlertDialog.Builder(activity).setTitle("Check the original payment")
                .setView(scroll)
                .setNegativeButton("Later",null).setPositiveButton("Continue",null).show();
        var dialog=open;
        dialog.getButton(-1).setOnClickListener(v->{
            int choice=choices.indexOfChild(choices.findViewById(choices.getCheckedRadioButtonId()));
            if(choice<0){toast("Choose an action");return;}
            if(!isPending(item.key)||!uid.equals(session.getUserUid())){dialog.dismiss();return;}
            if(choice==2){remove(item);dialog.dismiss();toast("Dismissed without counting");return;}
            long n=UncertainPayment.paise(amount.getText().toString().trim());
            if(n<=0){amount.setError("Enter a positive amount with up to two decimals");return;}
            String digits=ref.getText().toString().trim();
            if(!known&&!digits.matches("[0-9]{1,24}")){ref.setError("Check the numeric reference");return;}
            String id=known?item.id:PracticePayment.key(uid,digits);
            dialog.dismiss();
            boolean credit=choice==1;
            open=new AlertDialog.Builder(activity).setTitle(actions[choice]+"  "+DashboardMoney.format(n/100.0))
                    .setMessage(credit?"Move this to Review credits to classify as repayment or income?":
                            "Record this expense? A budget alert may be sent.")
                    .setNegativeButton("Cancel",null)
                    .setPositiveButton(credit?"Review credit":"Add expense",(d,w)->{
                        var user=FirebaseHelper.getInstance().getAuth().getCurrentUser();
                        if(!isPending(item.key)||!uid.equals(session.getUserUid())||user==null||!uid.equals(user.getUid()))return;
                        if(!credit){
                            if(prefs.contains("credit:"+uid+":"+id)){toast("Reference already recorded as a credit");return;}
                            save(new Item(item.key,id,item.time,"Other",n));
                            return;
                        }
                        if(!saving.add(item.id))return;
                        FirebaseHelper.getInstance().getDb().collection(Constants.COLLECTION_TRANSACTIONS)
                            .whereEqualTo("childId",uid).whereEqualTo("transactionId",id).limit(1)
                            .get(com.google.firebase.firestore.Source.SERVER).addOnCompleteListener(result->{
                                saving.remove(item.id);
                                if(!isPending(item.key)||!uid.equals(session.getUserUid()))return;
                                if(!result.isSuccessful()){toast("Reconnect to check this reference. Payment kept for review.");return;}
                                if(!result.getResult().isEmpty()){toast("Already recorded as an expense. Check Activity.");return;}
                                var payment=new PracticePayment.Decision(PracticePayment.Action.CREDIT,n,id);
                                if(CreditReview.receive(activity,session,payment,item.time)){
                                    remove(item);
                                    CreditReview.sync(activity,session,()->{});
                                }else toast("Conflicting amount. Check Review credits.");
                            });
                    }).show();
        });
    }
    private void remove(Item item) {
        prefs.edit().remove(item.key).remove("asked:"+item.id).apply();
    }
    private void toast(String text) {
        Toast.makeText(activity.getApplicationContext(),text,Toast.LENGTH_SHORT).show();
    }
    private void save(Item item) {
        FirebaseHelper helper=FirebaseHelper.getInstance();
        var user=helper.getAuth().getCurrentUser();
        if(!isPending(item.key) || !uid.equals(session.getUserUid()) || user==null || !uid.equals(user.getUid())) {
            toast("Check your student login"); return;
        }
        if(!saving.add(item.id)) return;
        SpendTransaction tx=new SpendTransaction(item.id.startsWith("sms_")?item.id:"review_"+item.id,uid,item.amount/100.0,item.category,
                "Confirmed practice payment",item.time,System.currentTimeMillis());
        helper.savePracticePayment(tx,result->{
            saving.remove(item.id);
            if(!uid.equals(session.getUserUid())) return;
            if(!result.isSuccessful()) {
                session.smsStatus(uid,"Could not confirm. Check Activity before retrying.");
                toast("Save unconfirmed. Check Activity and retry from Review payments."); return;
            }
            String notice=result.getResult();
            if(!notice.isEmpty()) {
                if(notice.equals("Duplicate skipped")) remove(item);
                session.smsStatus(uid,notice); toast(notice); return;
            }
            remove(item);
            session.smsStatus(uid,"Saved to Activity");
            toast("Expense added");
            String phone=session.getParentPhone();
            helper.getSpendingLimitForChild(uid,phone,task->{
                if(!uid.equals(session.getUserUid()) || !task.isSuccessful() || task.getResult()==null) return;
                SpendingLimit budget=task.getResult().toObject(SpendingLimit.class);
                if(budget==null || item.time<SpendingCalculator.getPeriodStartTime(
                        budget.getLimitPeriod(),System.currentTimeMillis())) return;
                SpendingCalculator.checkAndTriggerAlert(activity.getApplicationContext(),uid,session.getChildName(),
                        session.getParentId(),phone,budget,(sent,message)->{});
            });
        });
    }
}
