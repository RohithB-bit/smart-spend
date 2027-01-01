package com.example.smartspend.lab;
public class PaymentStreamExperiment {
  public static void run(){
    int exact=0,naive=0,byAmount=0,n=0;
    for(int i=1;i<=100;i++)for(int type=0;type<4;type++){
      var stream=new PaymentStream(0,100000);
      int second=type>=2?i+1:i;
      boolean sameRef=type==0||type==3;
      stream.accept("UPI Rs."+i+" debited Ref 501");
      var r=stream.accept("UPI Rs."+second+" debited Ref "+(sameRef?501:502));
      var expected=type==0?PaymentStream.Outcome.DUPLICATE:type==3?PaymentStream.Outcome.REVIEW:PaymentStream.Outcome.COUNTED;
      if(r.outcome()==expected&&r.total()==100L*(i+(sameRef?0:second)))exact++;
      if(expected==PaymentStream.Outcome.COUNTED)naive++;
      if(expected==(i==second?PaymentStream.Outcome.DUPLICATE:PaymentStream.Outcome.COUNTED))byAmount++;
      n++;
    }
    System.out.printf("Pair decision cases=%d lab_exact=%d count_all=%d equal_amount_merge=%d%n",n,exact,naive,byAmount);
  }
}
