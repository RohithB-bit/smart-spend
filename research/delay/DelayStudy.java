import java.util.*;
import java.io.*;

public final class DelayStudy {
    enum Policy { THRESHOLD, DEADLINE, EARLY, EAGER }
    enum Mode { NOW, ONE, TWO, MIXED, SILENT }
    static final int N=80*256*8;
    static final int[][] GRIDS={{2,6,12,20},{1,3,9,35}};
    static final int[] ERR={5,15,35};
    static final int WINDOW=10;
    static int sum(int m,int[] v){return (m&1)*v[0]+((m>>1)&1)*v[1]+((m>>2)&1)*v[2];}
    static int action(int n,int sent){return sent<100&&n>=100?100:sent<80&&n>=80?80:0;}
    static int largest(int bits,int[] v){
        int best=0,amount=-1;
        for(int i=0;i<3;i++)if((bits&(1<<i))!=0 && v[i]>amount){amount=v[i];best=1<<i;}
        return best;
    }
    static boolean atRisk(int lo,int hi,int sent){
        // Can a shared additional debit of 1..WINDOW units make an open item decisive?
        return hi>lo && ((sent<80 && hi<80 && hi+WINDOW>=80) ||
                         (sent<100 && hi<100 && hi+WINDOW>=100));
    }
    static final class Score {
        int events,hits,extra,questions,early,open,unasked,wrong;
        void add(Score o,int sign){
            events+=sign*o.events;hits+=sign*o.hits;extra+=sign*o.extra;questions+=sign*o.questions;
            early+=sign*o.early;open+=sign*o.open;unasked+=sign*o.unasked;wrong+=sign*o.wrong;
        }
        String row(){return events+","+hits+","+(events-hits)+","+extra+","+(events-hits+extra)+","+questions+","+early+","+open+","+unasked+","+wrong;}
    }
    record History(int start,int[] v,int hidden,int errors,int[] delays){}
    static Score play(History h,Policy policy,int cap,int expectedLag){
        Score s=new Score();
        int lo=h.start,truth=lo,open=0,asked=0,sent=0;
        int[] pending=new int[7];
        for(int t=0;t<7;t++){
            int i=t/2,bit=1<<i,before=truth;
            if(t%2==0){truth+=h.v[i];lo+=h.v[i];}
            else{open|=bit;if((h.hidden&bit)!=0)truth+=h.v[i];}
            lo+=sum(pending[t]&(h.hidden^h.errors),h.v);
            open&=~pending[t];
            boolean advanced=false;
            while(s.questions<cap&&(open&~asked)!=0){
                if(policy!=Policy.THRESHOLD && t+expectedLag>6)break;
                int hi=lo+sum(open,h.v);
                boolean disputed=action(lo,sent)!=action(hi,sent);
                if(!disputed && policy!=Policy.EAGER){
                    if(policy!=Policy.EARLY||advanced||expectedLag==0||!atRisk(lo,hi,sent))break;
                    advanced=true;s.early++;
                }
                int selected=largest(open&~asked,h.v);
                if(selected==0 || (selected&asked)!=0)throw new AssertionError();
                asked|=selected;s.questions++;
                int due=t+h.delays[Integer.numberOfTrailingZeros(selected)];
                if(due==t){lo+=sum(selected&(h.hidden^h.errors),h.v);open&=~selected;}
                else if(due<7)pending[due]|=selected;
            }
            int out=action(lo,sent);
            if(out!=action(lo+sum(open,h.v),sent))out=0;
            if(out!=0)sent=out;
            // Independent ground truth based only on first crossings of actual totals.
            int target=before<100&&truth>=100?100:before<80&&truth>=80?80:0;
            if(target!=0)s.events++;
            if(out!=0){if(out==target)s.hits++;else s.extra++;}
        }
        s.open=Integer.bitCount(open);
        s.unasked=3-s.questions;
        s.wrong=sent==(truth>=100?100:truth>=80?80:0)?0:1;
        if(s.questions>cap||s.open<s.unasked)throw new AssertionError();
        return s;
    }
    static History[] generate(int grid,Mode mode,int seed){
        var random=new SplittableRandom(seed);
        History[] all=new History[N];
        int k=0;
        for(int start=0;start<80;start++)for(int code=0;code<256;code++){
            int[] v=new int[4];
            for(int j=0;j<4;j++)v[j]=GRIDS[grid][(code>>(2*j))&3];
            for(int hidden=0;hidden<8;hidden++){
                int errors=0;int[] lag=new int[3];
                for(int j=0;j<3;j++){
                    if(random.nextInt(100)<ERR[j])errors|=1<<j;
                    int r=random.nextInt(100);
                    lag[j]=switch(mode){
                        case NOW->0;case ONE->1;case TWO->2;case SILENT->8;
                        case MIXED->r<25?0:r<75?1:r<90?2:8;
                    };
                }
                all[k++]=new History(start,v,hidden,errors,lag);
            }
        }
        // Same independent allocation order for every policy. Never sort by spending or outcome.
        var shuffle=new SplittableRandom(seed+80001);
        for(int j=N-1;j>0;j--){int swap=shuffle.nextInt(j+1);var temp=all[j];all[j]=all[swap];all[swap]=temp;}
        return all;
    }
    static void run(PrintWriter out,int grid,Mode mode,int seed,Policy policy,History[] all){
        int lag=switch(mode){case NOW->0;case TWO->2;default->1;};
        Score total=new Score();
        // Raise per-history cap in shuffled order. A one-slot increase adds zero or one
        // prompts. Match total prompts exactly using costs only, never event accuracy.
        for(var h:all)total.add(play(h,policy,0,lag),1);
        int target=N/2;
        for(int cap=1;cap<=3;cap++){
            for(int j=0;j<N;j++){
                Score prior=play(all[j],policy,cap-1,lag),next=play(all[j],policy,cap,lag);
                int delta=next.questions-prior.questions;
                if(delta<0||delta>1||next.events!=prior.events)throw new AssertionError("cap");
                total.add(prior,-1);total.add(next,1);
                if(total.questions==target){
                    // Replay with fixed caps to verify the cost-matched comparison.
                    Score matched=new Score();
                    for(int z=0;z<N;z++)matched.add(play(all[z],policy,z<=j?cap:cap-1,lag),1);
                    if(!matched.row().equals(total.row()))throw new AssertionError("fixed-cap replay");
                    if(matched.events!=(grid==0?180468:referenceEvents(all)))throw new AssertionError("oracle");
                    out.println(grid+","+mode+","+seed+","+policy+","+target+","+cap+","+(j+1)+","+matched.row());
                    target=target==N/2?3*N/4:target==3*N/4?N:Integer.MAX_VALUE;
                }
            }
        }
        if(target<N)throw new AssertionError("budget unavailable "+grid+mode+policy+total.questions);
        if(mode==Mode.SILENT && total.hits!=(grid==0?53140:total.hits))throw new AssertionError("silence");
        if(grid==0 && mode==Mode.ONE && policy==Policy.THRESHOLD && seed==41){
            int count=0;
            for(var h:all)count+=play(new History(h.start,h.v,h.hidden,0,h.delays),policy,3,lag).questions;
            if(count!=301624)throw new AssertionError("clean replay "+count);
        }
        out.println(grid+","+mode+","+seed+","+policy+",all,3,"+N+","+total.row());
    }
    static int referenceEvents(History[] all){
        int total=0;
        for(var h:all){
            int value=h.start,level=0;
            for(int i=0;i<7;i++){
                if(i%2==0||(h.hidden&(1<<(i/2)))!=0)value+=h.v[i/2];
                int next=value>=100?2:value>=80?1:0;
                if(next>level){level=next;total++;}
            }
        }
        return total;
    }
    public static void main(String[] args)throws Exception{
        try(var out=new PrintWriter(args[0])){
            out.println("grid,mode,seed,policy,budget,upper_cap,upper_cap_histories,events,on_time,missed,unmatched,error_sum,prompts,early_prompts,open_items,unasked,wrong_final_band");
            for(int grid=0;grid<2;grid++)for(var mode:Mode.values())for(int seed:new int[]{41,72,103}){
                var all=generate(grid,mode,seed);
                for(var p:Policy.values())run(out,grid,mode,seed,p,all);
            }
            if(out.checkError())throw new IOException("output failure");
        }
    }
}


