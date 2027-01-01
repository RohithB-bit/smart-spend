package delayedtwostage;

import delayedtwostage.DelayedTwoStageModel.*;
import delayedtwostage.DelayedTwoStageOracleEngine.*;
import ledger.Model.Prefix;
import relevance.RelevanceModel.CandidateId;
import voi.VoiModel.Objective;

import java.util.*;

/**
 * Fair strategy comparison under the exact same delayed-response environment,
 * information, interruption costs, deadlines, and question budget.
 *
 * <p>Evaluated strategies:
 * <ol>
 *   <li>{@link Strategy#NEVER_ASK}: never asks a question ($B = 0$).</li>
 *   <li>{@link Strategy#IMMEDIATE_ASSUMPTION_POLICY}: plans using the immediate-response model
 *       (same eventual reply probability, ignoring delay and outstanding-question arrival), then
 *       is executed and scored under the <em>actual</em> delayed-response environment.</li>
 *   <li>{@link Strategy#GREEDY_EVSI}: myopic 1-step delayed-response EVSI at Stage 1 (ignoring
 *       WAIT and 2-stage synergy), followed by optimal 1-step delayed-response decision at Stage 2.</li>
 *   <li>{@link Strategy#FIXED_NON_ADAPTIVE_ORDERING}: best open-loop plan of length $\le B$
 *       (ignoring Stage 1 student replies and passive evidence), scored under the actual delayed environment.</li>
 *   <li>{@link Strategy#BEST_SINGLE_QUESTION}: exact adaptive delayed-response policy with $B = \min(1, \text{budget})$.</li>
 *   <li>{@link Strategy#EXACT_DELAYED_TWO_STAGE}: exact delayed-response backward-induction oracle.</li>
 * </ol>
 */
public final class DelayedTwoStageBaselines {
    private DelayedTwoStageBaselines() {}

    public enum Strategy {
        NEVER_ASK,
        IMMEDIATE_ASSUMPTION_POLICY,
        GREEDY_EVSI,
        FIXED_NON_ADAPTIVE_ORDERING,
        BEST_SINGLE_QUESTION,
        EXACT_DELAYED_TWO_STAGE
    }

