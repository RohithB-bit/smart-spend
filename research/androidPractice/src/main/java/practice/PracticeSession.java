package practice;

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

/** A deterministic local replay. No account, persistence or notification APIs. */
final class PracticeSession {
    enum Case { TWO_PAYMENTS, BANK_UPDATE, NOISY }
    enum Reply { NONE, YES, NO, SILENT }
    record View(String action, String target, long estimate, long low, long high, int alert, int questions) {}
    private static final long T = 1767225600L;
    private static final String[] IDS = {"food", "travel"};
    private final Ledger ledger = new Ledger();
    private final ScalableDelayedOracleEngine engine = new ScalableDelayedOracleEngine();
    private final ScalableDelayedOracleEngine.Prepared prep;
    private FactorizedWorldModel.FactorizedBelief belief;
    private int first = -1, questions;
    private String target = NONE;
    private String action;
    private boolean settled;
    private final Case scenario;
    private String pending = NONE;
    private static final double ACCURACY = .95;

    PracticeSession(Case example, long spent, long budget) {
        scenario = example;


        if (spent < 0 || budget <= 0) throw new IllegalArgumentException();
        ledger.append(new Budget("limit",T,month(T),budget));
        if (spent > 0) ledger.append(new Debit("base",T,T,spent,"known",Rank.BANK,Status.POSTED));
        for (String id : IDS) ledger.append(new Debit(id,T,T,amount(id),NONE,Rank.APP,Status.PENDING));
        boolean batch = example == Case.BANK_UPDATE;
        var voi = VoiConfig.simulationDefaults(ResponseModel.symmetric(1, example == Case.NOISY ? .5 : ACCURACY),
                0, batch ? 10 : 1, .04);
        var cfg = DelayedTwoStageConfig.absoluteEpoch(voi,
                DiscreteArrivalLaw.fromPmf(30,new double[]{.8,.1,.05},.05),
                DiscreteArrivalLaw.never(30), T,30,T+60,2,IndependenceAssumptions.standardSynthetic());
        if (batch) cfg = cfg.withChannels(List.of(new EvidenceChannel("bank", Set.of(IDS),
                DiscreteArrivalLaw.fromPmf(30,new double[]{0,.7},.3),T)));
        var tuning = ScalableConfig.defaults(20261231);
        var result = engine.solve(ledger.prefix(),cfg,tuning);
        if (!result.determinate()) throw new IllegalStateException(result.indeterminacyReason());
        prep = engine.prepare(ledger.prefix(),cfg,tuning);
        belief = prep.model().priorBelief();
        var plan = result.estimatePlan();
        action = plan.stage1Action().name();
        if (plan.stage1Action() == StageAction.ASK) {
            for (int i=0;i<prep.candidateCount();i++)
                if (prep.candidateId(i).equals(plan.stage1Candidate().get())) first=i;
            if (first < 0) throw new IllegalStateException();
            ask(first);
        }
    }

    long amount(String id) {
        boolean food = "food".equals(id);
        return scenario == Case.BANK_UPDATE ? (food ? 12000 : 1600) : (food ? 6000 : 7000);
    }

    private void ask(int index) {
        action="ASK";
        target=prep.candidateId(index).primaryId();
        questions++;
    }

    void advance(Reply reply) {
        boolean asking = action.equals("ASK");
        if (settled || (!asking && !action.equals("WAIT")) || asking == (reply == Reply.NONE))
            throw new IllegalStateException();
        var status=OutstandingStatus.NONE;
        if (asking && reply != Reply.SILENT) {
            boolean yes=reply == Reply.YES;
            status=OutstandingStatus.RESOLVED_BY_REPLY;
            recordReply(target, yes, questions, first >= 0 && questions==1 ? 30 : 60);
        } else if (asking) {
            if (first >= 0 && questions==1) pending=target;
            status=OutstandingStatus.PENDING_OUTSTANDING;
        }
        target=NONE;
        boolean checkpoint=action.equals("WAIT") || (first>=0 && questions==1);
        action="DONE";
        if (checkpoint) {
            int next=engine.buildStage2Policy(prep,Objective.PROVISIONAL_ESTIMATE)
                    .chooseStage2(belief,new BitSet(),first,status,2-questions);
            if(next>=0 && next!=first) ask(next);
        }
    }

    String pending() { return pending; }

    void lateReply(boolean yes) {
        if (!action.equals("DONE") || pending.equals(NONE)) throw new IllegalStateException();
        recordReply(pending,yes,1,60);
        pending=NONE;
    }

    private void recordReply(String target, boolean yes, int number, int seconds) {
            ledger.append(new Answer("a"+number,T+seconds,target,
                    yes?AnswerKind.PAID:AnswerKind.NOT_PAID,NONE));
            var model=prep.model();
            int c=model.debitToComponent().get(target);
            var worlds=model.components().get(c).worlds();
            double[] p=belief.probs(c).clone();
            double sum=0;
            var id=relevance.RelevanceModel.CandidateId.existence(target);
            for(int i=0;i<p.length;i++){
                p[i]*=worlds.get(i).truth(id)==yes ? ACCURACY : 1-ACCURACY;
                sum+=p[i];
            }
            for(int i=0;i<p.length;i++) p[i]/=sum;
            belief=belief.withComponent(c,p);
    }

    void reveal(boolean both) {
        if(settled) throw new IllegalStateException();
        for(String id:IDS) ledger.append(new Evidence("e"+id,T+60,id,"ref"+id,Rank.BANK,
                both || id.equals("food") ? Status.POSTED : Status.FAILED));
        pending=NONE;
        settled=true;
        target=NONE;
        action="VERIFIED";
    }

    // BigInteger.longValueExact() is unavailable on Android 8 through 11.
    private static long exactPaise(java.math.BigInteger value) {
        if (value.bitLength() > 63) throw new ArithmeticException("Amount exceeds signed long");
        return value.longValue();
    }

    View view() {
        var range=ledger.snapshot().period(month(T)).spend();
        long lo=exactPaise(range.low()), hi=exactPaise(range.high()), estimate=lo;
        if(!settled) {
            var dist=FactorizedWorldModel.totalSpendDistribution(prep.model().components(),belief,
                    512,256,new SplittableRandom(1));
            double mass=0;
            for(int i=0;i<dist.probs().length;i++) {
                mass+=dist.probs()[i];
                if(mass>=.5-1e-12){estimate=exactPaise(dist.sortedSpends()[i]);break;}
            }
        }
        int alert=ledger.history().stream().mapToInt(Notice::level).max().orElse(0);
        return new View(action,target,estimate,lo,hi,alert,questions);
    }
}


