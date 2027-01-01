package twostage;

import static ledger.Model.*;
import relevance.RelevanceModel.*;
import scheduler.AskWaitSkipModel.*;
import scheduler.CausalPrefixResolver;
import timing.*;
import timing.TimingModel.*;
import twostage.TwoStageModel.*;
import twostage.TwoStageWorldSnapshot.*;
import voi.*;
import voi.VoiModel.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/**
 * Exact finite-horizon backward-induction oracle for two-stage sequential transaction questioning
 * with a limited question budget ({@code maxQuestions in {0, 1, 2}}).
 *
 * <p>Solves the exact two-stage dynamic program over:
 * <ul>
 *   <li>Stage 1 ({@code t0 = now}): {@code SKIP} (abstain permanently), {@code WAIT} (defer to
 *       {@code t1 = now + waitSeconds}), or {@code ASK(x_i)} (issue immediate confirmation question
 *       for candidate {@code x_i}, receive immediate possibly noisy/missing student outcome, then
 *       observe passive evidence arriving in {@code (t0, t1]}).</li>
 *   <li>Stage 2 ({@code t1 = now + waitSeconds}): recompute optimal {@code SKIP} or {@code ASK(x_j)}
 *       ({@code x_j != x_i}, remaining budget {@code >= 1}) using ONLY information causally observed
 *       by {@code t1}, accounting for remaining passive evidence arriving in {@code (t1, D]}.</li>
 * </ul>
 *
 * <p>Designed strictly for small tractable instances ({@code k <= 5} active passive-evidence
 * channels, {@code |Omega| <= 512} joint worlds, {@code m <= 8} eligible candidates). Instances
 * exceeding exact limits return {@link StageAction#INDETERMINATE} cleanly.
 */
public final class TwoStageOracleEngine {
    public static final int MAX_EXACT_CHANNELS = 5;
    public static final int MAX_EXACT_CANDIDATES = 8;
    static final double TOL = 1e-12;

    private final BayesianVoiEngine voiEngine;

    public TwoStageOracleEngine() {
        this(new BayesianVoiEngine());
    }

    public TwoStageOracleEngine(BayesianVoiEngine voiEngine) {
        this.voiEngine = Objects.requireNonNull(voiEngine);
    }

    /**
     * Solves the exact two-stage sequential questioning problem for all three separated objectives.
     */
    public TwoStageDecision solve(Prefix visible, TwoStageConfig config) {
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);

        Prepared prep = prepare(visible, config);
        if (prep.earlyDecision != null) return prep.earlyDecision;

        ObjectivePlan est = solveObjective(prep, Objective.PROVISIONAL_ESTIMATE, config.maxQuestions());
        ObjectivePlan cls = solveObjective(prep, Objective.PROVISIONAL_CLASSIFICATION, config.maxQuestions());
        ObjectivePlan strict = solveStrictAlert(prep);

