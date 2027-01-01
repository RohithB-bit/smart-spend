package delayedtwostage;

import delayedtwostage.DelayedTwoStageModel.*;
import delayedtwostage.DelayedWorldSnapshot.*;
import java.math.BigDecimal;
import ledger.Model.*;
import relevance.RelevanceModel.*;
import scheduler.CausalPrefixResolver;
import scheduler.AskWaitSkipModel.*;
import timing.DiscreteArrivalLaw;
import timing.TimingModel.*;
import voi.BayesianVoiEngine;
import voi.VoiModel.*;

import java.math.BigInteger;
import java.util.*;

/**
 * Exact finite-horizon backward-induction oracle for two-stage sequential questioning
 * with delayed student responses ({@code src/delayedtwostage/}).
 *
 * <p>Key guarantees:
 * <ul>
 *   <li>Causal protection via frozen {@link CausalPrefixResolver} before any world enumeration.</li>
 *   <li>Explicit tracking of outstanding unanswered Stage 1 questions at Stage 2, conditioned on
 *       observed silence via {@link DiscreteArrivalLaw#conditionalCdfByRemainingSeconds}.</li>
 *   <li>Exact joint posterior conditioning over student replies and passive-evidence partitions
 *       at the common terminal deadline $D$ (zero double-counting).</li>
 *   <li>Interruption costs incurred immediately upon asking, even if replies arrive late or never.</li>
 *   <li>No repeated questioning of the same candidate.</li>
 *   <li>Strict parental alert safeguard: {@code STRICT_PARENTAL_ALERT} always selects {@code SKIP}.</li>
 * </ul>
 */
public final class DelayedTwoStageOracleEngine {
    public static final int MAX_EXACT_CANDIDATES = 8;
    public static final int MAX_EXACT_CHANNELS = 5;
    static final double TOL = 1e-9;

    private final BayesianVoiEngine voiEngine = new BayesianVoiEngine();

