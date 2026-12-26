import com.example.smartspend.firebase.BudgetThreshold;
import java.util.*;

/**
 * Finite synthetic model, not a phone test. Three independent ambiguous pairs.
 * Only the answer routine can expose hidden multiplicity to a policy.
 * Each pair's first SMS represents a confirmed debit. The second may be a repeat.
 * Run from repository root with JDK 21 using the commands in SEQUENCES.md.
 */
public final class SequenceStudy {
    enum Policy { COUNT_BOTH, MERGE, ASK_ALL, PAIR_ONLY, FIFO, LARGEST }
    enum Response { CORRECT, SILENT, FIRST_WRONG, LATE_EVIDENCE }
    static final int[] VALUES = {2, 6, 12, 20};
    static int band(int total) { return BudgetThreshold.next(total, 100, 0); }
    static int next(int total, int previous) { return BudgetThreshold.next(total,100,previous); }
    static class Score {
        long traces, crossings, correct, falseActions, missed, prompts, unresolved, absError, wrongBand, openItems;
        void print(Policy p, Response r) {
            System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",r,p,traces,crossings,correct,
                    falseActions,missed,prompts,unresolved,absError,wrongBand,openItems);
        }
    }
    static void evaluate(int start, int[] v, int hidden, Policy p, Response response, Score s) {
        int low=start, high=start, truth=start, sent=0, due=0, open=0, asked=0;
        s.traces++;
        for(int step=0;step<7;step++) {
            int idx=step/2, amount=v[idx];
            boolean uncertain=(step%2==1);
            if(!uncertain || (hidden & (1<<idx))!=0) truth+=amount;
            if(!uncertain || p==Policy.COUNT_BOTH) { low+=amount; high+=amount; }
            else if(p!=Policy.MERGE) { high+=amount; open |= 1<<idx; }
            // Hypothetical reliable reconciliation, two arrivals after each candidate.
            if(response==Response.LATE_EVIDENCE && uncertain && idx>0) {
                int bit=1<<(idx-1);
                if((open & bit)!=0) {
                    if((hidden & bit)!=0) low+=v[idx-1]; else high-=v[idx-1];
                    open &= ~bit;
                }
            }
            // PAIR_ONLY simulates discarding unresolved duplicates whenever a pair
            // does not affect the current decision. It is a deliberately weak baseline.
            while((open & ~asked)!=0 && (p==Policy.ASK_ALL || next(low,sent)!=next(high,sent))) {
                int choice=-1;
                for(int j=0;j<3;j++) {
                    if(((open & ~asked) & (1<<j))==0) continue;
                    if(choice<0 || (p==Policy.LARGEST && v[j]>v[choice])) choice=j;
                }
                boolean first=asked==0;
                asked |= 1<<choice;
                s.prompts++;
                if(response==Response.SILENT) continue;
                boolean distinct=(hidden & (1<<choice))!=0;
                if(first && response==Response.FIRST_WRONG) distinct=!distinct;
                if(distinct) low+=v[choice]; else high-=v[choice];
                open &= ~(1<<choice);
            }
            if(p==Policy.PAIR_ONLY) { high=low; open=0; }
            int predicted=next(low,sent)==next(high,sent) ? next(low,sent) : 0;
            int actual=next(truth,due);
            if(actual!=0) { due=actual; s.crossings++; }
            if(predicted!=0) sent=predicted;
            if(actual!=0 && predicted==actual) s.correct++;
            if(predicted!=0 && predicted!=actual) s.falseActions++;
            if(actual!=0 && predicted!=actual) s.missed++;
            if(low>high) throw new AssertionError("range");
            if((response==Response.CORRECT || response==Response.LATE_EVIDENCE) && (p==Policy.LARGEST || p==Policy.FIFO || p==Policy.ASK_ALL)
                    && (truth<low || truth>high || predicted!=actual)) throw new AssertionError("decision");
        }
        s.openItems+=Integer.bitCount(open);
        if(low!=high) s.unresolved++;
        else s.absError+=Math.abs(low-truth);
        if(sent!=band(truth)) s.wrongBand++;
    }
    public static void main(String[] args) {
        System.out.println("response,policy,traces,true_crossings,on_time,unmatched_alerts,missed_on_time,prompts,unresolved_totals,abs_error_resolved_sum,wrong_final_alert_level,open_items");
        for(Response r:Response.values()) for(Policy p:Policy.values()) {
            if(r!=Response.CORRECT && (p==Policy.COUNT_BOTH || p==Policy.MERGE)) continue;
            if(r==Response.LATE_EVIDENCE && p==Policy.PAIR_ONLY) continue;
            Score s=new Score();
            for(int start=0;start<80;start++) for(int a:VALUES) for(int b:VALUES)
                for(int c:VALUES) for(int d:VALUES) {
                    int[] amounts={a,b,c,d};
                    for(int h=0;h<8;h++) evaluate(start,amounts,h,p,r,s);
                }
            s.print(p,r);
        }
    }
}
