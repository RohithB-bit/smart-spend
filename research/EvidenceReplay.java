import java.nio.file.*;
import com.example.smartspend.lab.DebitEvidence;
import static java.lang.Math.round;

/** Replay each labelled pair four times, changing one component at a time. */
class EvidenceReplay {
    static void check(String body, DebitEvidence.State state, long paise) {
        if (!DebitEvidence.parse(body).equals(new DebitEvidence.Result(state, paise)))
            throw new AssertionError(body);
    }
    public static void main(String[] args) throws Exception {
        var debit = DebitEvidence.State.DEBIT;
        var review = DebitEvidence.State.REVIEW;
        var ignore = DebitEvidence.State.IGNORE;
        check("Avl Bal Rs.18. Account debited Rs.2 via UPI", debit, 200);
        check("INR 75.50 has been debited. Bal INR 400", debit, 7550);
        check("Paid ₹1,23,456.05 via UPI", debit, 12345605);
        check("Rs.8 failed. Account not debited.", ignore, 0);
        check("Account not debited INR 120", ignore, 0);
        check("INR 80 credited via UPI", ignore, 0);
        check("OTP for transaction of Rs.50 paid", ignore, 0);
        check("SmartSpend: spent INR 30", ignore, 0);
        check("UPI INR 33 pending", review, 0);
        check("Account debited Rs.20 but payment failed", review, 0);
        check("Rs.4 debited and Rs.6 debited", review, 0);
        check("Rs.20 debited and reversed", review, 0);
        check("Account debited INR 1.001", review, 0);
        check("INR 5 debited via UPI Reference 123", debit, 500);
        var baseline = new Current();
        System.out.println("parser,linkage,pairs,false,missed_or_deferred,questions,wrong_or_open_totals");
        for (boolean contextual : new boolean[]{false,true})
        for (boolean link : new boolean[]{false,true}) {
            int n=0, extra=0, miss=0, ask=0, wrong=0;
            for(String row : Files.readAllLines(Path.of(args[0]))) {
                if(row.isBlank() || row.startsWith("#")) continue;
                String[] f=row.split("\t");
                int start=Integer.parseInt(f[1]), gold=Integer.parseInt(f[4]);
                int truth=Replay.level(start,gold);
                long[] amounts=new long[2];
                boolean unknown=false;
                for(int j=0;j<2;j++){
                    String body=f[j+2];
                    if(contextual){
                        var r=DebitEvidence.parse(body);
                        if(r.state()==DebitEvidence.State.REVIEW) unknown=true;
                        amounts[j]=r.paise();
                    } else amounts[j]=round(baseline.parse(body)*100);
                }
                n++;
                if(unknown){ask++;wrong++;if(truth!=0)miss++;continue;}
                if((amounts[0]%100)!=0 || (amounts[1]%100)!=0)
                    throw new IllegalArgumentException("Pair fixture requires whole rupees");
                int a=Math.toIntExact(amounts[0]/100), b=Math.toIntExact(amounts[1]/100);
                int lo=a+b, hi=lo;
                if(link && a>0 && a==b){
                    String x=Replay.ref(f[2]),y=Replay.ref(f[3]);
                    if(x.isEmpty() || y.isEmpty()) lo=a;
                    else if(x.equals(y)) lo=hi=a;
                }
                int pred=Replay.level(start,lo);
                if(pred!=Replay.level(start,hi)){ask++;pred=0;}
                if(pred!=truth){if(pred!=0)extra++;if(truth!=0)miss++;}
                if(lo!=hi || lo!=gold)wrong++;
            }
            System.out.printf("%s,%s,%d,%d,%d,%d,%d%n",contextual?"context":"original",
                link?"conditional":"count_both",n,extra,miss,ask,wrong);
        }
    }
}
