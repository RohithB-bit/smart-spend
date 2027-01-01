package relevance;

import static ledger.Model.*;
import relevance.RelevanceModel.*;
import relevance.WorldEnumerator.*;
import static java.math.BigInteger.*;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Deterministic transaction decision-relevance engine.
 *
 * <p>Determines whether perfectly resolving an uncertain debit observation (EXISTENCE) or
 * duplicate observation pair (DUPLICATE_PAIR) can change a 80% or 100% spending threshold
 * decision immediately (d = 0) or after a hypothetical non-negative future confirmed expenditure d.
 *
 * <p>Strictly aligns operational status and {@link StudentAnswerEffect} with the frozen ledger's
 * actual overflow and quarantine behaviour, while preserving mathematically valid component-level
 * {@link TheoreticalAnalysis} separately whenever individual components do not overflow.
 */
public final class DecisionRelevanceEngine implements RelevanceEngine {
    /** Matches frozen Ledger.MAX_ALERT_EPISODES (initial alert + at most one reactivation after correction). */
    private static final int MAX_ALERT_EPISODES = 2;

    @Override
    public RelevanceReport assess(Prefix visible) {
        Objects.requireNonNull(visible);
        Snapshot snap = visible.snapshot();
        long clock = snap.clock();
        YearMonth now = month(clock);
        long budget = snap.period(now).budget();

        // Compute active covered spending level and alert episode counts identically to Ledger.decide.
        Set<Integer> corrected = new HashSet<>();
        for (Notice n : visible.history())
            if (n.action() == Action.CORRECTION) corrected.add(n.corrects());
        int activeCovered = 0;
        Map<Integer, Integer> episodes = new HashMap<>();
        for (Notice n : visible.history()) {
            if (n.action() != Action.ALERT || n.channel() != Channel.SPEND || !n.period().equals(now)) continue;
            episodes.merge(n.level(), 1, Integer::sum);
            if (!corrected.contains(n.number()))
                activeCovered = Math.max(activeCovered, n.level());
        }

        boolean open80 = 80 > activeCovered && episodes.getOrDefault(80, 0) < MAX_ALERT_EPISODES;
        boolean open100 = 100 > activeCovered && episodes.getOrDefault(100, 0) < MAX_ALERT_EPISODES;

        EnumerationResult en = WorldEnumerator.enumerate(visible, now);

        List<ComponentResult> targetComponents = new ArrayList<>();
        boolean componentOverflow = false;
        boolean componentConflict = false;
        for (ComponentResult cr : en.components()) {
            if (!cr.touchesTargetPeriod()) continue;
            targetComponents.add(cr);
            if (cr.conflicted()) componentConflict = true;
            if (cr.overflow()) componentOverflow = true;
        }

        // The frozen ledger does not run component isolation on a single-period snapshot without
        // isolatable credit conflicts; its global search overflows when the Cartesian product of
        // components exceeds MAX_WORLDS (2048). Reflect that operational overflow faithfully.
        boolean singlePeriodOperationalOverflow = snap.overflow() && snap.periods().size() <= 1;

        IndeterminateReason periodReason = IndeterminateReason.NONE;
        boolean theoreticalAvailable = false;
        if (budget <= 0) {
            periodReason = IndeterminateReason.NO_ACTIVE_BUDGET;
        } else if (en.globalConflict() || componentConflict) {
            periodReason = IndeterminateReason.CONFLICT_QUARANTINE;
        } else if (componentOverflow) {
            periodReason = IndeterminateReason.COMPUTATIONAL_OVERFLOW;
        } else if (singlePeriodOperationalOverflow) {
            periodReason = IndeterminateReason.COMPUTATIONAL_OVERFLOW;
            // Every individual component touching 'now' is exact and unconflicted, so theoretical
            // component-level relevance remains mathematically valid even though the frozen ledger
            // operationally overflowed its single-period global search.
            theoreticalAvailable = true;
        }

        if (periodReason != IndeterminateReason.NONE && !theoreticalAvailable) {
            List<CandidateAssessment> indet = collectIndeterminateCandidates(visible, now, targetComponents, periodReason);
            return new RelevanceReport(now, clock, budget, activeCovered, true, periodReason,
                    en.totalWorldsExamined(), indet);
        }

        // Exact paise thresholds matching Model.level(amount, budget, Channel.SPEND).
        BigInteger b = valueOf(budget);
        BigInteger t80 = b.multiply(valueOf(4)).add(valueOf(4)).divide(valueOf(5));
        BigInteger t100 = b;

        // Sum exact extrema and baseline estimates across all independent components in period 'now'.
        BigInteger totalMin = ZERO, totalMax = ZERO, totalEstimate = ZERO;
        for (ComponentResult cr : targetComponents) {
            totalMin = totalMin.add(cr.minSpend());
            totalMax = totalMax.add(cr.maxSpend());
            totalEstimate = totalEstimate.add(cr.baselineEstimate());
        }

        boolean operationalOverflowOnly = periodReason == IndeterminateReason.COMPUTATIONAL_OVERFLOW;
        List<CandidateAssessment> assessments = new ArrayList<>();
        for (ComponentResult cr : targetComponents) {
            if (cr.worlds().size() <= 1) continue; // Deterministic component has no uncertain candidates.
            BigInteger otherMin = totalMin.subtract(cr.minSpend());
            BigInteger otherMax = totalMax.subtract(cr.maxSpend());
            BigInteger otherEst = totalEstimate.subtract(cr.baselineEstimate());

            List<String> debits = cr.targetPeriodDebitIds();
            // 1. EXISTENCE candidates (single uncertain debit observation).
            for (String id : debits) {
                CandidateId cid = CandidateId.existence(id);
                CandidateAssessment ca = evaluateCandidate(
                        cid, cr, otherMin, otherMax, otherEst,
                        t80, t100, open80, open100, operationalOverflowOnly,
                        w -> w.postedDebits().contains(id));
                if (ca != null) assessments.add(ca);
            }
            // 2. DUPLICATE_PAIR candidates (pairs of debit observations that may merge or stay distinct).
            for (int i = 0; i < debits.size(); i++) {
                String a = debits.get(i);
                for (int j = i + 1; j < debits.size(); j++) {
                    String bId = debits.get(j);
                    CandidateId cid = CandidateId.duplicatePair(a, bId);
                    CandidateAssessment ca = evaluateCandidate(
                            cid, cr, otherMin, otherMax, otherEst,
                            t80, t100, open80, open100, operationalOverflowOnly,
                            w -> {
                                Integer ga = w.groupOf().get(a);
                                Integer gb = w.groupOf().get(bId);
                                return ga != null && ga.equals(gb);
                            });
                    if (ca != null) assessments.add(ca);
                }
            }
        }
        assessments.sort(Comparator.comparing(CandidateAssessment::candidate));
        return new RelevanceReport(now, clock, budget, activeCovered, operationalOverflowOnly, periodReason,
                en.totalWorldsExamined(), assessments);
    }

