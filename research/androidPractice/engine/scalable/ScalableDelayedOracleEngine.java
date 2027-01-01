package scalable;

import delayedtwostage.DelayedTwoStageModel.*;
import ledger.Model.*;
import relevance.DecisionRelevanceEngine;
import relevance.RelevanceModel.*;
import scalable.FactorizedWorldModel.*;
import scalable.ScalableOracleModel.*;
import scheduler.AskWaitSkipModel.*;
import scheduler.CausalPrefixResolver;
import timing.DiscreteArrivalLaw;
import timing.TimingModel.*;
import voi.VoiModel.*;

import java.math.BigInteger;
import java.util.*;

/**
 * Phase 3E: Scalable approximation of the delayed-response two-stage sequential
 * questioning oracle ({@code src/scalable/}).
 *
 * <p>Eliminates both exponential bottlenecks of {@link delayedtwostage.DelayedTwoStageOracleEngine}:
 * <ol>
 *   <li><b>Component-factorized posterior belief states</b> ({@link FactorizedWorldModel}):
 *       never enumerates the joint Cartesian product $\prod_{c=1}^{C} |W_c|$. Exact
 *       per-component posteriors $b = (P_1, \dots, P_C)$ preserve all correlated duplicate
 *       transactions, credit allocations, and prior answers with zero particle degeneracy.</li>
 *   <li><b>Common Random Numbers (CRN) Sample-Average Approximation (SAA) backward induction</b>:
 *       replaces $O(2^M)$ passive-evidence channel enumeration with a bounded number of
 *       deterministic seeded CRN evidence rollouts ($R_1$ Stage 1, $R_T$ terminal), preserving
 *       atomic shared-evidence channels, delayed student replies, silence conditioning,
 *       outstanding-question tracking, and the two-question budget.</li>
 *   <li><b>Synergy-preserving candidate screening</b>: when eligible candidates exceed
 *       {@code stage1CandidateCap} or {@code stage2CandidateCap}, combines top individual
 *       myopic EVSI candidates with threshold-boundary / high-swing synergy candidates so
 *       zero-individual-EVSI candidates with joint two-stage value are not blindly pruned.</li>
 * </ol>
 *
 * <p>Preserves causal prefix enforcement via frozen {@link CausalPrefixResolver},
 * operational determinacy via frozen {@link DecisionRelevanceEngine}, and the strict
 * parental alert safeguard ({@code STRICT_PARENTAL_ALERT} always selects {@code SKIP}).
 */
public final class ScalableDelayedOracleEngine {
    static final double TOL = 1e-9;

    private final DecisionRelevanceEngine relevanceEngine = new DecisionRelevanceEngine();

