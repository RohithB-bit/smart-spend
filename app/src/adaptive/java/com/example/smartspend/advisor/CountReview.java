package com.example.smartspend.advisor;

import java.util.*;

/** Android-only what-if review. A count applies only to the current preview. */
final class CountReview {
    private final long[] amounts;
    private final long limit, now;
    private final List<Integer> remaining=new ArrayList<>();
    private int counts;
    private long subtotal;
    private long repeated;
    private PendingEstimate model;

    CountReview(long spent,long limit,long[] amounts,long now) {
        if(spent<0 || limit<=0 || amounts.length<1 || amounts.length>6) throw new IllegalArgumentException();
        this.amounts=amounts.clone();
        this.limit=limit;
        this.now=now;
        subtotal=spent;
        long maximum=spent;
        for(int i=0;i<amounts.length;i++) {
            if(amounts[i]<=0 || amounts[i]>9999999999L) throw new IllegalArgumentException();
            maximum=Math.addExact(maximum,amounts[i]);
            remaining.add(i);
        }
        prepare();
    }

    private void prepare() {
        repeated=0;
        int budget=2-counts;
        if(budget>0) {
            Set<Long> seen=new HashSet<>();
            for(int i:remaining) if(!seen.add(amounts[i])) repeated=Math.max(repeated,amounts[i]);
        }
        if(repeated>0 || remaining.isEmpty()) return;
        long[] rest=new long[remaining.size()];
        for(int i=0;i<rest.length;i++) rest[i]=amounts[remaining.get(i)];
        model=new PendingEstimate(subtotal,limit,rest,now,budget);
    }

    long repeated(){return repeated;}
    List<Integer> group(){
        List<Integer> result=new ArrayList<>();
        for(int i:remaining) if(amounts[i]==repeated) result.add(i);
        return result;
    }
    void count(int paid) {
        var group=group();
        if(repeated<=0 || paid<0 || paid>group.size()) throw new IllegalArgumentException();
        subtotal=Math.addExact(subtotal,paid*repeated);
        counts++;
        remaining.removeAll(group);
        prepare();
    }
    int original(int i){return remaining.get(i);}
    void answer(boolean yes) {model.answer(yes);}
    PendingEstimate.Result result(){
        if(repeated>0) throw new IllegalStateException();
        if(model!=null) return model.view();
        return new PendingEstimate.Result(subtotal,subtotal,subtotal,-1,-1,0,
                delayedtwostage.DelayedTwoStageModel.StageAction.SKIP);
    }
}