    private static CandidateAssessment evaluateCandidate(
            CandidateId cid,
            ComponentResult cr,
            BigInteger otherMin,
            BigInteger otherMax,
            BigInteger otherEst,
            BigInteger t80,
            BigInteger t100,
            boolean open80,
            boolean open100,
            boolean operationalOverflowOnly,
            java.util.function.Predicate<WorldState> positivePredicate) {

        int posCount = 0, negCount = 0;
        BigInteger posMin = null, posMax = ZERO;
        BigInteger negMin = null, negMax = ZERO;

        String aKey = WorldEnumerator.answerKey(cid.primaryId(), cid.secondaryId());
        Answer existing = cr.answers().get(aKey);

        WorldState bestPos = null, bestNeg = null;
        int bestPosDelta = 0, bestNegDelta = 0;

        for (WorldState w : cr.worlds()) {
            boolean inPos = positivePredicate.test(w);
            BigInteger s = w.spendInTargetPeriod();
            if (inPos) {
                posCount++;
                posMin = posMin == null ? s : posMin.min(s);
                posMax = posMax.max(s);
            } else {
                negCount++;
                negMin = negMin == null ? s : negMin.min(s);
                negMax = negMax.max(s);
            }

            int oldErr = existing == null ? 0 : (agrees(existing, w) ? 0 : 1);
            int posErr = agreesAnswer(cid, true, w) ? 0 : 1;
            int negErr = agreesAnswer(cid, false, w) ? 0 : 1;
            int dPos = posErr - oldErr;
            int dNeg = negErr - oldErr;

            if (w.betterThan(bestPos, dPos, bestPosDelta)) { bestPos = w; bestPosDelta = dPos; }
            if (w.betterThan(bestNeg, dNeg, bestNegDelta)) { bestNeg = w; bestNegDelta = dNeg; }
        }

        if (posCount == 0 || negCount == 0) return null;

        BigInteger gPosMin = posMin.add(otherMin);
        BigInteger gPosMax = posMax.add(otherMax);
        BigInteger gNegMin = negMin.add(otherMin);
        BigInteger gNegMax = negMax.add(otherMax);
        BigInteger gPosEst = bestPos.spendInTargetPeriod().add(otherEst);
        BigInteger gNegEst = bestNeg.spendInTargetPeriod().add(otherEst);

        BranchSummary posBranch = new BranchSummary(posCount, gPosMin, gPosMax, gPosEst);
        BranchSummary negBranch = new BranchSummary(negCount, gNegMin, gNegMax, gNegEst);

        ThresholdRelevance tr80 = thresholdRelevance(80, t80, open80, gPosMin, gPosMax, gNegMin, gNegMax, gPosEst, gNegEst);
        ThresholdRelevance tr100 = thresholdRelevance(100, t100, open100, gPosMin, gPosMax, gNegMin, gNegMax, gPosEst, gNegEst);
        List<ThresholdRelevance> thresholds = List.of(tr80, tr100);

        boolean currentlyRelevant = (tr80.open() && tr80.certificationInterval().containsZero())
                || (tr100.open() && tr100.certificationInterval().containsZero());
        boolean potentiallyRelevant = !currentlyRelevant && (
                (tr80.open() && (!tr80.certificationInterval().isEmpty() || !tr80.exclusionInterval().isEmpty()))
                || (tr100.open() && (!tr100.certificationInterval().isEmpty() || !tr100.exclusionInterval().isEmpty())));

        RelevanceStatus theoreticalStatus = currentlyRelevant ? RelevanceStatus.CURRENTLY_RELEVANT
                : potentiallyRelevant ? RelevanceStatus.POTENTIALLY_RELEVANT
                : RelevanceStatus.IRRELEVANT;

        TheoreticalAnalysis theoretical = new TheoreticalAnalysis(
                theoreticalStatus, posBranch, negBranch, thresholds,
                !gPosEst.equals(gNegEst), gPosEst, gNegEst);

        if (operationalOverflowOnly) {
            // Operational ledger overflowed its single-period global search: never claim an
            // operational estimate change or operational decisiveness; preserve theoretical separately.
            return new CandidateAssessment(
                    cid,
                    RelevanceStatus.INDETERMINATE,
                    IndeterminateReason.COMPUTATIONAL_OVERFLOW,
                    null, null, List.of(),
                    StudentAnswerEffect.unknownOperational(),
                    theoretical);
        }

        // Under the frozen ledger's strict support-only alert gate, a soft Answer never alters [low, high].
        StudentAnswerEffect answerEffect = new StudentAnswerEffect(
                false, !gPosEst.equals(gNegEst), true, gPosEst, gNegEst);

        return new CandidateAssessment(cid, theoreticalStatus, IndeterminateReason.NONE,
                posBranch, negBranch, thresholds, answerEffect, theoretical);
    }

