import com.example.smartspend.firebase.BudgetThreshold;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** Two arrivals within a minute, same account, INR 100 limit. Integer rupees.
 * Each first debit is below the next threshold. A genuine second debit may cross it.
 * The last column is synthetic ground truth, never supplied to the policies. */
class Replay {
    static final Pattern REF = Pattern.compile("Ref (\\d+)");
    static String ref(String text) {
        Matcher m = REF.matcher(text);
        return m.find() ? m.group(1) : "";
    }
    static int level(int start, int delta) {
        int previous = BudgetThreshold.next(start,100,0);
        return BudgetThreshold.next(start+delta,100,previous);
    }
    static class Score {
        int falseAlerts, misses, reviews, inexact;
        void record(int actual, int predicted, boolean ask, boolean exact) {
            if (ask) reviews++;
            if (actual != 0 && predicted == 0) misses++; // includes deferred true alerts
            if (predicted != 0 && actual == 0) falseAlerts++;
            if (!exact) inexact++;
        }
    }
    public static void main(String[] args) throws Exception {
        Current parser = new Current();
        Score[] scores={new Score(),new Score(),new Score(),new Score(),new Score()};
        int count=0;
        System.out.println("case,truth,current,window,reference_only,review_all_ambiguous,proposed,low,high");
        for(String row:Files.readAllLines(Path.of(args[0]))) {
            if(row.isBlank() || row.startsWith("#")) continue;
            String[] f=row.split("\t");
            int start=Integer.parseInt(f[1]);
            int a=(int)parser.parse(f[2]), b=(int)parser.parse(f[3]);
            if(a<=0 || b<=0 || level(start,a)!=0) throw new IllegalArgumentException(row);
            String x=ref(f[2]), y=ref(f[3]);
            int current=a+b, window=a==b?a:current;
            // Simplified candidate model: reliable reference IDs distinguish separate
            // events. Equal amounts with missing identity may be one or two payments.
            boolean known=!x.isEmpty() && !y.isEmpty();
            int lo=a!=b || (known && !x.equals(y)) ? current : a;
            int hi=known && x.equals(y) && a==b ? a : current;
            boolean ask=level(start,lo)!=level(start,hi);
            int[] prediction={level(start,current),level(start,window),level(start,hi),
                    lo!=hi ? 0 : level(start,lo),level(start,lo)};
            int gold=Integer.parseInt(f[4]), truth=level(start,gold);
            int[] values={current,window,hi,lo,lo};
            for(int i=0;i<5;i++) scores[i].record(truth,prediction[i],i==3 ? lo!=hi : i==4 && ask,
                    values[i]==gold && (i<3 || lo==hi));
            System.out.printf("%s,%d,%d,%d,%d,%s,%s,%d,%d%n",f[0],truth,prediction[0],
                    prediction[1],prediction[2],lo!=hi?"review":Integer.toString(prediction[3]),
                    ask?"review":Integer.toString(prediction[4]),start+lo,start+hi);
            count++;
        }
        System.out.println("policy,cases,false_alerts,missed_or_deferred,reviews,wrong_or_unresolved_total");
        int i=0;
        for(String label:List.of("current","window","reference_only","review_all_ambiguous","proposed")) {
            Score s=scores[i++];
            System.out.printf("%s,%d,%d,%d,%d,%d%n",label,count,s.falseAlerts,s.misses,s.reviews,s.inexact);
        }
    }
}
