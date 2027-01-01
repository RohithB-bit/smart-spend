package practice;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import com.example.smartspend.lab.LabActivity;
import java.util.ArrayList;
import java.util.concurrent.*;
import static practice.PracticeSession.*;

public final class PracticeActivity extends Activity {
    private static final int GREEN=0xff106247, INK=0xff142a21, GRAY=0xff50645b;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LinearLayout page;
    private int example=-1;
    private long spent=75000;
    private ArrayList<String> steps=new ArrayList<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if(state!=null) {
            example=state.getInt("example");
            spent=state.getLong("spent");
            steps=state.getStringArrayList("steps");
        }
        render();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("example",example);
        state.putLong("spent",spent);
        state.putStringArrayList("steps",steps);
    }
    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
    private int dp(int value){return Math.round(getResources().getDisplayMetrics().density*value);}
    private void add(TextView v,String text,int size,int color,int gap) {
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(color);
        if(size>=20) v.setTypeface(Typeface.DEFAULT_BOLD);
        var params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(gap);
        page.addView(v,params);
    }
    private void line(String text,int size,int color){add(new TextView(this),text,size,color,10);}
    private void button(String label,boolean primary,Runnable press) {
        Button b=new Button(this);
        b.setAllCaps(false);
        b.setMinHeight(dp(52));
        var bg=new GradientDrawable();
        bg.setColor(primary?GREEN:0xffe3f5ec);
        bg.setCornerRadius(dp(15));
        b.setBackground(bg);
        b.setOnClickListener(v->press.run());
        add(b,label,16,primary?0xffffffff:GREEN,12);
    }
    private void start(Case c){example=c.ordinal();steps.clear();render();}
    private void step(String item){steps.add(item);render();}
    private static String rs(long amount){return "\u20b9"+amount/100;}
    private void render() {
        var scroll=new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(0xffffffff);
        page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22),dp(26),dp(22),dp(36));
        scroll.addView(page);
        setContentView(scroll);
        line("SmartSpend   /   Offline practice",16,GREEN);
        if(example<0){
            line("Check uncertain payments",26,INK);
            line("Try two pending expenses. Your answers update the estimate. Only simulated bank records can confirm a budget alert.",16,GRAY);
            line(rs(spent)+" spent of \u20b91,000",21,INK);
            button(spent==75000?"Start at \u20b9930 instead":"Start at \u20b9750 instead",false,()->{
                spent=spent==75000?93000:75000;render();
            });
            button("Two pending payments",true,()->start(Case.TWO_PAYMENTS));
            button("Bank update expected",false,()->start(Case.BANK_UPDATE));
            button("Unreliable answers",false,()->start(Case.NOISY));
            line("Previous practice tools",20,INK);
            button("Duplicate and SMS examples",false,()->startActivity(new Intent(this,LabActivity.class)));
            line("Sample data only. No sign-in, SMS, network access or saved payments.",14,GRAY);
            return;
        }
        var loading=new TextView(this);
        add(loading,"Checking the sample payments\u2026",16,GRAY,16);
        Case c=Case.values()[example];
        var replay=new ArrayList<>(steps);
        long initial=spent;
        worker.execute(()->{
            try{
                var session=new PracticeSession(c,initial,100000);
                for(String s:replay) switch(s) {
                    case "BOTH","FOOD" -> session.reveal(s.equals("BOTH"));
                    case "LATE_YES","LATE_NO" -> session.lateReply(s.equals("LATE_YES"));
                    default -> session.advance(Reply.valueOf(s));
                }
                var view=session.view();
                runOnUiThread(()->{
                    if(isDestroyed() || isFinishing()) return;
                    loading.setVisibility(View.GONE);
                    show(session,view);
                });
            }catch(RuntimeException | LinkageError error) {
                android.util.Log.e("Practice","Sample unavailable",error);
                runOnUiThread(()->{
                    if(isDestroyed() || isFinishing()) return;
                    loading.setText("Sample unavailable. No payments were changed.");
                    back();
                });
            }
        });
    }
    private void back(){button("All examples",false,()->{example=-1;steps.clear();render();});}
    private void show(PracticeSession session, PracticeSession.View v){
        boolean verified=v.action().equals("VERIFIED");
        line(verified?"Verified spending":"Estimated spending",18,GRAY);
        line(rs(v.estimate())+" / \u20b91,000",30,INK);
        line("Starting total "+rs(spent)+"   \u00b7   Food "+rs(session.amount("food"))+"   \u00b7   Travel "+rs(session.amount("travel")),15,GRAY);
        if(!verified) line("Possible total "+rs(v.low())+" to "+rs(v.high()),16,INK);
        line("Parent preview   \u00b7   "+(v.alert()==0?"No confirmed alert":v.alert()==80?"80% warning":"100% reached"),16,GREEN);
        line(v.action()+"   \u00b7   "+v.questions()+" of 2 questions",15,GRAY);
        switch(v.action()){
            case "ASK" -> {
                line("Did you pay "+rs(session.amount(v.target()))+" for "+v.target()+"?",21,INK);
                button("Yes, I paid",true,()->step("YES"));
                button("No, I didn\u2019t",false,()->step("NO"));
                button("Simulate no reply",false,()->step("SILENT"));
            }
            case "WAIT" -> {
                line("A bank update may settle both payments. Wait before asking.",17,INK);
                button("30 seconds pass without an update",true,()->step("NONE"));
            }
            case "SKIP" -> line("An unreliable answer would add no useful information.",17,INK);
            case "DONE" -> {
                line("No more questions. The estimate can still change.",16,INK);
                if(!session.pending().equals("-")){
                    line("Late reply for "+session.pending(),17,INK);
                    button("Late reply \u00b7 Paid",false,()->step("LATE_YES"));
                    button("Late reply \u00b7 Not paid",false,()->step("LATE_NO"));
                }
            }
            case "VERIFIED" -> line(steps.contains("BOTH")?"Both payments posted.":"Food posted. Travel failed.",17,INK);
        }
        if(!verified){
            line("Simulate bank records",20,INK);
            button("Both payments posted",false,()->step("BOTH"));
            button("Only food posted",false,()->step("FOOD"));
        }
        if(!steps.isEmpty()) button("Restart example",false,()->start(Case.values()[example]));
        back();
    }
}