    /** Internal value tuple propagated through approximate backward induction. */
    record PolicyValue(
            double totalLoss,
            double terminalRisk,
            double interruptionCost,
            double expectedQuestions,
            double p0Q,
            double p1Q,
            double p2Q,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding,
            double lossStdErr) {

        static PolicyValue terminal(double risk, double stdErr) {
            return new PolicyValue(risk, risk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, stdErr);
        }

        static PolicyValue terminalWithOutstanding(double risk, boolean q1Outstanding, double stdErr) {
            return new PolicyValue(
                    risk, risk, 0.0, 0.0, 1.0, 0.0, 0.0,
                    q1Outstanding ? 1.0 : 0.0, 0.0, stdErr);
        }

        static PolicyValue zero() {
            return new PolicyValue(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }

        PolicyValue addWeighted(double w, PolicyValue o) {
            double combinedSe = Math.hypot(lossStdErr, w * o.lossStdErr);
            return new PolicyValue(
                    totalLoss + w * o.totalLoss,
                    terminalRisk + w * o.terminalRisk,
                    interruptionCost + w * o.interruptionCost,
                    expectedQuestions + w * o.expectedQuestions,
                    p0Q + w * o.p0Q,
                    p1Q + w * o.p1Q,
                    p2Q + w * o.p2Q,
                    probFirstOutstandingAtStage2 + w * o.probFirstOutstandingAtStage2,
                    probSecondWhileFirstOutstanding + w * o.probSecondWhileFirstOutstanding,
                    combinedSe);
        }

        PolicyValue withPrependedQuestion(double cost, boolean whileFirstOutstanding) {
            return new PolicyValue(
                    totalLoss + cost,
                    terminalRisk,
                    interruptionCost + cost,
                    expectedQuestions + 1.0,
                    0.0,
                    p0Q,
                    p1Q + p2Q,
                    probFirstOutstandingAtStage2,
                    probSecondWhileFirstOutstanding + (whileFirstOutstanding ? 1.0 : 0.0),
                    lossStdErr);
        }

        PolicyValue withStdErr(double se) {
            return new PolicyValue(
                    totalLoss, terminalRisk, interruptionCost, expectedQuestions,
                    p0Q, p1Q, p2Q, probFirstOutstandingAtStage2, probSecondWhileFirstOutstanding, se);
        }
    }

    record CandSpec(
            int index,
            CandidateId id,
            RelevanceStatus relevanceStatus,
            int compIdx,
            boolean[] localTruth,
            DelayedCandidateProfile profile,
            double pS1ByStage2,
            double pS1SilentAtStage2,
            double pS1LateGivenSilent,
            double pS2ByDeadline,
            double pS1ByDeadline,
            double localSpendSwingRupees) {

        double cost(Objective obj) {
            return profile.cost(obj);
        }
    }

    private static final int MAX_BAYES_CACHE = 65_536;
    private static final int MAX_TERMINAL_CACHE = 32_768;

    record ActiveChannel(
            int index,
            EvidenceChannel channel,
            Map<Integer, List<String>> compToSortedDebits,
            int[] affectedComps,
            long[] compDebitMasks,
            boolean fastBitmaskOk,
            double pStage1,
            double pStage2GivenNot1,
            double pDeadline) {}

    private record CanonicalSig(int[] worldSig, int numSigs) {}
    private record Stage2Choice(int bestIdx, PolicyValue bestValue) {}
    private record TerminalKey(FactorizedBelief belief, BitSet wMask, boolean atStage2, Objective obj) {}

    record Stage1Rollout(BitSet wMask, double[] compSignatureU) {}

    record TerminalRollout(double[] chanArrivalU, double[] compSignatureU) {}

    /** Prepared factorized problem state (immutable after construction, except runtime counters). */
    public static final class Prepared {
        final boolean determinate;
        final String indeterminacyReason;
        final CausalResolution causal;
        final RelevanceReport relevance;
        final DelayedTwoStageConfig config;
        final ScalableConfig sConfig;
        final ModelResult model;
        final long budgetPaise;
        final BigInteger futureSpendPaise;
        final double cFalsePos;
        final double cFalseNeg;
        final List<CandSpec> candidates;
        final List<ActiveChannel> channels;
        final List<Stage1Rollout> stage1Rollouts;
        final List<TerminalRollout> terminalRollouts;
        final long spendRngBaseSeed;
        final boolean[] usedSpendSampling = {false};
        final boolean[] usedEvidenceSampling = {false};
        final long[][] compSpendsLong;
        final boolean fastLongRiskOk;
        final long futureSpendLong;
        final long threshold80Paise;
        final List<List<String>> compDebitList;
        final List<Map<Long, CanonicalSig>> compSigCaches;
        final Map<FactorizedBelief, double[]> bayesRiskCache;
        final Map<TerminalKey, double[]> terminalRiskCache;

        Prepared(
                boolean determinate,
                String indeterminacyReason,
                CausalResolution causal,
                RelevanceReport relevance,
                DelayedTwoStageConfig config,
                ScalableConfig sConfig,
                ModelResult model,
                long budgetPaise,
                BigInteger futureSpendPaise,
                double cFalsePos,
                double cFalseNeg,
                List<CandSpec> candidates,
                List<ActiveChannel> channels,
                List<Stage1Rollout> stage1Rollouts,
                List<TerminalRollout> terminalRollouts,
                long spendRngBaseSeed) {
            this.determinate = determinate;
            this.indeterminacyReason = indeterminacyReason;
            this.causal = causal;
            this.relevance = relevance;
            this.config = config;
            this.sConfig = sConfig;
            this.model = model;
            this.budgetPaise = budgetPaise;
            this.futureSpendPaise = futureSpendPaise;
            this.cFalsePos = cFalsePos;
            this.cFalseNeg = cFalseNeg;
            this.candidates = candidates;
            this.channels = channels;
            this.stage1Rollouts = stage1Rollouts;
            this.terminalRollouts = terminalRollouts;
            this.spendRngBaseSeed = spendRngBaseSeed;
            if (determinate && model != null) {
                this.compSpendsLong = FactorizedWorldModel.extractLongSpendsIfSafe(model.components());
                boolean longOk = this.compSpendsLong != null
                        && futureSpendPaise.signum() >= 0
                        && futureSpendPaise.bitLength() <= 60
                        && budgetPaise > 0L
                        && budgetPaise <= Long.MAX_VALUE / 5L;
                this.fastLongRiskOk = longOk;
                this.futureSpendLong = longOk ? futureSpendPaise.longValue() : 0L;
                this.threshold80Paise = longOk ? ((4L * budgetPaise + 4L) / 5L) : 0L;
                int nC = model.components().size();
                List<List<String>> dList = new ArrayList<>(nC);
                List<Map<Long, CanonicalSig>> sCaches = new ArrayList<>(nC);
                for (int c = 0; c < nC; c++) {
                    List<String> sorted = new ArrayList<>(model.components().get(c).debitIds());
                    Collections.sort(sorted);
                    dList.add(sorted);
                    sCaches.add(new HashMap<>());
                }
                this.compDebitList = dList;
                this.compSigCaches = sCaches;
                this.bayesRiskCache = new HashMap<>(4096);
                this.terminalRiskCache = new HashMap<>(2048);
            } else {
                this.compSpendsLong = null;
                this.fastLongRiskOk = false;
                this.futureSpendLong = 0L;
                this.threshold80Paise = 0L;
                this.compDebitList = List.of();
                this.compSigCaches = List.of();
                this.bayesRiskCache = null;
                this.terminalRiskCache = null;
            }
        }

        public boolean determinate() { return determinate; }
        public String indeterminacyReason() { return indeterminacyReason; }
        public ModelResult model() { return model; }
        public int candidateCount() { return candidates.size(); }
        public CandidateId candidateId(int idx) { return candidates.get(idx).id; }
        public int channelCount() { return channels.size(); }
    }

    /** Solves the scalable approximate delayed-response two-stage problem for all three objectives. */
    public ScalableDecision solve(Prefix visible, DelayedTwoStageConfig config, ScalableConfig sConfig) {
        Objects.requireNonNull(visible, "visible");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(sConfig, "sConfig");

        long startNanos = System.nanoTime();
        long memBefore = usedMemoryBytes();

        Prepared prep = prepare(visible, config, sConfig);
        if (!prep.determinate) {
            long elapsed = System.nanoTime() - startNanos;
            long memDelta = Math.max(0L, usedMemoryBytes() - memBefore);
            return indeterminateDecision(prep, elapsed, memDelta);
        }

        int budget = config.maxQuestions();
        int[] s1EvalCounts = new int[2]; // [evaluated, synergyRetained]
        ScalableObjectivePlan est = solveObjective(prep, Objective.PROVISIONAL_ESTIMATE, budget, s1EvalCounts);
        int estEval = s1EvalCounts[0], estSyn = s1EvalCounts[1];
        ScalableObjectivePlan cls = solveObjective(prep, Objective.PROVISIONAL_CLASSIFICATION, budget, s1EvalCounts);
        int maxEval = Math.max(estEval, s1EvalCounts[0]);
        int maxSyn = Math.max(estSyn, s1EvalCounts[1]);
        ScalableObjectivePlan strict = solveStrictAlert(prep);

        long elapsed = System.nanoTime() - startNanos;
        long memDelta = Math.max(0L, usedMemoryBytes() - memBefore);
        int maxCompW = 0;
        for (Component c : prep.model.components()) {
            if (c.size() > maxCompW) maxCompW = c.size();
        }
        long structuralMemBytes = estimateStructuralMemoryBytes(prep);
        long reportedMem = Math.max(memDelta, structuralMemBytes);

        ApproximationMetadata meta = new ApproximationMetadata(
                true,
                ApproximationStrategy.FACTORIZED_CRN_SAA_DP,
                sConfig.seed(),
                prep.model.exactJointWorldCount(),
                prep.model.components().size(),
                maxCompW,
                prep.channels.size(),
                prep.candidates.size(),
                maxEval,
                maxSyn,
                prep.usedSpendSampling[0],
                prep.usedEvidenceSampling[0],
                elapsed,
                reportedMem);

        return new ScalableDecision(
                true, "", prep.causal, prep.relevance, meta, est, cls, strict);
    }

    /** Prepares the factorized world model and deterministic CRN rollout tables. */
    public Prepared prepare(Prefix visible, DelayedTwoStageConfig config, ScalableConfig sConfig) {
        // 1. Causal prefix enforcement via frozen CausalPrefixResolver
        long anchorWait = Math.min(config.waitSeconds(), config.horizonSeconds());
        DiscreteArrivalLaw dummyStudent = DiscreteArrivalLaw.immediate(
                config.defaultEvidenceLaw().stepSeconds(), 1.0);
        ScheduleConfig anchor = new ScheduleConfig(
                config.baseVoiConfig(),
                dummyStudent,
                config.defaultEvidenceLaw(),
                config.nowSeconds(),
                config.nowSeconds(),
                config.deadlineSeconds(),
                anchorWait,
                config.timingAssumptions(),
                config.clockMode(),
                config.causalPolicy(),
                config.simulationEpochOriginSeconds());
        CausalResolution causal = CausalPrefixResolver.resolve(visible, anchor);
        Prefix effVisible = causal.effectivePrefix();

        // 2. Operational determinacy & candidate discovery via frozen DecisionRelevanceEngine
        RelevanceReport rel = relevanceEngine.assess(effVisible);
        if (rel.indeterminate()) {
            return indeterminatePrep(
                    "Operational relevance is indeterminate (" + rel.reason() + "); preserving operational indeterminacy.",
                    causal, rel, config, sConfig);
        }

        List<CandidateAssessment> eligibleAssessments = new ArrayList<>();
        for (CandidateAssessment ca : rel.candidates()) {
            if (ca.status() != RelevanceStatus.INDETERMINATE) {
                eligibleAssessments.add(ca);
            }
        }
        eligibleAssessments.sort(Comparator.comparing((CandidateAssessment ca) -> ca.candidate().kind().name())
                .thenComparing(ca -> ca.candidate().primaryId())
                .thenComparing(ca -> ca.candidate().secondaryId()));

        // 3. Build component-factorized world model (NEVER forms Cartesian product!)
        VoiConfig unitVoi = unitReplyConfig(config.baseVoiConfig());
        ModelResult model = FactorizedWorldModel.build(effVisible, rel.period(), unitVoi);
        if (!model.valid() || model.componentOverflow()) {
            return indeterminatePrep(
                    "Factorized world model invalid or component overflow: " + model.reason(),
                    causal, rel, config, sConfig);
        }
        var actualSpend = effVisible.snapshot().period(rel.period()).spend();
        if (!actualSpend.low().equals(model.minSpend()) || !actualSpend.high().equals(model.maxSpend())) {
            return indeterminatePrep(
                    "Factorized component spend bounds do not match frozen ledger bounds.",
                    causal, rel, config, sConfig);
        }

        // 4. Build candidate specs with exact local truth and delayed-response probabilities
        long wSec = config.waitSeconds();
        long hSec = config.horizonSeconds();
        boolean stage2AfterDeadline = wSec > hSec;

        List<CandSpec> candSpecs = new ArrayList<>(eligibleAssessments.size());
        ResponseModel defRm = config.baseVoiConfig().responseModel();
        for (CandidateAssessment ca : eligibleAssessments) {
            CandidateId cid = ca.candidate();
            Integer compIdx = model.debitToComponent().get(cid.primaryId());
            if (compIdx == null) continue;
            if (cid.kind() == CandidateKind.DUPLICATE_PAIR) {
                Integer comp2 = model.debitToComponent().get(cid.secondaryId());
                if (!compIdx.equals(comp2)) continue;
            }
            Component comp = model.components().get(compIdx);
            boolean[] localTruth = new boolean[comp.size()];
            boolean anyT = false, anyF = false;
            double sumT = 0.0, wT = 0.0, sumF = 0.0, wF = 0.0;
            for (int wi = 0; wi < comp.size(); wi++) {
                boolean t = comp.worlds().get(wi).truth(cid);
                localTruth[wi] = t;
                double pw = comp.priorProbs()[wi];
                double sRs = comp.spends()[wi].doubleValue() / 100.0;
                if (t) { anyT = true; sumT += pw * sRs; wT += pw; }
                else { anyF = true; sumF += pw * sRs; wF += pw; }
            }
            if (!anyT || !anyF) continue; // Already resolved structurally

            double swingRs = Math.abs((wT > 0 ? sumT / wT : 0.0) - (wF > 0 ? sumF / wF : 0.0));
            DelayedCandidateProfile prof = config.candidateOverrides().getOrDefault(
                    cid,
                    new DelayedCandidateProfile(
                            cid,
                            config.defaultStudentLaw(),
                            defRm.truePositiveRate(),
                            defRm.trueNegativeRate(),
                            config.baseVoiConfig().estimateQuestionCostRupees(),
                            config.baseVoiConfig().classificationQuestionCost(),
                            config.baseVoiConfig().alertQuestionCost()));

            DiscreteArrivalLaw sLaw = prof.studentLaw();
            double pS1ByD = sLaw.cdfBySeconds(hSec);
            double pS1ByS2, pS1Silent, pS1LateGivenSilent, pS2ByD;
            if (stage2AfterDeadline) {
                pS1ByS2 = pS1ByD;
                pS1Silent = 1.0 - pS1ByS2;
                pS1LateGivenSilent = 0.0;
                pS2ByD = 0.0;
            } else {
                pS1ByS2 = sLaw.cdfBySeconds(wSec);
                pS1Silent = sLaw.survivalAfterSeconds(wSec);
                if (pS1Silent > 0.0 && hSec > wSec) {
                    pS1LateGivenSilent = sLaw.conditionalCdfByRemainingSeconds(
                            WaitState.noArrivalThrough(wSec), hSec - wSec).orElse(0.0);
                } else {
                    pS1LateGivenSilent = 0.0;
                }
                pS2ByD = sLaw.cdfBySeconds(hSec - wSec);
            }

            candSpecs.add(new CandSpec(
                    candSpecs.size(), cid, ca.status(), compIdx, localTruth, prof,
                    pS1ByS2, pS1Silent, pS1LateGivenSilent, pS2ByD, pS1ByD, swingRs));
        }

        // 5. Build active passive-evidence channels (NO hard cap on channel count!)
        List<CandidateId> candIds = candSpecs.stream().map(c -> c.id).toList();
        List<EvidenceChannel> rawChannels = buildChannelList(effVisible, candIds, config);
        long t0 = config.nowSeconds();
        long t1 = config.stage2Seconds();
        long tD = config.deadlineSeconds();
        long tS2Eff = Math.min(t1, tD);
        long wEff = tS2Eff - t0;

        List<ActiveChannel> activeChannels = new ArrayList<>();
        for (EvidenceChannel ch : rawChannels) {
            if (ch.channelOriginSeconds() > t0) {
                throw new IllegalArgumentException(
                        "Passive channel '" + ch.channelId() + "' origin (" + ch.channelOriginSeconds()
                                + ") is after decision time (" + t0 + ")");
            }
            long e0 = Math.subtractExact(t0, ch.channelOriginSeconds());
            WaitState ws0 = WaitState.noArrivalThrough(e0);
            double p1 = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws0, wEff).orElse(0.0);
            double pD = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws0, hSec).orElse(0.0);
            double p2GivenNot1 = 0.0;
            if (!stage2AfterDeadline && tD > t1) {
                long e1 = Math.subtractExact(t1, ch.channelOriginSeconds());
                p2GivenNot1 = ch.evidenceLaw().conditionalCdfByRemainingSeconds(
                        WaitState.noArrivalThrough(e1), tD - t1).orElse(0.0);
            }
            if (p1 > 0.0 || p2GivenNot1 > 0.0 || pD > 0.0) {
                Map<Integer, List<String>> compDebits = new LinkedHashMap<>();
                for (String txId : ch.coveredTxIds()) {
                    Integer ci = model.debitToComponent().get(txId);
                    if (ci != null) {
                        compDebits.computeIfAbsent(ci, k -> new ArrayList<>()).add(txId);
                    }
                }
                for (List<String> list : compDebits.values()) Collections.sort(list);
                if (!compDebits.isEmpty()) {
                    int[] affComps = new int[compDebits.size()];
                    long[] masks = new long[compDebits.size()];
                    boolean bitmaskOk = true;
                    int pos = 0;
                    for (var entry : compDebits.entrySet()) {
                        int ci = entry.getKey();
                        affComps[pos] = ci;
                        List<String> compSorted = new ArrayList<>(model.components().get(ci).debitIds());
                        Collections.sort(compSorted);
                        if (compSorted.size() > 63) {
                            bitmaskOk = false;
                        } else {
                            long mask = 0L;
                            for (String tx : entry.getValue()) {
                                int bit = Collections.binarySearch(compSorted, tx);
                                if (bit >= 0) mask |= (1L << bit);
                            }
                            masks[pos] = mask;
                        }
                        pos++;
                    }
                    activeChannels.add(new ActiveChannel(
                            activeChannels.size(), ch, Collections.unmodifiableMap(compDebits),
                            affComps, masks, bitmaskOk,
                            p1, p2GivenNot1, pD));
                }
            }
        }

