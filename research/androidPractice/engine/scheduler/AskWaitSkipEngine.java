package scheduler;

import ledger.Model.Prefix;
import relevance.RelevanceModel.*;
import scheduler.AskWaitSkipModel.*;
import timing.*;
import timing.TimingModel.*;
import voi.*;
import voi.VoiModel.*;
import java.util.*;

/**
 * Single-candidate ASK-WAIT-SKIP decision engine combining {@link BayesianVoiEngine} and
 * {@link CompetingArrivalModel}, guarded by {@link CausalPrefixResolver}.
 *
 * <p>Evaluates all three actions under a common terminal decision deadline {@code D}:
 * <ul>
 *   <li>Causal decision-time contract: under {@link ClockMode#ABSOLUTE_EPOCH}, no event observed
 *       after {@code config.nowSeconds()} ({@code Event.seen() > nowSeconds}) or notice issued
 *       after {@code config.nowSeconds()} can influence the decision. Under
 *       {@link ClockMode#RELATIVE_SIMULATION}, relative scheduler offsets are kept decoupled from
 *       ledger UTC epoch timestamps while still enforcing internal prefix consistency.</li>
 *   <li>Automatic perfect passive evidence remains available under every action up to {@code D}.</li>
 *   <li>If passive evidence arrives before {@code D} (even after a student reply), terminal risk
 *       is the exact resolved risk {@code R_perf = R_prior - EVPPI}, awarding zero spurious
 *       additional terminal value for the student having replied earlier.</li>
 *   <li>Interruption cost {@code c} is charged unconditionally whenever a question is issued
 *       (including unanswered or later-superseded questions).</li>
 *   <li>{@link Action#WAIT} explicitly includes the option to {@link ContinuationAction#SKIP_LATER}
 *       at {@code now + waitSeconds}.</li>
 *   <li>Strict parental alerts ({@link Objective#STRICT_PARENTAL_ALERT}) preserve the frozen
 *       ledger's support-only gate ({@code evsiGivenReply = 0}), so {@link Action#SKIP} always
 *       dominates soft confirmation prompts for strict parental certification.</li>
 * </ul>
 */
public final class AskWaitSkipEngine {
    private static final double TOL = 1e-12;
    private final BayesianVoiEngine voiEngine;

    public AskWaitSkipEngine() {
        this(new BayesianVoiEngine());
    }

    public AskWaitSkipEngine(BayesianVoiEngine voiEngine) {
        this.voiEngine = Objects.requireNonNull(voiEngine);
    }

    /**
     * Resolves the causally admissible ledger {@link Prefix} for {@code config} without modifying
     * the caller's prefix.
     */
    public CausalResolution resolveCausalPrefix(Prefix visible, ScheduleConfig config) {
        return CausalPrefixResolver.resolve(visible, config);
    }