    /** Internal exact value tuple propagated through backward induction. */
    record PolicyValue(
            double totalLoss,
            double terminalRisk,
            double interruptionCost,
            double expectedQuestions,
            double p0Q,
            double p1Q,
            double p2Q,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding) {

        static PolicyValue terminal(double risk) {
            return new PolicyValue(risk, risk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0);
        }

        static PolicyValue terminalWithOutstanding(double risk, boolean q1Outstanding) {
            return new PolicyValue(risk, risk, 0.0, 0.0, 1.0, 0.0, 0.0, q1Outstanding ? 1.0 : 0.0, 0.0);
        }

        static PolicyValue zero() {
            return new PolicyValue(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        }

        PolicyValue addWeighted(double w, PolicyValue o) {
            return new PolicyValue(
                    totalLoss + w * o.totalLoss,
                    terminalRisk + w * o.terminalRisk,
                    interruptionCost + w * o.interruptionCost,
                    expectedQuestions + w * o.expectedQuestions,
                    p0Q + w * o.p0Q,
                    p1Q + w * o.p1Q,
                    p2Q + w * o.p2Q,
                    probFirstOutstandingAtStage2 + w * o.probFirstOutstandingAtStage2,
                    probSecondWhileFirstOutstanding + w * o.probSecondWhileFirstOutstanding);
        }

        /** Adds an immediate question with interruption cost {@code cost} (optionally while Q1 is outstanding). */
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
                    probSecondWhileFirstOutstanding + (whileFirstOutstanding ? 1.0 : 0.0));
        }
    }

    /** Stage 2 decision rule interface used both by exact DP and by baseline evaluators. */
    @FunctionalInterface
    interface Stage2Rule {
        /** Returns candidate index to ask at Stage 2, or {@code -1} to SKIP. */
        int chooseStage2Candidate(
                double[] b1, int wMask, int askedS1, OutstandingStatus status, int remBudget);
    }

    record CandSpec(
            int index,
            CandidateId id,
            DelayedCandidateProfile profile,
            boolean[] worldTruth,
            double pS1ByStage2,
            double pS1SilentAtStage2,
            double pS1LateGivenSilent,
            double pS2ByDeadline,
            double pS1ByDeadline) {

        double cost(Objective obj) {
            return profile.cost(obj);
        }
    }

    record ActiveChannel(
            int index,
            EvidenceChannel channel,
            double pStage1,
            double pStage2GivenNot1,
            double pDeadline) {}

    record Prepared(
            boolean determinate,
            String indeterminacyReason,
            CausalResolution causal,
            RelevanceReport relevance,
            DelayedTwoStageConfig config,
            List<World> worlds,
            double[] priorBelief,
            BigInteger[] sortedSpends,
            int[] worldBand,
            long budgetPaise,
            double cFalsePos,
            double cFalseNeg,
            List<CandSpec> candidates,
            List<ActiveChannel> channels,
            int[][] sigGroupId,
            int[] sigGroupCount) {}

    /** Solves the exact delayed-response two-stage problem for all three separated objectives. */
    public DelayedTwoStageDecision solve(Prefix visible, DelayedTwoStageConfig config) {
        Objects.requireNonNull(visible, "visible");
        Objects.requireNonNull(config, "config");
        Prepared prep = prepare(visible, config);
        if (!prep.determinate) {
            return indeterminateDecision(prep);
        }
        int budget = config.maxQuestions();
        ObjectivePlan est = solveObjective(prep, Objective.PROVISIONAL_ESTIMATE, budget);
        ObjectivePlan cls = solveObjective(prep, Objective.PROVISIONAL_CLASSIFICATION, budget);
        ObjectivePlan strict = solveStrictAlert(prep);
        return new DelayedTwoStageDecision(
                true, "", prep.causal, prep.relevance,
                prep.worlds.size(), prep.candidates.size(), prep.channels.size(),
                est, cls, strict);
    }

    Prepared prepare(Prefix visible, DelayedTwoStageConfig config) {
        // 1. Enforce causal observation-time contract FIRST via frozen CausalPrefixResolver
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

        // 2. Evaluate frozen BayesianVoiEngine for operational relevance & eligible candidates
        VoiConfig unitVoi = unitReplyConfig(config.baseVoiConfig());
        BayesianVoiEngine.Report baseReport = voiEngine.evaluate(effVisible, unitVoi);
        RelevanceReport rel = baseReport.operational();
        if (rel.indeterminate()) {
            return indeterminatePrep("Operational relevance is indeterminate: " + rel.reason(),
                    causal, rel, config);
        }

        // Collect eligible candidates (deterministic sorted order by CandidateId)
        List<CandidateId> candIds = new ArrayList<>();
        for (BayesianVoiEngine.Candidate bc : baseReport.candidates()) {
            boolean eligible = bc.status() == BayesianVoiEngine.Status.SCORED
                    && bc.result().isPresent()
                    && bc.relevance() != RelevanceStatus.INDETERMINATE;
            if (eligible) candIds.add(bc.id());
        }
        candIds.sort(Comparator.comparing((CandidateId c) -> c.kind().name())
                .thenComparing(CandidateId::primaryId)
                .thenComparing(CandidateId::secondaryId));

        if (candIds.size() > MAX_EXACT_CANDIDATES) {
            return indeterminatePrep(
                    "Eligible candidate count (" + candIds.size() + ") exceeds exact oracle cap ("
                            + MAX_EXACT_CANDIDATES + ").",
                    causal, rel, config);
        }

        // 3. Reconstruct exact joint world space and cross-check spend bounds against frozen ledger
        SnapshotResult snap = DelayedWorldSnapshot.build(effVisible, rel.period(), unitVoi);
        boolean jointVerified = false;
        if (snap.valid() && !snap.jointLimitExceeded() && !snap.worlds().isEmpty()) {
            var actualSpend = effVisible.snapshot().period(rel.period()).spend();
            jointVerified = actualSpend.low().equals(snap.minSpend())
                    && actualSpend.high().equals(snap.maxSpend());
        }
        if (!jointVerified) {
            return indeterminatePrep(
                    "Exact joint world enumeration limit exceeded (max "
                            + DelayedWorldSnapshot.MAX_JOINT_WORLDS + " worlds) or snapshot invalid.",
                    causal, rel, config);
        }
        List<World> worlds = new ArrayList<>(snap.worlds());
        worlds.sort(Comparator.comparing(World::spend));
        int nW = worlds.size();
        BigDecimal totalW = BigDecimal.ZERO;
        for (World w : worlds) totalW = totalW.add(w.weight());
        double totalWD = totalW.doubleValue();
        double[] prior = new double[nW];
        BigInteger[] spends = new BigInteger[nW];
        long budgetPaise = rel.budget();
        BigInteger fut = BigInteger.valueOf(config.baseVoiConfig().futureSpendPaise());
        int[] bands = new int[nW];
        for (int i = 0; i < nW; i++) {
            World w = worlds.get(i);
            prior[i] = w.weight().doubleValue() / totalWD;
            spends[i] = w.spend();
            int lvl = ledger.Model.level(spends[i].add(fut), budgetPaise, Channel.SPEND);
            bands[i] = lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0);
        }

        // 4. Build candidate specs with exact delayed-response timing probabilities
        long wSec = config.waitSeconds();
        long hSec = config.horizonSeconds();
        boolean stage2AfterDeadline = wSec > hSec;

        List<CandSpec> candSpecs = new ArrayList<>(candIds.size());
        ResponseModel defRm = config.baseVoiConfig().responseModel();
        for (int i = 0; i < candIds.size(); i++) {
            CandidateId cid = candIds.get(i);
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

            boolean[] truth = new boolean[nW];
            for (int wi = 0; wi < nW; wi++) {
                truth[wi] = worlds.get(wi).truth(cid);
            }

            DiscreteArrivalLaw sLaw = prof.studentLaw();
            double pS1ByD = sLaw.cdfBySeconds(hSec);
            double pS1ByS2;
            double pS1Silent;
            double pS1LateGivenSilent;
            double pS2ByD;

            if (stage2AfterDeadline) {
                // Stage 2 occurs strictly after terminal deadline D:
                // Any Stage 1 reply arriving after D has zero terminal value, and any Stage 2 question
                // asked at t1 > D has zero probability of arriving by D.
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
                    i, cid, prof, truth,
                    pS1ByS2, pS1Silent, pS1LateGivenSilent, pS2ByD, pS1ByD));
        }

        // 5. Build active passive-evidence channels
        List<EvidenceChannel> rawChannels = buildChannelList(effVisible, rel, candIds, config);
        if (rawChannels.size() > MAX_EXACT_CHANNELS) {
            return indeterminatePrep(
                    "Active passive-evidence channel count (" + rawChannels.size()
                            + ") exceeds exact oracle cap (" + MAX_EXACT_CHANNELS + ").",
                    causal, rel, config);
        }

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
                activeChannels.add(new ActiveChannel(activeChannels.size(), ch, p1, p2GivenNot1, pD));
            }
        }

        // 6. Precompute equivalence-class partition IDs for every channel mask M in 0..(1<<k)-1
        int k = activeChannels.size();
        int numMasks = 1 << k;
        int[][] sigGroupId = new int[numMasks][nW];
        int[] sigGroupCount = new int[numMasks];
        for (int mask = 0; mask < numMasks; mask++) {
                        Set<String> covered = new LinkedHashSet<>();
            for (int c = 0; c < k; c++) {
                if ((mask & (1 << c)) != 0) {
                    covered.addAll(activeChannels.get(c).channel.coveredTxIds());
                }
            }
            if (covered.isEmpty()) {
                sigGroupCount[mask] = 1;
                Arrays.fill(sigGroupId[mask], 0);
            } else {
                List<String> sortedCovered = new ArrayList<>(covered);
                Collections.sort(sortedCovered);
                Map<List<Integer>, Integer> sigMap = new LinkedHashMap<>();
                for (int wi = 0; wi < nW; wi++) {
                    List<Integer> sig = worlds.get(wi).evidenceSignature(sortedCovered);
                    int gid = sigMap.computeIfAbsent(sig, s -> sigMap.size());
                    sigGroupId[mask][wi] = gid;
                }
                sigGroupCount[mask] = sigMap.size();
            }
        }

        return new Prepared(
                true, "", causal, rel, config,
                worlds, prior, spends, bands, budgetPaise,
                config.baseVoiConfig().falseAlertCost(),
                config.baseVoiConfig().missedAlertCost(),
                Collections.unmodifiableList(candSpecs),
                Collections.unmodifiableList(activeChannels),
                sigGroupId, sigGroupCount);
    }

    ObjectivePlan solveObjective(Prepared prep, Objective obj, int budget) {
        if (obj == Objective.STRICT_PARENTAL_ALERT) {
            return solveStrictAlert(prep);
        }

        // 1. SKIP at Stage 1 (0 questions)
        double skipRisk = terminalRisk(prep, prep.priorBelief, 0, false, obj);
        PolicyValue skipVal = PolicyValue.terminal(skipRisk);

        if (budget <= 0 || prep.candidates.isEmpty()) {
            return new ObjectivePlan(
                    obj, StageAction.SKIP, Optional.empty(),
                    skipVal.totalLoss, skipVal.terminalRisk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0,
                    skipVal.totalLoss, skipVal.totalLoss, List.of(),
                    budget <= 0 ? "Zero question budget; SKIP." : "No eligible uncertain candidates; SKIP.");
        }

        // 2. WAIT at Stage 1 (0 questions at Stage 1; remaining budget B at Stage 2)
        PolicyValue waitVal = evalWait(prep, prep.priorBelief, budget, obj);

        // 3. ASK(i) at Stage 1 for each eligible candidate i (remaining budget B - 1 at Stage 2)
        List<ActionMetrics> askEvals = new ArrayList<>(prep.candidates.size());
        int bestAskIdx = -1;
        PolicyValue bestAskVal = null;
        for (int i = 0; i < prep.candidates.size(); i++) {
            PolicyValue v = evalStage1Ask(prep, i, budget - 1, obj);
            CandSpec c = prep.candidates.get(i);
            askEvals.add(new ActionMetrics(
                    c.id, v.totalLoss, v.terminalRisk, v.interruptionCost,
                    v.expectedQuestions, v.p0Q, v.p1Q, v.p2Q, v.probFirstOutstandingAtStage2, v.probSecondWhileFirstOutstanding));
            if (bestAskVal == null || isBetterAsk(v, c, bestAskVal, prep.candidates.get(bestAskIdx), obj)) {
                bestAskVal = v;
                bestAskIdx = i;
            }
        }

        // Parsimony tie-breaking:
        // 1. SKIP beats WAIT and ASK on equal totalLoss.
        // 2. Between WAIT and ASK on equal totalLoss, prefer WAIT only if it strictly reduces E[Q];
        //    when both totalLoss and E[Q] tie, prefer immediate ASK over vacuous delay.
        double minLoss = Math.min(skipVal.totalLoss, waitVal.totalLoss);
        if (bestAskVal != null) minLoss = Math.min(minLoss, bestAskVal.totalLoss);

        if (skipVal.totalLoss <= minLoss + TOL) {
            return new ObjectivePlan(
                    obj, StageAction.SKIP, Optional.empty(),
                    skipVal.totalLoss, skipVal.terminalRisk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0,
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
                    waitVal.probFirstOutstandingAtStage2,
                    waitVal.probSecondWhileFirstOutstanding,
                    skipVal.totalLoss, waitVal.totalLoss, askEvals,
                    String.format(Locale.ROOT,
                            "WAIT at Stage 1 minimizes expected total loss (%.4f vs SKIP=%.4f; E[Q]=%.3f).",
                            waitVal.totalLoss, skipVal.totalLoss, waitVal.expectedQuestions));
        }

        CandidateId chosen = prep.candidates.get(bestAskIdx).id;
        return new ObjectivePlan(
                obj, StageAction.ASK, Optional.of(chosen),
                bestAskVal.totalLoss, bestAskVal.terminalRisk, bestAskVal.interruptionCost,
                bestAskVal.expectedQuestions, bestAskVal.p0Q, bestAskVal.p1Q, bestAskVal.p2Q,
                bestAskVal.probFirstOutstandingAtStage2,
                bestAskVal.probSecondWhileFirstOutstanding,
                skipVal.totalLoss, waitVal.totalLoss, askEvals,
                String.format(Locale.ROOT,
                        "ASK %s at Stage 1 minimizes expected total loss (%.4f vs WAIT=%.4f, SKIP=%.4f; E[Q]=%.3f).",
                        chosen, bestAskVal.totalLoss, waitVal.totalLoss, skipVal.totalLoss,
                        bestAskVal.expectedQuestions));
    }

    private ObjectivePlan solveStrictAlert(Prepared prep) {
        double strictSkipRisk = strictTerminalRisk(prep);
        return new ObjectivePlan(
                Objective.STRICT_PARENTAL_ALERT, StageAction.SKIP, Optional.empty(),
                strictSkipRisk, strictSkipRisk, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0,
                strictSkipRisk, strictSkipRisk, List.of(),
                "Strict parental alert safeguard: soft student answers never certify or retract strict alerts; SKIP dominates.");
    }

    /** Evaluates WAIT at Stage 1 followed by optimal Stage 2 play. */
    PolicyValue evalWait(Prepared prep, double[] b0, int remBudget, Objective obj) {
        return evalPolicyUnderTrueEnv(prep, StageAction.WAIT, -1, remBudget,
                (b1, wMask, askedS1, status, rb) -> chooseOptimalStage2(prep, b1, wMask, askedS1, status, rb, obj),
                obj);
    }

    /** Evaluates ASK(candIdx) at Stage 1 followed by optimal Stage 2 play. */
    PolicyValue evalStage1Ask(Prepared prep, int candIdx, int remBudgetAfterS1, Objective obj) {
        return evalPolicyUnderTrueEnv(prep, StageAction.ASK, candIdx, remBudgetAfterS1 + 1,
                (b1, wMask, askedS1, status, rb) -> chooseOptimalStage2(prep, b1, wMask, askedS1, status, rb, obj),
                obj);
    }

    /**
     * Evaluates any specified Stage 1 action + Stage 2 decision rule {@code s2Rule}
     * under the exact delayed-response environment {@code prep}.
     */
    PolicyValue evalPolicyUnderTrueEnv(
            Prepared prep,
            StageAction s1Action,
            int s1CandIdx,
            int budget,
            Stage2Rule s2Rule,
            Objective obj) {
        if (s1Action == StageAction.SKIP || budget <= 0) {
            return PolicyValue.terminal(terminalRisk(prep, prep.priorBelief, 0, false, obj));
        }

        if (s1Action == StageAction.WAIT) {
            return expectedOverStage1Evidence(prep, prep.priorBelief, (b1, wMask) -> {
                int s2Idx = s2Rule.chooseStage2Candidate(b1, wMask, -1, OutstandingStatus.NONE, budget);
                return evalStage2Action(prep, b1, wMask, -1, OutstandingStatus.NONE, s2Idx, obj);
            });
        }

        // Stage 1 = ASK(s1CandIdx)
        CandSpec c1 = prep.candidates.get(s1CandIdx);
        double cost1 = c1.cost(obj);
        int remBudget = budget - 1;
        PolicyValue acc = PolicyValue.zero();

        // Branch 1: Student 1 replies at or before Stage 2 (T_S1 <= w, prob pS1ByStage2)
        if (c1.pS1ByStage2 > 0.0) {
            PolicyValue repliedBranch = expectedOverStudentAnswerGivenReply(prep, prep.priorBelief, s1CandIdx, bAfter ->
                    expectedOverStage1Evidence(prep, bAfter, (b1, wMask) -> {
                        int s2Idx = s2Rule.chooseStage2Candidate(
                                b1, wMask, s1CandIdx, OutstandingStatus.RESOLVED_BY_REPLY, remBudget);
                        return evalStage2Action(prep, b1, wMask, s1CandIdx, OutstandingStatus.RESOLVED_BY_REPLY, s2Idx, obj);
                    }));
            acc = acc.addWeighted(c1.pS1ByStage2, repliedBranch);
        }

        // Branch 2: Student 1 is still silent at Stage 2 (T_S1 > w, prob pS1SilentAtStage2)
        if (c1.pS1SilentAtStage2 > 0.0) {
            PolicyValue silentBranch = expectedOverStage1Evidence(prep, prep.priorBelief, (b1, wMask) -> {
                OutstandingStatus status = isCandidateResolvedInBelief(prep, b1, s1CandIdx)
                        ? OutstandingStatus.RESOLVED_BY_EVIDENCE
                        : OutstandingStatus.PENDING_OUTSTANDING;
                int s2Idx = s2Rule.chooseStage2Candidate(b1, wMask, s1CandIdx, status, remBudget);
                return evalStage2Action(prep, b1, wMask, s1CandIdx, status, s2Idx, obj);
            });
            acc = acc.addWeighted(c1.pS1SilentAtStage2, silentBranch);
        }

        return acc.withPrependedQuestion(cost1, false);
    }

    /** Optimal Stage 2 candidate choice (or -1 for SKIP) under {@code prep}. */
    int chooseOptimalStage2(
            Prepared prep,
            double[] b1,
            int wMask,
            int askedS1,
            OutstandingStatus status,
            int remBudget,
            Objective obj) {
        PolicyValue best = evalStage2Action(prep, b1, wMask, askedS1, status, -1, obj);
        double skipLoss = best.totalLoss;
        if (remBudget <= 0) return -1;

        int bestIdx = -1;
        for (int j = 0; j < prep.candidates.size(); j++) {
            if (j == askedS1) continue; // no repeated questioning of the same candidate
            PolicyValue askJ = evalStage2Action(prep, b1, wMask, askedS1, status, j, obj);
            if (askJ.totalLoss < best.totalLoss - TOL
                    || (bestIdx >= 0
                        && isBetterAsk(askJ, prep.candidates.get(j), best, prep.candidates.get(bestIdx), obj)
                        && askJ.totalLoss < skipLoss - TOL)) {
                best = askJ;
                bestIdx = j;
            }
        }
        return bestIdx;
    }

    /**
     * Evaluates a Stage 2 action ({@code s2CandIdx == -1} for SKIP, or {@code j >= 0} for ASK(j)),
     * accounting for any pending outstanding Stage 1 question arriving in {@code (t1, D]} AND
     * any Stage 2 reply arriving in {@code [t1, D]} AND any remaining passive evidence in {@code (t1, D]}.
     */
    PolicyValue evalStage2Action(
            Prepared prep,
            double[] b1,
            int wMask,
            int askedS1,
            OutstandingStatus status,
            int s2CandIdx,
            Objective obj) {
        // Separate outstanding status at Stage 2 from remaining pre-deadline information value:
        // Q1 is outstanding whenever it was asked at Stage 1, has not replied by t1, and has not
        // been resolved by Stage 1 passive evidence — even if its conditional probability of
        // arriving in (t1, D] is 0 (e.g., arrives strictly after D or never).
        boolean q1Outstanding = (status == OutstandingStatus.PENDING_OUTSTANDING) && askedS1 >= 0;
        boolean hasLatePreDeadlineInfo = q1Outstanding && prep.candidates.get(askedS1).pS1LateGivenSilent > 0.0;
        double p1Late = hasLatePreDeadlineInfo ? prep.candidates.get(askedS1).pS1LateGivenSilent : 0.0;

        if (s2CandIdx < 0) {
            // SKIP at Stage 2: still receive outstanding S1 answer with prob p1Late!
            double risk = expectedTerminalWithLateS1(prep, b1, wMask, askedS1, p1Late, obj);
            return PolicyValue.terminalWithOutstanding(risk, q1Outstanding);
        }

        if (s2CandIdx == askedS1) {
            throw new IllegalStateException("Repeated questioning of candidate " + askedS1 + " is forbidden.");
        }

        CandSpec c2 = prep.candidates.get(s2CandIdx);
        double cost2 = c2.cost(obj);
        double p2 = c2.pS2ByDeadline;
        boolean whileFirstOutstanding = q1Outstanding;

        double risk = 0.0;
        // 1. Both S1 (late) and S2 arrive by D
        if (p1Late > 0.0 && p2 > 0.0) {
            double rBoth = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, b1AfterS1 ->
                    expectedOverStudentAnswerGivenReply(prep, b1AfterS1, s2CandIdx, b1AfterBoth ->
                            PolicyValue.terminal(terminalRisk(prep, b1AfterBoth, wMask, true, obj)))).terminalRisk;
            risk += (p1Late * p2) * rBoth;
        }
        // 2. Only S1 (late) arrives by D
        if (p1Late > 0.0 && (1.0 - p2) > 0.0) {
            double rS1Only = expectedOverStudentAnswerGivenReply(prep, b1, askedS1, b1AfterS1 ->
                    PolicyValue.terminal(terminalRisk(prep, b1AfterS1, wMask, true, obj))).terminalRisk;
            risk += (p1Late * (1.0 - p2)) * rS1Only;
        }
        // 3. Only S2 arrives by D
        if ((1.0 - p1Late) > 0.0 && p2 > 0.0) {
            double rS2Only = expectedOverStudentAnswerGivenReply(prep, b1, s2CandIdx, b1AfterS2 ->
                    PolicyValue.terminal(terminalRisk(prep, b1AfterS2, wMask, true, obj))).terminalRisk;
            risk += ((1.0 - p1Late) * p2) * rS2Only;
        }
        // 4. Neither arrives by D
        if ((1.0 - p1Late) > 0.0 && (1.0 - p2) > 0.0) {
            risk += ((1.0 - p1Late) * (1.0 - p2)) * terminalRisk(prep, b1, wMask, true, obj);
        }

        return PolicyValue.terminalWithOutstanding(risk, q1Outstanding).withPrependedQuestion(cost2, whileFirstOutstanding);
    }

    /** Myopic 1-step ASK(candIdx) evaluated at Stage 1 under the true delayed-response environment. */
    PolicyValue evalMyopicStage1Ask(Prepared prep, int candIdx, Objective obj) {
        CandSpec c = prep.candidates.get(candIdx);
        double cost = c.cost(obj);
        double pArr = c.pS1ByDeadline;
        double risk = 0.0;
        if (pArr > 0.0) {
            risk += pArr * expectedOverStudentAnswerGivenReply(prep, prep.priorBelief, candIdx, bAfter ->
                    PolicyValue.terminal(terminalRisk(prep, bAfter, 0, false, obj))).terminalRisk;
        }
        if (1.0 - pArr > 0.0) {
            risk += (1.0 - pArr) * terminalRisk(prep, prep.priorBelief, 0, false, obj);
        }
        return PolicyValue.terminal(risk).withPrependedQuestion(cost, false);
    }

    private double expectedTerminalWithLateS1(
            Prepared prep, double[] b1, int wMask, int askedS1, double p1Late, Objective obj) {
        double risk = 0.0;
        if (p1Late > 0.0) {
            risk += p1Late * expectedOverStudentAnswerGivenReply(prep, b1, askedS1, bAfter ->
                    PolicyValue.terminal(terminalRisk(prep, bAfter, wMask, true, obj))).terminalRisk;
        }
        if (1.0 - p1Late > 0.0) {
            risk += (1.0 - p1Late) * terminalRisk(prep, b1, wMask, true, obj);
        }
        return risk;
    }

    /** Checks whether candidate {@code candIdx} has constant truth across all positive-mass worlds in {@code belief}. */
    boolean isCandidateResolvedInBelief(Prepared prep, double[] belief, int candIdx) {
        boolean[] truth = prep.candidates.get(candIdx).worldTruth;
        boolean seenTrue = false;
        boolean seenFalse = false;
        for (int wi = 0; wi < belief.length; wi++) {
            if (belief[wi] > 0.0) {
                if (truth[wi]) seenTrue = true;
                else seenFalse = true;
                if (seenTrue && seenFalse) return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    interface BeliefConsumer {
        PolicyValue eval(double[] posterior);
    }

    @FunctionalInterface
    interface Stage1EvidenceConsumer {
        PolicyValue eval(double[] posterior, int wMask);
    }

    /** Marginalizes over Stage 1 passive evidence masks W arriving in (t0, min(t1, D)]. */
    PolicyValue expectedOverStage1Evidence(
            Prepared prep, double[] belief, Stage1EvidenceConsumer consumer) {
        int k = prep.channels.size();
        if (k == 0) {
            return consumer.eval(belief, 0);
        }
        int numMasks = 1 << k;
        int nW = belief.length;
        PolicyValue total = PolicyValue.zero();

        for (int wMask = 0; wMask < numMasks; wMask++) {
            double pMask = 1.0;
            for (int c = 0; c < k; c++) {
                double p1 = prep.channels.get(c).pStage1;
                pMask *= ((wMask & (1 << c)) != 0) ? p1 : (1.0 - p1);
            }
            if (pMask <= 0.0) continue;

            int numGroups = prep.sigGroupCount[wMask];
            if (numGroups == 1) {
                total = total.addWeighted(pMask, consumer.eval(belief, wMask));
                continue;
            }
            int[] gidOf = prep.sigGroupId[wMask];
            double[] groupMass = new double[numGroups];
            for (int wi = 0; wi < nW; wi++) {
                groupMass[gidOf[wi]] += belief[wi];
            }
            for (int g = 0; g < numGroups; g++) {
                double gm = groupMass[g];
                if (gm <= 0.0) continue;
                double[] cond = new double[nW];
                for (int wi = 0; wi < nW; wi++) {
                    if (gidOf[wi] == g) cond[wi] = belief[wi] / gm;
                }
                total = total.addWeighted(pMask * gm, consumer.eval(cond, wMask));
            }
        }
        return total;
    }

    /** Marginalizes over realized student answer y in {YES, NO} GIVEN that a reply arrived. */
    PolicyValue expectedOverStudentAnswerGivenReply(
            Prepared prep, double[] belief, int candIdx, BeliefConsumer consumer) {
        CandSpec cand = prep.candidates.get(candIdx);
        double sens = cand.profile.sensitivity();
        double spec = cand.profile.specificity();
        boolean[] truth = cand.worldTruth;
        int nW = belief.length;

        PolicyValue total = PolicyValue.zero();

        // Outcome YES: P(YES | X=1)=sens, P(YES | X=0)=1-spec
        double pYes = 0.0;
        double[] bYes = new double[nW];
        for (int wi = 0; wi < nW; wi++) {
            double bw = belief[wi];
            if (bw <= 0.0) continue;
            double lik = truth[wi] ? sens : (1.0 - spec);
            double unnorm = bw * lik;
            bYes[wi] = unnorm;
            pYes += unnorm;
        }
        if (pYes > 0.0) {
            for (int wi = 0; wi < nW; wi++) bYes[wi] /= pYes;
            total = total.addWeighted(pYes, consumer.eval(bYes));
        }

        // Outcome NO: P(NO | X=1)=1-sens, P(NO | X=0)=spec
        double pNo = 0.0;
        double[] bNo = new double[nW];
        for (int wi = 0; wi < nW; wi++) {
            double bw = belief[wi];
            if (bw <= 0.0) continue;
            double lik = truth[wi] ? (1.0 - sens) : spec;
            double unnorm = bw * lik;
            bNo[wi] = unnorm;
            pNo += unnorm;
        }
        if (pNo > 0.0) {
            for (int wi = 0; wi < nW; wi++) bNo[wi] /= pNo;
            total = total.addWeighted(pNo, consumer.eval(bNo));
        }

        return total;
    }

    /**
     * Exact expected terminal Bayes risk at deadline D given belief {@code belief} and
     * already-arrived passive channel mask {@code wMask}.
     *
     * <p>When {@code atStage2 == true}, remaining channels {@code c not in wMask} arrive in
     * {@code (t1, D]} with conditional probability {@code pStage2GivenNot1}. When
     * {@code atStage2 == false} (from Stage 1), each channel arrives in {@code (t0, D]} with
     * probability {@code pDeadline}.
     */
    double terminalRisk(Prepared prep, double[] belief, int wMask, boolean atStage2, Objective obj) {
        int k = prep.channels.size();
        if (k == 0) {
            return bayesRisk(prep, belief, obj);
        }

        int[] remIdx = new int[k];
        int remCount = 0;
        for (int c = 0; c < k; c++) {
            if (!atStage2 || (wMask & (1 << c)) == 0) {
                remIdx[remCount++] = c;
            }
        }
        if (remCount == 0) {
            return bayesRisk(prep, belief, obj);
        }

        int nW = belief.length;
        double expected = 0.0;
        int subMasks = 1 << remCount;
        for (int s = 0; s < subMasks; s++) {
            double prob = 1.0;
            int fullMask = atStage2 ? wMask : 0;
            for (int r = 0; r < remCount; r++) {
                int c = remIdx[r];
                ActiveChannel ch = prep.channels.get(c);
                double pArr = atStage2 ? ch.pStage2GivenNot1 : ch.pDeadline;
                if ((s & (1 << r)) != 0) {
                    prob *= pArr;
                    fullMask |= (1 << c);
                } else {
                    prob *= (1.0 - pArr);
                }
            }
            if (prob <= 0.0) continue;

            int numGroups = prep.sigGroupCount[fullMask];
            if (numGroups == 1) {
                expected += prob * bayesRisk(prep, belief, obj);
                continue;
            }
            int[] gidOf = prep.sigGroupId[fullMask];
            double[] groupMass = new double[numGroups];
            for (int wi = 0; wi < nW; wi++) {
                groupMass[gidOf[wi]] += belief[wi];
            }
            double condRisk = 0.0;
            for (int g = 0; g < numGroups; g++) {
                double gm = groupMass[g];
                if (gm <= 0.0) continue;
                double[] cond = new double[nW];
                for (int wi = 0; wi < nW; wi++) {
                    if (gidOf[wi] == g) cond[wi] = belief[wi] / gm;
                }
                condRisk += gm * bayesRisk(prep, cond, obj);
            }
            expected += prob * condRisk;
        }
        return expected;
    }

    /** Bayes-optimal terminal risk under posterior {@code belief} for the given objective. */
    double bayesRisk(Prepared prep, double[] belief, Objective obj) {
        return switch (obj) {
            case PROVISIONAL_ESTIMATE -> estimateL1RiskRupees(prep, belief);
            case PROVISIONAL_CLASSIFICATION -> classificationRisk(prep, belief);
            case STRICT_PARENTAL_ALERT -> strictTerminalRisk(prep);
        };
    }

    private double estimateL1RiskRupees(Prepared prep, double[] belief) {
        int nW = belief.length;
        // Sort active world indices by spendPaise (ascending)
        Integer[] order = new Integer[nW];
        int cnt = 0;
        for (int i = 0; i < nW; i++) {
            if (belief[i] > 0.0) order[cnt++] = i;
        }
        if (cnt <= 1) return 0.0;
        Arrays.sort(order, 0, cnt, Comparator.comparing(i -> prep.sortedSpends[i]));

        double cum = 0.0;
        BigInteger median = prep.sortedSpends[order[cnt - 1]];
        for (int k = 0; k < cnt; k++) {
            cum += belief[order[k]];
            if (cum >= 0.5 - 1e-12) {
                median = prep.sortedSpends[order[k]];
                break;
            }
        }
        double riskPaise = 0.0;
        for (int k = 0; k < cnt; k++) {
            int wi = order[k];
            riskPaise += belief[wi] * prep.sortedSpends[wi].subtract(median).abs().doubleValue();
        }
        return riskPaise / 100.0;
    }

    private double classificationRisk(Prepared prep, double[] belief) {
        double[] pBand = new double[3];
        for (int i = 0; i < belief.length; i++) {
            if (belief[i] > 0.0) pBand[prep.worldBand[i]] += belief[i];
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
        // Strict alert depends only on confirmed/certified spend; under passive evidence we compute
        // expected terminal classification risk of the conservative certified band.
        double[] pBand = new double[3];
        for (int i = 0; i < prep.priorBelief.length; i++) {
            pBand[prep.worldBand[i]] += prep.priorBelief[i];
        }
        int minBand = 2;
        for (int i = 0; i < prep.priorBelief.length; i++) {
            if (prep.priorBelief[i] > 0.0 && prep.worldBand[i] < minBand) {
                minBand = prep.worldBand[i];
            }
        }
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

    private static List<EvidenceChannel> buildChannelList(
            Prefix effVisible, RelevanceReport rel, List<CandidateId> candIds, DelayedTwoStageConfig config) {
        if (!config.channels().isEmpty()) {
            return config.channels();
        }
        // Default: one independent passive-evidence channel per distinct uncertain debit ID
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

    private static int spendBand(BigInteger spendPaise, long budgetPaise) {
        if (budgetPaise <= 0L) return 0;
        BigInteger b = BigInteger.valueOf(budgetPaise);
        if (spendPaise.compareTo(b) >= 0) return 2;
        if (spendPaise.multiply(BigInteger.valueOf(5)).compareTo(b.multiply(BigInteger.valueOf(4))) >= 0) {
            return 1;
        }
        return 0;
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

    private static Prepared indeterminatePrep(
            String reason, CausalResolution causal, RelevanceReport rel, DelayedTwoStageConfig config) {
        return new Prepared(
                false, reason, causal, rel, config,
                List.of(), new double[0], new BigInteger[0], new int[0], 0L, 1.0, 1.0,
                List.of(), List.of(), new int[0][0], new int[0]);
    }

    private static DelayedTwoStageDecision indeterminateDecision(Prepared prep) {
        ObjectivePlan est = indeterminatePlan(Objective.PROVISIONAL_ESTIMATE, prep.indeterminacyReason);
        ObjectivePlan cls = indeterminatePlan(Objective.PROVISIONAL_CLASSIFICATION, prep.indeterminacyReason);
        ObjectivePlan strict = indeterminatePlan(Objective.STRICT_PARENTAL_ALERT, prep.indeterminacyReason);
        return new DelayedTwoStageDecision(
                false, prep.indeterminacyReason, prep.causal, prep.relevance,
                0, 0, 0, est, cls, strict);
    }

    private static ObjectivePlan indeterminatePlan(Objective obj, String reason) {
        return new ObjectivePlan(
                obj, StageAction.SKIP, Optional.empty(),
                Double.NaN, Double.NaN, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0,
                Double.NaN, Double.NaN, List.of(), "INDETERMINATE: " + reason);
    }
}
