package selection;

import static ledger.Model.*;
import relevance.RelevanceModel.*;
import scheduler.AskWaitSkipModel.*;
import scheduler.CausalPrefixResolver;
import selection.CandidateSelectionModel.*;
import selection.JointWorldSnapshot.*;
import timing.*;
import timing.TimingModel.*;
import voi.*;
import voi.VoiModel.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Single-question candidate selection engine across multiple uncertain transactions.
 *
 * <p>Solves the one-step decision problem where the system may issue at most ONE confirmation
 * question at the current decision opportunity ({@link SelectionAction#ASK}), defer for
 * {@code waitSeconds} to let automatic passive evidence arrive ({@link SelectionAction#WAIT}),
 * or abstain ({@link SelectionAction#SKIP}), all compared under a common terminal decision
 * deadline {@code D = now + H}.
 *
 * <p>Supports two modes:
 * <ul>
 *   <li>{@link SelectionMode#EXACT_JOINT}: exact joint optimization over all passive-evidence
 *       channel arrival patterns and joint world posteriors (tractable for {@code k <= 6} active
 *       channels and {@code |Omega| <= 1024} joint worlds), also computing exact ground-truth
 *       expected losses for fixed-candidate and adaptive-marginal WAIT continuation policies.</li>
 *   <li>{@link SelectionMode#MARGINAL_APPROXIMATION}: polynomial-time marginal ASK-WAIT-SKIP
 *       decomposition with shared-channel passive-evidence union and component correlation
 *       grouping.</li>
 * </ul>
 *
 * <p>All causal observation-time restrictions are enforced FIRST via {@link CausalPrefixResolver}
 * before any candidate generation, relevance assessment, Bayesian VoI scoring, or selection.
 */
public final class CandidateSelectionEngine {
    public static final int MAX_EXACT_CHANNELS = 6;
    private static final double TOL = 1e-12;
    private final BayesianVoiEngine voiEngine;

    public CandidateSelectionEngine() {
        this(new BayesianVoiEngine());
    }

    public CandidateSelectionEngine(BayesianVoiEngine voiEngine) {
        this.voiEngine = Objects.requireNonNull(voiEngine);
    }

    /**
     * Selects at most one candidate to ask now (or WAIT / SKIP / INDETERMINATE) for each of the
     * three separated objectives using only information causally observable at decision time.
     */
    public SelectionDecision select(Prefix visible, SelectionConfig config) {
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);

        // Step 1: Enforce causal observation-time contract BEFORE candidate generation or scoring.
        ScheduleConfig anchor = new ScheduleConfig(
                config.baseVoiConfig(),
                config.defaultStudentLaw(),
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

        // Step 2: Evaluate Bayesian VoI with replyProbability = 1.0 (base accuracy)
        VoiConfig baseUnitVoi = unitReplyConfig(config.baseVoiConfig(),
                config.baseVoiConfig().responseModel().truePositiveRate(),
                config.baseVoiConfig().responseModel().trueNegativeRate());
        BayesianVoiEngine.Report baseReport = voiEngine.evaluate(effVisible, baseUnitVoi);
        RelevanceReport rel = baseReport.operational();

        if (rel.indeterminate()) {
            String reason = "Period operationally indeterminate: " + rel.reason();
            return new SelectionDecision(
                    causal, true, rel.reason(), false, false, 0, 0,
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectiveSelection.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
        }

        // Collect all target-period candidates from baseReport
        List<BayesianVoiEngine.Candidate> allCands = baseReport.candidates();
        if (allCands.isEmpty()) {
            String reason = "No unresolved uncertain candidates in target period; SKIP.";
            return new SelectionDecision(
                    causal, false, IndeterminateReason.NONE, true, true, 0, 1,
                    skipEmpty(Objective.PROVISIONAL_ESTIMATE, reason),
                    skipEmpty(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    skipEmpty(Objective.STRICT_PARENTAL_ALERT, reason));
        }

        // Build component map and (if potentially exact) joint world snapshot
        boolean wantJoint = config.selectionMode() != SelectionMode.MARGINAL_APPROXIMATION;
        SnapshotResult snap = JointWorldSnapshot.build(effVisible, rel.period(), baseUnitVoi, wantJoint);

        // Verify joint snapshot consistency against frozen ledger snapshot if built
        boolean jointVerified = false;
        if (wantJoint && snap.valid() && !snap.jointLimitExceeded() && !snap.jointWorlds().isEmpty()) {
            var actualSpend = effVisible.snapshot().period(rel.period()).spend();
            jointVerified = actualSpend.low().equals(snap.minSpend())
                    && actualSpend.high().equals(snap.maxSpend());
        }

        // Build eligible candidate descriptors (supporting per-candidate accuracy/delay/cost overrides)
        Map<String, BayesianVoiEngine.Report> overrideReports = new HashMap<>();
        List<CandInfo> cands = new ArrayList<>();
        Set<String> activeTargetDebitIds = new TreeSet<>();

        for (BayesianVoiEngine.Candidate bc : allCands) {
            CandidateId cid = bc.id();
            CandidateTimingProfile ov = config.candidateOverrides().get(cid);
            BayesianVoiEngine.Candidate effectiveBc = bc;
            double tpr = config.baseVoiConfig().responseModel().truePositiveRate();
            double tnr = config.baseVoiConfig().responseModel().trueNegativeRate();
            DiscreteArrivalLaw sLaw = config.defaultStudentLaw();
            double estCost = config.baseVoiConfig().estimateQuestionCostRupees();
            double clsCost = config.baseVoiConfig().classificationQuestionCost();
            double alertCost = config.baseVoiConfig().alertQuestionCost();

            if (ov != null) {
                tpr = ov.truePositiveRate();
                tnr = ov.trueNegativeRate();
                sLaw = ov.studentLaw();
                estCost = ov.estimateCostRupees();
                clsCost = ov.classificationCost();
                alertCost = ov.alertCost();
                String accKey = tpr + "|" + tnr;
                BayesianVoiEngine.Report ovRep = overrideReports.computeIfAbsent(accKey, k ->
                        voiEngine.evaluate(effVisible, unitReplyConfig(config.baseVoiConfig(),
                                ov.truePositiveRate(), ov.trueNegativeRate())));
                effectiveBc = ovRep.find(cid).orElse(bc);
            }

            boolean eligible = effectiveBc.status() == BayesianVoiEngine.Status.SCORED
                    && effectiveBc.result().isPresent()
                    && effectiveBc.relevance() != RelevanceStatus.INDETERMINATE;

            int compId = snap.debitComponentId().getOrDefault(cid.primaryId(), -1);
            long obs1 = snap.debitObservedAt().getOrDefault(cid.primaryId(), causal.decisionEpochSeconds());
            long obs2 = cid.kind() == CandidateKind.DUPLICATE_PAIR
                    ? snap.debitObservedAt().getOrDefault(cid.secondaryId(), obs1)
                    : obs1;
            long earliestObs = Math.min(obs1, obs2);
            long amt = snap.debitAmountPaise().getOrDefault(cid.primaryId(), 0L);

            Set<String> touchedDebits = new TreeSet<>();
            touchedDebits.add(cid.primaryId());
            if (cid.kind() == CandidateKind.DUPLICATE_PAIR) touchedDebits.add(cid.secondaryId());
            if (eligible) activeTargetDebitIds.addAll(touchedDebits);

            long remH = config.remainingDeadlineSeconds();
            long remAfterWait = Math.subtractExact(remH, config.waitSeconds());
            double pSNow = sLaw.cdfBySeconds(remH);
            double pSAfter = sLaw.cdfBySeconds(remAfterWait);

            VoiConfig candUnitVoi = unitReplyConfig(config.baseVoiConfig(), tpr, tnr);

            cands.add(new CandInfo(
                    cid, compId, touchedDebits, eligible, effectiveBc.status(),
                    effectiveBc.result().orElse(null), earliestObs, amt,
                    sLaw, estCost, clsCost, alertCost, pSNow, pSAfter, candUnitVoi));
        }

        // Compute correlated sibling lists per component
        Map<Integer, List<CandidateId>> byComp = new HashMap<>();
        for (CandInfo ci : cands) {
            if (ci.compId >= 0) {
                byComp.computeIfAbsent(ci.compId, k -> new ArrayList<>()).add(ci.id);
            }
        }
        for (List<CandidateId> list : byComp.values()) {
            list.sort(CandidateSelectionEngine::compareCandidateIds);
        }

        List<CandInfo> eligibleCands = cands.stream().filter(c -> c.eligible).toList();
        if (eligibleCands.isEmpty()) {
            String reason = "All candidates operationally indeterminate or unscored; abstaining.";
            return new SelectionDecision(
                    causal, false, IndeterminateReason.NONE, false, false, 0,
                    snap.jointWorlds().size(),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectiveSelection.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
        }

        // Step 3: Build effective passive-evidence channels covering activeTargetDebitIds
        List<ActiveChannel> activeChannels = buildActiveChannels(
                config, activeTargetDebitIds, snap.debitObservedAt(), causal.decisionEpochSeconds());
        if (activeChannels == null) {
            String reason = "Zero-probability conditioning event in passive evidence channel.";
            return new SelectionDecision(
                    causal, false, IndeterminateReason.NONE, false, false, 0,
                    snap.jointWorlds().size(),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectiveSelection.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
        }

        // Step 4: Choose solver mode (EXACT_JOINT vs MARGINAL_APPROXIMATION)
        boolean canExact = jointVerified && activeChannels.size() <= MAX_EXACT_CHANNELS;
        if (config.selectionMode() == SelectionMode.EXACT_JOINT && !canExact) {
            String reason = "EXACT_JOINT limit exceeded (channels=" + activeChannels.size()
                    + " > " + MAX_EXACT_CHANNELS + " or jointWorlds=" + snap.jointWorlds().size()
                    + " > " + JointWorldSnapshot.MAX_JOINT_WORLDS + "); use AUTO or MARGINAL_APPROXIMATION.";
            return new SelectionDecision(
                    causal, false, IndeterminateReason.COMPUTATIONAL_OVERFLOW, false, false,
                    activeChannels.size(), snap.jointWorlds().size(),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_ESTIMATE, reason),
                    ObjectiveSelection.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, reason),
                    ObjectiveSelection.indeterminate(Objective.STRICT_PARENTAL_ALERT, reason));
        }

        boolean useExact = (config.selectionMode() == SelectionMode.EXACT_JOINT)
                || (config.selectionMode() == SelectionMode.AUTO && canExact);

        ObjectiveSelection estSel;
        ObjectiveSelection clsSel;
        ObjectiveSelection strictSel;

        if (useExact) {
            ExactJointResult ej = solveExactJoint(
                    snap.jointWorlds(), rel.budget(), cands, eligibleCands, byComp, activeChannels);
            estSel = ej.est;
            clsSel = ej.cls;
            strictSel = ej.strict;
        } else {
            estSel = solveMarginal(Objective.PROVISIONAL_ESTIMATE, cands, eligibleCands, byComp, activeChannels);
            clsSel = solveMarginal(Objective.PROVISIONAL_CLASSIFICATION, cands, eligibleCands, byComp, activeChannels);
            strictSel = solveMarginal(Objective.STRICT_PARENTAL_ALERT, cands, eligibleCands, byComp, activeChannels);
        }

        return new SelectionDecision(
                causal, false, IndeterminateReason.NONE, true, useExact,
                activeChannels.size(), snap.jointWorlds().size(),
                estSel, clsSel, strictSel);
    }

    // ==================== Exact Joint Solver (k <= 6 channels, |Omega| <= 1024) ====================

    private record ExactJointResult(ObjectiveSelection est, ObjectiveSelection cls, ObjectiveSelection strict) {}

    private static ExactJointResult solveExactJoint(
            List<JointWorld> worlds,
            long budget,
            List<CandInfo> allCands,
            List<CandInfo> eligible,
            Map<Integer, List<CandidateId>> byComp,
            List<ActiveChannel> channels) {
        int k = channels.size();
        int m = eligible.size();
        int numMasks = 1 << k;

        BigDecimal totalWeight = BigDecimal.ZERO;
        for (JointWorld jw : worlds) totalWeight = totalWeight.add(jw.weight());
        double totalWeightD = totalWeight.doubleValue();

        // Precompute deadline channel probabilities and exact conditional risks per uMask
        double[] probU = new double[numMasks];
        double[] rSkipEst = new double[numMasks];
        double[] rSkipCls = new double[numMasks];
        double[] rSkipStrict = new double[numMasks];
        double[][] rAnsEst = new double[numMasks][m];
        double[][] rAnsCls = new double[numMasks][m];

        for (int uMask = 0; uMask < numMasks; uMask++) {
            double p = 1.0;
            for (int g = 0; g < k; g++) {
                p *= ((uMask & (1 << g)) != 0) ? channels.get(g).pDead : (1.0 - channels.get(g).pDead);
            }
            probU[uMask] = p;
            List<String> revDebits = revealedDebits(channels, uMask);
            Map<List<Integer>, List<JointWorld>> parts = partitionWorlds(worlds, revDebits);

            double sEst = 0.0, sCls = 0.0, sStrict = 0.0;
            double[] aEst = new double[m];
            double[] aCls = new double[m];

            for (List<JointWorld> group : parts.values()) {
                double gw = sumWeight(group) / totalWeightD;
                for (int i = 0; i < m; i++) {
                    CandInfo ci = eligible.get(i);
                    BayesRisk.Result br = evalGroup(group, ci.id, budget, ci.unitVoi);
                    if (i == 0) {
                        sEst += gw * br.estimate().r0().doubleValue();
                        sCls += gw * br.classification().r0().doubleValue();
                        sStrict += gw * br.strict().risk().doubleValue();
                    }
                    aEst[i] += gw * br.estimate().r1().doubleValue();
                    aCls[i] += gw * br.classification().r1().doubleValue();
                }
            }
            rSkipEst[uMask] = sEst;
            rSkipCls[uMask] = sCls;
            rSkipStrict[uMask] = sStrict;
            rAnsEst[uMask] = aEst;
            rAnsCls[uMask] = aCls;
        }

        // Exact SKIP expected loss (common baseline!)
        double skipEst = 0.0, skipCls = 0.0, skipStrict = 0.0;
        for (int uMask = 0; uMask < numMasks; uMask++) {
            skipEst += probU[uMask] * rSkipEst[uMask];
            skipCls += probU[uMask] * rSkipCls[uMask];
            skipStrict += probU[uMask] * rSkipStrict[uMask];
        }

        // Exact ASK(x_i) expected loss for every eligible candidate
        double[] askEst = new double[m];
        double[] askCls = new double[m];
        double[] askStrict = new double[m];
        for (int i = 0; i < m; i++) {
            CandInfo ci = eligible.get(i);
            double eLoss = ci.estCost;
            double cLoss = ci.clsCost;
            double sLoss = ci.alertCost + skipStrict; // soft student reply has zero gain on strict alert
            for (int uMask = 0; uMask < numMasks; uMask++) {
                double pu = probU[uMask];
                if (pu == 0.0) continue;
                eLoss += pu * (ci.pSNow * rAnsEst[uMask][i] + (1.0 - ci.pSNow) * rSkipEst[uMask]);
                cLoss += pu * (ci.pSNow * rAnsCls[uMask][i] + (1.0 - ci.pSNow) * rSkipCls[uMask]);
            }
            askEst[i] = eLoss;
            askCls[i] = cLoss;
            askStrict[i] = sLoss;
        }

        // Exact WAIT(w) expected losses across all continuation policies:
        // 1. Exact adaptive continuation (optimal over {SKIP, ASK(x_1)..ASK(x_m)})
        // 2. Exact restricted fixed-candidate continuation (min(cSkip, cAsk[i]))
        // 3. Marginal fixed-candidate continuation (checkpoint marginal rule restricted to {SKIP, ASK(i)})
        // 4. Marginal adaptive reselection (checkpoint marginal rule across all eligible candidates)
        double waitEst = 0.0, waitCls = 0.0;
        double waitMargAdaptEst = 0.0, waitMargAdaptCls = 0.0;
        double[] waitSingleEst = new double[m];
        double[] waitSingleCls = new double[m];
        double[] waitMargFixedEst = new double[m];
        double[] waitMargFixedCls = new double[m];
        double[] contWinWeightEst = new double[m];
        double[] contWinWeightCls = new double[m];

        int allBits = numMasks - 1;
        for (int wMask = 0; wMask < numMasks; wMask++) {
            double pW = 1.0;
            for (int g = 0; g < k; g++) {
                pW *= ((wMask & (1 << g)) != 0) ? channels.get(g).pWait : (1.0 - channels.get(g).pWait);
            }
            if (pW <= 0.0) continue;

            // Conditional arrival probabilities in (w, H] for channels NOT in wMask
            int remMask = allBits ^ wMask;
            List<String> revW = revealedDebits(channels, wMask);
            Set<String> revWSet = new HashSet<>(revW);
            Map<List<Integer>, List<JointWorld>> wParts = partitionWorlds(worlds, revW);

            for (List<JointWorld> wGroup : wParts.values()) {
                double wGroupWeight = sumWeight(wGroup);
                double pBranch = pW * (wGroupWeight / totalWeightD);

                double cSkipEst = 0.0, cSkipCls = 0.0;
                double[] cAskEst = new double[m];
                double[] cAskCls = new double[m];
                for (int i = 0; i < m; i++) {
                    cAskEst[i] = eligible.get(i).estCost;
                    cAskCls[i] = eligible.get(i).clsCost;
                }

                // Iterate over all subsets addMask of remMask for exact ground-truth conditional losses
                for (int addMask = remMask; ; addMask = (addMask - 1) & remMask) {
                    double pAdd = 1.0;
                    for (int g = 0; g < k; g++) {
                        if ((remMask & (1 << g)) != 0) {
                            double pa = channels.get(g).pAfterWait;
                            pAdd *= ((addMask & (1 << g)) != 0) ? pa : (1.0 - pa);
                        }
                    }
                    if (pAdd > 0.0) {
                        int uMask = wMask | addMask;
                        List<String> revU = revealedDebits(channels, uMask);
                        Map<List<Integer>, List<JointWorld>> uParts = partitionWorlds(wGroup, revU);
                        for (List<JointWorld> uGroup : uParts.values()) {
                            double ugProb = pAdd * (sumWeight(uGroup) / wGroupWeight);
                            for (int i = 0; i < m; i++) {
                                CandInfo ci = eligible.get(i);
                                BayesRisk.Result br = evalGroup(uGroup, ci.id, budget, ci.unitVoi);
                                double r0E = br.estimate().r0().doubleValue();
                                double r1E = br.estimate().r1().doubleValue();
                                double r0C = br.classification().r0().doubleValue();
                                double r1C = br.classification().r1().doubleValue();
                                if (i == 0) {
                                    cSkipEst += ugProb * r0E;
                                    cSkipCls += ugProb * r0C;
                                }
                                cAskEst[i] += ugProb * (ci.pSAfter * r1E + (1.0 - ci.pSAfter) * r0E);
                                cAskCls[i] += ugProb * (ci.pSAfter * r1C + (1.0 - ci.pSAfter) * r0C);
                            }
                        }
                    }
                    if (addMask == 0) break;
                }

                // 1. Optimal exact adaptive continuation & exact restricted fixed-candidate continuation
                double bestEst = cSkipEst;
                int bestIdxEst = -1;
                double bestCls = cSkipCls;
                int bestIdxCls = -1;
                for (int i = 0; i < m; i++) {
                    waitSingleEst[i] += pBranch * Math.min(cSkipEst, cAskEst[i]);
                    waitSingleCls[i] += pBranch * Math.min(cSkipCls, cAskCls[i]);
                    if (cAskEst[i] < bestEst - TOL) {
                        bestEst = cAskEst[i];
                        bestIdxEst = i;
                    }
                    if (cAskCls[i] < bestCls - TOL) {
                        bestCls = cAskCls[i];
                        bestIdxCls = i;
                    }
                }
                waitEst += pBranch * bestEst;
                waitCls += pBranch * bestCls;
                if (bestIdxEst >= 0) contWinWeightEst[bestIdxEst] += pBranch;
                if (bestIdxCls >= 0) contWinWeightCls[bestIdxCls] += pBranch;

                // 2. Marginal continuation policies at checkpoint t = now + w using ONLY causal
                //    checkpoint information (wGroup, wMask, remaining pAfterWait, pSAfter),
                //    scored under the EXACT ground-truth conditional losses (cSkip, cAsk[i])!
                double[] margGainEst = new double[m];
                double[] margGainCls = new double[m];
                for (int i = 0; i < m; i++) {
                    CandInfo ci = eligible.get(i);
                    BayesRisk.Result wBr = evalGroup(wGroup, ci.id, budget, ci.unitVoi);
                    double wEvsiEst = wBr.estimate().evsi().doubleValue();
                    double wEvsiCls = wBr.classification().evsi().doubleValue();
                    double pEvRem = remainingUnionChannelProb(ci, channels, wMask, revWSet);

                    margGainEst[i] = (1.0 - pEvRem) * ci.pSAfter * wEvsiEst - ci.estCost;
                    margGainCls[i] = (1.0 - pEvRem) * ci.pSAfter * wEvsiCls - ci.clsCost;

                    // Fixed-candidate marginal continuation (restricted to {SKIP, ASK(i)})
                    waitMargFixedEst[i] += pBranch * (margGainEst[i] > TOL ? cAskEst[i] : cSkipEst);
                    waitMargFixedCls[i] += pBranch * (margGainCls[i] > TOL ? cAskCls[i] : cSkipCls);
                }

                // Adaptive marginal reselection at checkpoint t = now + w
                int bestMargEstIdx = selectBestMarginalCheckpoint(eligible, margGainEst, Objective.PROVISIONAL_ESTIMATE);
                int bestMargClsIdx = selectBestMarginalCheckpoint(eligible, margGainCls, Objective.PROVISIONAL_CLASSIFICATION);
                waitMargAdaptEst += pBranch * (bestMargEstIdx >= 0 ? cAskEst[bestMargEstIdx] : cSkipEst);
                waitMargAdaptCls += pBranch * (bestMargClsIdx >= 0 ? cAskCls[bestMargClsIdx] : cSkipCls);
            }
        }

        ExactContinuationEvaluation estCont = new ExactContinuationEvaluation(
                waitEst, waitMargAdaptEst,
                toCandidateMap(eligible, waitMargFixedEst),
                toCandidateMap(eligible, waitSingleEst));
        ExactContinuationEvaluation clsCont = new ExactContinuationEvaluation(
                waitCls, waitMargAdaptCls,
                toCandidateMap(eligible, waitMargFixedCls),
                toCandidateMap(eligible, waitSingleCls));
        Map<CandidateId, Double> strictConstMap = new LinkedHashMap<>();
        for (CandInfo ci : eligible) strictConstMap.put(ci.id, skipStrict);
        ExactContinuationEvaluation strictCont = new ExactContinuationEvaluation(
                skipStrict, skipStrict, strictConstMap, strictConstMap);

        ObjectiveSelection estSel = buildSelection(
                Objective.PROVISIONAL_ESTIMATE, true, allCands, eligible, byComp, channels,
                skipEst, waitEst, askEst, waitSingleEst, contWinWeightEst, Optional.of(estCont));
        ObjectiveSelection clsSel = buildSelection(
                Objective.PROVISIONAL_CLASSIFICATION, true, allCands, eligible, byComp, channels,
                skipCls, waitCls, askCls, waitSingleCls, contWinWeightCls, Optional.of(clsCont));
        ObjectiveSelection strictSel = buildSelection(
                Objective.STRICT_PARENTAL_ALERT, true, allCands, eligible, byComp, channels,
                skipStrict, skipStrict, askStrict, new double[m], new double[m], Optional.of(strictCont));
        return new ExactJointResult(estSel, clsSel, strictSel);
    }

    // ==================== Polynomial-Time Marginal Approximation ====================

    private static ObjectiveSelection solveMarginal(
            Objective objective,
            List<CandInfo> allCands,
            List<CandInfo> eligible,
            Map<Integer, List<CandidateId>> byComp,
            List<ActiveChannel> channels) {
        int m = eligible.size();
        // Common static baseline R_prior (identical across all eligible candidates in the period)
        double commonPriorRisk = priorRiskOf(eligible.get(0), objective);

        double[] askLoss = new double[m];
        double[] waitSingleLoss = new double[m];
        double[] contWeight = new double[m];
        double bestWaitLoss = commonPriorRisk;

        for (int i = 0; i < m; i++) {
            CandInfo ci = eligible.get(i);
            double[] pEv = unionChannelProbs(ci, channels);
            double pEvW = pEv[0];
            double pEvD = pEv[1];
            double evsi1 = evsi1Of(ci, objective);
            double cost = costOf(ci, objective);

            // Marginal incremental gains against common baseline:
            double gainAsk = (1.0 - pEvD) * ci.pSNow * evsi1 - cost;
            double gainWait = Math.max(0.0, (1.0 - pEvD) * ci.pSAfter * evsi1 - (1.0 - pEvW) * cost);

            askLoss[i] = commonPriorRisk - gainAsk;
            waitSingleLoss[i] = commonPriorRisk - gainWait;
            if (waitSingleLoss[i] < bestWaitLoss - TOL) {
                bestWaitLoss = waitSingleLoss[i];
            }
            if (gainWait > TOL) contWeight[i] = gainWait;
        }

        return buildSelection(
                objective, false, allCands, eligible, byComp, channels,
                commonPriorRisk, bestWaitLoss, askLoss, waitSingleLoss, contWeight, Optional.empty());
    }

    // ==================== Deterministic Ranking, Redundancy & Action Selection ====================

    private static ObjectiveSelection buildSelection(
            Objective objective,
            boolean exactSolved,
            List<CandInfo> allCands,
            List<CandInfo> eligible,
            Map<Integer, List<CandidateId>> byComp,
            List<ActiveChannel> channels,
            double skipLoss,
            double waitLoss,
            double[] askLoss,
            double[] waitSingleLoss,
            double[] contWeight,
            Optional<ExactContinuationEvaluation> exactContinuationEval) {
        Map<CandidateId, Integer> eligIdx = new HashMap<>();
        for (int i = 0; i < eligible.size(); i++) eligIdx.put(eligible.get(i).id, i);

        // Sort eligible candidates deterministically by:
        // 1. Lowest askExpectedLoss (within TOL)
        // 2. Lowest interruptionCost (within TOL)
        // 3. Earliest observation time (older unresolved first)
        // 4. Canonical CandidateId (EXISTENCE before DUPLICATE_PAIR, then primaryId, secondaryId)
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < eligible.size(); i++) order.add(i);
        order.sort((ia, ib) -> {
            int c1 = compareDoubleTol(askLoss[ia], askLoss[ib]);
            if (c1 != 0) return c1;
            CandInfo a = eligible.get(ia), b = eligible.get(ib);
            int c2 = compareDoubleTol(costOf(a, objective), costOf(b, objective));
            if (c2 != 0) return c2;
            int c3 = Long.compare(a.earliestObs, b.earliestObs);
            if (c3 != 0) return c3;
            return compareCandidateIds(a.id, b.id);
        });

        // Mark redundant/overlapping siblings within the same connected component
        Map<Integer, Integer> bestPerComponent = new HashMap<>();
        Set<CandidateId> redundant = new HashSet<>();
        for (int idx : order) {
            CandInfo ci = eligible.get(idx);
            if (ci.compId >= 0) {
                Integer rep = bestPerComponent.putIfAbsent(ci.compId, idx);
                if (rep != null) {
                    CandInfo repCand = eligible.get(rep);
                    boolean sameScore = compareDoubleTol(askLoss[idx], askLoss[rep]) == 0
                            && compareDoubleTol(evsi1Of(ci, objective), evsi1Of(repCand, objective)) == 0;
                    if (sameScore || ci.id.kind() == repCand.id.kind()) {
                        redundant.add(ci.id);
                    }
                }
            }
        }

        List<CandidateEvaluation> evals = new ArrayList<>();
        for (int idx : order) {
            CandInfo ci = eligible.get(idx);
            double[] pEv = unionChannelProbs(ci, channels);
            double gain = skipLoss - askLoss[idx];
            List<CandidateId> siblings = siblingsOf(ci, byComp);
            boolean isRed = redundant.contains(ci.id);
            String note = isRed
                    ? "Correlated/redundant candidate in component " + ci.compId
                            + " (non-additive with higher-ranked sibling)."
                    : (gain > TOL
                            ? String.format(Locale.ROOT, "Positive incremental gain %.4f over SKIP.", gain)
                            : String.format(Locale.ROOT, "Non-positive incremental gain %.4f over SKIP.", gain));
            evals.add(new CandidateEvaluation(
                    ci.id, ci.compId, siblings, true, isRed,
                    ci.earliestObs, ci.amountPaise,
                    pEv[0], pEv[1], ci.pSNow, ci.pSAfter,
                    evsi1Of(ci, objective), askLoss[idx], gain, waitSingleLoss[idx],
                    costOf(ci, objective), note));
        }

        // Append ineligible/excluded candidates transparently at the end
        for (CandInfo ci : allCands) {
            if (eligIdx.containsKey(ci.id)) continue;
            evals.add(new CandidateEvaluation(
                    ci.id, ci.compId, siblingsOf(ci, byComp), false, false,
                    ci.earliestObs, ci.amountPaise,
                    Double.NaN, Double.NaN, ci.pSNow, ci.pSAfter,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    costOf(ci, objective), "Excluded: Bayesian VoI status=" + ci.status));
        }

        // Best ASK candidate
        int bestAskIdx = order.get(0);
        double bestAskLoss = askLoss[bestAskIdx];

        // Best WAIT continuation candidate (for explainability and marginal fixed-candidate policy)
        Optional<CandidateId> bestWaitCont = Optional.empty();
        double bestContScore = 0.0;
        for (int idx : order) {
            if (contWeight[idx] > bestContScore + TOL) {
                bestContScore = contWeight[idx];
                bestWaitCont = Optional.of(eligible.get(idx).id);
            }
        }

        // Strict parental alert safeguard: SKIP always dominates soft student answers
        if (objective == Objective.STRICT_PARENTAL_ALERT) {
            return new ObjectiveSelection(
                    objective, SelectionAction.SKIP, Optional.empty(), Optional.empty(),
                    WaitContinuationPolicy.NONE, exactSolved,
                    skipLoss, skipLoss, skipLoss, 0.0, evals, exactContinuationEval,
                    "Strict parental alert gate ignores soft student answers; SKIP dominates all candidates.");
        }

        // Parsimony tie-breaking: SKIP > WAIT > ASK
        double minLoss = Math.min(skipLoss, Math.min(waitLoss, bestAskLoss));
        if (skipLoss <= minLoss + TOL) {
            return new ObjectiveSelection(
                    objective, SelectionAction.SKIP, Optional.empty(), Optional.empty(),
                    WaitContinuationPolicy.NONE, exactSolved,
                    skipLoss, skipLoss, waitLoss, 0.0, evals, exactContinuationEval,
                    "No candidate achieves positive expected net loss reduction over SKIP.");
        }
        if (waitLoss < bestAskLoss - TOL) {
            WaitContinuationPolicy contPol = exactSolved
                    ? WaitContinuationPolicy.EXACT_ADAPTIVE_RESELECTION
                    : WaitContinuationPolicy.FIXED_CANDIDATE;
            return new ObjectiveSelection(
                    objective, SelectionAction.WAIT, Optional.empty(), bestWaitCont,
                    contPol, exactSolved,
                    skipLoss, waitLoss, waitLoss, skipLoss - waitLoss, evals, exactContinuationEval,
                    String.format(Locale.ROOT,
                            "WAIT beats immediate ASK on all candidates (expected loss %.4f < best ASK %.4f; policy=%s).",
                            waitLoss, bestAskLoss, contPol));
        }
        CandidateId chosen = eligible.get(bestAskIdx).id;
        return new ObjectiveSelection(
                objective, SelectionAction.ASK, Optional.of(chosen), Optional.empty(),
                WaitContinuationPolicy.NONE, exactSolved,
                skipLoss, bestAskLoss, waitLoss, skipLoss - bestAskLoss, evals, exactContinuationEval,
                String.format(Locale.ROOT,
                        "ASK %s minimizes expected total loss (%.4f vs SKIP %.4f, WAIT %.4f; mode=%s).",
                        chosen, bestAskLoss, skipLoss, waitLoss, exactSolved ? "EXACT_JOINT" : "MARGINAL"));
    }

    // ==================== Internal Helpers ====================

    private record CandInfo(
            CandidateId id,
            int compId,
            Set<String> touchedDebits,
            boolean eligible,
            BayesianVoiEngine.Status status,
            BayesRisk.Result voiResult,
            long earliestObs,
            long amountPaise,
            DiscreteArrivalLaw studentLaw,
            double estCost,
            double clsCost,
            double alertCost,
            double pSNow,
            double pSAfter,
            VoiConfig unitVoi) {}

    private record ActiveChannel(
            String channelId,
            Set<String> coveredDebits,
            double pWait,
            double pDead,
            double pAfterWait) {}

    private static List<ActiveChannel> buildActiveChannels(
            SelectionConfig config,
            Set<String> activeDebits,
            Map<String, Long> debitObservedAt,
            long decisionEpoch) {
        List<ActiveChannel> out = new ArrayList<>();
        Set<String> covered = new HashSet<>();
        long remH = config.remainingDeadlineSeconds();
        long w = config.waitSeconds();

        for (PassiveEvidenceChannel ch : config.explicitChannels()) {
            Set<String> inter = new TreeSet<>(ch.coveredDebitIds());
            inter.retainAll(activeDebits);
            if (inter.isEmpty()) continue;
            long elapsed = Math.subtractExact(config.nowSeconds(), ch.originSeconds());
            WaitState ws = elapsed == 0L ? WaitState.unconditioned() : WaitState.noArrivalThrough(elapsed);
            OptionalDouble pWOpt = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws, w);
            OptionalDouble pDOpt = ch.evidenceLaw().conditionalCdfByRemainingSeconds(ws, remH);
            if (pWOpt.isEmpty() || pDOpt.isEmpty()) return null;
            double pW = pWOpt.getAsDouble();
            double pD = pDOpt.getAsDouble();
            double pAfter = (1.0 - pW) > 0.0 ? (pD - pW) / (1.0 - pW) : 0.0;
            out.add(new ActiveChannel(ch.channelId(), inter, pW, pD, pAfter));
            covered.addAll(inter);
        }

        // Auto-create default per-debit channels for any active debit not covered by an explicit channel
        for (String debitId : activeDebits) {
            if (covered.contains(debitId)) continue;
            long obsEpoch = debitObservedAt.getOrDefault(debitId, decisionEpoch);
            long elapsed = Math.max(0L, Math.subtractExact(decisionEpoch, obsEpoch));
            WaitState ws = elapsed == 0L ? WaitState.unconditioned() : WaitState.noArrivalThrough(elapsed);
            OptionalDouble pWOpt = config.defaultEvidenceLaw().conditionalCdfByRemainingSeconds(ws, w);
            OptionalDouble pDOpt = config.defaultEvidenceLaw().conditionalCdfByRemainingSeconds(ws, remH);
            if (pWOpt.isEmpty() || pDOpt.isEmpty()) return null;
            double pW = pWOpt.getAsDouble();
            double pD = pDOpt.getAsDouble();
            double pAfter = (1.0 - pW) > 0.0 ? (pD - pW) / (1.0 - pW) : 0.0;
            out.add(new ActiveChannel("default:" + debitId, Set.of(debitId), pW, pD, pAfter));
        }
        return out;
    }

    private static double[] unionChannelProbs(CandInfo ci, List<ActiveChannel> channels) {
        double survW = 1.0, survD = 1.0;
        for (ActiveChannel ch : channels) {
            boolean coversAll = ch.coveredDebits.containsAll(ci.touchedDebits);
            if (coversAll) {
                survW *= (1.0 - ch.pWait);
                survD *= (1.0 - ch.pDead);
            }
        }
        return new double[]{1.0 - survW, 1.0 - survD};
    }

    /**
     * Computes the marginal probability that remaining unrevealed debits of {@code ci} are
     * resolved by passive evidence in {@code (w, H]} given {@code wMask} already arrived in {@code [0, w]}.
     */
    private static double remainingUnionChannelProb(
            CandInfo ci, List<ActiveChannel> channels, int wMask, Set<String> revWSet) {
        Set<String> unrevealed = new TreeSet<>();
        for (String d : ci.touchedDebits) {
            if (!revWSet.contains(d)) unrevealed.add(d);
        }
        if (unrevealed.isEmpty()) return 1.0;
        double surv = 1.0;
        for (int g = 0; g < channels.size(); g++) {
            if ((wMask & (1 << g)) == 0 && channels.get(g).coveredDebits.containsAll(unrevealed)) {
                surv *= (1.0 - channels.get(g).pAfterWait);
            }
        }
        return 1.0 - surv;
    }

    /**
     * Selects the best candidate at checkpoint {@code t = now + w} under the marginal rule,
     * returning {@code -1} if no candidate achieves strictly positive marginal gain ({@code > TOL}).
     */
    private static int selectBestMarginalCheckpoint(
            List<CandInfo> eligible, double[] margGain, Objective objective) {
        int bestIdx = -1;
        for (int i = 0; i < eligible.size(); i++) {
            if (margGain[i] <= TOL) continue;
            if (bestIdx < 0) {
                bestIdx = i;
                continue;
            }
            // Maximize margGain; tie-break by lowest cost, earliest obs, canonical CandidateId
            int cGain = compareDoubleTol(margGain[bestIdx], margGain[i]); // negative if i has larger gain
            if (cGain < 0) {
                bestIdx = i;
            } else if (cGain == 0) {
                CandInfo a = eligible.get(i), b = eligible.get(bestIdx);
                int cCost = compareDoubleTol(costOf(a, objective), costOf(b, objective));
                if (cCost < 0
                        || (cCost == 0 && a.earliestObs < b.earliestObs)
                        || (cCost == 0 && a.earliestObs == b.earliestObs
                        && compareCandidateIds(a.id, b.id) < 0)) {
                    bestIdx = i;
                }
            }
        }
        return bestIdx;
    }

    private static Map<CandidateId, Double> toCandidateMap(List<CandInfo> eligible, double[] values) {
        Map<CandidateId, Double> map = new LinkedHashMap<>();
        for (int i = 0; i < eligible.size(); i++) {
            map.put(eligible.get(i).id, values[i]);
        }
        return map;
    }

    private static List<String> revealedDebits(List<ActiveChannel> channels, int mask) {
        if (mask == 0) return List.of();
        TreeSet<String> s = new TreeSet<>();
        for (int g = 0; g < channels.size(); g++) {
            if ((mask & (1 << g)) != 0) s.addAll(channels.get(g).coveredDebits);
        }
        return new ArrayList<>(s);
    }

    private static Map<List<Integer>, List<JointWorld>> partitionWorlds(
            List<JointWorld> worlds, List<String> sortedRevealed) {
        Map<List<Integer>, List<JointWorld>> parts = new LinkedHashMap<>();
        for (JointWorld jw : worlds) {
            parts.computeIfAbsent(jw.evidenceSignature(sortedRevealed), k -> new ArrayList<>()).add(jw);
        }
        return parts;
    }

    private static double sumWeight(List<JointWorld> group) {
        BigDecimal s = BigDecimal.ZERO;
        for (JointWorld jw : group) s = s.add(jw.weight());
        return s.doubleValue();
    }

    private static BayesRisk.Result evalGroup(
            List<JointWorld> group, CandidateId cid, long budget, VoiConfig unitVoi) {
        List<BayesRisk.Atom> atoms = new ArrayList<>(group.size());
        for (JointWorld jw : group) {
            atoms.add(new BayesRisk.Atom(jw.spend(), jw.truth(cid), jw.weight()));
        }
        return BayesRisk.evaluate(atoms, budget, unitVoi);
    }

    private static VoiConfig unitReplyConfig(VoiConfig base, double tpr, double tnr) {
        return new VoiConfig(
                base.priorKind(), base.weakErrorPenalty(), base.answerDisagreementPenalty(),
                new ResponseModel(1.0, tpr, tnr),
                base.futureSpendPaise(), base.falseAlertCost(), base.missedAlertCost(),
                base.estimateQuestionCostRupees(), base.classificationQuestionCost(), base.alertQuestionCost());
    }

    private static double priorRiskOf(CandInfo ci, Objective obj) {
        return switch (obj) {
            case PROVISIONAL_ESTIMATE -> ci.voiResult.estimate().r0().doubleValue();
            case PROVISIONAL_CLASSIFICATION -> ci.voiResult.classification().r0().doubleValue();
            case STRICT_PARENTAL_ALERT -> ci.voiResult.strict().risk().doubleValue();
        };
    }

    private static double evsi1Of(CandInfo ci, Objective obj) {
        return switch (obj) {
            case PROVISIONAL_ESTIMATE -> ci.voiResult.estimate().evsi().doubleValue();
            case PROVISIONAL_CLASSIFICATION -> ci.voiResult.classification().evsi().doubleValue();
            case STRICT_PARENTAL_ALERT -> 0.0;
        };
    }

    private static double costOf(CandInfo ci, Objective obj) {
        return switch (obj) {
            case PROVISIONAL_ESTIMATE -> ci.estCost;
            case PROVISIONAL_CLASSIFICATION -> ci.clsCost;
            case STRICT_PARENTAL_ALERT -> ci.alertCost;
        };
    }

    private static List<CandidateId> siblingsOf(CandInfo ci, Map<Integer, List<CandidateId>> byComp) {
        if (ci.compId < 0) return List.of();
        List<CandidateId> all = byComp.getOrDefault(ci.compId, List.of());
        List<CandidateId> out = new ArrayList<>();
        for (CandidateId other : all) {
            if (!other.equals(ci.id)) out.add(other);
        }
        return out;
    }

    private static ObjectiveSelection skipEmpty(Objective obj, String reason) {
        return new ObjectiveSelection(
                obj, SelectionAction.SKIP, Optional.empty(), Optional.empty(),
                WaitContinuationPolicy.NONE, true,
                0.0, 0.0, 0.0, 0.0, List.of(),
                Optional.of(new ExactContinuationEvaluation(0.0, 0.0, Map.of(), Map.of())),
                reason);
    }

    private static int compareDoubleTol(double a, double b) {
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