    /**
     * Evaluates ASK, WAIT, and SKIP for one uncertain candidate {@code candidateId} using only
     * information causally observable at decision time under {@code config}.
     */
    public CandidateDecision decide(Prefix visible, CandidateId candidateId, ScheduleConfig config) {
        Objects.requireNonNull(visible);
        Objects.requireNonNull(candidateId);
        Objects.requireNonNull(config);

        CausalResolution causal = CausalPrefixResolver.resolve(visible, config);
        Prefix effectiveVisible = causal.effectivePrefix();

        TimingSummary timing = computeTiming(config);
        VoiConfig baseVoi = config.voiAssumptions();

        // Build unit-reply VoI config (replyProbability = 1.0) to extract exact conditional-on-reply
        // Bayes risk without double-counting timing response probabilities.
        ResponseModel accOnly = new ResponseModel(
                1.0,
                baseVoi.responseModel().truePositiveRate(),
                baseVoi.responseModel().trueNegativeRate());
        VoiConfig unitReplyCfg = new VoiConfig(
                baseVoi.priorKind(),
                baseVoi.weakErrorPenalty(),
                baseVoi.answerDisagreementPenalty(),
                accOnly,
                baseVoi.futureSpendPaise(),
                baseVoi.falseAlertCost(),
                baseVoi.missedAlertCost(),
                baseVoi.estimateQuestionCostRupees(),
                baseVoi.classificationQuestionCost(),
                baseVoi.alertQuestionCost());

        BayesianVoiEngine.Report report = voiEngine.evaluate(effectiveVisible, unitReplyCfg);
        Optional<BayesianVoiEngine.Candidate> optCand = report.find(candidateId);
        if (optCand.isEmpty()) {
            return indeterminateDecision(
                    candidateId, RelevanceStatus.INDETERMINATE,
                    BayesianVoiEngine.Status.MODEL_MISMATCH, timing, baseVoi,
                    "Candidate not present among unresolved target-period candidates.");
        }
        BayesianVoiEngine.Candidate cand = optCand.get();
        if (!timing.valid()) {
            return indeterminateDecision(
                    candidateId, cand.relevance(), cand.status(), timing, baseVoi,
                    "Zero-probability conditioning event in passive evidence timing model.");
        }
        if (cand.status() != BayesianVoiEngine.Status.SCORED || cand.result().isEmpty()) {
            return indeterminateDecision(
                    candidateId, cand.relevance(), cand.status(), timing, baseVoi,
                    "Bayesian VoI not scored: " + cand.status());
        }

        BayesRisk.Result res = cand.result().get();

        // Objective A: Provisional expenditure estimation (L1 error in rupees)
        ObjectiveDecision estDec = evaluateObjective(
                Objective.PROVISIONAL_ESTIMATE,
                res.estimate().r0().doubleValue(),
                res.estimate().r1().doubleValue(),
                res.estimate().candidateRisk().doubleValue(),
                baseVoi.estimateQuestionCostRupees(),
                timing);

        // Objective B: Provisional budget classification (asymmetric C_F / C_M band loss)
        ObjectiveDecision clsDec = evaluateObjective(
                Objective.PROVISIONAL_CLASSIFICATION,
                res.classification().r0().doubleValue(),
                res.classification().r1().doubleValue(),
                res.classification().candidateRisk().doubleValue(),
                baseVoi.classificationQuestionCost(),
                timing);

        // Objective C: Strict parental alert (support-only gate: soft student answer leaves risk unchanged;
        // perfect passive evidence resolves candidate support with gain hardCandidateGain)
        double strictPrior = res.strict().risk().doubleValue();
        double strictResolved = strictPrior - res.strict().hardCandidateGain().doubleValue();
        ObjectiveDecision strictDec = evaluateObjective(
                Objective.STRICT_PARENTAL_ALERT,
                strictPrior,
                strictPrior, // soft student reply never alters strict support
                strictResolved,
                baseVoi.alertQuestionCost(),
                timing);

        return new CandidateDecision(
                candidateId, cand.relevance(), cand.status(), true,
                timing, estDec, clsDec, strictDec);
    }

