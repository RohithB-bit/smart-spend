package com.example.smartspend.lab;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.widget.*;
import com.example.smartspend.utils.DashboardMoney;
import static com.example.smartspend.lab.Verification.*;

public final class LabActivity extends Activity {
    private static final int GREEN=0xff106247, INK=0xff142a21, GRAY=0xff50645b, MINT=0xffe3f5ec;
    private static final String SMS="Rs.150 debited via UPI";
    private record Example(String title, long start, String first, String second, String laterRef) {}
    private static final Example[] examples={
        new Example("Possible overspend",75000,SMS,SMS,"101"),
        new Example("Near the warning",55000,SMS,SMS,"102"),
        new Example("Below both thresholds",10000,SMS,SMS,"102"),
        new Example("Repeated message",75000,SMS+" Ref 101",SMS+" Ref 101",""),
        new Example("Separate payments",75000,SMS+" Ref 101",SMS+" Ref 102",""),
        new Example("Conflicting amounts",75000,SMS+" Ref 101","Rs.90 debited Ref 101",""),
        new Example("Failed payment",75000,"Balance Rs.5000. Debited Rs.20 via UPI","UPI failed. Rs.150 not debited.","")
    };
    private int index;
    private int step=-1;
    private static final String[] arrivals={
        "Rs.100 debited via UPI Ref 101",
        "INR 50 paid Ref 102",
        "Rs.100 debited via UPI Ref 101",
        "UPI failed. Rs.100 not debited Ref 103",
        "Rs.100 paid Ref 103",
        "Rs.20 paid Ref 101"
    };
    private Answer answer=Answer.UNKNOWN;
    private boolean revealed;
    private LinearLayout page;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if(state!=null){
            index=state.getInt("example");
            step=state.getInt("step",-1);
            answer=Answer.valueOf(state.getString("answer","UNKNOWN"));
            revealed=state.getBoolean("revealed");
        }
        render();
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        out.putInt("example",index);
        out.putInt("step",step);
        out.putString("answer",answer.name());
        out.putBoolean("revealed",revealed);
    }
    private int dp(int n){ return Math.round(n*getResources().getDisplayMetrics().density); }
    private void put(TextView v,String label,int size,int color,int gap){
        v.setText(label);
        v.setTextSize(size);
        v.setTextColor(color);
        var p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(gap);
        page.addView(v,p);
    }
    private void line(String label,int size,int color,int gap){
        TextView v=new TextView(this);
        if(size>=18 || color==GREEN) v.setTypeface(Typeface.DEFAULT_BOLD);
        put(v,label,size,color,gap);
    }
    private void button(String label,boolean primary,Runnable click){
        Button v=new Button(this);
        v.setAllCaps(false);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(primary?GREEN:MINT);
        bg.setCornerRadius(dp(14));
        v.setBackground(bg);
        v.setMinHeight(dp(50));
        v.setOnClickListener(view->{click.run(); if(!isFinishing()) render();});
        put(v,label,16,primary?0xffffffff:GREEN,10);
    }
    private String money(long amount){ return DashboardMoney.format(amount/100.0); }
    private void reset(){ answer=Answer.UNKNOWN; revealed=false; }
    private EditText amountField(String hint,String value){
        EditText input=new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setHint(hint);
        input.setText(value);
        return input;
    }
    private void customBudget(){
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22),dp(12),dp(22),0);
        EditText spent=amountField("Already spent","750");
        EditText budget=amountField("Budget","1000");
        for(EditText field:new EditText[]{spent,budget}){
            TextView label=new TextView(this);
            label.setText(field.getHint()+" (₹)");
            field.setId(android.view.View.generateViewId());
            label.setLabelFor(field.getId());
            form.addView(label);
            form.addView(field);
        }
        var dialog=new android.app.AlertDialog.Builder(this).setTitle("Try a sample budget")
                .setView(form).setPositiveButton("Test payments",null).setNegativeButton("Cancel",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            long start=Verification.parseRupees(spent.getText().toString());
            long limit=Verification.parseRupees(budget.getText().toString());
            if(start<0 || limit<=0){
                (start<0?spent:budget).setError("Use up to 8 digits and 2 decimals. Budget must be positive.");
                return;
            }
            dialog.dismiss();
            startActivity(new android.content.Intent(this,LabActivity.class)
                    .putExtra("startPaise",start).putExtra("limitPaise",limit));
        });
    }
    private void streamView(long start,long limit){
        PaymentStream stream=new PaymentStream(start,limit);
        long total=start;
        String summary="Waiting for the first message";
        StringBuilder history=new StringBuilder();
        for(int i=0;i<step;i++){
            var result=stream.accept(arrivals[i]);
            total=result.total();
            summary=switch(result.outcome()){
                case COUNTED -> "Payment added";
                case DUPLICATE -> "Duplicate skipped";
                case IGNORED -> "Failed payment ignored";
                case REVIEW -> "Conflicting amount held for review";
            };
            history.insert(0,(i+1)+"   "+summary+"  ·  "+money(total)+
                    (result.newAlert()==0?"":"  ·  "+result.newAlert()+"% alert")+"\n");
        }
        line("SmartSpend Lab    /    "+step+" of "+arrivals.length,15,GREEN,0);
        line("Incoming payments",25,INK,12);
        line("Started at "+money(start)+" of "+money(limit),16,GRAY,6);
        line(money(total),34,GREEN,16);
        line(summary,18,INK,4);
        if(step>0) line(arrivals[step-1],15,GRAY,8);
        if(step<arrivals.length) button("Receive next message",true,()->step++);
        else button("Replay",true,()->step=0);
        button("Back to examples",false,()->step=-1);
        line("SIMULATED HISTORY  ·  NEWEST FIRST",12,GREEN,20);
        line(history.toString(),15,INK,10);
        line("No real SMS or changes to your account.",14,GRAY,8);
    }
    private void render(){
        ScrollView scroll=new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(0xffffffff);
        page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22),dp(18),dp(22),dp(30));
        scroll.addView(page);
        setContentView(scroll);
        long limit=getIntent().getLongExtra("limitPaise",0);
        long start=getIntent().getLongExtra("startPaise",-1);
        boolean preview=limit>0 && start>=0;
        if(step>=0){
            streamView(preview?start:75000,preview?limit:100000);
            return;
        }
        Example e=preview ? new Example("Duplicate payment test",start,SMS,SMS,index==0?"101":"102") : examples[index];
        if(!preview) limit=100000;
        String first=e.first()+(revealed?" Ref 101":"");
        String second=e.second()+(revealed?" Ref "+e.laterRef():"");
        Decision d=assess(e.start(),limit,first,second,answer);
        line(preview?"Practice    /    Read-only preview":"SmartSpend Lab     /     "+(index+1)+" of "+examples.length,15,GREEN,0);
        button("Test incoming payments",false,()->step=0);
        line(e.title(),25,INK,12);
        line("Already spent "+money(e.start())+" of "+money(limit)+(preview?" this period":" today"),16,GRAY,5);
        if(preview) line("Sample payments only. Your balance stays unchanged.",14,GREEN,8);
        line("SIMULATED MESSAGES",12,GREEN,22);
        line("1    "+first+"\n2    "+second,16,INK,6);
        boolean review=d.status()==Status.REVIEW;
        line(review?"Review required":money(d.low())+(d.low()==d.high()?"":" – "+money(d.high())),30,INK,18);
        String reason=switch(d.status()){
            case REVIEW -> "The same reference has conflicting amounts. Check the original record.";
            case CLEAR -> "Only the successful debit counts. The balance and failed payment are excluded.";
            case REPEAT -> "One payment counted.";
            case DISTINCT -> "Two payments counted.";
            case UNCERTAIN -> d.askNow()?"Your answer changes the budget alert.":"Both totals give the same alert level. Confirmation can wait.";
        };
        if(revealed) reason+=" The new references take priority.";
        else if(answer!=Answer.UNKNOWN) reason+=" Based on your answer.";
        line(reason,16,GRAY,4);
        String alert=review?"Awaiting review":d.certainBand()==100?"Limit reached":d.certainBand()==80?"80% warning":"Below 80%";
        line("Parent preview  ·  "+alert,16,GREEN,16);
        if(d.askNow()){
            line("How many "+money(15000)+" payments did you make?",18,INK,18);
            button("One payment",true,()->answer=Answer.REPEAT);
            button("Two payments",false,()->answer=Answer.DISTINCT);
        }
        if(!revealed && !e.laterRef().isEmpty())
            button("Reveal simulated references",false,()->revealed=true);
        if(revealed || answer!=Answer.UNKNOWN) button("Reset example",false,this::reset);
        if(preview) {
            if(revealed) button("Try opposite reference outcome",false,()->{index=1-index; reset();});
            button("Back",!d.askNow(),this::finish);
        } else {
            button("Next example →",!d.askNow(),()->{index=(index+1)%examples.length; reset();});
            button("Try a sample budget",false,this::customBudget);
        }
        line("Offline simulation only. No messages are read or sent.",14,GRAY,15);
    }
}
