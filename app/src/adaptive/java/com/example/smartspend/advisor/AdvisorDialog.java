package com.example.smartspend.advisor;

import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;
import com.example.smartspend.notifications.PaymentReview;
import com.example.smartspend.utils.DashboardMoney;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** On-demand practice estimate only. Closing discards all answers. */
public final class AdvisorDialog implements PaymentReview.Advisor {
    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor();
    private CountReview session;
    private String counts="";
    private AlertDialog dialog;
    private AppCompatActivity activity;
    private BooleanSupplier current;
    private String[] labels;
    private String heading;

    @Override public void show(AppCompatActivity host,long spent,long limit,long[] amounts,
                               String[] labels,BooleanSupplier current) {
        this.activity=host;
        this.labels=labels;
        this.current=current;
        heading="Recorded "+money(spent)+" of "+money(limit)+"\n"+labels.length+
                " pending debit"+(labels.length==1?"":"s")+" with known amounts";
        compute(()->session=new CountReview(spent,limit,amounts,System.currentTimeMillis()/1000));
    }

    private static String money(long paise){return DashboardMoney.format(paise/100.0);}

    private boolean valid(){
        return !activity.isFinishing() && !activity.isDestroyed() &&
                activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                && current.getAsBoolean();
    }

    private void compute(Runnable change) {
        if(!valid()) return;
        dialog=new AlertDialog.Builder(activity).setTitle("Pending spending")
                .setMessage("Checking this period on your phone…").setNegativeButton("Cancel",null).show();
        WORKER.execute(()->{
            try {
                change.run();
                var result=session.repeated()>0 ? null : session.result();
                activity.runOnUiThread(()->finish(result,false));
            } catch(RuntimeException | LinkageError failure) {
                activity.runOnUiThread(()->finish(null,true));
            }
        });
    }

    private void finish(PendingEstimate.Result r, boolean failed){
        if(!dialog.isShowing()) return;
        dialog.dismiss();
        if(!valid() || failed){
            if(!activity.isDestroyed() && !activity.isFinishing())
                Toast.makeText(activity,"Estimate unavailable. Reopen after refreshing.",Toast.LENGTH_SHORT).show();
            return;
        }
        if(r==null){ showCount(); return; }
        String info=heading+counts+"\n\nEstimated total   "+money(r.estimate())+
                "\nPossible total   "+money(r.minimum())+" – "+money(r.maximum())+
                "\n\nPractice estimate only. Answers are discarded on close. No expense or alert is created.";
        var builder=new AlertDialog.Builder(activity).setTitle("Pending spending");
        if(r.first()>=0) {
            boolean pair=r.second()>=0;
            String question=pair?"Are these the same payment?":"This debit has no reference. Did it go through?";
            builder.setMessage(info+"\n\n"+question+"\n"+labels[session.original(r.first())]+
                    (pair?"\n\n"+labels[session.original(r.second())]:""))
                    .setPositiveButton(pair?"Same":"Yes",(d,w)->compute(()->session.answer(true)))
                    .setNegativeButton(pair?"Different":"No",(d,w)->compute(()->session.answer(false)))
                    .setNeutralButton("Close",null);
        } else {
            builder.setMessage(info+"\n\nNo more questions. To record a payment, open Review payments.")
                    .setPositiveButton("Close",null);
        }
        dialog=builder.show();
    }
    private void showCount(){
        var group=session.group();
        long amount=session.repeated();
        var scroll=new android.widget.ScrollView(activity);
        var list=new android.widget.LinearLayout(activity);
        list.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad=(int)(20*activity.getResources().getDisplayMetrics().density);
        list.setPadding(pad,pad/2,pad,0);
        scroll.addView(list);
        var details=new android.widget.TextView(activity);
        StringBuilder text=new StringBuilder("These messages have the same amount and no payment reference. Check your bank history.\n");
        for(int i:group) text.append("\n").append(labels[i]).append("\n");
        text.append("\nHow many payments went through?\nEstimate only. Nothing will be saved.");
        details.setText(text);
        details.setTextSize(16);
        list.addView(details);
        for(int i=1;i<=group.size()+1;i++){
            final int n=i>group.size()?0:i;
            var button=new android.widget.Button(activity);
            String label=n==0?"None":n==1?"One payment":n+" separate payments";
            button.setAllCaps(false);
            button.setText(label+" · "+money(n*amount));
            button.setOnClickListener(v->{
                v.setEnabled(false);
                dialog.dismiss();
                counts+="\n"+n+" × "+money(amount)+" in this estimate";
                compute(()->session.count(n));
            });
            list.addView(button);
        }
        dialog=new AlertDialog.Builder(activity).setTitle("Possible duplicate")
                .setView(scroll).setNegativeButton("Unsure · Close",null).show();
    }
}