    /** Computes exact timing probabilities for ASK NOW, WAIT, and SKIP without double counting. */
    public static TimingSummary computeTiming(ScheduleConfig config) {
        Objects.requireNonNull(config);
        long remH = config.remainingDeadlineSeconds();
        long w = config.waitSeconds();
        WaitState evWaitNow = config.evidenceWaitState();

        OptionalDouble pEvByWaitOpt = config.evidenceLaw().conditionalCdfByRemainingSeconds(evWaitNow, w);
        OptionalDouble pEvByDeadOpt = config.evidenceLaw().conditionalCdfByRemainingSeconds(evWaitNow, remH);
        if (pEvByWaitOpt.isEmpty() || pEvByDeadOpt.isEmpty()) {
            return new TimingSummary(
                    false, remH, w,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, null, null);
        }

        double pEvByWait = pEvByWaitOpt.getAsDouble();
        double pEvByDead = pEvByDeadOpt.getAsDouble();
        double survEvAfterWait = 1.0 - pEvByWait;
        double pEvAfterWait = survEvAfterWait > 0.0
                ? (pEvByDead - pEvByWait) / survEvAfterWait
                : 0.0;

        // Student prompt is unconditioned at whichever time it is sent (now for ASK, now+w for WAIT-then-ASK)
        double pStudentNow = config.studentLaw().cdfBySeconds(remH);
        long remAfterWait = Math.subtractExact(remH, w);
        double pStudentAfterWait = config.studentLaw().cdfBySeconds(remAfterWait);

        // Terminal probability that student answer is actually needed (evidence does NOT arrive by deadline)
        double pTermNeedNow = (1.0 - pEvByDead) * pStudentNow;
        double pTermNeedAfterWait = (1.0 - pEvByDead) * pStudentAfterWait;

        CompetingArrivalModel comp = new CompetingArrivalModel(
                config.studentLaw(), config.evidenceLaw(), config.timingAssumptions());
        CompetingOutcome askNowComp = comp.evaluate(WaitState.unconditioned(), evWaitNow, remH);

        WaitState evWaitAfter = WaitState.noArrivalThrough(
                Math.addExact(config.elapsedSinceObservationSeconds(), w));
        CompetingOutcome waitThenAskComp = comp.evaluate(
                WaitState.unconditioned(), evWaitAfter, remAfterWait);

        return new TimingSummary(
                true, remH, w,
                pEvByWait, pEvByDead, pEvAfterWait,
                pStudentNow, pStudentAfterWait,
                pTermNeedNow, pTermNeedAfterWait,
                askNowComp, waitThenAskComp);
    }

