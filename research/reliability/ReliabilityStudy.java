import java.util.*;

/** Offline study only. The policy sees observed answers and assumed error rates, never truth. */
public final class ReliabilityStudy {
    enum Policy { ASK_ALL, FIFO, LARGEST, RELIABLE, IMPACT, WEIGHTED }
    enum Scenario { CORRECT, FIRST_WRONG, SILENT, MIXED, REVERSED, UNIFORM, DELAY_ONE }
    // Hypothetical candidate error percentages in arrival order. No real-user calibration.
    static final int[] estimated={5,15,35};
    static final int[] reversed={35,15,5}, uniform={15,15,15};
    static final int[] amounts={2,6,12,20};
    static int action(int value,int sent){
        if(value>=100 && sent<100)return 100;
        if(value>=80 && sent<80)return 80;
        return 0;
    }
    // Independent reference for a monotone, fixed 100-unit budget.
    static int truthEvent(int before,int after){
        if(before<100 && after>=100)return 100;
        if(before<80 && after>=80)return 80;
        return 0;
    }
    static int sum(int mask,int[] v){
        return ((mask&1)*v[0])+((mask>>1&1)*v[1])+((mask>>2&1)*v[2]);
    }
    // Under equal odds for the unknown bits, compare counts for the three alert outcomes
    // conditional on a duplicate versus a genuine debit. The squared distance is proportional
    // to the one-step reduction in Gini impurity, common denominators cancel across candidates.
    static int impact(int low,int open,int sent,int[] v,int i){
        int none=0,warn=0,full=0,remaining=open&~(1<<i);
        for(int sub=remaining;;sub=(sub-1)&remaining){
            int base=low+sum(sub,v);
            switch(action(base,sent)){case 0->none++;case 80->warn++;case 100->full++;}
            switch(action(base+v[i],sent)){case 0->none--;case 80->warn--;case 100->full--;}
            if(sub==0)break;
        }
        return none*none+warn*warn+full*full;
    }
    static int choose(Policy policy,int low,int open,int asked,int sent,int[] v){
        int best=-1,score=-1;
        for(int i=0;i<3;i++){
            if((open&~asked&(1<<i))==0)continue;
            int reliability=100-2*estimated[i];
            int candidate=switch(policy){
                case ASK_ALL,FIFO -> 1;
                case LARGEST -> v[i];
                case RELIABLE -> reliability;
                case IMPACT -> impact(low,open,sent,v,i);
                case WEIGHTED -> impact(low,open,sent,v,i)*reliability*reliability;
            };
            if(candidate>score){score=candidate;best=i;}
        }
        return best;
    }
    static final class Stats{
        long histories,events,onTime,extra,questions,openItems,wrongBand;
        void report(Scenario scenario,int cap,Policy policy,long scale){
            if(histories!=163840L*scale||events!=180468L*scale||questions>cap*histories)
                throw new AssertionError("grid mismatch");
            if(scenario==Scenario.CORRECT && cap==3 && (onTime!=events||extra!=0||questions+openItems!=491520L))
                throw new AssertionError("correct-reply invariant");
            if(cap==3 && (policy==Policy.LARGEST||policy==Policy.FIFO||policy==Policy.ASK_ALL)
                    && (scenario==Scenario.CORRECT||scenario==Scenario.SILENT||scenario==Scenario.FIRST_WRONG)){
                SequenceStudy.Score old=legacy.get(SequenceStudy.Response.valueOf(scenario.name())).get(SequenceStudy.Policy.valueOf(policy.name()));
                if(old.correct!=onTime||old.falseActions!=extra||old.prompts!=questions||old.openItems!=openItems||old.wrongBand!=wrongBand)
                    throw new AssertionError("legacy replay mismatch");
            }
            System.out.printf(Locale.ROOT,"%s,%d,%s,163840,180468,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f%n",
                scenario,cap,policy,(double)onTime/scale,(double)(events-onTime)/scale,(double)extra/scale,
                (double)(events-onTime+extra)/scale,(double)questions/scale,(double)openItems/scale,(double)wrongBand/scale);
        }
    }
    static void play(int start,int[] v,int hidden,int errors,Scenario scenario,Policy policy,int cap,long weight,Stats s){
        int truth=start,known=start,sent=0,open=0,asked=0,waiting=0,used=0;
        int fullReplyTotal=start;
        s.histories+=weight;
        for(int step=0;step<7;step++){
            int i=step/2,b=1<<i,prior=truth;
            if((step&1)==0){truth+=v[i];known+=v[i];}
            else {open|=b;if((hidden&b)!=0)truth+=v[i];}
            if(waiting!=0){
                known+=sum(waiting&(hidden^errors),v);
                open&=~waiting;waiting=0;
            }
            while(used<cap && (open&~asked)!=0 &&
                  (policy==Policy.ASK_ALL || action(known,sent)!=action(known+sum(open,v),sent))){
                int j=choose(policy,known,open,asked,sent,v);
                if(j<0||j>i)throw new AssertionError("invalid prompt");
                int bit=1<<j;
                used++;asked|=bit;
                if(scenario==Scenario.SILENT)continue;
                if(scenario==Scenario.DELAY_ONE){waiting|=bit;continue;}
                boolean distinct=((hidden^errors)&bit)!=0;
                if(scenario==Scenario.FIRST_WRONG && used==1)distinct=!distinct;
                if(distinct)known+=v[j];
                open&=~bit;
            }
            int target=truthEvent(prior,truth);
            int out=action(known,sent);
            if(out!=action(known+sum(open,v),sent))out=0;
            // Compare each arrival (not just aggregate counts) against all fixed replies,
            // including wrong replies. This is a different reference from actual spending.
            if(cap==3 && scenario!=Scenario.FIRST_WRONG && scenario!=Scenario.SILENT && scenario!=Scenario.DELAY_ONE){
                int previous=fullReplyTotal;
                if((step&1)==0 || ((hidden^errors)&b)!=0)fullReplyTotal+=v[i];
                if(out!=truthEvent(previous,fullReplyTotal))throw new AssertionError("fixed-reply disagreement");
            }
            if(out!=0)sent=out;
            if(target!=0)s.events+=weight;
            if(out!=0 && out==target)s.onTime+=weight;
            if(out!=0 && out!=target)s.extra+=weight;
        }
        s.questions+=used*weight;s.openItems+=Integer.bitCount(open)*weight;
        if(sent!=(truth>=100?100:truth>=80?80:0))s.wrongBand+=weight;
    }
    static final Map<SequenceStudy.Response,Map<SequenceStudy.Policy,SequenceStudy.Score>> legacy=new HashMap<>();
    static void checkLegacy()throws Exception{
        for(String row:java.nio.file.Files.readAllLines(java.nio.file.Path.of("research/sequence-results.csv"))){
            if(row.startsWith("response,"))continue;
            String[] f=row.split(",");
            var s=new SequenceStudy.Score();
            s.correct=Long.parseLong(f[4]);s.falseActions=Long.parseLong(f[5]);s.prompts=Long.parseLong(f[7]);
            s.wrongBand=Long.parseLong(f[10]);s.openItems=Long.parseLong(f[11]);
            legacy.computeIfAbsent(SequenceStudy.Response.valueOf(f[0]),k->new HashMap<>()).put(SequenceStudy.Policy.valueOf(f[1]),s);
        }
    }
    public static void main(String[] args)throws Exception{
        checkLegacy();
        System.out.println("scenario,cap,policy,histories,events,on_time,missed,unmatched,error_sum,prompts,open_items,wrong_final_band");
        for(var scenario:Scenario.values()){
            int[] rates=switch(scenario){
                case MIXED,DELAY_ONE -> estimated;
                case REVERSED -> reversed;
                case UNIFORM -> uniform;
                default -> null;
            };
            long[] weights=new long[rates==null?1:8];
            for(int mask=0;mask<weights.length;mask++){
                weights[mask]=1;
                if(rates!=null)for(int j=0;j<3;j++)
                    weights[mask]*=(mask&(1<<j))==0?100-rates[j]:rates[j];
            }
            for(int cap=1;cap<=3;cap++)for(var policy:Policy.values()){
                Stats stats=new Stats();
                for(int a:amounts)for(int b:amounts)for(int c:amounts)for(int d:amounts){
                    int[] v={a,b,c,d};
                    for(int start=0;start<80;start++)for(int h=0;h<8;h++)for(int m=0;m<weights.length;m++)
                        play(start,v,h,m,scenario,policy,cap,weights[m],stats);
                }
                stats.report(scenario,cap,policy,rates==null?1:1000000);
            }
        }
    }
}