    public record BaselineOutcome(
            Strategy strategy,
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            double expectedTotalLoss,
            double expectedTerminalRisk,
            double expectedInterruptionCost,
            double expectedQuestions,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding,
            double regretVsOracle) {
        /** Conditional probability P(Q2 asked at Stage 2 | Q1 outstanding at Stage 2), or empty if P(Q1 outstanding) == 0. */
        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    public static List<BaselineOutcome> evaluateAll(
            DelayedTwoStageOracleEngine engine,
            Prefix visible,
            DelayedTwoStageConfig config,
            Objective objective) {
        Objects.requireNonNull(engine);
        Objects.requireNonNull(visible);
        Objects.requireNonNull(config);
        Objects.requireNonNull(objective);

        Prepared truePrep = engine.prepare(visible, config);
        if (!truePrep.determinate()) {
            List<BaselineOutcome> ind = new ArrayList<>();
            for (Strategy s : Strategy.values()) {
                ind.add(new BaselineOutcome(
                        s, StageAction.SKIP, Optional.empty(),
                        Double.NaN, Double.NaN, 0.0, 0.0, 0.0, 0.0, Double.NaN));
            }
            return ind;
        }

        if (objective == Objective.STRICT_PARENTAL_ALERT) {
            ObjectivePlan p = engine.solve(visible, config).strictAlertPlan();
            List<BaselineOutcome> out = new ArrayList<>();
            for (Strategy s : Strategy.values()) {
                out.add(new BaselineOutcome(
                        s, StageAction.SKIP, Optional.empty(),
                        p.expectedTotalLoss(), p.expectedTerminalRisk(), 0.0, 0.0, 0.0, 0.0, 0.0));
            }
            return out;
        }

        int budget = config.maxQuestions();
        ObjectivePlan exactPlan = engine.solveObjective(truePrep, objective, budget);
        double oracleLoss = exactPlan.expectedTotalLoss();

        List<BaselineOutcome> out = new ArrayList<>();

        // 1. NEVER_ASK
        ObjectivePlan neverPlan = engine.solveObjective(truePrep, objective, 0);
        out.add(fromPlan(Strategy.NEVER_ASK, neverPlan, oracleLoss));

        // 2. IMMEDIATE_ASSUMPTION_POLICY (planned under immediate assumption, executed under true delayed env)
        out.add(evalImmediateAssumptionPolicy(engine, visible, config, truePrep, budget, objective, oracleLoss));

        // 3. GREEDY_EVSI
        out.add(evalGreedyEvsi(engine, truePrep, budget, objective, oracleLoss));

        // 4. FIXED_NON_ADAPTIVE_ORDERING
        out.add(evalBestFixedOrdering(engine, truePrep, budget, objective, oracleLoss));

        // 5. BEST_SINGLE_QUESTION
        ObjectivePlan singlePlan = engine.solveObjective(truePrep, objective, Math.min(1, budget));
        out.add(fromPlan(Strategy.BEST_SINGLE_QUESTION, singlePlan, oracleLoss));

        // 6. EXACT_DELAYED_TWO_STAGE
        out.add(fromPlan(Strategy.EXACT_DELAYED_TWO_STAGE, exactPlan, oracleLoss));

        return out;
    }

    private static BaselineOutcome evalImmediateAssumptionPolicy(
            DelayedTwoStageOracleEngine engine,
            Prefix visible,
            DelayedTwoStageConfig config,
            Prepared truePrep,
            int budget,
            Objective obj,
            double oracleLoss) {
        Prepared immPrep = engine.prepare(visible, config.asImmediateAssumption());
        ObjectivePlan immPlan = engine.solveObjective(immPrep, obj, budget);

        int s1Idx = -1;
        if (immPlan.stage1Action() == StageAction.ASK && immPlan.stage1Candidate().isPresent()) {
            CandidateId cid = immPlan.stage1Candidate().get();
            for (int i = 0; i < truePrep.candidates().size(); i++) {
                if (truePrep.candidates().get(i).id().equals(cid)) {
                    s1Idx = i;
                    break;
                }
            }
        }

        // Under the immediate-response planner's model, at Stage 2 it assumes:
        // - If Stage 1 hasn't replied yet, it will NEVER reply (pS1LateGivenSilent == 0 in immPrep).
        // - Any Stage 2 question replies immediately with eventual prob (pS2ByDeadline == eventualProb in immPrep).
        Stage2Rule immRule = (b1, wMask, askedS1, status, rb) ->
                engine.chooseOptimalStage2(immPrep, b1, wMask, askedS1, OutstandingStatus.RESOLVED_BY_REPLY, rb, obj);

        PolicyValue actual = engine.evalPolicyUnderTrueEnv(
                truePrep, immPlan.stage1Action(), s1Idx, budget, immRule, obj);
        return new BaselineOutcome(
                Strategy.IMMEDIATE_ASSUMPTION_POLICY,
                immPlan.stage1Action(),
                immPlan.stage1Candidate(),
                actual.totalLoss(),
                actual.terminalRisk(),
                actual.interruptionCost(),
                actual.expectedQuestions(),
                actual.probFirstOutstandingAtStage2(),
                actual.probSecondWhileFirstOutstanding(),
                Math.max(0.0, actual.totalLoss() - oracleLoss));
    }

    private static BaselineOutcome evalGreedyEvsi(
            DelayedTwoStageOracleEngine engine,
            Prepared truePrep,
            int budget,
            Objective obj,
            double oracleLoss) {
        if (budget <= 0) {
            double skipRisk = engine.terminalRisk(truePrep, truePrep.priorBelief(), 0, false, obj);
            return new BaselineOutcome(Strategy.GREEDY_EVSI, StageAction.SKIP, Optional.empty(),
                    skipRisk, skipRisk, 0.0, 0.0, 0.0, 0.0, Math.max(0.0, skipRisk - oracleLoss));
        }

        double baseRisk = engine.terminalRisk(truePrep, truePrep.priorBelief(), 0, false, obj);
        int bestS1 = -1;
        PolicyValue bestMyopic = PolicyValue.terminal(baseRisk);
        for (int i = 0; i < truePrep.candidates().size(); i++) {
            PolicyValue myopicI = engine.evalMyopicStage1Ask(truePrep, i, obj);
            if (myopicI.totalLoss() < bestMyopic.totalLoss() - DelayedTwoStageOracleEngine.TOL
                    || (bestS1 >= 0
                        && DelayedTwoStageOracleEngine.isBetterAsk(
                                myopicI, truePrep.candidates().get(i),
                                bestMyopic, truePrep.candidates().get(bestS1), obj)
                        && myopicI.totalLoss() < baseRisk - DelayedTwoStageOracleEngine.TOL)) {
                bestMyopic = myopicI;
                bestS1 = i;
            }
        }

        if (bestS1 < 0) {
            // Greedy finds no positive 1-step gain at Stage 1 -> waits to Stage 2, then applies optimal 1-step Stage 2
            PolicyValue pv = engine.evalWait(truePrep, truePrep.priorBelief(), budget, obj);
            StageAction act = pv.expectedQuestions() > DelayedTwoStageOracleEngine.TOL
                    ? StageAction.WAIT : StageAction.SKIP;
            return new BaselineOutcome(Strategy.GREEDY_EVSI, act, Optional.empty(),
                    pv.totalLoss(), pv.terminalRisk(), pv.interruptionCost(),
                    pv.expectedQuestions(), pv.probFirstOutstandingAtStage2(), pv.probSecondWhileFirstOutstanding(),
                    Math.max(0.0, pv.totalLoss() - oracleLoss));
        }

        PolicyValue pv = engine.evalStage1Ask(truePrep, bestS1, budget - 1, obj);
        return new BaselineOutcome(Strategy.GREEDY_EVSI, StageAction.ASK,
                Optional.of(truePrep.candidates().get(bestS1).id()),
                pv.totalLoss(), pv.terminalRisk(), pv.interruptionCost(),
                pv.expectedQuestions(), pv.probFirstOutstandingAtStage2(), pv.probSecondWhileFirstOutstanding(),
                Math.max(0.0, pv.totalLoss() - oracleLoss));
    }

    private static BaselineOutcome evalBestFixedOrdering(
            DelayedTwoStageOracleEngine engine,
            Prepared truePrep,
            int budget,
            Objective obj,
            double oracleLoss) {
        int m = truePrep.candidates().size();
        // Plan 0: fixed SKIP (0 questions)
        double skipRisk = engine.terminalRisk(truePrep, truePrep.priorBelief(), 0, false, obj);
        PolicyValue bestVal = PolicyValue.terminal(skipRisk);
        StageAction bestAct = StageAction.SKIP;
        Optional<CandidateId> bestCand = Optional.empty();

        if (budget >= 1) {
            // Plan 1a: fixed single question ASK(i) at Stage 1, SKIP at Stage 2
            for (int i = 0; i < m; i++) {
                PolicyValue v = engine.evalPolicyUnderTrueEnv(
                        truePrep, StageAction.ASK, i, budget,
                        (b1, wMask, askedS1, status, rb) -> -1, obj);
                if (isBetterFixed(v, bestVal)) {
                    bestVal = v;
                    bestAct = StageAction.ASK;
                    bestCand = Optional.of(truePrep.candidates().get(i).id());
                }
            }
            // Plan 1b: fixed WAIT at Stage 1, unconditionally ASK(j) at Stage 2
            for (int j = 0; j < m; j++) {
                final int fj = j;
                PolicyValue v = engine.evalPolicyUnderTrueEnv(
                        truePrep, StageAction.WAIT, -1, budget,
                        (b1, wMask, askedS1, status, rb) -> fj, obj);
                if (isBetterFixed(v, bestVal)) {
                    bestVal = v;
                    bestAct = StageAction.WAIT;
                    bestCand = Optional.empty();
                }
            }
        }

        if (budget >= 2) {
            // Plan 2: fixed ordered pair ASK(i) at Stage 1, unconditionally ASK(j) at Stage 2 (j != i)
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < m; j++) {
                    if (i == j) continue;
                    final int fj = j;
                    PolicyValue v = engine.evalPolicyUnderTrueEnv(
                            truePrep, StageAction.ASK, i, budget,
                            (b1, wMask, askedS1, status, rb) -> fj, obj);
                    if (isBetterFixed(v, bestVal)) {
                        bestVal = v;
                        bestAct = StageAction.ASK;
                        bestCand = Optional.of(truePrep.candidates().get(i).id());
                    }
                }
            }
        }

