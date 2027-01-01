package twostage;

import static ledger.Model.Prefix;
import relevance.RelevanceModel.CandidateId;
import twostage.TwoStageModel.*;
import twostage.TwoStageOracleEngine.*;
import voi.VoiModel.Objective;
import java.util.*;

/**
 * Fair baseline comparison strategies for the two-stage sequential questioning problem, all
 * evaluated under identical causal information, identical terminal deadline, identical ground-truth
 * joint probabilities, and the same maximum question budget ({@code maxQuestions <= 2}).
 *
 * <p>Strategies compared:
 * <ol>
 *   <li>{@link Strategy#NEVER_ASK}: always skips at both stages (0 questions).</li>
 *   <li>{@link Strategy#BEST_SINGLE_QUESTION}: exact adaptive policy capped at 1 question total
 *       (may ask at Stage 1, or wait and adaptively ask at Stage 2).</li>
 *   <li>{@link Strategy#GREEDY_EVSI}: myopic one-step EVSI maximizer at Stage 1 (ignoring WAIT
 *       and two-stage synergy), followed by myopic one-step EVSI selection at Stage 2 on the
 *       causally updated posterior with remaining budget and unasked candidates.</li>
 *   <li>{@link Strategy#FIXED_NON_ADAPTIVE_ORDERING}: best open-loop fixed plan committed at
 *       {@code t0} (either SKIP, fixed 1-question {@code [x_i]}, or fixed 2-question
 *       {@code [x_i, x_j]} unconditionally asking both regardless of Stage 1 outcome or passive
 *       evidence).</li>
 *   <li>{@link Strategy#EXACT_ADAPTIVE_TWO_STAGE}: exact backward-induction two-stage oracle.</li>
 * </ol>
 */
public final class TwoStageBaselines {
    private TwoStageBaselines() {}

    public enum Strategy {
        NEVER_ASK,
        BEST_SINGLE_QUESTION,
        GREEDY_EVSI,
        FIXED_NON_ADAPTIVE_ORDERING,
        EXACT_ADAPTIVE_TWO_STAGE
    }

    public record BaselineOutcome(
            Strategy strategy,
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            double expectedTotalLoss,
            double expectedTerminalRisk,
            double expectedInterruptionCost,
            double expectedQuestions,
            double regretVsOracle) {
        public BaselineOutcome {
            Objects.requireNonNull(strategy);
            Objects.requireNonNull(stage1Action);
            Objects.requireNonNull(stage1Candidate);
        }
    }

    /**
     * Evaluates all 5 strategies for one objective under identical causal prefix, deadline, and budget.
     */
    public static List<BaselineOutcome> evaluateAll(
            TwoStageOracleEngine engine, Prefix visible, TwoStageConfig config, Objective objective) {
        Objects.requireNonNull(engine);
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);
        Objects.requireNonNull(objective);

        Prepared prep = engine.prepare(visible, config);
        if (prep.earlyDecision() != null) {
            ObjectivePlan p = prep.earlyDecision().plan(objective);
            List<BaselineOutcome> out = new ArrayList<>();
            for (Strategy s : Strategy.values()) {
                out.add(new BaselineOutcome(
                        s, p.stage1Action(), p.stage1Candidate(),
                        p.expectedTotalLoss(), p.expectedTerminalRisk(),
                        p.expectedInterruptionCost(), p.expectedQuestions(),
                        p.stage1Action() == StageAction.INDETERMINATE ? Double.NaN : 0.0));
            }
            return out;
        }

        if (objective == Objective.STRICT_PARENTAL_ALERT) {
            ObjectivePlan p = engine.solve(visible, config).strictAlertPlan();
            List<BaselineOutcome> out = new ArrayList<>();
            for (Strategy s : Strategy.values()) {
                out.add(new BaselineOutcome(
                        s, StageAction.SKIP, Optional.empty(),
                        p.expectedTotalLoss(), p.expectedTerminalRisk(), 0.0, 0.0, 0.0));
            }
            return out;
        }

        int budget = config.maxQuestions();
        ObjectivePlan exactPlan = engine.solveObjective(prep, objective, budget);
        double oracleLoss = exactPlan.expectedTotalLoss();

        List<BaselineOutcome> out = new ArrayList<>();

        // 1. Never Ask (budget = 0)
        ObjectivePlan neverPlan = engine.solveObjective(prep, objective, 0);
        out.add(fromPlan(Strategy.NEVER_ASK, neverPlan, oracleLoss));

        // 2. Best Single-Question Policy (exact adaptive policy with budget = min(1, budget))
        ObjectivePlan singlePlan = engine.solveObjective(prep, objective, Math.min(1, budget));
        out.add(fromPlan(Strategy.BEST_SINGLE_QUESTION, singlePlan, oracleLoss));

        // 3. Greedy EVSI Selection (myopic 1-step at Stage 1, then myopic 1-step at Stage 2)
        out.add(evalGreedyEvsi(engine, prep, budget, objective, oracleLoss));

        // 4. Best Fixed Non-Adaptive Question Ordering (best open-loop plan of length <= budget)
        out.add(evalBestFixedOrdering(engine, prep, budget, objective, oracleLoss));

        // 5. Exact Adaptive Two-Stage Oracle
        out.add(fromPlan(Strategy.EXACT_ADAPTIVE_TWO_STAGE, exactPlan, oracleLoss));

