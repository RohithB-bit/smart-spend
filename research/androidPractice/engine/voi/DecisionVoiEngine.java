package voi;

import ledger.Model;
import static ledger.Model.*;
import relevance.*;
import relevance.RelevanceModel.*;
import voi.VoiModel.*;
import voi.VoiWorldModel.*;
import static java.math.BigInteger.*;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Decision-theoretic Value of Information (VoI) engine for student transaction confirmation.
 *
 * <p>Evaluates three strictly separated objectives:
 * <ol>
 *   <li>Provisional expenditure estimation error (MAE in rupees).</li>
 *   <li>Provisional budget-band classification loss (asymmetric C_F / C_M matrix).</li>
 *   <li>Strictly certified parental alerts under the frozen ledger's support-only gate
 *       (where soft student answers always have zero gross value and net value -c_alert).</li>
 * </ol>
 *
 * <p>Preserves operational conservatism: whenever {@link DecisionRelevanceEngine} reports
 * operational indeterminacy (overflow, conflict quarantine, or missing budget), VoI scoring
 * refuses to fabricate expected values and returns {@link BenefitVerdict#INDETERMINATE}.
 */
public final class DecisionVoiEngine implements ValueOfInformationEngine {
    private static final double EPS = 1e-9;
    private final RelevanceEngine relevanceEngine;

    public DecisionVoiEngine() {
        this(new DecisionRelevanceEngine());
    }

    public DecisionVoiEngine(RelevanceEngine relevanceEngine) {
        this.relevanceEngine = Objects.requireNonNull(relevanceEngine);
    }

    @Override
    public VoiReport evaluate(Prefix visible, VoiConfig config) {
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);

        RelevanceReport rel = relevanceEngine.assess(visible);
        YearMonth now = rel.period();
        long clock = rel.clock();
        long budget = rel.budget();

        if (rel.indeterminate()) {
            List<CandidateVoi> indet = new ArrayList<>();
            for (CandidateAssessment ca : rel.candidates()) {
                indet.add(indeterminateCandidate(ca.candidate(), ca.status(), rel.reason(), config));
            }
            return new VoiReport(now, clock, budget, true, rel.reason(), config, indet);
        }

        List<ComponentWorlds> comps = VoiWorldModel.buildComponents(visible, now, config);
        BigInteger totalMin = ZERO, totalEst = ZERO;
        Map<String, Integer> debitToComp = new HashMap<>();
        for (int i = 0; i < comps.size(); i++) {
            ComponentWorlds cw = comps.get(i);
            totalMin = totalMin.add(cw.minSpend());
            totalEst = totalEst.add(cw.baselineEstimate());
            for (String id : cw.targetPeriodDebitIds()) debitToComp.put(id, i);
        }

        Map<Integer, Map<BigInteger, Double>> otherDistCache = new HashMap<>();
        List<CandidateVoi> results = new ArrayList<>();

        for (CandidateAssessment ca : rel.candidates()) {
            CandidateId cid = ca.candidate();
            if (ca.status() == RelevanceStatus.INDETERMINATE) {
                results.add(indeterminateCandidate(cid, ca.status(), rel.reason(), config));
                continue;
            }
            Integer compIdx = debitToComp.get(cid.primaryId());
            if (compIdx == null) {
                results.add(indeterminateCandidate(cid, ca.status(), IndeterminateReason.COMPUTATIONAL_OVERFLOW, config));
                continue;
            }
            ComponentWorlds cw = comps.get(compIdx);
            if (cw.overflow() || cw.conflicted() || cw.worlds().isEmpty()) {
                IndeterminateReason r = cw.conflicted()
                        ? IndeterminateReason.CONFLICT_QUARANTINE
                        : IndeterminateReason.COMPUTATIONAL_OVERFLOW;
                results.add(indeterminateCandidate(cid, ca.status(), r, config));
                continue;
            }
            Map<BigInteger, Double> otherDist = otherDistCache.computeIfAbsent(
                    compIdx, idx -> VoiWorldModel.convolveOtherSpends(comps, idx));
            if (otherDist == null) {
                results.add(indeterminateCandidate(cid, ca.status(), IndeterminateReason.COMPUTATIONAL_OVERFLOW, config));
                continue;
            }

            BigInteger otherMin = totalMin.subtract(cw.minSpend());
            BigInteger otherEst = totalEst.subtract(cw.baselineEstimate());
            results.add(scoreCandidate(ca, cw, otherDist, otherMin, otherEst, budget, config));
        }

        results.sort(Comparator.comparing(CandidateVoi::candidate));
        return new VoiReport(now, clock, budget, false, IndeterminateReason.NONE, config, results);
    }

    private static CandidateVoi scoreCandidate(
            CandidateAssessment ca,
            ComponentWorlds cw,
            Map<BigInteger, Double> otherDist,
            BigInteger otherMin,
            BigInteger otherEst,
            long budget,
            VoiConfig config) {

        CandidateId cid = ca.candidate();
        String aKey = VoiWorldModel.answerKey(cid.primaryId(), cid.secondaryId());
        Answer existing = cw.answers().get(aKey);

        double pPos = 0.0, pNeg = 0.0;
        BigInteger posMinComp = null, negMinComp = null;
        WeightedWorld bestBase = null, bestPosAns = null, bestNegAns = null;
        WeightedWorld bestPosPerf = null, bestNegPerf = null;
        int bestPosDelta = 0, bestNegDelta = 0;

        for (WeightedWorld w : cw.worlds()) {
            boolean inPos = inPositiveBranch(cid, w);
            if (inPos) {
                pPos += w.priorProb();
                posMinComp = posMinComp == null ? w.spend() : posMinComp.min(w.spend());
                if (w.betterThan(bestPosPerf, 0, 0)) bestPosPerf = w;
            } else {
                pNeg += w.priorProb();
                negMinComp = negMinComp == null ? w.spend() : negMinComp.min(w.spend());
                if (w.betterThan(bestNegPerf, 0, 0)) bestNegPerf = w;
            }
            if (w.betterThan(bestBase, 0, 0)) bestBase = w;

            int oldErr = existing == null ? 0 : (agrees(existing, w) ? 0 : 1);
            int posErr = agreesAnswer(cid, true, w) ? 0 : 1;
            int negErr = agreesAnswer(cid, false, w) ? 0 : 1;
            int dPos = posErr - oldErr;
            int dNeg = negErr - oldErr;
            if (w.betterThan(bestPosAns, dPos, bestPosDelta)) { bestPosAns = w; bestPosDelta = dPos; }
            if (w.betterThan(bestNegAns, dNeg, bestNegDelta)) { bestNegAns = w; bestNegDelta = dNeg; }
        }

        if (bestBase == null || bestPosPerf == null || bestNegPerf == null) {
            return indeterminateCandidate(cid, ca.status(), IndeterminateReason.COMPUTATIONAL_OVERFLOW, config);
        }

        BigInteger estBase = bestBase.spend().add(otherEst);
        BigInteger estPosAns = bestPosAns.spend().add(otherEst);
        BigInteger estNegAns = bestNegAns.spend().add(otherEst);
        BigInteger estPosPerf = bestPosPerf.spend().add(otherEst);
        BigInteger estNegPerf = bestNegPerf.spend().add(otherEst);

        BigInteger minAll = cw.minSpend().add(otherMin);
        BigInteger minPosPerf = posMinComp.add(otherMin);
        BigInteger minNegPerf = negMinComp.add(otherMin);

        BigInteger future = BigInteger.valueOf(config.futureSpendPaise());
        int bandEstBase = band(estBase, future, budget);
        int bandEstPosAns = band(estPosAns, future, budget);
        int bandEstNegAns = band(estNegAns, future, budget);
        int bandEstPosPerf = band(estPosPerf, future, budget);
        int bandEstNegPerf = band(estNegPerf, future, budget);

        int bandStrictBase = band(minAll, future, budget);
        int bandStrictPosPerf = band(minPosPerf, future, budget);
        int bandStrictNegPerf = band(minNegPerf, future, budget);

        ResponseModel rm = config.responseModel();
        double r = rm.replyProbability();
        double pPosGivenTrue = r * rm.truePositiveRate();
        double pNegGivenTrue = r * (1.0 - rm.truePositiveRate());
        double pPosGivenFalse = r * (1.0 - rm.trueNegativeRate());
        double pNegGivenFalse = r * rm.trueNegativeRate();
        double pNone = 1.0 - r;

        double lossNoAskEst = 0.0, lossAskEst = 0.0, lossPerfEst = 0.0;
        double lossNoAskCls = 0.0, lossAskCls = 0.0, lossPerfCls = 0.0;
        double lossNoAskStrict = 0.0, lossAskStrict = 0.0, lossPerfStrict = 0.0;

        for (WeightedWorld w : cw.worlds()) {
            boolean inPos = inPositiveBranch(cid, w);
            double pRepPos = inPos ? pPosGivenTrue : pPosGivenFalse;
            double pRepNeg = inPos ? pNegGivenTrue : pNegGivenFalse;
            BigInteger estPerfBranch = inPos ? estPosPerf : estNegPerf;
            int bandClsPerfBranch = inPos ? bandEstPosPerf : bandEstNegPerf;
            int bandStrictPerfBranch = inPos ? bandStrictPosPerf : bandStrictNegPerf;

            for (var oe : otherDist.entrySet()) {
                double jointProb = w.priorProb() * oe.getValue();
                if (jointProb == 0.0) continue;
                BigInteger trueSpend = w.spend().add(oe.getKey());
                int trueBand = band(trueSpend, future, budget);

                // Objective A: Provisional expenditure estimation error (rupees)
                double errBase = absRupees(estBase, trueSpend);
                double errPos = absRupees(estPosAns, trueSpend);
                double errNeg = absRupees(estNegAns, trueSpend);
                double errPerf = absRupees(estPerfBranch, trueSpend);

                lossNoAskEst += jointProb * errBase;
                lossAskEst += jointProb * (pRepPos * errPos + pRepNeg * errNeg + pNone * errBase);
                lossPerfEst += jointProb * errPerf;

                // Objective B: Provisional budget classification loss
                double clsBase = bandLoss(bandEstBase, trueBand, config);
                double clsPos = bandLoss(bandEstPosAns, trueBand, config);
                double clsNeg = bandLoss(bandEstNegAns, trueBand, config);
                double clsPerf = bandLoss(bandClsPerfBranch, trueBand, config);

                lossNoAskCls += jointProb * clsBase;
                lossAskCls += jointProb * (pRepPos * clsPos + pRepNeg * clsNeg + pNone * clsBase);
                lossPerfCls += jointProb * clsPerf;

                // Objective C: Strictly certified parental alerts
                // Soft student Answer NEVER alters strict support [low, high], so bandStrictBase is invariant.
                double strictBase = bandLoss(bandStrictBase, trueBand, config);
                double strictPerf = bandLoss(bandStrictPerfBranch, trueBand, config);

                lossNoAskStrict += jointProb * strictBase;
                lossAskStrict += jointProb * strictBase;
                lossPerfStrict += jointProb * strictPerf;
            }
        }

        ObjectiveScore objA = buildScore(Objective.PROVISIONAL_ESTIMATE,
                lossNoAskEst, lossAskEst, config.estimateQuestionCostRupees(), lossPerfEst);
        ObjectiveScore objB = buildScore(Objective.PROVISIONAL_CLASSIFICATION,
                lossNoAskCls, lossAskCls, config.classificationQuestionCost(), lossPerfCls);
        ObjectiveScore objC = buildScore(Objective.STRICT_PARENTAL_ALERT,
                lossNoAskStrict, lossAskStrict, config.alertQuestionCost(), lossPerfStrict);

        return new CandidateVoi(cid, ca.status(), true, IndeterminateReason.NONE,
                pPos, pNeg, objA, objB, objC);
    }

    private static ObjectiveScore buildScore(Objective obj, double lossNoAsk, double lossAsk,
                                             double cost, double lossPerf) {
        double gross = lossNoAsk - lossAsk;
        double net = gross - cost;
        double evpi = lossNoAsk - lossPerf;
        BenefitVerdict verdict = net > EPS ? BenefitVerdict.POSITIVE
                : net < -EPS ? BenefitVerdict.NEGATIVE : BenefitVerdict.ZERO;
        return new ObjectiveScore(obj, lossNoAsk, lossAsk, cost, gross, net, lossPerf, evpi, verdict);
    }

    private static CandidateVoi indeterminateCandidate(CandidateId cid, RelevanceStatus status,
                                                       IndeterminateReason reason, VoiConfig config) {
        return new CandidateVoi(
                cid, status, false, reason, Double.NaN, Double.NaN,
                ObjectiveScore.indeterminate(Objective.PROVISIONAL_ESTIMATE, config.estimateQuestionCostRupees()),
                ObjectiveScore.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, config.classificationQuestionCost()),
                ObjectiveScore.indeterminate(Objective.STRICT_PARENTAL_ALERT, config.alertQuestionCost()));
    }

    static int band(BigInteger spend, BigInteger future, long budget) {
        int lvl = Model.level(spend.add(future), budget, Channel.SPEND);
        return lvl >= 100 ? 2 : lvl >= 80 ? 1 : 0;
    }

    static double bandLoss(int predictedBand, int trueBand, VoiConfig config) {
        if (predictedBand == trueBand) return 0.0;
        return predictedBand > trueBand ? config.falseAlertCost() : config.missedAlertCost();
    }

    private static double absRupees(BigInteger a, BigInteger b) {
        return a.subtract(b).abs().doubleValue() / 100.0;
    }

    private static boolean inPositiveBranch(CandidateId cid, WeightedWorld w) {
        if (cid.kind() == CandidateKind.EXISTENCE)
            return w.postedDebits().contains(cid.primaryId());
        Integer ga = w.groupOf().get(cid.primaryId());
        Integer gb = w.groupOf().get(cid.secondaryId());
        return ga != null && ga.equals(gb);
    }

    private static boolean agrees(Answer a, WeightedWorld w) {
        Integer i = w.groupOf().get(a.target());
        Integer j = NONE.equals(a.other()) ? null : w.groupOf().get(a.other());
        return switch (a.kind()) {
            case PAID -> i != null;
            case NOT_PAID -> i == null;
            case SAME -> i != null && i.equals(j);
            case DISTINCT -> i != null && j != null && !i.equals(j);
            case UNSURE -> true;
        };
    }

    private static boolean agreesAnswer(CandidateId cid, boolean positive, WeightedWorld w) {
        if (cid.kind() == CandidateKind.EXISTENCE)
            return positive == w.postedDebits().contains(cid.primaryId());
        Integer ga = w.groupOf().get(cid.primaryId());
        Integer gb = w.groupOf().get(cid.secondaryId());
        if (positive) return ga != null && ga.equals(gb);
        return ga != null && gb != null && !ga.equals(gb);
    }
}