    private static ThresholdRelevance thresholdRelevance(
            int level, BigInteger threshold, boolean open,
            BigInteger posMin, BigInteger posMax,
            BigInteger negMin, BigInteger negMax,
            BigInteger posEst, BigInteger negEst) {
        if (!open) {
            return new ThresholdRelevance(level, threshold, false,
                    ExpenditureInterval.EMPTY, ExpenditureInterval.EMPTY, ExpenditureInterval.EMPTY);
        }
        BigInteger lMin = posMin.min(negMin);
        BigInteger lMax = posMin.max(negMin);
        BigInteger hMin = posMax.min(negMax);
        BigInteger hMax = posMax.max(negMax);
        BigInteger eMin = posEst.min(negEst);
        BigInteger eMax = posEst.max(negEst);

        ExpenditureInterval cert = ExpenditureInterval.of(threshold.subtract(lMax), threshold.subtract(lMin));
        ExpenditureInterval excl = ExpenditureInterval.of(threshold.subtract(hMax), threshold.subtract(hMin));
        ExpenditureInterval est = ExpenditureInterval.of(threshold.subtract(eMax), threshold.subtract(eMin));
        return new ThresholdRelevance(level, threshold, true, cert, excl, est);
    }

    private static boolean agrees(Answer a, WorldState w) {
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

    private static boolean agreesAnswer(CandidateId cid, boolean positive, WorldState w) {
        if (cid.kind() == CandidateKind.EXISTENCE) {
            boolean posted = w.postedDebits().contains(cid.primaryId());
            return positive == posted;
        }
        Integer ga = w.groupOf().get(cid.primaryId());
        Integer gb = w.groupOf().get(cid.secondaryId());
        if (positive) return ga != null && ga.equals(gb);
        return ga != null && gb != null && !ga.equals(gb);
    }

    /**
     * When neither operational nor theoretical component-level evaluation is available
     * (missing budget, conflict quarantine, or component-level overflow), conservatively
     * surface unresolved debit observations in the target period as INDETERMINATE.
     */
    private static List<CandidateAssessment> collectIndeterminateCandidates(
            Prefix visible, YearMonth now, List<ComponentResult> targetComponents, IndeterminateReason reason) {
        Set<String> unresolved = visible.snapshot().unresolved();
        Set<String> ids = new TreeSet<>();
        for (ComponentResult cr : targetComponents) {
            for (String id : cr.targetPeriodDebitIds()) {
                if (unresolved.contains(id) || cr.overflow() || cr.conflicted()) ids.add(id);
            }
        }
        for (Event e : visible.events()) {
            if (e instanceof Debit d && d.at() <= visible.snapshot().clock()
                    && month(d.at()).equals(now) && unresolved.contains(d.id())) {
                ids.add(d.id());
            }
        }
        List<CandidateAssessment> out = new ArrayList<>();
        for (String id : ids) {
            out.add(new CandidateAssessment(
                    CandidateId.existence(id),
                    RelevanceStatus.INDETERMINATE,
                    reason,
                    null, null, List.of(),
                    StudentAnswerEffect.unknownOperational(),
                    null));
        }
        return out;
    }
}
