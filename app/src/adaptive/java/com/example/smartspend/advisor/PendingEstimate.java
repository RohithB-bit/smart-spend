package com.example.smartspend.advisor;

import java.util.*;
import ledger.Ledger;
import static ledger.Model.*;
import static voi.VoiModel.*;
import static delayedtwostage.DelayedTwoStageModel.*;
import static scalable.ScalableOracleModel.*;
import scalable.ScalableDelayedOracleEngine;
import scalable.FactorizedWorldModel;
import timing.DiscreteArrivalLaw;
import timing.TimingModel.IndependenceAssumptions;

/** One ephemeral budget-period snapshot. No account or transaction references leave the caller. */
final class PendingEstimate {
    private static final double ACCURACY = .90;
    private final long confirmed;
    private final ScalableDelayedOracleEngine engine = new ScalableDelayedOracleEngine();
    private final ScalableDelayedOracleEngine.Prepared prep;
    private FactorizedWorldModel.FactorizedBelief belief;
    private int candidate = -1;
    private int asked;
    private StageAction action;

    record Result(long estimate, long minimum, long maximum, int first, int second,
                  int questions, StageAction action) {}

    PendingEstimate(long spent, long limit, long[] amounts, long now) {
        this(spent,limit,amounts,now,2);
    }

    private final int questionBudget;
    PendingEstimate(long spent, long limit, long[] amounts, long now, int budget) {
        if(budget<0 || budget>2) throw new IllegalArgumentException();
        questionBudget=budget;
        if (spent < 0 || limit <= 0 || amounts.length == 0 || amounts.length > 6)
            throw new IllegalArgumentException();
        confirmed = spent;
        Ledger ledger = new Ledger();
        // The caller filters the active period. Use one observation time for this snapshot,
        // even when the user's week crosses a calendar month.
        ledger.append(new Budget("cap",now,month(now),limit));
        long max = spent;
        for (int i=0;i<amounts.length;i++) {
            if (amounts[i]<=0 || amounts[i]>9999999999L) throw new IllegalArgumentException();
            max = Math.addExact(max,amounts[i]);
            ledger.append(new Debit("d"+i,now,now,amounts[i],NONE,Rank.APP,Status.PENDING));
        }
        // Confirmed spending is a deterministic shift, never a possible duplicate.
        // One rupee of estimated error is the simulated interruption cost, not a charge.
        var voi = VoiConfig.simulationDefaults(ResponseModel.symmetric(1,ACCURACY),spent,1,.04);
        var cfg = DelayedTwoStageConfig.absoluteEpoch(voi,
                DiscreteArrivalLaw.immediate(30,1), DiscreteArrivalLaw.never(30),
                now,30,Math.addExact(now,60),budget,IndependenceAssumptions.standardSynthetic());
        var tune = ScalableConfig.defaults(20261231);
        var decision=engine.solve(ledger.prefix(),cfg,tune);
        if (!decision.determinate()) throw new IllegalStateException();
        prep=engine.prepare(ledger.prefix(),cfg,tune);
        if (!prep.determinate()) throw new IllegalStateException();
        belief=prep.model().priorBelief();
        var plan=decision.estimatePlan();
        action=plan.stage1Action();
        if(action==StageAction.ASK) {
            for(int i=0;i<prep.candidateCount();i++)
                if(prep.candidateId(i).equals(plan.stage1Candidate().get())) candidate=i;
            if(candidate<0) throw new IllegalStateException();
            asked=1;
        }
    }

    void answer(boolean yes) {
        if(candidate<0) throw new IllegalStateException();
        var id=prep.candidateId(candidate);
        int c=prep.model().debitToComponent().get(id.primaryId());
        var worlds=prep.model().components().get(c).worlds();
        double[] weights=belief.probs(c).clone();
        double sum=0;
        for(int i=0;i<weights.length;i++) {
            weights[i]*=worlds.get(i).truth(id)==yes ? ACCURACY : 1-ACCURACY;
            sum+=weights[i];
        }
        for(int i=0;i<weights.length;i++) weights[i]/=sum;
        belief=belief.withComponent(c,weights);
        int prior=candidate;
        candidate=-1;
        action=StageAction.SKIP;
        if (asked==1 && questionBudget==2) {
            int next=engine.buildStage2Policy(prep,Objective.PROVISIONAL_ESTIMATE)
                    .chooseStage2(belief,new BitSet(),prior,OutstandingStatus.RESOLVED_BY_REPLY,1);
            if(next>=0 && next!=prior) {
                candidate=next;
                action=StageAction.ASK;
                asked++;
            }
        }
    }

    Result view() {
        // At most six pending items give at most 64 distinct spending totals.
        var d=FactorizedWorldModel.totalSpendDistribution(prep.model().components(),belief,
                512,256,new SplittableRandom(1));
        if(d.sampled()) throw new IllegalStateException();
        double mass=0;
        int median=0;
        for(int i=0;i<d.probs().length;i++) {
            mass+=d.probs()[i];
            if(mass>=.5-1e-12) {median=i; break;}
        }
        int a=-1,b=-1;
        if(candidate>=0) {
            var id=prep.candidateId(candidate);
            a=Integer.parseInt(id.primaryId().substring(1));
            if(!id.secondaryId().equals(NONE)) b=Integer.parseInt(id.secondaryId().substring(1));
        }
        var values=d.sortedSpends();
        return new Result(confirmed+values[median].longValue(),confirmed+values[0].longValue(),
                confirmed+values[values.length-1].longValue(),a,b,asked,action);
    }
}