        // 6. Pre-generate deterministic Latin Hypercube Stratified CRN rollout tables
        SplittableRandom rng = new SplittableRandom(sConfig.seed());
        int nC = model.components().size();
        int nCh = activeChannels.size();

        int r1 = sConfig.stage1EvidenceRollouts();
        double[][] s1ChanU = latinHypercube(r1, nCh, rng);
        double[][] s1CompU = latinHypercube(r1, nC, rng);
        List<Stage1Rollout> s1Rollouts = new ArrayList<>(r1);
        for (int r = 0; r < r1; r++) {
            BitSet wMask = new BitSet(nCh);
            for (int e = 0; e < nCh; e++) {
                double p1 = activeChannels.get(e).pStage1;
                if (p1 >= 1.0 || (p1 > 0.0 && s1ChanU[r][e] < p1)) {
                    wMask.set(e);
                }
            }
            s1Rollouts.add(new Stage1Rollout(wMask, s1CompU[r]));
        }

        int rT = sConfig.terminalEvidenceRollouts();
        double[][] termChanU = latinHypercube(rT, nCh, rng);
        double[][] termCompU = latinHypercube(rT, nC, rng);
        List<TerminalRollout> termRollouts = new ArrayList<>(rT);
        for (int r = 0; r < rT; r++) {
            termRollouts.add(new TerminalRollout(termChanU[r], termCompU[r]));
        }

        long spendSeed = rng.nextLong();