    /**
     * Exact single-candidate ASK-WAIT-SKIP decision from terminal Bayesian risks and timing summary.
     *
     * <p>All three actions share the common terminal deadline {@code D}:
     * <ul>
     *   <li>{@code L(SKIP) = pE(H) * R_perf + (1 - pE(H)) * R_prior}</li>
     *   <li>{@code L(ASK)  = c + pE(H) * R_perf + (1 - pE(H)) * [pS(H) * R_ans + (1 - pS(H)) * R_prior]}</li>
     *   <li>{@code L(WAIT) = pE(w) * R_perf + (1 - pE(w)) * min(L(ASK_LATER | T_E > w), L(SKIP_LATER | T_E > w))}</li>
     * </ul>
     */
    public static ObjectiveDecision evaluateObjective(
            Objective objective,
            double priorRisk,
            double answeredRisk,
            double resolvedRisk,
            double cost,
            TimingSummary timing) {
        Objects.requireNonNull(objective);
        Objects.requireNonNull(timing);
        if (!timing.valid()) {
            return ObjectiveDecision.indeterminate(objective, cost, "Invalid timing conditioning.");
        }

        double pEvDead = timing.pEvidenceByDeadline();
        double pEvWait = timing.pEvidenceByWait();
        double pEvAfter = timing.pEvidenceAfterWaitGivenNoArrivalByWait();
        double pSNow = timing.pStudentByDeadline();
        double pSAfter = timing.pStudentAfterWaitByDeadline();

        double evsiGivenReply = priorRisk - answeredRisk;
        double evppi = priorRisk - resolvedRisk;

        // 1. SKIP: no interruption cost; passive evidence still arrives up to terminal deadline D
        double skipLoss = pEvDead * resolvedRisk + (1.0 - pEvDead) * priorRisk;

        // 2. ASK NOW: pay cost c unconditionally; passive evidence arriving by D supersedes student answer
        double askLoss = cost
                + pEvDead * resolvedRisk
                + (1.0 - pEvDead) * (pSNow * answeredRisk + (1.0 - pSNow) * priorRisk);

        // 3. WAIT(w): if evidence arrives in [0, w], resolved at zero cost; otherwise choose min(ASK_LATER, SKIP_LATER)
        double survAfterWait = 1.0 - pEvWait;
        double waitThenAskLoss;
        double waitLoss;
        ContinuationAction continuation;

        if (survAfterWait <= TOL) {
            // Evidence is guaranteed to arrive during [0, w]
            waitThenAskLoss = skipLoss;
            waitLoss = skipLoss;
            continuation = ContinuationAction.NONE;
        } else {
            double contSkip = pEvAfter * resolvedRisk + (1.0 - pEvAfter) * priorRisk;
            double contAsk = cost
                    + pEvAfter * resolvedRisk
                    + (1.0 - pEvAfter) * (pSAfter * answeredRisk + (1.0 - pSAfter) * priorRisk);
            waitThenAskLoss = pEvWait * resolvedRisk + survAfterWait * contAsk;
            if (contAsk < contSkip - TOL) {
                continuation = ContinuationAction.ASK_LATER;
                waitLoss = waitThenAskLoss;
            } else {
                continuation = ContinuationAction.SKIP_LATER;
                waitLoss = pEvWait * resolvedRisk + survAfterWait * contSkip; // identically equal to skipLoss
            }
        }

        double gainAskOverSkip = skipLoss - askLoss;
        double gainWaitOverSkip = skipLoss - waitLoss;
        double gainWaitOverAsk = askLoss - waitLoss;

        // Optimal action selection with clean parsimony tie-breaking:
        // SKIP preferred on tie (no unnecessary interruption or delay); ASK preferred over WAIT on tie.
        double minLoss = Math.min(skipLoss, Math.min(askLoss, waitLoss));
        Action optimal;
        String rationale;
        if (skipLoss <= minLoss + TOL) {
            optimal = Action.SKIP;
            if (objective == Objective.STRICT_PARENTAL_ALERT) {
                rationale = "Strict parental alert gate ignores soft student answers; SKIP dominates.";
            } else if (evsiGivenReply <= TOL) {
                rationale = "Zero conditional EVSI (uninformative answer or irrelevant candidate); SKIP dominates.";
            } else if (pEvDead >= 1.0 - TOL) {
                rationale = "Passive evidence guaranteed by deadline; SKIP achieves resolved risk at zero cost.";
            } else {
                rationale = "Expected terminal EVSI does not justify interruption cost; SKIP optimal.";
            }
        } else if (askLoss <= waitLoss + TOL) {
            optimal = Action.ASK;
            rationale = "ASK NOW minimizes expected total loss (lost terminal EVSI from waiting exceeds saved cost).";
        } else {
            optimal = Action.WAIT;
            rationale = "WAIT minimizes expected total loss (saved interruption cost from passive evidence exceeds lost EVSI).";
        }

        return new ObjectiveDecision(
                objective, optimal, continuation,
                skipLoss, askLoss, waitLoss, waitThenAskLoss, cost,
                priorRisk, answeredRisk, resolvedRisk, evsiGivenReply, evppi,
                gainAskOverSkip, gainWaitOverSkip, gainWaitOverAsk, rationale);
    }

    private static CandidateDecision indeterminateDecision(
            CandidateId id, RelevanceStatus rel, BayesianVoiEngine.Status voiStatus,
            TimingSummary timing, VoiConfig voi, String reason) {
        return new CandidateDecision(
                id, rel, voiStatus, false, timing,
                ObjectiveDecision.indeterminate(Objective.PROVISIONAL_ESTIMATE, voi.estimateQuestionCostRupees(), reason),
                ObjectiveDecision.indeterminate(Objective.PROVISIONAL_CLASSIFICATION, voi.classificationQuestionCost(), reason),
                ObjectiveDecision.indeterminate(Objective.STRICT_PARENTAL_ALERT, voi.alertQuestionCost(), reason));
    }
}
