package com.example.smartspend.notifications;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.lab.PaymentStreamExperiment;
import static com.example.smartspend.notifications.PracticePayment.*;
public class Evaluation {
  static final String PHONE="9000000000";
  static final Pattern cash=Pattern.compile("(?i)(?:rs\\.?|inr|₹)\\s*(\\d+(?:\\.\\d+)?)");
  record Example(String text,String label,long amount){}
  record Prediction(String label,long amount){}
  static Prediction predict(String text,boolean app){
    if(app){
      var d=evaluate("sample",PHONE,PHONE,text);
      return new Prediction(d.action().name(),d.paise());
    }
    var m=cash.matcher(text);
    String s=text.toLowerCase(Locale.ROOT);
    String action=s.contains("credited")?"CREDIT":s.matches(".*\\b(debited|paid|spent)\\b.*")?"SAVE":"SKIP";
    return new Prediction(action,m.find()?Math.round(Double.parseDouble(m.group(1))*100):0);
  }
  static volatile long sink;
  public static void main(String[] args)throws Exception{
    Locale.setDefault(Locale.ROOT);
    var cases=new ArrayList<Example>();
    boolean challenge=args.length==1;
    String suite=challenge?args[0]:"templates";
    int ref=challenge?3000:1000;
    for(String line:Files.readAllLines(Path.of(suite+".txt"))){
      var f=line.split("[|]",2);
      for(String a:(challenge?List.of("1.09","27","93.75","550","1210"):List.of("0.01","10","125.50","800","1000")))
        cases.add(new Example(f[1].replace("{a}",a).replace("{r}",""+(++ref)),f[0],Math.round(Double.parseDouble(a)*100)));
    }
    try(var out=Files.newBufferedWriter(Path.of(challenge?suite+".csv":"predictions.csv"))){
      out.write("method,case_id,synthetic_sms,expected,fixture_paise,prediction,predicted_paise,correct,unsafe_auto_post\n");
      for(boolean app:new boolean[]{false,true}){
        String method=app?"PracticePayment":"Keyword";
        int ok=0,unsafe=0,review=0,i=0;
        for(var e:cases){
          var p=predict(e.text,app);
          boolean post=p.label.equals("SAVE")||p.label.equals("CREDIT");
          boolean hit=e.label.equals(p.label)&&(!post||p.amount==e.amount);
          if(hit)ok++;
          if(post&&!hit)unsafe++;
          if(p.label.equals("REVIEW"))review++;
          out.write(method+","+(++i)+",\""+e.text+"\","+e.label+","+e.amount+","+p.label+","+p.amount+","+hit+","+(post&&!hit)+"\n");
        }
        long[] timings=new long[31];
        for(int run=-10;run<31;run++){
          long total=0,t=System.nanoTime();
          for(var e:cases){var p=predict(e.text,app);total+=p.amount+p.label.length();}
          if(run>=0)timings[run]=System.nanoTime()-t;
          sink=total;
        }
        Arrays.sort(timings);
        System.out.printf("%s correct=%d/%d unsafe=%d reviews=%d median_batch_mean_us=%.2f p95_batch_mean_us=%.2f%n",
            method,ok,cases.size(),unsafe,review,timings[15]/1000.0/cases.size(),timings[29]/1000.0/cases.size());
      }
    }
    int prompts=0,all=0,wrong=0;
    for(int spent=0;spent<=1100;spent++)for(int pending:new int[]{1,25,50,100,150,250,500,1000}){
      int expected=spent>=1000?0:spent+pending>=1000?100:spent<800&&spent+pending>=800?80:0;
      int actual=ReviewPolicy.crossing(spent*100,100000,pending*100);
      all++;if(actual>0)prompts++;if(expected!=actual)wrong++;
    }
    System.out.printf("ReviewPolicy immediate prompts=%d/%d wrong levels=%d%n",prompts,all,wrong);
    int splits=0,errors=0;
    for(long gross:new long[]{100,10000,55000,100000})for(long prior:new long[]{0,gross/2,gross})
      for(boolean linked:new boolean[]{false,true})for(long credit:new long[]{1,100,5000,10000,15000,55000,120000}){
        var ledger=new Repayments(Map.of("old",Map.of("paise",prior,"debit","d")));
        var result=ledger.split(linked?"d":null,gross,credit);
        long expected=linked?Math.min(credit,gross-prior):0;
        splits++;
        if(result.repayment()!=expected||result.income()!=credit-expected)errors++;
      }
    System.out.printf("Repayment split cases=%d errors=%d%n",splits,errors);
    PaymentStreamExperiment.run();
  }
}