        return new Prepared(
                true, "", causal, rel, config, sConfig, model,
                rel.budget(), BigInteger.valueOf(config.baseVoiConfig().futureSpendPaise()),
                config.baseVoiConfig().falseAlertCost(),
                config.baseVoiConfig().missedAlertCost(),
                Collections.unmodifiableList(candSpecs),
                Collections.unmodifiableList(activeChannels),
                Collections.unmodifiableList(s1Rollouts),
                Collections.unmodifiableList(termRollouts),
                spendSeed);
    }

    /** Returns the executable Stage 2 decision rule induced by this scalable solver. */
    public Stage2Policy buildStage2Policy(Prepared prep, Objective obj) {
        return (belief, arrivedChannels, askedS1, status, remBudget) ->
                chooseApproximateStage2(prep, belief, arrivedChannels, askedS1, status, remBudget, obj);
    }

    ScalableObjectivePlan solveObjective(Prepared prep, Objective obj, int budget, int[] outCounts) {
        if (obj == Objective.STRICT_PARENTAL_ALERT) {
            outCounts[0] = 0;
            outCounts[1] = 0;
            return solveStrictAlert(prep);
        }

        BitSet emptyMask = new BitSet(prep.channels.size());
        // Evaluate SKIP over the exact same Stage 1 CRN rollouts (Tower Law coupling) so SKIP,
        // WAIT, and ASK share identical Common Random Numbers and WAIT never violates monotonicity.
        PolicyValue skipVal = expectedOverStage1EvidenceCRN(prep, prep.model.priorBelief(), (b1, wMask) -> {
            double[] se = {0.0};
            double r = terminalRisk(prep, b1, wMask, true, obj, se);
            return PolicyValue.terminal(r, se[0]);
        });

        if (budget <= 0 || prep.candidates.isEmpty()) {
            outCounts[0] = 0;
            outCounts[1] = 0;
            return new ScalableObjectivePlan(
                    obj, true, StageAction.SKIP, Optional.empty(),
                    skipVal.totalLoss, skipVal.terminalRisk, 0.0, 0.0,
                    1.0, 0.0, 0.0, 0.0, 0.0, skipVal.lossStdErr,
                    skipVal.totalLoss, skipVal.totalLoss, List.of(),
                    budget <= 0 ? "[APPROXIMATE] Zero question budget; SKIP."
                            : "[APPROXIMATE] No eligible uncertain candidates; SKIP.");
        }

        // 1. Synergy-preserving candidate shortlist for Stage 1
        ShortlistResult shortlist = selectCandidateShortlist(
                prep, prep.model.priorBelief(), emptyMask, false, -1,
                prep.sConfig.stage1CandidateCap(), obj);
        outCounts[0] = shortlist.indices.size();
        outCounts[1] = shortlist.synergySet.size();

        // 2. WAIT at Stage 1
        PolicyValue waitVal = evalWait(prep, prep.model.priorBelief(), budget, obj);

        // 3. ASK(i) at Stage 1 for each shortlisted candidate i
        List<ScalableActionMetrics> askEvals = new ArrayList<>(shortlist.indices.size());
        int bestAskIdx = -1;
        PolicyValue bestAskVal = null;
        for (int idx : shortlist.indices) {
            PolicyValue v = evalStage1Ask(prep, idx, budget - 1, obj);
            CandSpec c = prep.candidates.get(idx);
            askEvals.add(new ScalableActionMetrics(
                    c.id, v.totalLoss, v.terminalRisk, v.interruptionCost,
                    v.expectedQuestions, v.p0Q, v.p1Q, v.p2Q,
                    v.probFirstOutstandingAtStage2, v.probSecondWhileFirstOutstanding,
                    v.lossStdErr, shortlist.synergySet.contains(idx)));
            if (bestAskVal == null || isBetterAsk(v, c, bestAskVal, prep.candidates.get(bestAskIdx), obj)) {
                bestAskVal = v;
                bestAskIdx = idx;
            }
        }

        // Parsimony tie-breaking identical to DelayedTwoStageOracleEngine
        double minLoss = Math.min(skipVal.totalLoss, waitVal.totalLoss);
        if (bestAskVal != null) minLoss = Math.min(minLoss, bestAskVal.totalLoss);

        if (skipVal.totalLoss <= minLoss + TOL) {
            return new ScalableObjectivePlan(
                    obj, true, StageAction.SKIP, Optional.empty(),
                    skipVal.totalLoss, skipVal.terminalRisk, 0.0, 0.0,
                    1.0, 0.0, 0.0, 0.0, 0.0, skipVal.lossStdErr,
                    skipVal.totalLoss, waitVal.totalLoss, askEvals,
                    String.format(Locale.ROOT,
                            "[APPROXIMATE] SKIP minimizes estimated total loss (%.4f +/- %.4f; WAIT=%.4f).",
                            skipVal.totalLoss, skipVal.lossStdErr, waitVal.totalLoss));
        }

        boolean waitBeatsAsk = bestAskVal == null
                || waitVal.totalLoss < bestAskVal.totalLoss - TOL
                || (Math.abs(waitVal.totalLoss - bestAskVal.totalLoss) <= TOL
                    && waitVal.expectedQuestions < bestAskVal.expectedQuestions - TOL);
        if (waitBeatsAsk) {
            return new ScalableObjectivePlan(
                    obj, true, StageAction.WAIT, Optional.empty(),
                    waitVal.totalLoss, waitVal.terminalRisk, waitVal.interruptionCost,
                    waitVal.expectedQuestions, waitVal.p0Q, waitVal.p1Q, waitVal.p2Q,
                    waitVal.probFirstOutstandingAtStage2, waitVal.probSecondWhileFirstOutstanding,
                    waitVal.lossStdErr, skipVal.totalLoss, waitVal.totalLoss, askEvals,
                    String.format(Locale.ROOT,
                            "[APPROXIMATE] WAIT minimizes estimated total loss (%.4f +/- %.4f vs SKIP=%.4f; E[Q]=%.3f).",
                            waitVal.totalLoss, waitVal.lossStdErr, skipVal.totalLoss, waitVal.expectedQuestions));
        }

        CandidateId chosen = prep.candidates.get(bestAskIdx).id;
        return new ScalableObjectivePlan(
                obj, true, StageAction.ASK, Optional.of(chosen),
                bestAskVal.totalLoss, bestAskVal.terminalRisk, bestAskVal.interruptionCost,
                bestAskVal.expectedQuestions, bestAskVal.p0Q, bestAskVal.p1Q, bestAskVal.p2Q,
                bestAskVal.probFirstOutstandingAtStage2, bestAskVal.probSecondWhileFirstOutstanding,
                bestAskVal.lossStdErr, skipVal.totalLoss, waitVal.totalLoss, askEvals,
                String.format(Locale.ROOT,
                        "[APPROXIMATE] ASK %s minimizes estimated total loss (%.4f +/- %.4f vs WAIT=%.4f, SKIP=%.4f; E[Q]=%.3f).",
                        chosen, bestAskVal.totalLoss, bestAskVal.lossStdErr,
                        waitVal.totalLoss, skipVal.totalLoss, bestAskVal.expectedQuestions));
    }

    private ScalableObjectivePlan solveStrictAlert(Prepared prep) {
        double strictRisk = strictTerminalRisk(prep);
        return new ScalableObjectivePlan(
                Objective.STRICT_PARENTAL_ALERT, true, StageAction.SKIP, Optional.empty(),
                strictRisk, strictRisk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                strictRisk, strictRisk, List.of(),
                "[APPROXIMATE] Strict parental alert safeguard: soft student answers never certify or retract strict alerts; SKIP dominates.");
    }

    PolicyValue evalWait(Prepared prep, FactorizedBelief b0, int remBudget, Objective obj) {
        return expectedOverStage1EvidenceCRN(prep, b0, (b1, wMask) ->
                chooseApproximateStage2WithValue(prep, b1, wMask, -1, OutstandingStatus.NONE, remBudget, obj).bestValue);
    }

    PolicyValue evalStage1Ask(Prepared prep, int candIdx, int remBudgetAfterS1, Objective obj) {
        CandSpec c1 = prep.candidates.get(candIdx);
        double cost1 = c1.cost(obj);
        PolicyValue acc = PolicyValue.zero();

        // Branch 1: Student 1 replies at or before Stage 2
        if (c1.pS1ByStage2 > 0.0) {
            PolicyValue repliedBranch = expectedOverStudentAnswerGivenReply(prep, prep.model.priorBelief(), candIdx, bAfter ->
                    expectedOverStage1EvidenceCRN(prep, bAfter, (b1, wMask) ->
                            chooseApproximateStage2WithValue(
                                    prep, b1, wMask, candIdx, OutstandingStatus.RESOLVED_BY_REPLY, remBudgetAfterS1, obj).bestValue));
            acc = acc.addWeighted(c1.pS1ByStage2, repliedBranch);
        }

        // Branch 2: Student 1 is silent at Stage 2
        if (c1.pS1SilentAtStage2 > 0.0) {
            PolicyValue silentBranch = expectedOverStage1EvidenceCRN(prep, prep.model.priorBelief(), (b1, wMask) -> {
                OutstandingStatus status = isCandidateResolvedInBelief(prep, b1, candIdx)
                        ? OutstandingStatus.RESOLVED_BY_EVIDENCE
                        : OutstandingStatus.PENDING_OUTSTANDING;
                return chooseApproximateStage2WithValue(prep, b1, wMask, candIdx, status, remBudgetAfterS1, obj).bestValue;
            });
            acc = acc.addWeighted(c1.pS1SilentAtStage2, silentBranch);
        }

        return acc.withPrependedQuestion(cost1, false);
    }

    /** Selects the Stage 2 candidate (or -1 for SKIP) using synergy-preserving screening. */
    int chooseApproximateStage2(
            Prepared prep,
            FactorizedBelief b1,
            BitSet wMask,
            int askedS1,
            OutstandingStatus status,
            int remBudget,
            Objective obj) {
        return chooseApproximateStage2WithValue(prep, b1, wMask, askedS1, status, remBudget, obj).bestIdx;
    }

    /**
     * Selects the optimal Stage 2 action and returns its exact {@link PolicyValue} directly,
     * avoiding redundant re-evaluation and applying mathematically exact lower-bound pruning.
     */
    private Stage2Choice chooseApproximateStage2WithValue(
            Prepared prep,
            FactorizedBelief b1,
            BitSet wMask,
            int askedS1,
            OutstandingStatus status,
            int remBudget,
            Objective obj) {
        boolean q1Outstanding = (status == OutstandingStatus.PENDING_OUTSTANDING) && askedS1 >= 0;
        boolean hasLateInfo = q1Outstanding && prep.candidates.get(askedS1).pS1LateGivenSilent > 0.0;
        double p1Late = hasLateInfo ? prep.candidates.get(askedS1).pS1LateGivenSilent : 0.0;

        // Precompute candidate-independent terminal terms once for this Stage 2 state
        double[] seNone = {0.0};
        double rNone = terminalRisk(prep, b1, wMask, true, obj, seNone);
        double rS1Only = 0.0;
        double seS1Only = 0.0;
        if (p1Late > 0.0) {
            PolicyValue pvS1 = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, bA -> {
                double[] se = {0.0};
                return PolicyValue.terminal(terminalRisk(prep, bA, wMask, true, obj, se), se[0]);
            });
            rS1Only = pvS1.terminalRisk;
            seS1Only = pvS1.lossStdErr;
        }
        double skipRisk = p1Late * rS1Only + (1.0 - p1Late) * rNone;
        double skipSe = Math.hypot(p1Late * seS1Only, (1.0 - p1Late) * seNone[0]);
        PolicyValue best = PolicyValue.terminalWithOutstanding(skipRisk, q1Outstanding, skipSe);
        double skipLoss = best.totalLoss;
        if (remBudget <= 0) return new Stage2Choice(-1, best);

        ShortlistResult shortlist = selectCandidateShortlist(
                prep, b1, wMask, true, askedS1, prep.sConfig.stage2CandidateCap(), obj);

        int bestIdx = -1;
        for (int j : shortlist.indices) {
            if (j == askedS1) continue;
            CandSpec c2 = prep.candidates.get(j);
            double cost2 = c2.cost(obj);
            double p2 = c2.pS2ByDeadline;

            // Exact pruning 1: zero reply probability or already resolved in b1 cannot reduce risk
            if (cost2 >= 0.0 && (p2 <= 0.0 || isCandidateResolvedInBelief(prep, b1, j))) {
                continue;
            }
            // Exact pruning 2: terminal risk >= 0 => totalLoss >= cost2 + (1 - p2) * skipRisk
            double lb0 = cost2 + (1.0 - p2) * skipRisk;
            if (lb0 > best.totalLoss + TOL || lb0 >= skipLoss - TOL) {
                continue;
            }

            PolicyValue askJ = evalStage2AskFast(
                    prep, b1, wMask, askedS1, q1Outstanding, p1Late, rNone, seNone[0], rS1Only, seS1Only,
                    j, obj, best.totalLoss, skipLoss);
            if (askJ == null) continue; // Pruned mid-evaluation by exact lower bound

            if (askJ.totalLoss < best.totalLoss - TOL
                    || (bestIdx >= 0
                        && isBetterAsk(askJ, c2, best, prep.candidates.get(bestIdx), obj)
                        && askJ.totalLoss < skipLoss - TOL)) {
                best = askJ;
                bestIdx = j;
            }
        }
        return new Stage2Choice(bestIdx, best);
    }

    private PolicyValue evalStage2AskFast(
            Prepared prep, FactorizedBelief b1, BitSet wMask, int askedS1,
            boolean q1Outstanding, double p1Late, double rNone, double seNone,
            double rS1Only, double seS1Only, int s2CandIdx, Objective obj,
            double bestTotalLoss, double skipLoss) {
        CandSpec c2 = prep.candidates.get(s2CandIdx);
        double cost2 = c2.cost(obj);
        double p2 = c2.pS2ByDeadline;
        double risk = 0.0;
        double seSq = 0.0;

        // Evaluate non-reply terms first (already known in O(1))
        if (p1Late > 0.0 && (1.0 - p2) > 0.0) {
            double w = p1Late * (1.0 - p2);
            risk += w * rS1Only;
            seSq += (w * seS1Only) * (w * seS1Only);
        }
        if ((1.0 - p1Late) > 0.0 && (1.0 - p2) > 0.0) {
            double w = (1.0 - p1Late) * (1.0 - p2);
            risk += w * rNone;
            seSq += (w * seNone) * (w * seNone);
        }
        // Evaluate 2-branch rS2Only before 4-branch rBoth to enable exact mid-evaluation pruning
        if ((1.0 - p1Late) > 0.0 && p2 > 0.0) {
            PolicyValue rS2Only = expectedOverStudentAnswerGivenReply(prep, b1, s2CandIdx, b1AfterS2 -> {
                double[] se = {0.0};
                return PolicyValue.terminal(terminalRisk(prep, b1AfterS2, wMask, true, obj, se), se[0]);
            });
            double w = (1.0 - p1Late) * p2;
            risk += w * rS2Only.terminalRisk;
            seSq += (w * rS2Only.lossStdErr) * (w * rS2Only.lossStdErr);
        }
        // Exact pruning 3: since rBoth >= 0, cost2 + risk is an exact lower bound on totalLoss
        double lb1 = cost2 + risk;
        if (lb1 > bestTotalLoss + TOL || lb1 >= skipLoss - TOL) {
            return null;
        }
        if (p1Late > 0.0 && p2 > 0.0) {
            PolicyValue rBoth = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, b1AfterS1 ->
                    expectedOverStudentAnswerGivenReply(prep, b1AfterS1, s2CandIdx, b1AfterBoth -> {
                        double[] se = {0.0};
                        return PolicyValue.terminal(terminalRisk(prep, b1AfterBoth, wMask, true, obj, se), se[0]);
                    }));
            double w = p1Late * p2;
            risk += w * rBoth.terminalRisk;
            seSq += (w * rBoth.lossStdErr) * (w * rBoth.lossStdErr);
        }
        return PolicyValue.terminalWithOutstanding(risk, q1Outstanding, Math.sqrt(seSq))
                .withPrependedQuestion(cost2, q1Outstanding);
    }

    /**
     * Evaluates a Stage 2 action ({@code s2CandIdx == -1} for SKIP, or {@code j >= 0} for ASK(j)),
     * explicitly separating outstanding status ({@code q1Outstanding}) from remaining
     * pre-deadline information value ({@code hasLatePreDeadlineInfo}).
     */
    PolicyValue evalStage2Action(
            Prepared prep,
            FactorizedBelief b1,
            BitSet wMask,
            int askedS1,
            OutstandingStatus status,
            int s2CandIdx,
            Objective obj) {
        boolean q1Outstanding = (status == OutstandingStatus.PENDING_OUTSTANDING) && askedS1 >= 0;
        boolean hasLatePreDeadlineInfo = q1Outstanding && prep.candidates.get(askedS1).pS1LateGivenSilent > 0.0;
        double p1Late = hasLatePreDeadlineInfo ? prep.candidates.get(askedS1).pS1LateGivenSilent : 0.0;

        if (s2CandIdx < 0) {
            double[] seOut = {0.0};
            double risk = expectedTerminalWithLateS1(prep, b1, wMask, askedS1, p1Late, obj, seOut);
            return PolicyValue.terminalWithOutstanding(risk, q1Outstanding, seOut[0]);
        }

        if (s2CandIdx == askedS1) {
            throw new IllegalStateException("Repeated questioning of candidate " + askedS1 + " is forbidden.");
        }

        CandSpec c2 = prep.candidates.get(s2CandIdx);
        double cost2 = c2.cost(obj);
        double p2 = c2.pS2ByDeadline;

        double risk = 0.0;
        double seSq = 0.0;

        // 1. Both S1 (late) and S2 arrive by D
        if (p1Late > 0.0 && p2 > 0.0) {
            PolicyValue rBoth = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, b1AfterS1 ->
                    expectedOverStudentAnswerGivenReply(prep, b1AfterS1, s2CandIdx, b1AfterBoth -> {
                        double[] se = {0.0};
                        double r = terminalRisk(prep, b1AfterBoth, wMask, true, obj, se);
                        return PolicyValue.terminal(r, se[0]);
                    }));
            double w = p1Late * p2;
            risk += w * rBoth.terminalRisk;
            seSq += (w * rBoth.lossStdErr) * (w * rBoth.lossStdErr);
        }
        // 2. Only S1 (late) arrives by D
        if (p1Late > 0.0 && (1.0 - p2) > 0.0) {
            PolicyValue rS1Only = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, b1AfterS1 -> {
                double[] se = {0.0};
                double r = terminalRisk(prep, b1AfterS1, wMask, true, obj, se);
                return PolicyValue.terminal(r, se[0]);
            });
            double w = p1Late * (1.0 - p2);
            risk += w * rS1Only.terminalRisk;
            seSq += (w * rS1Only.lossStdErr) * (w * rS1Only.lossStdErr);
        }
        // 3. Only S2 arrives by D
        if ((1.0 - p1Late) > 0.0 && p2 > 0.0) {
            PolicyValue rS2Only = expectedOverStudentAnswerGivenReply(prep, b1, s2CandIdx, b1AfterS2 -> {
                double[] se = {0.0};
                double r = terminalRisk(prep, b1AfterS2, wMask, true, obj, se);
                return PolicyValue.terminal(r, se[0]);
            });
            double w = (1.0 - p1Late) * p2;
            risk += w * rS2Only.terminalRisk;
            seSq += (w * rS2Only.lossStdErr) * (w * rS2Only.lossStdErr);
        }
        // 4. Neither arrives by D
        if ((1.0 - p1Late) > 0.0 && (1.0 - p2) > 0.0) {
            double[] se = {0.0};
            double rNone = terminalRisk(prep, b1, wMask, true, obj, se);
            double w = (1.0 - p1Late) * (1.0 - p2);
            risk += w * rNone;
            seSq += (w * se[0]) * (w * se[0]);
        }

        return PolicyValue.terminalWithOutstanding(risk, q1Outstanding, Math.sqrt(seSq))
                .withPrependedQuestion(cost2, q1Outstanding);
    }

    /** Evaluates myopic 1-step ASK(candIdx) at Stage 1 under the factorized approximation. */
    PolicyValue evalMyopicStage1Ask(Prepared prep, int candIdx, Objective obj) {
        BitSet empty = new BitSet(prep.channels.size());
        CandSpec c = prep.candidates.get(candIdx);
        double cost = c.cost(obj);
        double pArr = c.pS1ByDeadline;
        double risk = 0.0;
        if (pArr > 0.0) {
            risk += pArr * expectedOverStudentAnswerGivenReply(prep, prep.model.priorBelief(), candIdx, bAfter -> {
                double[] se = {0.0};
                return PolicyValue.terminal(terminalRisk(prep, bAfter, empty, false, obj, se), se[0]);
            }).terminalRisk;
        }
        if (1.0 - pArr > 0.0) {
            double[] se = {0.0};
            risk += (1.0 - pArr) * terminalRisk(prep, prep.model.priorBelief(), empty, false, obj, se);
        }
        return PolicyValue.terminal(risk, 0.0).withPrependedQuestion(cost, false);
    }

    private double expectedTerminalWithLateS1(
            Prepared prep, FactorizedBelief b1, BitSet wMask, int askedS1, double p1Late,
            Objective obj, double[] seOut) {
        double risk = 0.0;
        double seSq = 0.0;
        if (p1Late > 0.0) {
            PolicyValue pv = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, bAfter -> {
                double[] se = {0.0};
                return PolicyValue.terminal(terminalRisk(prep, bAfter, wMask, true, obj, se), se[0]);
            });
            risk += p1Late * pv.terminalRisk;
            seSq += (p1Late * pv.lossStdErr) * (p1Late * pv.lossStdErr);
        }
        if (1.0 - p1Late > 0.0) {
            double[] se = {0.0};
            double r = terminalRisk(prep, b1, wMask, true, obj, se);
            risk += (1.0 - p1Late) * r;
            seSq += ((1.0 - p1Late) * se[0]) * ((1.0 - p1Late) * se[0]);
        }
        seOut[0] = Math.sqrt(seSq);
        return risk;
    }

    /**
     * Synergy-preserving candidate screening.
     *
     * <p>When {@code available <= cap}, returns all candidates (zero pruning).
     * When {@code available > cap}, selects a union of:
     * <ol>
     *   <li>Top individual delayed-EVSI candidates (standard myopic signal); and</li>
     *   <li>Synergy-potential candidates: candidates that may have <b>zero</b> individual
     *       EVSI but remain structurally unresolved, have {@code CURRENTLY_RELEVANT} or
     *       {@code POTENTIALLY_RELEVANT} status, and have large spend swing or threshold-crossing
     *       synergy potential, with component diversity so correlated duplicate components are
     *       never starved.</li>
     * </ol>
     */
    record ShortlistResult(List<Integer> indices, Set<Integer> synergySet) {}

    ShortlistResult selectCandidateShortlist(
            Prepared prep,
            FactorizedBelief belief,
            BitSet wMask,
            boolean atStage2,
            int excludeIdx,
            int cap,
            Objective obj) {
        List<Integer> available = new ArrayList<>();
        for (int i = 0; i < prep.candidates.size(); i++) {
            if (i == excludeIdx) continue;
            available.add(i);
        }
        if (available.size() <= cap) {
            return new ShortlistResult(available, Set.of());
        }

        // Compute fast 1-step immediate risk reduction (without passive evidence rollout fanout)
        double baseRisk = bayesRisk(prep, belief, obj);
        double[] myopicGain = new double[prep.candidates.size()];
        double[] synergyScore = new double[prep.candidates.size()];

        for (int i : available) {
            CandSpec c = prep.candidates.get(i);
            boolean resolved = isCandidateResolvedInBelief(prep, belief, i);
            double pArr = atStage2 ? c.pS2ByDeadline : c.pS1ByDeadline;
            if (resolved || pArr <= 0.0) {
                myopicGain[i] = -c.cost(obj);
                synergyScore[i] = -1.0;
                continue;
            }
            // Fast 1-step Bayes risk under current factorized belief
            PolicyValue post = expectedOverStudentAnswerGivenReply(prep, belief, i, bAfter ->
                    PolicyValue.terminal(bayesRisk(prep, bAfter, obj), 0.0));
            double grossEvsi = Math.max(0.0, baseRisk - post.terminalRisk);
            myopicGain[i] = pArr * grossEvsi - c.cost(obj);

            // Synergy score: preserves zero-individual-EVSI candidates that have real spend swing,
            // decision relevance, and reply probability!
            double relBoost = switch (c.relevanceStatus) {
                case CURRENTLY_RELEVANT -> 3.0;
                case POTENTIALLY_RELEVANT -> 2.0;
                case IRRELEVANT -> 0.5;
                case INDETERMINATE -> 0.0;
            };
            double effectiveInfoPower = Math.abs(c.profile.sensitivity() + c.profile.specificity() - 1.0);
            double costNorm = Math.max(0.01, c.cost(obj));
            synergyScore[i] = relBoost * pArr * effectiveInfoPower * (c.localSpendSwingRupees + 1.0) / Math.sqrt(costNorm);
        }

        int myopicQuota = Math.max(1, (cap + 1) / 2);
        List<Integer> byMyopic = new ArrayList<>(available);
        byMyopic.sort((a, b) -> {
            int cmp = Double.compare(myopicGain[b], myopicGain[a]);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });

        LinkedHashSet<Integer> chosen = new LinkedHashSet<>();
        Set<Integer> coveredComps = new HashSet<>();
        for (int i = 0; i < byMyopic.size() && chosen.size() < myopicQuota; i++) {
            int idx = byMyopic.get(i);
            chosen.add(idx);
            coveredComps.add(prep.candidates.get(idx).compIdx);
        }

        // Fill remaining slots with highest synergy-score candidates, prioritizing uncovered components first
        List<Integer> remaining = new ArrayList<>();
        for (int idx : available) {
            if (!chosen.contains(idx)) remaining.add(idx);
        }
        remaining.sort((a, b) -> {
            boolean aNewComp = !coveredComps.contains(prep.candidates.get(a).compIdx);
            boolean bNewComp = !coveredComps.contains(prep.candidates.get(b).compIdx);
            if (aNewComp != bNewComp) return aNewComp ? -1 : 1;
            int cmp = Double.compare(synergyScore[b], synergyScore[a]);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });

        Set<Integer> synergySet = new LinkedHashSet<>();
        for (int idx : remaining) {
            if (chosen.size() >= cap) break;
            chosen.add(idx);
            coveredComps.add(prep.candidates.get(idx).compIdx);
            if (myopicGain[idx] <= TOL) {
                synergySet.add(idx);
            }
        }

        List<Integer> ordered = new ArrayList<>(chosen);
        Collections.sort(ordered);
        return new ShortlistResult(ordered, synergySet);
    }

    /** Checks whether candidate {@code candIdx} has constant truth in its component's posterior. */
    boolean isCandidateResolvedInBelief(Prepared prep, FactorizedBelief belief, int candIdx) {
        CandSpec c = prep.candidates.get(candIdx);
        double[] cp = belief.probs(c.compIdx);
        boolean[] truth = c.localTruth;
        boolean seenT = false, seenF = false;
        for (int wi = 0; wi < cp.length; wi++) {
            if (cp[wi] > 0.0) {
                if (truth[wi]) seenT = true;
                else seenF = true;
                if (seenT && seenF) return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    interface BeliefConsumer {
        PolicyValue eval(FactorizedBelief posterior);
    }

    @FunctionalInterface
    interface Stage1EvidenceConsumer {
        PolicyValue eval(FactorizedBelief posterior, BitSet wMask);
    }

    /**
     * CRN Sample-Average Approximation over Stage 1 passive evidence arrivals in $(t_0, \min(t_1, D)]$.
     *
     * <p>When no active channel has $p_{\text{stage1}} > 0$, executes once deterministically with
     * zero sampling overhead. Otherwise averages over {@code prep.stage1Rollouts} using Common
     * Random Numbers and exact per-component signature conditioning (zero particle degeneracy).
     */
    PolicyValue expectedOverStage1EvidenceCRN(
            Prepared prep, FactorizedBelief belief, Stage1EvidenceConsumer consumer) {
        boolean anyS1Channel = false;
        for (ActiveChannel ch : prep.channels) {
            if (ch.pStage1 > 0.0) { anyS1Channel = true; break; }
        }
        if (!anyS1Channel) {
            return consumer.eval(belief, new BitSet(prep.channels.size()));
        }

        prep.usedEvidenceSampling[0] = true;
        int R = prep.stage1Rollouts.size();
        double invR = 1.0 / R;
        PolicyValue acc = PolicyValue.zero();
        double[] rolloutLosses = new double[R];

        for (int r = 0; r < R; r++) {
            Stage1Rollout ro = prep.stage1Rollouts.get(r);
            FactorizedBelief cond = conditionOnEvidenceMask(prep, belief, ro.wMask, ro.compSignatureU);
            PolicyValue pv = consumer.eval(cond, ro.wMask);
            rolloutLosses[r] = pv.totalLoss;
            acc = acc.addWeighted(invR, pv);
        }

        double se = sampleStdErr(rolloutLosses, acc.totalLoss);
        return acc.withStdErr(se);
    }

    /**
     * Exact marginalization over realized student reply $y \in \{\text{YES}, \text{NO}\}$
     * GIVEN that a reply arrived, updating ONLY the candidate's own component in $O(|W_c|)$.
     */
    PolicyValue expectedOverStudentAnswerGivenReply(
            Prepared prep, FactorizedBelief belief, int candIdx, BeliefConsumer consumer) {
        CandSpec cand = prep.candidates.get(candIdx);
        double sens = cand.profile.sensitivity();
        double spec = cand.profile.specificity();
        boolean[] truth = cand.localTruth;
        double[] cp = belief.probs(cand.compIdx);
        int nW = cp.length;

        PolicyValue total = PolicyValue.zero();

        // Outcome YES
        double pYes = 0.0;
        double[] bYes = new double[nW];
        for (int wi = 0; wi < nW; wi++) {
            double bw = cp[wi];
            if (bw <= 0.0) continue;
            double unnorm = bw * (truth[wi] ? sens : (1.0 - spec));
            bYes[wi] = unnorm;
            pYes += unnorm;
        }
        if (pYes > 0.0) {
            for (int wi = 0; wi < nW; wi++) bYes[wi] /= pYes;
            total = total.addWeighted(pYes, consumer.eval(belief.withComponent(cand.compIdx, bYes)));
        }

        // Outcome NO
        double pNo = 0.0;
        double[] bNo = new double[nW];
        for (int wi = 0; wi < nW; wi++) {
            double bw = cp[wi];
            if (bw <= 0.0) continue;
            double unnorm = bw * (truth[wi] ? (1.0 - sens) : spec);
            bNo[wi] = unnorm;
            pNo += unnorm;
        }
        if (pNo > 0.0) {
            for (int wi = 0; wi < nW; wi++) bNo[wi] /= pNo;
            total = total.addWeighted(pNo, consumer.eval(belief.withComponent(cand.compIdx, bNo)));
        }

        return total;
    }

    /**
     * Approximate expected terminal Bayes risk at deadline $D$ given factorized belief
     * {@code belief} and already-arrived channel mask {@code wMask}.
     */
    double terminalRisk(
            Prepared prep, FactorizedBelief belief, BitSet wMask, boolean atStage2,
            Objective obj, double[] seOut) {
        boolean anyRemChannel = false;
        int nCh = prep.channels.size();
        for (int c = 0; c < nCh; c++) {
            if (atStage2 && wMask.get(c)) continue;
            ActiveChannel ch = prep.channels.get(c);
            double pArr = atStage2 ? ch.pStage2GivenNot1 : ch.pDeadline;
            if (pArr > 0.0) { anyRemChannel = true; break; }
        }
        if (!anyRemChannel) {
            seOut[0] = 0.0;
            return bayesRisk(prep, belief, obj);
        }

        prep.usedEvidenceSampling[0] = true;
        TerminalKey tKey = null;
        if (prep.terminalRiskCache != null) {
            tKey = new TerminalKey(belief, wMask, atStage2, obj);
            double[] cached = prep.terminalRiskCache.get(tKey);
            if (cached != null) {
                seOut[0] = cached[1];
                return cached[0];
            }
        }

        int R = prep.terminalRollouts.size();
        double[] vals = new double[R];
        double sum = 0.0;
        double baseRiskCached = Double.NaN;
        BitSet newArrivals = new BitSet(nCh);

        for (int r = 0; r < R; r++) {
            TerminalRollout ro = prep.terminalRollouts.get(r);
            newArrivals.clear();
            for (int c = 0; c < nCh; c++) {
                if (atStage2 && wMask.get(c)) continue;
                ActiveChannel ch = prep.channels.get(c);
                double pArr = atStage2 ? ch.pStage2GivenNot1 : ch.pDeadline;
                if (pArr >= 1.0 || (pArr > 0.0 && ro.chanArrivalU[c] < pArr)) {
                    newArrivals.set(c);
                }
            }
            double risk;
            if (newArrivals.isEmpty()) {
                if (Double.isNaN(baseRiskCached)) {
                    baseRiskCached = bayesRisk(prep, belief, obj);
                }
                risk = baseRiskCached;
            } else {
                FactorizedBelief cond = conditionOnEvidenceMask(prep, belief, newArrivals, ro.compSignatureU);
                risk = (cond == belief)
                        ? (Double.isNaN(baseRiskCached) ? (baseRiskCached = bayesRisk(prep, belief, obj)) : baseRiskCached)
                        : bayesRisk(prep, cond, obj);
            }
            vals[r] = risk;
            sum += risk;
        }
        double mean = sum / R;
        double se = sampleStdErr(vals, mean);
        seOut[0] = se;
        if (tKey != null) {
            if (prep.terminalRiskCache.size() >= MAX_TERMINAL_CACHE) {
                prep.terminalRiskCache.clear();
            }
            prep.terminalRiskCache.put(tKey, new double[]{mean, se});
        }
        return mean;
    }

    /**
     * Conditions factorized belief {@code belief} on the arrival of passive-evidence channels
     * in {@code mask}, sampling one realized canonical evidence signature per affected component
     * using CRN draws {@code compSignatureU}.
     */
    FactorizedBelief conditionOnEvidenceMask(
            Prepared prep, FactorizedBelief belief, BitSet mask, double[] compSignatureU) {
        if (mask.isEmpty()) return belief;

        int nC = prep.model.components().size();
        boolean allFast = true;
        long[] compMasks = new long[nC];
        int touchedCount = 0;
        for (int e = mask.nextSetBit(0); e >= 0; e = mask.nextSetBit(e + 1)) {
            ActiveChannel ch = prep.channels.get(e);
            if (!ch.fastBitmaskOk) {
                allFast = false;
                break;
            }
            int[] aff = ch.affectedComps;
            long[] dm = ch.compDebitMasks;
            for (int i = 0; i < aff.length; i++) {
                int ci = aff[i];
                if (compMasks[ci] == 0L && dm[i] != 0L) touchedCount++;
                compMasks[ci] |= dm[i];
            }
        }
        if (!allFast) {
            return conditionOnEvidenceMaskSlow(prep, belief, mask, compSignatureU);
        }
        if (touchedCount == 0) return belief;

        double[][] nextComps = null;
        for (int compIdx = 0; compIdx < nC; compIdx++) {
            long debitMask = compMasks[compIdx];
            if (debitMask == 0L) continue;

            double[] cp = belief.probs(compIdx);
            int nW = cp.length;
            if (nW <= 1) continue;

            CanonicalSig cs = getOrComputeCanonicalSig(prep, compIdx, debitMask);
            int[] canonSig = cs.worldSig;
            int numCanon = cs.numSigs;
            if (numCanon <= 1) continue;

            // Preserve exact first-active-world signature group ordering using primitive arrays
            int[] activeOrder = new int[numCanon];
            double[] groupMass = new double[numCanon];
            int activeCount = 0;
            for (int wi = 0; wi < nW; wi++) {
                double p = cp[wi];
                if (p <= 0.0) continue;
                int sg = canonSig[wi];
                if (groupMass[sg] == 0.0) activeOrder[activeCount++] = sg;
                groupMass[sg] += p;
            }
            if (activeCount <= 1) continue;

            double u = compSignatureU[compIdx];
            int chosenSig = activeOrder[activeCount - 1];
            double acc = 0.0;
            for (int k = 0; k < activeCount; k++) {
                int sg = activeOrder[k];
                acc += groupMass[sg];
                if (u <= acc) {
                    chosenSig = sg;
                    break;
                }
            }
            double gm = groupMass[chosenSig];
            if (gm <= 0.0) continue;

            double[] cond = new double[nW];
            for (int wi = 0; wi < nW; wi++) {
                if (canonSig[wi] == chosenSig && cp[wi] > 0.0) {
                    cond[wi] = cp[wi] / gm;
                }
            }
            if (nextComps == null) {
                nextComps = new double[nC][];
                for (int c = 0; c < nC; c++) nextComps[c] = belief.probs(c);
            }
            nextComps[compIdx] = cond;
        }
        return nextComps == null ? belief : new FactorizedBelief(nextComps);
    }

    private static CanonicalSig getOrComputeCanonicalSig(Prepared prep, int compIdx, long debitMask) {
        Map<Long, CanonicalSig> cache = prep.compSigCaches.get(compIdx);
        CanonicalSig existing = cache.get(debitMask);
        if (existing != null) return existing;

        Component comp = prep.model.components().get(compIdx);
        List<String> allDebits = prep.compDebitList.get(compIdx);
        List<String> sortedDebits = new ArrayList<>(Long.bitCount(debitMask));
        for (int b = 0; b < allDebits.size(); b++) {
            if ((debitMask & (1L << b)) != 0L) sortedDebits.add(allDebits.get(b));
        }

        int nW = comp.size();
        Map<List<Integer>, Integer> sigToId = new HashMap<>(nW * 2);
        int[] worldSig = new int[nW];
        for (int wi = 0; wi < nW; wi++) {
            List<Integer> sig = comp.worlds().get(wi).evidenceSignature(sortedDebits);
            worldSig[wi] = sigToId.computeIfAbsent(sig, s -> sigToId.size());
        }
        CanonicalSig created = new CanonicalSig(worldSig, sigToId.size());
        cache.put(debitMask, created);
        return created;
    }

    private FactorizedBelief conditionOnEvidenceMaskSlow(
            Prepared prep, FactorizedBelief belief, BitSet mask, double[] compSignatureU) {
        Map<Integer, Set<String>> revealedByComp = new LinkedHashMap<>();
        for (int e = mask.nextSetBit(0); e >= 0; e = mask.nextSetBit(e + 1)) {
            ActiveChannel ch = prep.channels.get(e);
            for (var entry : ch.compToSortedDebits.entrySet()) {
                revealedByComp.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>())
                        .addAll(entry.getValue());
            }
        }
        if (revealedByComp.isEmpty()) return belief;

        Map<Integer, double[]> updates = new HashMap<>(revealedByComp.size() * 2);
        for (var entry : revealedByComp.entrySet()) {
            int compIdx = entry.getKey();
            Component comp = prep.model.components().get(compIdx);
            double[] cp = belief.probs(compIdx);
            List<String> sortedDebits = new ArrayList<>(entry.getValue());
            Collections.sort(sortedDebits);

            Map<List<Integer>, Integer> sigToGroup = new LinkedHashMap<>();
            int[] worldGroup = new int[comp.size()];
            for (int wi = 0; wi < comp.size(); wi++) {
                if (cp[wi] <= 0.0) {
                    worldGroup[wi] = -1;
                    continue;
                }
                List<Integer> sig = comp.worlds().get(wi).evidenceSignature(sortedDebits);
                int gid = sigToGroup.computeIfAbsent(sig, s -> sigToGroup.size());
                worldGroup[wi] = gid;
            }
            int numGroups = sigToGroup.size();
            if (numGroups <= 1) continue;

            double[] groupMass = new double[numGroups];
            for (int wi = 0; wi < comp.size(); wi++) {
                int g = worldGroup[wi];
                if (g >= 0) groupMass[g] += cp[wi];
            }

            double u = compSignatureU[compIdx];
            int chosenG = numGroups - 1;
            double acc = 0.0;
            for (int g = 0; g < numGroups; g++) {
                acc += groupMass[g];
                if (u <= acc) {
                    chosenG = g;
                    break;
                }
            }
            double gm = groupMass[chosenG];
            if (gm <= 0.0) continue;

            double[] cond = new double[comp.size()];
            for (int wi = 0; wi < comp.size(); wi++) {
                if (worldGroup[wi] == chosenG) {
                    cond[wi] = cp[wi] / gm;
                }
            }
            updates.put(compIdx, cond);
        }
        return belief.withComponents(updates);
    }

    /**
     * Computes Bayes-optimal terminal risk under factorized posterior {@code belief}.
     * Memoizes both {@code PROVISIONAL_ESTIMATE} and {@code PROVISIONAL_CLASSIFICATION} risks
     * jointly per unique {@link FactorizedBelief} using primitive {@code long[]} merge-convolution.
     */
    double bayesRisk(Prepared prep, FactorizedBelief belief, Objective obj) {
        if (obj == Objective.STRICT_PARENTAL_ALERT) {
            return strictTerminalRisk(prep);
        }
        if (prep.bayesRiskCache != null) {
            double[] cached = prep.bayesRiskCache.get(belief);
            if (cached != null) {
                return obj == Objective.PROVISIONAL_ESTIMATE ? cached[0] : cached[1];
            }
        }

        double estRisk;
        double clsRisk;
        SplittableRandom spendRng = new SplittableRandom(prep.spendRngBaseSeed);
        if (prep.fastLongRiskOk) {
            LongSpendDistribution lsd = FactorizedWorldModel.totalSpendDistributionLong(
                    prep.compSpendsLong, belief,
                    prep.sConfig.maxExactSpendSupport(),
                    prep.sConfig.spendSamplesPerEval(),
                    spendRng);
            if (lsd.sampled()) prep.usedSpendSampling[0] = true;
            estRisk = estimateL1RiskRupeesLong(lsd);
            clsRisk = classificationRiskLong(prep, lsd);
        } else {
            SpendDistribution sd = FactorizedWorldModel.totalSpendDistribution(
                    prep.model.components(), belief,
                    prep.sConfig.maxExactSpendSupport(),
                    prep.sConfig.spendSamplesPerEval(),
                    spendRng);
            if (sd.sampled()) prep.usedSpendSampling[0] = true;
            estRisk = estimateL1RiskRupees(sd);
            clsRisk = classificationRisk(prep, sd);
        }

        if (prep.bayesRiskCache != null) {
            if (prep.bayesRiskCache.size() >= MAX_BAYES_CACHE) {
                prep.bayesRiskCache.clear();
            }
            prep.bayesRiskCache.put(belief, new double[]{estRisk, clsRisk});
        }
        return obj == Objective.PROVISIONAL_ESTIMATE ? estRisk : clsRisk;
    }

    private static double estimateL1RiskRupeesLong(LongSpendDistribution lsd) {
        long[] spends = lsd.sortedSpends();
        double[] probs = lsd.probs();
        int n = lsd.length();
        if (n <= 1) return 0.0;

        double cum = 0.0;
        long median = spends[n - 1];
        for (int i = 0; i < n; i++) {
            cum += probs[i];
            if (cum >= 0.5 - 1e-12) {
                median = spends[i];
                break;
            }
        }
        double riskPaise = 0.0;
        for (int i = 0; i < n; i++) {
            long diff = spends[i] - median;
            riskPaise += probs[i] * (diff >= 0L ? (double) diff : (double) (-diff));
        }
        return riskPaise / 100.0;
    }

    private static double classificationRiskLong(Prepared prep, LongSpendDistribution lsd) {
        long[] spends = lsd.sortedSpends();
        double[] probs = lsd.probs();
        int n = lsd.length();
        long fut = prep.futureSpendLong;
        long bud = prep.budgetPaise;
        long th80 = prep.threshold80Paise;
        double p0 = 0.0, p1 = 0.0, p2 = 0.0;
        for (int i = 0; i < n; i++) {
            long total = spends[i] + fut;
            if (total >= bud) p2 += probs[i];
            else if (total >= th80) p1 += probs[i];
            else p0 += probs[i];
        }
        double cFp = prep.cFalsePos;
        double cFn = prep.cFalseNeg;
        double l0 = (p1 + p2) * cFn;
        double l1 = p0 * cFp + p2 * cFn;
        double l2 = (p0 + p1) * cFp;
        return Math.min(l0, Math.min(l1, l2));
    }

    private static double estimateL1RiskRupees(SpendDistribution sd) {
        BigInteger[] spends = sd.sortedSpends();
        double[] probs = sd.probs();
        int n = spends.length;
        if (n <= 1) return 0.0;

        double cum = 0.0;
        BigInteger median = spends[n - 1];
        for (int i = 0; i < n; i++) {
            cum += probs[i];
            if (cum >= 0.5 - 1e-12) {
                median = spends[i];
                break;
            }
        }
        double riskPaise = 0.0;
        for (int i = 0; i < n; i++) {
            riskPaise += probs[i] * spends[i].subtract(median).abs().doubleValue();
        }
        return riskPaise / 100.0;
    }

    private static double classificationRisk(Prepared prep, SpendDistribution sd) {
        BigInteger[] spends = sd.sortedSpends();
        double[] probs = sd.probs();
        double[] pBand = new double[3];
        for (int i = 0; i < spends.length; i++) {
            int lvl = ledger.Model.level(spends[i].add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
            int band = lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0);
            pBand[band] += probs[i];
        }
        double best = Double.POSITIVE_INFINITY;
        for (int pred = 0; pred < 3; pred++) {
            double loss = 0.0;
            for (int actual = 0; actual < 3; actual++) {
                if (pred > actual) loss += pBand[actual] * prep.cFalsePos;
                else if (pred < actual) loss += pBand[actual] * prep.cFalseNeg;
            }
            if (loss < best) best = loss;
        }
        return best;
    }

    private double strictTerminalRisk(Prepared prep) {
        SplittableRandom spendRng = new SplittableRandom(prep.spendRngBaseSeed);
        SpendDistribution sd = FactorizedWorldModel.totalSpendDistribution(
                prep.model.components(), prep.model.priorBelief(),
                prep.sConfig.maxExactSpendSupport(),
                prep.sConfig.spendSamplesPerEval(),
                spendRng);
        if (sd.sampled()) prep.usedSpendSampling[0] = true;

        BigInteger[] spends = sd.sortedSpends();
        double[] probs = sd.probs();
        double[] pBand = new double[3];
        for (int i = 0; i < spends.length; i++) {
            int lvl = ledger.Model.level(spends[i].add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
            int band = lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0);
            pBand[band] += probs[i];
        }
        int minLvl = ledger.Model.level(prep.model.minSpend().add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
        int minBand = minLvl >= 100 ? 2 : (minLvl >= 80 ? 1 : 0);

        double loss = 0.0;
        for (int actual = 0; actual < 3; actual++) {
            if (minBand > actual) loss += pBand[actual] * prep.cFalsePos;
            else if (minBand < actual) loss += pBand[actual] * prep.cFalseNeg;
        }
        return loss;
    }

    static boolean isBetterAsk(
            PolicyValue a, CandSpec ca, PolicyValue b, CandSpec cb, Objective obj) {
        if (a.totalLoss < b.totalLoss - TOL) return true;
        if (a.totalLoss > b.totalLoss + TOL) return false;
        if (a.expectedQuestions < b.expectedQuestions - TOL) return true;
        if (a.expectedQuestions > b.expectedQuestions + TOL) return false;
        if (ca.cost(obj) < cb.cost(obj) - TOL) return true;
        if (ca.cost(obj) > cb.cost(obj) + TOL) return false;
        return ca.id.toString().compareTo(cb.id.toString()) < 0;
    }

    private static double[][] latinHypercube(int rows, int cols, SplittableRandom rng) {
        double[][] mat = new double[rows][cols];
        for (int c = 0; c < cols; c++) {
            double[] col = new double[rows];
            for (int r = 0; r < rows; r++) {
                col[r] = (r + rng.nextDouble()) / rows;
            }
            for (int r = rows - 1; r > 0; r--) {
                int j = rng.nextInt(r + 1);
                double tmp = col[r];
                col[r] = col[j];
                col[j] = tmp;
            }
            for (int r = 0; r < rows; r++) {
                mat[r][c] = col[r];
            }
        }
        return mat;
    }

    private static double sampleStdErr(double[] vals, double mean) {
        int n = vals.length;
        if (n <= 1) return 0.0;
        double sumSq = 0.0;
        for (double v : vals) {
            double d = v - mean;
            sumSq += d * d;
        }
        double variance = sumSq / (n - 1);
        return Math.sqrt(variance / n);
    }

    private static List<EvidenceChannel> buildChannelList(
            Prefix effVisible, List<CandidateId> candIds, DelayedTwoStageConfig config) {
        if (!config.channels().isEmpty()) {
            return config.channels();
        }
        Map<String, Long> seenAt = new LinkedHashMap<>();
        for (Event e : effVisible.events()) {
            if (e instanceof Debit d) {
                seenAt.putIfAbsent(d.id(), d.seen());
            }
        }
        Set<String> txIds = new LinkedHashSet<>();
        for (CandidateId cid : candIds) {
            txIds.add(cid.primaryId());
            if (cid.kind() == CandidateKind.DUPLICATE_PAIR && !cid.secondaryId().isEmpty()) {
                txIds.add(cid.secondaryId());
            }
        }
        List<EvidenceChannel> out = new ArrayList<>();
        for (String txId : txIds) {
            long origin = config.clockMode() == ClockMode.RELATIVE_SIMULATION
                    ? Math.max(0L, seenAt.getOrDefault(txId, config.simulationEpochOriginSeconds())
                            - config.simulationEpochOriginSeconds())
                    : seenAt.getOrDefault(txId, config.nowSeconds());
            if (origin > config.nowSeconds()) origin = config.nowSeconds();
            out.add(new EvidenceChannel("ev:" + txId, Set.of(txId), config.defaultEvidenceLaw(), origin));
        }
        return out;
    }

    private static VoiConfig unitReplyConfig(VoiConfig base) {
        return new VoiConfig(
                base.priorKind(),
                base.weakErrorPenalty(),
                base.answerDisagreementPenalty(),
                new ResponseModel(1.0, base.responseModel().truePositiveRate(), base.responseModel().trueNegativeRate()),
                base.futureSpendPaise(),
                base.falseAlertCost(),
                base.missedAlertCost(),
                base.estimateQuestionCostRupees(),
                base.classificationQuestionCost(),
                base.alertQuestionCost());
    }

    private static long usedMemoryBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    private static long estimateStructuralMemoryBytes(Prepared prep) {
        long bytes = 0L;
        for (Component c : prep.model.components()) {
            bytes += c.size() * 64L;
        }
        bytes += (long) prep.stage1Rollouts.size() * (prep.model.components().size() * 8L + 32L);
        bytes += (long) prep.terminalRollouts.size() * ((prep.channels.size() + prep.model.components().size()) * 8L + 32L);
        bytes += (long) prep.sConfig.spendSamplesPerEval() * 32L;
        return bytes;
    }

    private static Prepared indeterminatePrep(
            String reason, CausalResolution causal, RelevanceReport rel,
            DelayedTwoStageConfig config, ScalableConfig sConfig) {
        return new Prepared(
                false, reason, causal, rel, config, sConfig, null,
                0L, BigInteger.ZERO, 1.0, 1.0,
                List.of(), List.of(), List.of(), List.of(), 0L);
    }

    private static ScalableDecision indeterminateDecision(Prepared prep, long elapsedNanos, long memBytes) {
        ApproximationMetadata meta = new ApproximationMetadata(
                true, ApproximationStrategy.FACTORIZED_CRN_SAA_DP,
                prep.sConfig.seed(), BigInteger.ZERO, 0, 0, 0, 0, 0, 0,
                false, false, elapsedNanos, memBytes);
        ScalableObjectivePlan est = indeterminatePlan(Objective.PROVISIONAL_ESTIMATE, prep.indeterminacyReason);
        ScalableObjectivePlan cls = indeterminatePlan(Objective.PROVISIONAL_CLASSIFICATION, prep.indeterminacyReason);
        ScalableObjectivePlan strict = indeterminatePlan(Objective.STRICT_PARENTAL_ALERT, prep.indeterminacyReason);
        return new ScalableDecision(
                false, prep.indeterminacyReason, prep.causal, prep.relevance, meta, est, cls, strict);
    }

    private static ScalableObjectivePlan indeterminatePlan(Objective obj, String reason) {
        return new ScalableObjectivePlan(
                obj, true, StageAction.SKIP, Optional.empty(),
                Double.NaN, Double.NaN, 0.0, 0.0,
                1.0, 0.0, 0.0, 0.0, 0.0, Double.NaN,
                Double.NaN, Double.NaN, List.of(),
                "[APPROXIMATE] INDETERMINATE: " + reason);
    }
}