        return new TwoStageDecision(
                prep.causal, false, IndeterminateReason.NONE, true,
                prep.channels.size(), prep.worlds.size(), prep.candidates.size(),
                config.maxQuestions(), est, cls, strict);
    }

    // ==================== Package-Private Core DP & Primitives (Shared by TwoStageBaselines) ====================

    record PolicyValue(
            double totalLoss,
            double terminalRisk,
            double interruptionCost,
            double expectedQuestions,
            double p0Q,
            double p1Q,
            double p2Q) {
        static PolicyValue terminal(double risk) {
            return new PolicyValue(risk, risk, 0.0, 0.0, 1.0, 0.0, 0.0);
        }

        PolicyValue withPrependedQuestion(double cost) {
            return new PolicyValue(
                    cost + totalLoss,
                    terminalRisk,
                    cost + interruptionCost,
                    1.0 + expectedQuestions,
                    0.0,
                    p0Q,
                    p1Q);
        }
    }

    record CandSpec(
            CandidateId id,
            long earliestObs,
            double replyProb,
            double tpr,
            double tnr,
            double estCost,
            double clsCost,
            double alertCost,
            boolean[] truth) {
        double cost(Objective obj) {
            return switch (obj) {
                case PROVISIONAL_ESTIMATE -> estCost;
                case PROVISIONAL_CLASSIFICATION -> clsCost;
                case STRICT_PARENTAL_ALERT -> alertCost;
            };
        }
    }

    record ActiveChannel(
            String channelId,
            Set<String> coveredDebits,
            double pStage1,
            double pDead,
            double pStage2GivenNot1) {}

    record Prepared(
            CausalResolution causal,
            TwoStageDecision earlyDecision,
            List<World> worlds,
            double[] priorBelief,
            BigInteger[] sortedSpends,
            int[] worldBand,
            long budget,
            double cF,
            double cM,
            VoiConfig baseVoi,
            List<CandSpec> candidates,
            List<ActiveChannel> channels,
            int[][] sigGroupId,
            int[] sigGroupCount) {}

    Prepared prepare(Prefix visible, TwoStageConfig config) {
        // Step 1: Enforce causal observation-time contract FIRST via frozen CausalPrefixResolver
        DiscreteArrivalLaw dummyStudent = DiscreteArrivalLaw.immediate(config.defaultEvidenceLaw().stepSeconds(), 1.0);
        ScheduleConfig anchor = new ScheduleConfig(
                config.baseVoiConfig(),
                dummyStudent,
                config.defaultEvidenceLaw(),
                config.nowSeconds(),
                config.nowSeconds(),
                config.deadlineSeconds(),
                config.waitSeconds(),
                config.timingAssumptions(),
                config.clockMode(),
                config.causalPolicy(),
                config.simulationEpochOriginSeconds());
        CausalResolution causal = CausalPrefixResolver.resolve(visible, anchor);
        Prefix effVisible = causal.effectivePrefix();

        // Step 2: Evaluate BayesianVoiEngine for operational relevance & eligible candidates
        VoiConfig unitVoi = unitReplyConfig(config.baseVoiConfig());
        BayesianVoiEngine.Report baseReport = voiEngine.evaluate(effVisible, unitVoi);
        RelevanceReport rel = baseReport.operational();

        if (rel.indeterminate()) {
            String reason = "Period operationally indeterminate: " + rel.reason();
            TwoStageDecision early = new TwoStageDecision(
                    causal, true, rel.reason(), false, 0, 0, 0, config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    0L, 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        List<BayesianVoiEngine.Candidate> allCands = baseReport.candidates();
        if (allCands.isEmpty()) {
            String reason = "No unresolved uncertain candidates in target period; SKIP.";
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.NONE, true, 0, 1, 0, config.maxQuestions(),
                    skipEmpty(Objective.PROVISIONAL_ESTIMATE, reason),
                    skipEmpty(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    skipEmpty(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), config.baseVoiConfig().falseAlertCost(), config.baseVoiConfig().missedAlertCost(),
                    config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        // Step 3: Build exact joint world snapshot & verify spend bounds against frozen ledger
        SnapshotResult snap = TwoStageWorldSnapshot.build(effVisible, rel.period(), unitVoi);
        boolean jointVerified = false;
        if (snap.valid() && !snap.jointLimitExceeded() && !snap.worlds().isEmpty()) {
            var actualSpend = effVisible.snapshot().period(rel.period()).spend();
            jointVerified = actualSpend.low().equals(snap.minSpend())
                    && actualSpend.high().equals(snap.maxSpend());
        }
        if (!jointVerified) {
            String reason = "Exact joint world enumeration limit exceeded (max "
                    + TwoStageWorldSnapshot.MAX_JOINT_WORLDS + " worlds) or world snapshot invalid.";
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.COMPUTATIONAL_OVERFLOW, false, 0,
                    snap.worlds().size(), 0, config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        // Sort worlds by ascending spend once for O(|Omega|) exact weighted-median L1 risk
        List<World> worlds = new ArrayList<>(snap.worlds());
        worlds.sort(Comparator.comparing(World::spend));
        int nW = worlds.size();

        BigDecimal totalW = BigDecimal.ZERO;
        for (World w : worlds) totalW = totalW.add(w.weight());
        double totalWD = totalW.doubleValue();
        double[] prior = new double[nW];
        BigInteger[] sortedSpends = new BigInteger[nW];
        int[] worldBand = new int[nW];
        BigInteger fut = BigInteger.valueOf(config.baseVoiConfig().futureSpendPaise());
        for (int i = 0; i < nW; i++) {
            prior[i] = worlds.get(i).weight().doubleValue() / totalWD;
            sortedSpends[i] = worlds.get(i).spend();
            int lvl = level(sortedSpends[i].add(fut), rel.budget(), Channel.SPEND);
            worldBand[i] = lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0);
        }

        // Step 4: Collect eligible candidates
        List<CandSpec> cands = new ArrayList<>();
        Set<String> activeDebits = new TreeSet<>();
        for (BayesianVoiEngine.Candidate bc : allCands) {
            boolean eligible = bc.status() == BayesianVoiEngine.Status.SCORED
                    && bc.result().isPresent()
                    && bc.relevance() != RelevanceStatus.INDETERMINATE;
            if (!eligible) continue;

            CandidateId cid = bc.id();
            CandidateProfile ov = config.candidateOverrides().get(cid);
            double rp = ov != null ? ov.replyProbability() : config.baseVoiConfig().responseModel().replyProbability();
            double tpr = ov != null ? ov.truePositiveRate() : config.baseVoiConfig().responseModel().truePositiveRate();
            double tnr = ov != null ? ov.trueNegativeRate() : config.baseVoiConfig().responseModel().trueNegativeRate();
            double estC = ov != null ? ov.estimateCostRupees() : config.baseVoiConfig().estimateQuestionCostRupees();
            double clsC = ov != null ? ov.classificationCost() : config.baseVoiConfig().classificationQuestionCost();
            double altC = ov != null ? ov.alertCost() : config.baseVoiConfig().alertQuestionCost();

            long obs1 = snap.debitObservedAt().getOrDefault(cid.primaryId(), causal.decisionEpochSeconds());
            long obs2 = cid.kind() == CandidateKind.DUPLICATE_PAIR
                    ? snap.debitObservedAt().getOrDefault(cid.secondaryId(), obs1) : obs1;
            activeDebits.add(cid.primaryId());
            if (cid.kind() == CandidateKind.DUPLICATE_PAIR) activeDebits.add(cid.secondaryId());

            boolean[] tr = new boolean[nW];
            for (int w = 0; w < nW; w++) tr[w] = worlds.get(w).truth(cid);

            cands.add(new CandSpec(cid, Math.min(obs1, obs2), rp, tpr, tnr, estC, clsC, altC, tr));
        }
        cands.sort(Comparator.comparing(CandSpec::id, TwoStageOracleEngine::compareCandidateIds));

        if (cands.isEmpty()) {
            String reason = "All candidates operationally indeterminate or unscored; abstaining.";
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.NONE, false, 0, nW, 0, config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        if (cands.size() > MAX_EXACT_CANDIDATES) {
            String reason = "Candidate count " + cands.size() + " exceeds exact oracle limit " + MAX_EXACT_CANDIDATES;
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.COMPUTATIONAL_OVERFLOW, false, 0, nW, cands.size(),
                    config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        // Step 5: Build active passive-evidence channels
        List<ActiveChannel> channels = buildActiveChannels(
                config, activeDebits, snap.debitObservedAt(), causal.decisionEpochSeconds());
        if (channels == null) {
            String reason = "Zero-probability conditioning event in passive evidence channel.";
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.NONE, false, 0, nW, cands.size(), config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }
        if (channels.size() > MAX_EXACT_CHANNELS) {
            String reason = "Active channel count " + channels.size() + " exceeds exact oracle limit " + MAX_EXACT_CHANNELS;
            TwoStageDecision early = new TwoStageDecision(
                    causal, false, IndeterminateReason.COMPUTATIONAL_OVERFLOW, false,
                    channels.size(), nW, cands.size(), config.maxQuestions(),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectivePlan.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectivePlan.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
            return new Prepared(causal, early, List.of(), new double[0], new BigInteger[0], new int[0],
                    rel.budget(), 0.0, 0.0, config.baseVoiConfig(), List.of(), List.of(), new int[0][], new int[0]);
        }

        // Precompute canonical evidence partition IDs for every channel subset mask in [0, 2^k)
        int numMasks = 1 << channels.size();
        int[][] sigGroupId = new int[numMasks][nW];
        int[] sigGroupCount = new int[numMasks];
        for (int mask = 0; mask < numMasks; mask++) {
            List<String> revDebits = revealedDebits(channels, mask);
            Map<List<Integer>, Integer> map = new LinkedHashMap<>();
            for (int w = 0; w < nW; w++) {
                List<Integer> sig = worlds.get(w).evidenceSignature(revDebits);
                Integer gid = map.get(sig);
                if (gid == null) {
                    gid = map.size();
                    map.put(sig, gid);
                }
                sigGroupId[mask][w] = gid;
            }
            sigGroupCount[mask] = map.size();
        }

        return new Prepared(
                causal, null, worlds, prior, sortedSpends, worldBand, rel.budget(),
                config.baseVoiConfig().falseAlertCost(), config.baseVoiConfig().missedAlertCost(),
                config.baseVoiConfig(), cands, channels, sigGroupId, sigGroupCount);
    }

    /** Exact backward-induction solver for PROVISIONAL_ESTIMATE or PROVISIONAL_CLASSIFICATION. */
    ObjectivePlan solveObjective(Prepared prep, Objective obj, int maxQuestions) {
        int m = prep.candidates.size();

        // 1. SKIP permanently at Stage 1 (0 questions)
        double skipRisk = terminalRisk(prep, prep.priorBelief, 0, false, obj);
        PolicyValue skipVal = PolicyValue.terminal(skipRisk);

        // 2. WAIT at Stage 1, then act optimally at Stage 2 with full budget maxQuestions
        PolicyValue waitVal = evalWait(prep, prep.priorBelief, maxQuestions, obj);

        // 3. ASK(x_i) at Stage 1 (if maxQuestions >= 1), then act optimally at Stage 2 with maxQuestions - 1
        List<ActionMetrics> askEvals = new ArrayList<>();
        int bestAskIdx = -1;
        PolicyValue bestAskVal = null;
        if (maxQuestions >= 1) {
            for (int i = 0; i < m; i++) {
                PolicyValue pv = evalStage1Ask(prep, i, maxQuestions - 1, obj);
                CandSpec ci = prep.candidates.get(i);
                askEvals.add(new ActionMetrics(
                        StageAction.ASK, Optional.of(ci.id),
                        pv.totalLoss, pv.terminalRisk, pv.interruptionCost,
                        pv.expectedQuestions, pv.p0Q, pv.p1Q, pv.p2Q,
                        String.format(Locale.ROOT,
                                "ASK %s at Stage 1 (totalLoss=%.4f, risk=%.4f, cost=%.4f, E[Q]=%.3f).",
                                ci.id, pv.totalLoss, pv.terminalRisk, pv.interruptionCost, pv.expectedQuestions)));
                if (bestAskVal == null || isBetterAsk(pv, ci, bestAskVal, prep.candidates.get(bestAskIdx), obj)) {
                    bestAskVal = pv;
                    bestAskIdx = i;
                }
            }
            askEvals.sort((a, b) -> {
                int c1 = compareDoubleTol(a.expectedTotalLoss(), b.expectedTotalLoss());
                if (c1 != 0) return c1;
                int c2 = compareDoubleTol(a.expectedInterruptionCost(), b.expectedInterruptionCost());
                if (c2 != 0) return c2;
                return compareCandidateIds(a.candidate().orElseThrow(), b.candidate().orElseThrow());
            });
        }

        // Parsimony tie-breaking:
        // 1. SKIP beats WAIT and ASK on equal totalLoss (zero interruptions).
        // 2. Between WAIT and ASK on equal totalLoss, prefer WAIT only when it strictly
        //    reduces expected questions; when both totalLoss and E[Q] tie (e.g. no passive
        //    evidence makes waiting vacuous), prefer immediate ASK over needless delay.
        double minLoss = Math.min(skipVal.totalLoss, waitVal.totalLoss);
        if (bestAskVal != null) minLoss = Math.min(minLoss, bestAskVal.totalLoss);

        if (skipVal.totalLoss <= minLoss + TOL) {
            return new ObjectivePlan(
                    obj, StageAction.SKIP, Optional.empty(),
                    skipVal.totalLoss, skipVal.terminalRisk, 0.0, 0.0, 1.0, 0.0, 0.0,
                    skipVal.totalLoss, waitVal.totalLoss, askEvals,
                    String.format(Locale.ROOT,
                            "SKIP minimizes expected total loss (%.4f; WAIT=%.4f).",
                            skipVal.totalLoss, waitVal.totalLoss));
        }
        boolean waitBeatsAsk = bestAskVal == null
                || waitVal.totalLoss < bestAskVal.totalLoss - TOL
                || (Math.abs(waitVal.totalLoss - bestAskVal.totalLoss) <= TOL
                    && waitVal.expectedQuestions < bestAskVal.expectedQuestions - TOL);
        if (waitBeatsAsk) {
            return new ObjectivePlan(
                    obj, StageAction.WAIT, Optional.empty(),
                    waitVal.totalLoss, waitVal.terminalRisk, waitVal.interruptionCost,
                    waitVal.expectedQuestions, waitVal.p0Q, waitVal.p1Q, waitVal.p2Q,
                    skipVal.totalLoss, waitVal.totalLoss, askEvals,
                    String.format(Locale.ROOT,
                            "WAIT at Stage 1 beats immediate ASK (totalLoss=%.4f vs SKIP=%.4f, E[Q]=%.3f).",
                            waitVal.totalLoss, skipVal.totalLoss, waitVal.expectedQuestions));
        }
        CandidateId chosen = prep.candidates.get(bestAskIdx).id;
        return new ObjectivePlan(
                obj, StageAction.ASK, Optional.of(chosen),
                bestAskVal.totalLoss, bestAskVal.terminalRisk, bestAskVal.interruptionCost,
                bestAskVal.expectedQuestions, bestAskVal.p0Q, bestAskVal.p1Q, bestAskVal.p2Q,
                skipVal.totalLoss, waitVal.totalLoss, askEvals,
                String.format(Locale.ROOT,
                        "ASK %s at Stage 1 minimizes expected total loss (%.4f vs WAIT=%.4f, SKIP=%.4f; E[Q]=%.3f).",
                        chosen, bestAskVal.totalLoss, waitVal.totalLoss, skipVal.totalLoss, bestAskVal.expectedQuestions));
    }

    /** Strict parental alert safeguard: soft student answers NEVER change strict alerts -> SKIP dominates. */
    private ObjectivePlan solveStrictAlert(Prepared prep) {
        double strictSkipRisk = strictTerminalRisk(prep);
        return new ObjectivePlan(
                Objective.STRICT_PARENTAL_ALERT, StageAction.SKIP, Optional.empty(),
                strictSkipRisk, strictSkipRisk, 0.0, 0.0, 1.0, 0.0, 0.0,
                strictSkipRisk, strictSkipRisk, List.of(),
                "Strict parental alert safeguard: soft student answers never certify or retract strict alerts; SKIP dominates.");
    }

    /** Evaluates WAIT at Stage 1 followed by optimal Stage 2 decision with budget {@code remBudget}. */
    PolicyValue evalWait(Prepared prep, double[] b0, int remBudget, Objective obj) {
        return expectedOverStage1Evidence(prep, b0, (b1, wMask) ->
                solveStage2Optimal(prep, b1, wMask, -1, remBudget, obj));
    }

    /** Evaluates ASK(candIdx) at Stage 1 followed by optimal Stage 2 decision with budget {@code remBudget}. */
    PolicyValue evalStage1Ask(Prepared prep, int candIdx, int remBudget, Objective obj) {
        double cost1 = prep.candidates.get(candIdx).cost(obj);
        PolicyValue cont = expectedOverStudentOutcome(prep, prep.priorBelief, candIdx, bAfterStudent ->
                expectedOverStage1Evidence(prep, bAfterStudent, (b1, wMask) ->
                        solveStage2Optimal(prep, b1, wMask, candIdx, remBudget, obj)));
        return cont.withPrependedQuestion(cost1);
    }

    /** Exact optimal Stage 2 decision at t1 = t0 + w given causal posterior (b1, wMask, askedAtStage1, remBudget). */
    PolicyValue solveStage2Optimal(
            Prepared prep, double[] b1, int wMask, int askedAtStage1, int remBudget, Objective obj) {
        double skipRisk = terminalRisk(prep, b1, wMask, true, obj);
        PolicyValue best = PolicyValue.terminal(skipRisk);
        if (remBudget <= 0) return best;

        int bestIdx = -1;
        for (int j = 0; j < prep.candidates.size(); j++) {
            if (j == askedAtStage1) continue; // no repeated questioning of the same candidate
            PolicyValue askJ = evalStage2Ask(prep, b1, wMask, j, obj);
            if (askJ.totalLoss < best.totalLoss - TOL
                    || (bestIdx >= 0 && isBetterAsk(askJ, prep.candidates.get(j), best, prep.candidates.get(bestIdx), obj)
                        && askJ.totalLoss < skipRisk - TOL)) {
                best = askJ;
                bestIdx = j;
            }
        }
        return best;
    }

    /** Exact expected value of ASK(candIdx) at Stage 2 given (b1, wMask). */
    PolicyValue evalStage2Ask(Prepared prep, double[] b1, int wMask, int candIdx, Objective obj) {
        double cost = prep.candidates.get(candIdx).cost(obj);
        PolicyValue cont = expectedOverStudentOutcome(prep, b1, candIdx, b2 ->
                PolicyValue.terminal(terminalRisk(prep, b2, wMask, true, obj)));
        return cont.withPrependedQuestion(cost);
    }

    /** Myopic 1-step ASK(candIdx) evaluated at Stage 1 (marginalizing passive evidence over (t0, D]). */
    PolicyValue evalMyopicStage1Ask(Prepared prep, int candIdx, Objective obj) {
        double cost = prep.candidates.get(candIdx).cost(obj);
        PolicyValue cont = expectedOverStudentOutcome(prep, prep.priorBelief, candIdx, bAfter ->
                PolicyValue.terminal(terminalRisk(prep, bAfter, 0, false, obj)));
        return cont.withPrependedQuestion(cost);
    }

    @FunctionalInterface
    interface BeliefConsumer {
        PolicyValue eval(double[] posterior);
    }

    @FunctionalInterface
    interface Stage2StateConsumer {
        PolicyValue eval(double[] b1, int wMask);
    }

    /** Exact expectation over immediate student outcomes {YES, NO, NO_REPLY} with exact Bayesian update. */
    PolicyValue expectedOverStudentOutcome(
            Prepared prep, double[] belief, int candIdx, BeliefConsumer next) {
        CandSpec ci = prep.candidates.get(candIdx);
        int nW = belief.length;

        double totalLoss = 0.0, termRisk = 0.0, intCost = 0.0, expQ = 0.0;
        double p0 = 0.0, p1 = 0.0, p2 = 0.0;

        for (StudentOutcome out : StudentOutcome.values()) {
            double[] post = new double[nW];
            double pOut = 0.0;
            for (int w = 0; w < nW; w++) {
                double bw = belief[w];
                if (bw == 0.0) continue;
                double lik = likelihood(ci, ci.truth[w], out);
                double prod = bw * lik;
                post[w] = prod;
                pOut += prod;
            }
            if (pOut <= 0.0) continue;
            for (int w = 0; w < nW; w++) post[w] /= pOut;

            PolicyValue pv = next.eval(post);
            totalLoss += pOut * pv.totalLoss;
            termRisk += pOut * pv.terminalRisk;
            intCost += pOut * pv.interruptionCost;
            expQ += pOut * pv.expectedQuestions;
            p0 += pOut * pv.p0Q;
            p1 += pOut * pv.p1Q;
            p2 += pOut * pv.p2Q;
        }
        return new PolicyValue(totalLoss, termRisk, intCost, expQ, p0, p1, p2);
    }

    /** Exact expectation over passive evidence channels W1 arriving in (t0, t1] and their realized signatures z_W1. */
    PolicyValue expectedOverStage1Evidence(
            Prepared prep, double[] belief, Stage2StateConsumer next) {
        int k = prep.channels.size();
        int numMasks = 1 << k;
        int nW = belief.length;

        double totalLoss = 0.0, termRisk = 0.0, intCost = 0.0, expQ = 0.0;
        double p0 = 0.0, p1 = 0.0, p2 = 0.0;

        for (int wMask = 0; wMask < numMasks; wMask++) {
            double pW = 1.0;
            for (int g = 0; g < k; g++) {
                pW *= ((wMask & (1 << g)) != 0)
                        ? prep.channels.get(g).pStage1
                        : (1.0 - prep.channels.get(g).pStage1);
            }
            if (pW <= 0.0) continue;

            int numGroups = prep.sigGroupCount[wMask];
            int[] gidOf = prep.sigGroupId[wMask];
            double[] gMass = new double[numGroups];
            for (int w = 0; w < nW; w++) {
                if (belief[w] > 0.0) gMass[gidOf[w]] += belief[w];
            }

            for (int g = 0; g < numGroups; g++) {
                double gm = gMass[g];
                if (gm <= 0.0) continue;
                double[] post = new double[nW];
                for (int w = 0; w < nW; w++) {
                    if (gidOf[w] == g && belief[w] > 0.0) post[w] = belief[w] / gm;
                }
                double pBranch = pW * gm;
                PolicyValue pv = next.eval(post, wMask);
                totalLoss += pBranch * pv.totalLoss;
                termRisk += pBranch * pv.terminalRisk;
                intCost += pBranch * pv.interruptionCost;
                expQ += pBranch * pv.expectedQuestions;
                p0 += pBranch * pv.p0Q;
                p1 += pBranch * pv.p1Q;
                p2 += pBranch * pv.p2Q;
            }
        }
        return new PolicyValue(totalLoss, termRisk, intCost, expQ, p0, p1, p2);
    }

    /**
     * Exact expected terminal Bayes risk at deadline D given current belief {@code b} and
     * already-arrived passive-evidence mask {@code wMask}, marginalizing over remaining channels
     * arriving in {@code (t1, D]} (or {@code (t0, D]} when {@code wMask == 0}).
     */
    double terminalRisk(Prepared prep, double[] belief, int wMask, boolean atStage2, Objective obj) {
        int k = prep.channels.size();
        int allBits = (1 << k) - 1;
        int remMask = allBits ^ wMask;
        int nW = belief.length;

        double risk = 0.0;
        for (int addMask = remMask; ; addMask = (addMask - 1) & remMask) {
            double pAdd = 1.0;
            for (int g = 0; g < k; g++) {
                if ((remMask & (1 << g)) != 0) {
                    double pa = atStage2
                            ? prep.channels.get(g).pStage2GivenNot1
                            : prep.channels.get(g).pDead;
                    pAdd *= ((addMask & (1 << g)) != 0) ? pa : (1.0 - pa);
                }
            }
            if (pAdd > 0.0) {
                int uMask = wMask | addMask;
                int numGroups = prep.sigGroupCount[uMask];
                int[] gidOf = prep.sigGroupId[uMask];
                double[] gMass = new double[numGroups];
                for (int w = 0; w < nW; w++) {
                    if (belief[w] > 0.0) gMass[gidOf[w]] += belief[w];
                }
                for (int g = 0; g < numGroups; g++) {
                    double gm = gMass[g];
                    if (gm <= 0.0) continue;
                    risk += pAdd * gm * bayesRiskForGroup(prep, belief, gidOf, g, gm, obj);
                }
            }
            if (addMask == 0) break;
        }
        return risk;
    }

    /** Exact Bayes risk of a single posterior support group (normalized by {@code groupMass}). */
    private static double bayesRiskForGroup(
            Prepared prep, double[] belief, int[] gidOf, int groupId, double groupMass, Objective obj) {
        int nW = belief.length;
        if (obj == Objective.PROVISIONAL_ESTIMATE) {
            // Worlds are pre-sorted by ascending spend -> exact weighted median in O(|Omega|)
            double cum = 0.0;
            BigInteger median = null;
            for (int w = 0; w < nW; w++) {
                if (gidOf[w] != groupId || belief[w] <= 0.0) continue;
                cum += belief[w] / groupMass;
                if (cum >= 0.5 - 1e-15) {
                    median = prep.sortedSpends[w];
                    break;
                }
            }
            if (median == null) return 0.0;
            double errPaise = 0.0;
            for (int w = 0; w < nW; w++) {
                if (gidOf[w] != groupId || belief[w] <= 0.0) continue;
                double pw = belief[w] / groupMass;
                errPaise += pw * prep.sortedSpends[w].subtract(median).abs().doubleValue();
            }
            return errPaise / 100.0;
        } else {
            // PROVISIONAL_CLASSIFICATION
            double b0 = 0.0, b1 = 0.0, b2 = 0.0;
            for (int w = 0; w < nW; w++) {
                if (gidOf[w] != groupId || belief[w] <= 0.0) continue;
                double pw = belief[w] / groupMass;
                int band = prep.worldBand[w];
                if (band == 0) b0 += pw;
                else if (band == 1) b1 += pw;
                else b2 += pw;
            }
            double l0 = prep.cM * (b1 + b2);
            double l1 = prep.cF * b0 + prep.cM * b2;
            double l2 = prep.cF * (b0 + b1);
            return Math.min(l0, Math.min(l1, l2));
        }
    }

    /** Exact strict parental alert risk under deadline passive evidence via frozen BayesRisk.evaluate. */
    private static double strictTerminalRisk(Prepared prep) {
        int k = prep.channels.size();
        int numMasks = 1 << k;
        int nW = prep.worlds.size();
        double risk = 0.0;
        for (int uMask = 0; uMask < numMasks; uMask++) {
            double pu = 1.0;
            for (int g = 0; g < k; g++) {
                pu *= ((uMask & (1 << g)) != 0)
                        ? prep.channels.get(g).pDead
                        : (1.0 - prep.channels.get(g).pDead);
            }
            if (pu <= 0.0) continue;
            int numGroups = prep.sigGroupCount[uMask];
            int[] gidOf = prep.sigGroupId[uMask];
            for (int g = 0; g < numGroups; g++) {
                List<BayesRisk.Atom> atoms = new ArrayList<>();
                double gm = 0.0;
                for (int w = 0; w < nW; w++) {
                    if (gidOf[w] == g && prep.priorBelief[w] > 0.0) {
                        gm += prep.priorBelief[w];
                        atoms.add(new BayesRisk.Atom(prep.sortedSpends[w], false, BigDecimal.valueOf(prep.priorBelief[w])));
                    }
                }
                if (gm <= 0.0) continue;
                BayesRisk.Result br = BayesRisk.evaluate(atoms, prep.budget, prep.baseVoi);
                risk += pu * gm * br.strict().risk().doubleValue();
            }
        }
        return risk;
    }

    // ==================== Helpers ====================

    private static double likelihood(CandSpec ci, boolean truth, StudentOutcome out) {
        return switch (out) {
            case YES -> ci.replyProb * (truth ? ci.tpr : (1.0 - ci.tnr));
            case NO -> ci.replyProb * (truth ? (1.0 - ci.tpr) : ci.tnr);
            case NO_REPLY -> 1.0 - ci.replyProb;
        };
    }

    static boolean isBetterAsk(
            PolicyValue a, CandSpec ca, PolicyValue b, CandSpec cb, Objective obj) {
        int c1 = compareDoubleTol(a.totalLoss, b.totalLoss);
        if (c1 != 0) return c1 < 0;
        int c2 = compareDoubleTol(ca.cost(obj), cb.cost(obj));
        if (c2 != 0) return c2 < 0;
        int c3 = Long.compare(ca.earliestObs, cb.earliestObs);
        if (c3 != 0) return c3 < 0;
        return compareCandidateIds(ca.id, cb.id) < 0;
    }

    private static List<ActiveChannel> buildActiveChannels(
            TwoStageConfig config, Set<String> activeDebits,
            Map<String, Long> debitObservedAt, long decisionEpoch) {
        List<ActiveChannel> out = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        long remH = config.remainingDeadlineSeconds();
        long w = config.waitSeconds();

        for (EvidenceChannel ch : config.explicitChannels()) {
            Set<String> inter = new TreeSet<>(ch.coveredDebitIds());
            inter.retainAll(activeDebits);
            if (inter.isEmpty()) continue;
            long elapsed = Math.subtractExact(config.nowSeconds(), ch.originSeconds());
            WaitState ws = elapsed == 0L ? WaitState.unconditioned() : WaitState.noArrivalThrough(elapsed);
            OptionalDouble p1Opt = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws, w);
            OptionalDouble pDOpt = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws, remH);
            if (p1Opt.isEmpty() || pDOpt.isEmpty()) return null;
            double p1 = p1Opt.getAsDouble();
            double pD = pDOpt.getAsDouble();
            double p2 = (1.0 - p1) > 0.0 ? (pD - p1) / (1.0 - p1) : 0.0;
            out.add(new ActiveChannel(ch.channelId(), inter, p1, pD, p2));
            covered.addAll(inter);
        }
        for (String debitId : activeDebits) {
            if (covered.contains(debitId)) continue;
            long obsEpoch = debitObservedAt.getOrDefault(debitId, decisionEpoch);
            long elapsed = Math.max(0L, Math.subtractExact(decisionEpoch, obsEpoch));
            WaitState ws = elapsed == 0L ? WaitState.unconditioned() : WaitState.noArrivalThrough(elapsed);
            OptionalDouble p1Opt = config.defaultEvidenceLaw().conditionalCdfByRemainingSeconds(ws, w);
            OptionalDouble pDOpt = config.defaultEvidenceLaw().conditionalCdfByRemainingSeconds(ws, remH);
            if (p1Opt.isEmpty() || pDOpt.isEmpty()) return null;
            double p1 = p1Opt.getAsDouble();
            double pD = pDOpt.getAsDouble();
            double p2 = (1.0 - p1) > 0.0 ? (pD - p1) / (1.0 - p1) : 0.0;
            out.add(new ActiveChannel("default:" + debitId, Set.of(debitId), p1, pD, p2));
        }
        return out;
    }

    private static List<String> revealedDebits(List<ActiveChannel> channels, int mask) {
        if (mask == 0) return List.of();
        TreeSet<String> s = new TreeSet<>();
        for (int g = 0; g < channels.size(); g++) {
            if ((mask & (1 << g)) != 0) s.addAll(channels.get(g).coveredDebits);
        }
        return new ArrayList<>(s);
    }

    private static VoiConfig unitReplyConfig(VoiConfig base) {
        return new VoiConfig(
                base.priorKind(), base.weakErrorPenalty(), base.answerDisagreementPenalty(),
                new ResponseModel(1.0, base.responseModel().truePositiveRate(), base.responseModel().trueNegativeRate()),
                base.futureSpendPaise(), base.falseAlertCost(), base.missedAlertCost(),
                base.estimateQuestionCostRupees(), base.classificationQuestionCost(), base.alertQuestionCost());
    }

    private static ObjectivePlan skipEmpty(Objective obj, String reason) {
        return new ObjectivePlan(
                obj, StageAction.SKIP, Optional.empty(),
                0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, List.of(), reason);
    }

    static int compareDoubleTol(double a, double b) {
        if (Math.abs(a - b) <= TOL) return 0;
        return Double.compare(a, b);
    }

    static int compareCandidateIds(CandidateId a, CandidateId b) {
        int c = a.kind().compareTo(b.kind());
        if (c != 0) return c;
        c = a.primaryId().compareTo(b.primaryId());
        if (c != 0) return c;
        return a.secondaryId().compareTo(b.secondaryId());
    }
}