        return out;
    }

    private static BaselineOutcome evalGreedyEvsi(
            TwoStageOracleEngine engine, Prepared prep, int budget, Objective obj, double oracleLoss) {
        if (budget <= 0) {
            double skipRisk = engine.terminalRisk(prep, prep.priorBelief(), 0, false, obj);
            return new BaselineOutcome(Strategy.GREEDY_EVSI, StageAction.SKIP, Optional.empty(),
                    skipRisk, skipRisk, 0.0, 0.0, Math.max(0.0, skipRisk - oracleLoss));
        }

        // Myopic Stage 1 decision: pick candidate minimizing immediate 1-step expected loss
        // (ignoring WAIT and ignoring potential Stage 2 follow-up synergy)
        double baseRisk = engine.terminalRisk(prep, prep.priorBelief(), 0, false, obj);
        int bestS1 = -1;
        PolicyValue bestMyopic = PolicyValue.terminal(baseRisk);
        for (int i = 0; i < prep.candidates().size(); i++) {
            PolicyValue myopicI = engine.evalMyopicStage1Ask(prep, i, obj);
            if (myopicI.totalLoss() < bestMyopic.totalLoss() - TwoStageOracleEngine.TOL
                    || (bestS1 >= 0
                        && TwoStageOracleEngine.isBetterAsk(
                                myopicI, prep.candidates().get(i),
                                bestMyopic, prep.candidates().get(bestS1), obj)
                        && myopicI.totalLoss() < baseRisk - TwoStageOracleEngine.TOL)) {
                bestMyopic = myopicI;
                bestS1 = i;
            }
        }

        if (bestS1 < 0) {
            // Greedy finds no positive 1-step gain at Stage 1 -> waits to Stage 2, then applies
            // myopic 1-step greedy rule at Stage 2 with remaining budget (at most 1 question at Stage 2)
            PolicyValue pv = engine.evalWait(prep, prep.priorBelief(), budget, obj);
            StageAction act = pv.expectedQuestions() > TwoStageOracleEngine.TOL
                    ? StageAction.WAIT : StageAction.SKIP;
            return new BaselineOutcome(Strategy.GREEDY_EVSI, act, Optional.empty(),
                    pv.totalLoss(), pv.terminalRisk(), pv.interruptionCost(),
                    pv.expectedQuestions(), Math.max(0.0, pv.totalLoss() - oracleLoss));
        }

        // Greedy asks bestS1 at Stage 1, then applies optimal/myopic 1-step decision at Stage 2
        // (at Stage 2 there is only 1 stage left, so myopic 1-step == optimal Stage 2!)
        PolicyValue pv = engine.evalStage1Ask(prep, bestS1, budget - 1, obj);
        return new BaselineOutcome(Strategy.GREEDY_EVSI, StageAction.ASK,
                Optional.of(prep.candidates().get(bestS1).id()),
                pv.totalLoss(), pv.terminalRisk(), pv.interruptionCost(),
                pv.expectedQuestions(), Math.max(0.0, pv.totalLoss() - oracleLoss));
    }

    private static BaselineOutcome evalBestFixedOrdering(
            TwoStageOracleEngine engine, Prepared prep, int budget, Objective obj, double oracleLoss) {
        int m = prep.candidates().size();
        // Candidate 0: fixed SKIP (0 questions)
        double skipRisk = engine.terminalRisk(prep, prep.priorBelief(), 0, false, obj);
        PolicyValue bestVal = PolicyValue.terminal(skipRisk);
        StageAction bestAct = StageAction.SKIP;
        Optional<CandidateId> bestCand = Optional.empty();

        // Candidate 1: fixed 1-question plan [x_i] (ask x_i at Stage 1, unconditionally SKIP at Stage 2)
        if (budget >= 1) {
            for (int i = 0; i < m; i++) {
                PolicyValue pv = engine.evalStage1Ask(prep, i, 0, obj);
                if (pv.totalLoss() < bestVal.totalLoss() - TwoStageOracleEngine.TOL) {
                    bestVal = pv;
                    bestAct = StageAction.ASK;
                    bestCand = Optional.of(prep.candidates().get(i).id());
                }
            }
        }

        // Candidate 2: fixed 2-question open-loop plan [x_i, x_j] (ask x_i at Stage 1, unconditionally ask x_j at Stage 2)
        if (budget >= 2) {
            for (int i = 0; i < m; i++) {
                double cost1 = prep.candidates().get(i).cost(obj);
                for (int j = 0; j < m; j++) {
                    if (j == i) continue; // no repeated questioning of the same candidate
                    final int secondIdx = j;
                    PolicyValue cont = engine.expectedOverStudentOutcome(prep, prep.priorBelief(), i, bAfter1 ->
                            engine.expectedOverStage1Evidence(prep, bAfter1, (b1, wMask) ->
                                    engine.evalStage2Ask(prep, b1, wMask, secondIdx, obj)));
                    PolicyValue pv = cont.withPrependedQuestion(cost1);
                    if (pv.totalLoss() < bestVal.totalLoss() - TwoStageOracleEngine.TOL) {
                        bestVal = pv;
                        bestAct = StageAction.ASK;
                        bestCand = Optional.of(prep.candidates().get(i).id());
                    }
                }
            }
        }

        return new BaselineOutcome(Strategy.FIXED_NON_ADAPTIVE_ORDERING, bestAct, bestCand,
                bestVal.totalLoss(), bestVal.terminalRisk(), bestVal.interruptionCost(),
                bestVal.expectedQuestions(), Math.max(0.0, bestVal.totalLoss() - oracleLoss));
    }

    private static BaselineOutcome fromPlan(Strategy s, ObjectivePlan p, double oracleLoss) {
        return new BaselineOutcome(
                s, p.stage1Action(), p.stage1Candidate(),
                p.expectedTotalLoss(), p.expectedTerminalRisk(),
                p.expectedInterruptionCost(), p.expectedQuestions(),
                Math.max(0.0, p.expectedTotalLoss() - oracleLoss));
    }
}