        return new BaselineOutcome(
                Strategy.FIXED_NON_ADAPTIVE_ORDERING,
                bestAct, bestCand,
                bestVal.totalLoss(), bestVal.terminalRisk(), bestVal.interruptionCost(),
                bestVal.expectedQuestions(), bestVal.probFirstOutstandingAtStage2(), bestVal.probSecondWhileFirstOutstanding(),
                Math.max(0.0, bestVal.totalLoss() - oracleLoss));
    }

    private static boolean isBetterFixed(PolicyValue a, PolicyValue b) {
        if (a.totalLoss() < b.totalLoss() - DelayedTwoStageOracleEngine.TOL) return true;
        if (a.totalLoss() > b.totalLoss() + DelayedTwoStageOracleEngine.TOL) return false;
        return a.expectedQuestions() < b.expectedQuestions() - DelayedTwoStageOracleEngine.TOL;
    }

    private static BaselineOutcome fromPlan(Strategy s, ObjectivePlan p, double oracleLoss) {
        return new BaselineOutcome(
                s, p.stage1Action(), p.stage1Candidate(),
                p.expectedTotalLoss(), p.expectedTerminalRisk(), p.expectedInterruptionCost(),
                p.expectedQuestions(), p.probFirstOutstandingAtStage2(), p.probSecondWhileFirstOutstanding(),
                Math.max(0.0, p.expectedTotalLoss() - oracleLoss));
    }
}
