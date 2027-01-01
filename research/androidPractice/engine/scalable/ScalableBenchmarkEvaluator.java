package scalable;

import delayedtwostage.DelayedTwoStageModel.*;
import delayedtwostage.DelayedTwoStageOracleEngine;
import ledger.Model.*;
import relevance.RelevanceModel.CandidateId;
import scalable.FactorizedWorldModel.*;
import scalable.ScalableDelayedOracleEngine.*;
import scalable.ScalableOracleModel.*;
import voi.VoiModel.Objective;

import java.math.BigInteger;
import java.util.*;

/**
 * Independent policy evaluator and benchmarking harness for Phase 3E ({@code src/scalable/}).
 *
 * <p>Provides two independent evaluation modes:
 * <ol>
 *   <li><b>Independent Exact Evaluation</b> (for tractable problems with $\le 8$ active channels
 *       and exact spend convolution): evaluates any Stage 1 action + {@link Stage2Policy}
 *       with zero sampling error to compute exact true expected loss and exact regret against
 *       {@link DelayedTwoStageOracleEngine}.</li>
 *   <li><b>Independent Out-of-Sample Monte Carlo Evaluation</b> (for both tractable and large
 *       candidate sets): simulates fresh-seed trajectories of true latent worlds $w^* \sim \prod_c P_c$,
 *       passive-evidence channel arrivals, delayed noisy student replies, and realized terminal
 *       losses against $w^*$, reporting unbiased mean loss and standard error.</li>
 * </ol>
 */
public final class ScalableBenchmarkEvaluator {
    private ScalableBenchmarkEvaluator() {}

    /** Maximum negative floating-point noise tolerated in raw regret (trueLoss - exactOracleLoss). */
    public static final double NEGATIVE_REGRET_TOL = 1e-9;

    /**
     * Verifies that raw regret ({@code policyTrueLoss - exactOracleLoss}) is finite and not
     * materially negative. Tolerates floating-point rounding noise up to {@link #NEGATIVE_REGRET_TOL}
     * and fails verification immediately on materially negative regret.
     */
    public static void assertNonNegativeRegret(double rawRegret, String context) {
        if (!Double.isFinite(rawRegret) || rawRegret < -NEGATIVE_REGRET_TOL) {
            throw new AssertionError(
                    "Materially negative or non-finite regret detected in " + context
                            + ": rawRegret=" + rawRegret + " (tol=-" + NEGATIVE_REGRET_TOL + ")");
        }
    }

    /** Result of independent exact or out-of-sample evaluation of a policy. */
    public record PolicyEvalResult(
            boolean exactEvaluation,
            int trajectories,
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            double totalLoss,
            double totalLossStdErr,
            double terminalRisk,
            double interruptionCost,
            double expectedQuestions,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding) {

        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    /** Complete head-to-head comparison row on a tractable scenario against the exact oracle. */
    public record TractableComparison(
            boolean exactDeterminate,
            boolean scalableDeterminate,
            StageAction exactAction,
            Optional<CandidateId> exactCandidate,
            StageAction scalableAction,
            Optional<CandidateId> scalableCandidate,
            boolean actionAgreement,
            double exactOracleLoss,
            double scalableApproxLoss,
            double scalableApproxStdErr,
            double scalableTrueLoss,
            double trueRegret,
            double estimationError,
            double exactExpectedQuestions,
            double scalableTrueExpectedQuestions,
            double exactRuntimeMs,
            double scalableRuntimeMs,
            double exactMemoryKb,
            double scalableMemoryKb,
            BigInteger exactJointWorldCount,
            int eligibleCandidates,
            int activeChannels) {}

    /**
     * Benchmarks {@link ScalableDelayedOracleEngine} against {@link DelayedTwoStageOracleEngine}
     * on a tractable scenario using identical inputs and independent exact policy evaluation.
     */
    public static TractableComparison benchmarkAgainstExact(
            Prefix visible,
            DelayedTwoStageConfig config,
            ScalableConfig sConfig,
            Objective objective) {
        DelayedTwoStageOracleEngine exactEngine = new DelayedTwoStageOracleEngine();
        ScalableDelayedOracleEngine scalableEngine = new ScalableDelayedOracleEngine();

        long exactMemBefore = usedMemoryBytes();
        long t0 = System.nanoTime();
        DelayedTwoStageDecision exactDec = exactEngine.solve(visible, config);
        long exactNanos = System.nanoTime() - t0;
        long exactMemBytes = Math.max(
                usedMemoryBytes() - exactMemBefore,
                exactDec.determinate() ? exactDec.jointWorldCount() * 96L : 0L);

        ScalableDecision scalDec = scalableEngine.solve(visible, config, sConfig);

        if (!exactDec.determinate() || !scalDec.determinate()) {
            return new TractableComparison(
                    exactDec.determinate(), scalDec.determinate(),
                    exactDec.determinate() ? exactDec.planFor(objective).stage1Action() : StageAction.SKIP,
                    exactDec.determinate() ? exactDec.planFor(objective).stage1Candidate() : Optional.empty(),
                    scalDec.determinate() ? scalDec.planFor(objective).stage1Action() : StageAction.SKIP,
                    scalDec.determinate() ? scalDec.planFor(objective).stage1Candidate() : Optional.empty(),
                    false,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN,
                    exactNanos / 1_000_000.0,
                    scalDec.metadata().runtimeMillis(),
                    exactMemBytes / 1024.0,
                    scalDec.metadata().estimatedMemoryKb(),
                    scalDec.determinate() ? scalDec.metadata().exactJointWorldCount()
                            : BigInteger.valueOf(exactDec.jointWorldCount()),
                    scalDec.determinate() ? scalDec.metadata().totalEligibleCandidates() : 0,
                    scalDec.determinate() ? scalDec.metadata().activeChannelCount() : 0);
        }

        ObjectivePlan ep = exactDec.planFor(objective);
        ScalableObjectivePlan sp = scalDec.planFor(objective);

        Prepared prep = scalableEngine.prepare(visible, config, sConfig);
        Stage2Policy s2Policy = scalableEngine.buildStage2Policy(prep, objective);

        PolicyEvalResult trueEval = evaluateExact(
                scalableEngine, prep, sp.stage1Action(), sp.stage1Candidate(), s2Policy, objective);

        boolean agree = ep.stage1Action() == sp.stage1Action()
                && ep.stage1Candidate().equals(sp.stage1Candidate());
        double trueRegret = trueEval.totalLoss() - ep.expectedTotalLoss();
        assertNonNegativeRegret(trueRegret, "benchmarkAgainstExact(" + objective + ")");
        double estErr = Math.abs(sp.estimatedTotalLoss() - trueEval.totalLoss());

        return new TractableComparison(
                true, true,
                ep.stage1Action(), ep.stage1Candidate(),
                sp.stage1Action(), sp.stage1Candidate(),
                agree,
                ep.expectedTotalLoss(),
                sp.estimatedTotalLoss(),
                sp.lossStdErr(),
                trueEval.totalLoss(),
                trueRegret,
                estErr,
                ep.expectedQuestions(),
                trueEval.expectedQuestions(),
                exactNanos / 1_000_000.0,
                scalDec.metadata().runtimeMillis(),
                exactMemBytes / 1024.0,
                scalDec.metadata().estimatedMemoryKb(),
                scalDec.metadata().exactJointWorldCount(),
                scalDec.metadata().totalEligibleCandidates(),
                scalDec.metadata().activeChannelCount());
    }

    /**
     * Independent exact evaluation of any policy (Stage 1 action + {@link Stage2Policy})
     * under the true factorized environment (tractable when {@code activeChannels <= 10}).
     */
    public static PolicyEvalResult evaluateExact(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            StageAction s1Action,
            Optional<CandidateId> s1Cand,
            Stage2Policy s2Policy,
            Objective objective) {
        if (objective == Objective.STRICT_PARENTAL_ALERT) {
            double r = exactBayesRisk(prep, prep.model().priorBelief(), objective);
            return new PolicyEvalResult(true, 0, StageAction.SKIP, Optional.empty(),
                    r, 0.0, r, 0.0, 0.0, 0.0, 0.0);
        }
        int budget = prep.config.maxQuestions();
        int s1Idx = findCandidateIndex(prep, s1Cand);

        ExactVal ev = evalExactPolicy(engine, prep, s1Action, s1Idx, budget, s2Policy, objective);
        return new PolicyEvalResult(
                true, 0, s1Action, s1Cand,
                ev.totalLoss, 0.0, ev.terminalRisk, ev.interruptionCost,
                ev.expectedQuestions, ev.probQ1Out, ev.jointProbQ2AndQ1Out);
    }

    /**
     * Independent out-of-sample Monte Carlo trajectory evaluation using a fresh seed
     * (completely decoupled from the solver's internal PRNG and rollouts).
     */
    public static PolicyEvalResult evaluateOutOfSampleMonteCarlo(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            StageAction s1Action,
            Optional<CandidateId> s1Cand,
            Stage2Policy s2Policy,
            Objective objective,
            int numTrajectories,
            long evalSeed) {
        if (numTrajectories < 1) throw new IllegalArgumentException("numTrajectories must be >= 1");

        if (objective == Objective.STRICT_PARENTAL_ALERT) {
            double r = exactOrSampledBayesRisk(prep, prep.model().priorBelief(), objective, new SplittableRandom(evalSeed));
            return new PolicyEvalResult(false, numTrajectories, StageAction.SKIP, Optional.empty(),
                    r, 0.0, r, 0.0, 0.0, 0.0, 0.0);
        }

        int budget = prep.config.maxQuestions();
        int s1Idx = findCandidateIndex(prep, s1Cand);
        SplittableRandom rng = new SplittableRandom(evalSeed);
        List<Component> comps = prep.model().components();
        int nC = comps.size();
        int nCh = prep.channels.size();

        double[] totalLosses = new double[numTrajectories];
        double sumLoss = 0.0, sumRisk = 0.0, sumCost = 0.0, sumQ = 0.0;
        double sumQ1Out = 0.0, sumQ2WhileOut = 0.0;

        for (int t = 0; t < numTrajectories; t++) {
            int[] trueWorldIdx = new int[nC];
            BigInteger trueSpend = BigInteger.ZERO;
            for (int c = 0; c < nC; c++) {
                int wi = sampleCategorical(comps.get(c).priorProbs(), rng.nextDouble());
                trueWorldIdx[c] = wi;
                trueSpend = trueSpend.add(comps.get(c).spends()[wi]);
            }

            FactorizedBelief belief = prep.model().priorBelief();
            BitSet arrived = new BitSet(nCh);
            double cost = 0.0;
            int questions = 0;
            int askedS1 = -1;
            boolean q1Out = false;
            boolean q2WhileOut = false;

            if (s1Action == StageAction.SKIP || budget <= 0) {
                BitSet allByD = new BitSet(nCh);
                for (int e = 0; e < nCh; e++) {
                    double pD = prep.channels.get(e).pDeadline();
                    if (pD >= 1.0 || (pD > 0.0 && rng.nextDouble() < pD)) allByD.set(e);
                }
                belief = conditionOnTrueWorldEvidence(prep, belief, allByD, trueWorldIdx);
            } else {
                boolean s1LateArrives = false;
                boolean s1RepliedByS2 = false;

                if (s1Action == StageAction.ASK && s1Idx >= 0) {
                    CandSpec c1 = prep.candidates.get(s1Idx);
                    cost += c1.cost(objective);
                    questions++;
                    askedS1 = s1Idx;

                    double uDelay = rng.nextDouble();
                    if (uDelay < c1.pS1ByStage2()) {
                        s1RepliedByS2 = true;
                        boolean x1 = c1.localTruth()[trueWorldIdx[c1.compIdx()]];
                        boolean y1 = sampleNoisyYes(x1, c1.profile().sensitivity(), c1.profile().specificity(), rng);
                        belief = updateBeliefForAnswer(prep, belief, s1Idx, y1);
                    } else if (c1.pS1LateGivenSilent() > 0.0 && rng.nextDouble() < c1.pS1LateGivenSilent()) {
                        s1LateArrives = true;
                    }
                }

                for (int e = 0; e < nCh; e++) {
                    double p1 = prep.channels.get(e).pStage1();
                    if (p1 >= 1.0 || (p1 > 0.0 && rng.nextDouble() < p1)) arrived.set(e);
                }
                belief = conditionOnTrueWorldEvidence(prep, belief, arrived, trueWorldIdx);

                OutstandingStatus status;
                if (askedS1 < 0) {
                    status = OutstandingStatus.NONE;
                } else if (s1RepliedByS2) {
                    status = OutstandingStatus.RESOLVED_BY_REPLY;
                } else if (engine.isCandidateResolvedInBelief(prep, belief, askedS1)) {
                    status = OutstandingStatus.RESOLVED_BY_EVIDENCE;
                } else {
                    status = OutstandingStatus.PENDING_OUTSTANDING;
                    q1Out = true;
                }

                int remBudget = budget - questions;
                int s2Idx = remBudget > 0
                        ? s2Policy.chooseStage2(belief, arrived, askedS1, status, remBudget)
                        : -1;

                if (s2Idx >= 0) {
                    CandSpec c2 = prep.candidates.get(s2Idx);
                    cost += c2.cost(objective);
                    questions++;
                    if (q1Out) q2WhileOut = true;

                    if (c2.pS2ByDeadline() >= 1.0 || (c2.pS2ByDeadline() > 0.0 && rng.nextDouble() < c2.pS2ByDeadline())) {
                        boolean x2 = c2.localTruth()[trueWorldIdx[c2.compIdx()]];
                        boolean y2 = sampleNoisyYes(x2, c2.profile().sensitivity(), c2.profile().specificity(), rng);
                        belief = updateBeliefForAnswer(prep, belief, s2Idx, y2);
                    }
                }

                if (q1Out && s1LateArrives) {
                    CandSpec c1 = prep.candidates.get(askedS1);
                    boolean x1 = c1.localTruth()[trueWorldIdx[c1.compIdx()]];
                    boolean y1 = sampleNoisyYes(x1, c1.profile().sensitivity(), c1.profile().specificity(), rng);
                    belief = updateBeliefForAnswer(prep, belief, askedS1, y1);
                }

                BitSet stage2New = new BitSet(nCh);
                for (int e = 0; e < nCh; e++) {
                    if (arrived.get(e)) continue;
                    double p2 = prep.channels.get(e).pStage2GivenNot1();
                    if (p2 >= 1.0 || (p2 > 0.0 && rng.nextDouble() < p2)) stage2New.set(e);
                }
                belief = conditionOnTrueWorldEvidence(prep, belief, stage2New, trueWorldIdx);
            }

            double realizedRisk = realizedTerminalLoss(prep, belief, trueSpend, objective, rng);
            double totalLoss = realizedRisk + cost;

            totalLosses[t] = totalLoss;
            sumLoss += totalLoss;
            sumRisk += realizedRisk;
            sumCost += cost;
            sumQ += questions;
            if (q1Out) sumQ1Out += 1.0;
            if (q2WhileOut) sumQ2WhileOut += 1.0;
        }

        double meanLoss = sumLoss / numTrajectories;
        double se = sampleStdErr(totalLosses, meanLoss);
        return new PolicyEvalResult(
                false, numTrajectories, s1Action, s1Cand,
                meanLoss, se, sumRisk / numTrajectories, sumCost / numTrajectories,
                sumQ / numTrajectories, sumQ1Out / numTrajectories, sumQ2WhileOut / numTrajectories);
    }

    /** Result of independent greedy Stage 1 policy selection with its own runtime and memory measurements. */
    public record TimedGreedyPolicy(
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            Stage2Policy stage2Policy,
            double runtimeMs,
            double memoryKb) {}

    /** Combined out-of-sample evaluation and independently measured greedy solver cost. */
    public record TimedGreedyEvalResult(
            PolicyEvalResult evalResult,
            double solverRuntimeMs,
            double solverMemoryKb) {}

    /**
     * Selects the scalable greedy myopic 1-step Stage 1 action and Stage 2 policy while
     * independently measuring its own execution time and heap delta. If JVM GC causes a
     * negative heap delta, {@code memoryKb} is reported as {@code Double.NaN} (unavailable).
     */
    public static TimedGreedyPolicy selectScalableGreedyPolicy(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            Objective objective) {
        if (objective == Objective.STRICT_PARENTAL_ALERT || prep.config.maxQuestions() <= 0) {
            return new TimedGreedyPolicy(
                    StageAction.SKIP, Optional.empty(), (b, w, a, s, rb) -> -1,
                    Double.NaN, Double.NaN);
        }

        long memBefore = usedMemoryBytes();
        long t0 = System.nanoTime();
        double[] se = {0.0};
        double baseRisk = engine.terminalRisk(prep, prep.model().priorBelief(), new BitSet(prep.channels.size()), false, objective, se);
        int bestS1 = -1;
        double bestLoss = baseRisk;
        for (int i = 0; i < prep.candidates.size(); i++) {
            PolicyValue myopic = engine.evalMyopicStage1Ask(prep, i, objective);
            if (myopic.totalLoss() < bestLoss - ScalableDelayedOracleEngine.TOL) {
                bestLoss = myopic.totalLoss();
                bestS1 = i;
            }
        }
        Stage2Policy s2Rule = engine.buildStage2Policy(prep, objective);
        StageAction act = bestS1 >= 0 ? StageAction.ASK : StageAction.WAIT;
        Optional<CandidateId> cand = bestS1 >= 0 ? Optional.of(prep.candidates.get(bestS1).id()) : Optional.empty();
        double runtimeMs = (System.nanoTime() - t0) / 1_000_000.0;
        long memDelta = usedMemoryBytes() - memBefore;
        double memoryKb = memDelta >= 0L ? (memDelta / 1024.0) : Double.NaN;
        return new TimedGreedyPolicy(act, cand, s2Rule, runtimeMs, memoryKb);
    }

    /** Scalable greedy myopic 1-step baseline with independent runtime and memory measurements. */
    public static TimedGreedyEvalResult evaluateScalableGreedyOutOfSampleTimed(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            Objective objective,
            int numTrajectories,
            long evalSeed) {
        TimedGreedyPolicy greedy = selectScalableGreedyPolicy(engine, prep, objective);
        PolicyEvalResult eval = evaluateOutOfSampleMonteCarlo(
                engine, prep, greedy.stage1Action(), greedy.stage1Candidate(),
                greedy.stage2Policy(), objective, numTrajectories, evalSeed);
        return new TimedGreedyEvalResult(eval, greedy.runtimeMs(), greedy.memoryKb());
    }

    /** Scalable greedy myopic 1-step baseline for large-scale comparisons. */
    public static PolicyEvalResult evaluateScalableGreedyOutOfSample(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            Objective objective,
            int numTrajectories,
            long evalSeed) {
        return evaluateScalableGreedyOutOfSampleTimed(engine, prep, objective, numTrajectories, evalSeed).evalResult();
    }

    // ---- Internal exact policy evaluator (zero sampling error for tractable cases) ----

    private record ExactVal(
            double totalLoss,
            double terminalRisk,
            double interruptionCost,
            double expectedQuestions,
            double probQ1Out,
            double jointProbQ2AndQ1Out) {

        static ExactVal zero() { return new ExactVal(0, 0, 0, 0, 0, 0); }
        static ExactVal terminal(double risk, boolean q1Out) {
            return new ExactVal(risk, risk, 0, 0, q1Out ? 1.0 : 0.0, 0.0);
        }
        ExactVal addWeighted(double w, ExactVal o) {
            return new ExactVal(
                    totalLoss + w * o.totalLoss,
                    terminalRisk + w * o.terminalRisk,
                    interruptionCost + w * o.interruptionCost,
                    expectedQuestions + w * o.expectedQuestions,
                    probQ1Out + w * o.probQ1Out,
                    jointProbQ2AndQ1Out + w * o.jointProbQ2AndQ1Out);
        }
        ExactVal prependQ(double cost, boolean whileOut) {
            return new ExactVal(
                    totalLoss + cost, terminalRisk, interruptionCost + cost,
                    expectedQuestions + 1.0, probQ1Out,
                    jointProbQ2AndQ1Out + (whileOut ? 1.0 : 0.0));
        }
    }

    private static ExactVal evalExactPolicy(
            ScalableDelayedOracleEngine engine,
            Prepared prep,
            StageAction s1Action,
            int s1Idx,
            int budget,
            Stage2Policy s2Policy,
            Objective obj) {
        if (s1Action == StageAction.SKIP || budget <= 0) {
            double r = exactTerminalRisk(prep, prep.model().priorBelief(), new BitSet(prep.channels.size()), false, obj);
            return ExactVal.terminal(r, false);
        }
        if (s1Action == StageAction.WAIT) {
            return exactOverStage1Evidence(prep, prep.model().priorBelief(), (b1, wMask) -> {
                int s2 = s2Policy.chooseStage2(b1, wMask, -1, OutstandingStatus.NONE, budget);
                return evalExactStage2(prep, b1, wMask, -1, OutstandingStatus.NONE, s2, obj);
            });
        }
        CandSpec c1 = prep.candidates.get(s1Idx);
        double cost1 = c1.cost(obj);
        int remBudget = budget - 1;
        ExactVal acc = ExactVal.zero();

        if (c1.pS1ByStage2() > 0.0) {
            ExactVal rep = exactOverStudentReply(prep, prep.model().priorBelief(), s1Idx, bAfter ->
                    exactOverStage1Evidence(prep, bAfter, (b1, wMask) -> {
                        int s2 = s2Policy.chooseStage2(b1, wMask, s1Idx, OutstandingStatus.RESOLVED_BY_REPLY, remBudget);
                        return evalExactStage2(prep, b1, wMask, s1Idx, OutstandingStatus.RESOLVED_BY_REPLY, s2, obj);
                    }));
            acc = acc.addWeighted(c1.pS1ByStage2(), rep);
        }
        if (c1.pS1SilentAtStage2() > 0.0) {
            ExactVal sil = exactOverStage1Evidence(prep, prep.model().priorBelief(), (b1, wMask) -> {
                OutstandingStatus st = engine.isCandidateResolvedInBelief(prep, b1, s1Idx)
                        ? OutstandingStatus.RESOLVED_BY_EVIDENCE
                        : OutstandingStatus.PENDING_OUTSTANDING;
                int s2 = s2Policy.chooseStage2(b1, wMask, s1Idx, st, remBudget);
                return evalExactStage2(prep, b1, wMask, s1Idx, st, s2, obj);
            });
            acc = acc.addWeighted(c1.pS1SilentAtStage2(), sil);
        }
        return acc.prependQ(cost1, false);
    }

    private static ExactVal evalExactStage2(
            Prepared prep, FactorizedBelief b1, BitSet wMask,
            int askedS1, OutstandingStatus status, int s2Idx, Objective obj) {
        boolean q1Out = (status == OutstandingStatus.PENDING_OUTSTANDING) && askedS1 >= 0;
        double p1Late = (q1Out && prep.candidates.get(askedS1).pS1LateGivenSilent() > 0.0)
                ? prep.candidates.get(askedS1).pS1LateGivenSilent() : 0.0;

        if (s2Idx < 0) {
            double risk = 0.0;
            if (p1Late > 0.0) {
                risk += p1Late * exactOverStudentReply(prep, b1, askedS1, bA ->
                        ExactVal.terminal(exactTerminalRisk(prep, bA, wMask, true, obj), q1Out)).terminalRisk;
            }
            if (1.0 - p1Late > 0.0) {
                risk += (1.0 - p1Late) * exactTerminalRisk(prep, b1, wMask, true, obj);
            }
            return ExactVal.terminal(risk, q1Out);
        }

        CandSpec c2 = prep.candidates.get(s2Idx);
        double cost2 = c2.cost(obj);
        double p2 = c2.pS2ByDeadline();
        double risk = 0.0;

        if (p1Late > 0.0 && p2 > 0.0) {
            risk += (p1Late * p2) * exactOverStudentReply(prep, b1, askedS1, bA ->
                    exactOverStudentReply(prep, bA, s2Idx, bB ->
                            ExactVal.terminal(exactTerminalRisk(prep, bB, wMask, true, obj), q1Out))).terminalRisk;
        }
        if (p1Late > 0.0 && (1.0 - p2) > 0.0) {
            risk += (p1Late * (1.0 - p2)) * exactOverStudentReply(prep, b1, askedS1, bA ->
                    ExactVal.terminal(exactTerminalRisk(prep, bA, wMask, true, obj), q1Out)).terminalRisk;
        }
        if ((1.0 - p1Late) > 0.0 && p2 > 0.0) {
            risk += ((1.0 - p1Late) * p2) * exactOverStudentReply(prep, b1, s2Idx, bB ->
                    ExactVal.terminal(exactTerminalRisk(prep, bB, wMask, true, obj), q1Out)).terminalRisk;
        }
        if ((1.0 - p1Late) > 0.0 && (1.0 - p2) > 0.0) {
            risk += ((1.0 - p1Late) * (1.0 - p2)) * exactTerminalRisk(prep, b1, wMask, true, obj);
        }
        return ExactVal.terminal(risk, q1Out).prependQ(cost2, q1Out);
    }

    @FunctionalInterface
    private interface ExactBeliefFn { ExactVal apply(FactorizedBelief b); }
    @FunctionalInterface
    private interface ExactEvFn { ExactVal apply(FactorizedBelief b, BitSet wMask); }

    private static ExactVal exactOverStudentReply(
            Prepared prep, FactorizedBelief belief, int candIdx, ExactBeliefFn fn) {
        CandSpec c = prep.candidates.get(candIdx);
        double sens = c.profile().sensitivity();
        double spec = c.profile().specificity();
        double[] cp = belief.probs(c.compIdx());
        boolean[] truth = c.localTruth();
        ExactVal acc = ExactVal.zero();

        double pY = 0.0;
        double[] bY = new double[cp.length];
        for (int i = 0; i < cp.length; i++) {
            double u = cp[i] * (truth[i] ? sens : (1.0 - spec));
            bY[i] = u; pY += u;
        }
        if (pY > 0.0) {
            for (int i = 0; i < cp.length; i++) bY[i] /= pY;
            acc = acc.addWeighted(pY, fn.apply(belief.withComponent(c.compIdx(), bY)));
        }
        double pN = 0.0;
        double[] bN = new double[cp.length];
        for (int i = 0; i < cp.length; i++) {
            double u = cp[i] * (truth[i] ? (1.0 - sens) : spec);
            bN[i] = u; pN += u;
        }
        if (pN > 0.0) {
            for (int i = 0; i < cp.length; i++) bN[i] /= pN;
            acc = acc.addWeighted(pN, fn.apply(belief.withComponent(c.compIdx(), bN)));
        }
        return acc;
    }

    private static ExactVal exactOverStage1Evidence(
            Prepared prep, FactorizedBelief belief, ExactEvFn fn) {
        int k = prep.channels.size();
        if (k == 0) return fn.apply(belief, new BitSet());
        if (k > 10) throw new IllegalStateException("Too many channels for exact evaluation: " + k);
        int numMasks = 1 << k;
        ExactVal acc = ExactVal.zero();
        for (int m = 0; m < numMasks; m++) {
            double pMask = 1.0;
            BitSet bs = new BitSet(k);
            for (int c = 0; c < k; c++) {
                double p1 = prep.channels.get(c).pStage1();
                if ((m & (1 << c)) != 0) { pMask *= p1; bs.set(c); }
                else pMask *= (1.0 - p1);
            }
            if (pMask <= 0.0) continue;
            acc = acc.addWeighted(pMask, exactOverSignatures(prep, belief, bs, bCond -> fn.apply(bCond, bs)));
        }
        return acc;
    }

    private static double exactTerminalRisk(
            Prepared prep, FactorizedBelief belief, BitSet wMask, boolean atStage2, Objective obj) {
        int k = prep.channels.size();
        List<Integer> rem = new ArrayList<>();
        for (int c = 0; c < k; c++) {
            if (!atStage2 || !wMask.get(c)) rem.add(c);
        }
        if (rem.isEmpty()) return exactBayesRisk(prep, belief, obj);
        if (rem.size() > 10) throw new IllegalStateException("Too many remaining channels for exact evaluation");

        int subMasks = 1 << rem.size();
        double expected = 0.0;
        for (int s = 0; s < subMasks; s++) {
            double p = 1.0;
            BitSet newArr = new BitSet(k);
            for (int r = 0; r < rem.size(); r++) {
                int c = rem.get(r);
                double pArr = atStage2 ? prep.channels.get(c).pStage2GivenNot1() : prep.channels.get(c).pDeadline();
                if ((s & (1 << r)) != 0) { p *= pArr; newArr.set(c); }
                else p *= (1.0 - pArr);
            }
            if (p <= 0.0) continue;
            expected += p * exactOverSignatures(prep, belief, newArr,
                    bCond -> ExactVal.terminal(exactBayesRisk(prep, bCond, obj), false)).terminalRisk;
        }
        return expected;
    }

    private static ExactVal exactOverSignatures(
            Prepared prep, FactorizedBelief belief, BitSet mask, ExactBeliefFn fn) {
        if (mask.isEmpty()) return fn.apply(belief);
        Map<Integer, Set<String>> revealedByComp = new LinkedHashMap<>();
        for (int e = mask.nextSetBit(0); e >= 0; e = mask.nextSetBit(e + 1)) {
            for (var entry : prep.channels.get(e).compToSortedDebits().entrySet()) {
                revealedByComp.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>())
                        .addAll(entry.getValue());
            }
        }
        List<Integer> compList = new ArrayList<>(revealedByComp.keySet());
        return recurseCompSignatures(prep, belief, compList, 0, revealedByComp, fn);
    }

    private static ExactVal recurseCompSignatures(
            Prepared prep, FactorizedBelief belief, List<Integer> compList, int pos,
            Map<Integer, Set<String>> revealedByComp, ExactBeliefFn fn) {
        if (pos == compList.size()) return fn.apply(belief);
        int compIdx = compList.get(pos);
        Component comp = prep.model().components().get(compIdx);
        double[] cp = belief.probs(compIdx);
        List<String> sortedDebits = new ArrayList<>(revealedByComp.get(compIdx));
        Collections.sort(sortedDebits);

        Map<List<Integer>, Integer> sigMap = new LinkedHashMap<>();
        int[] wg = new int[comp.size()];
        for (int wi = 0; wi < comp.size(); wi++) {
            if (cp[wi] <= 0.0) { wg[wi] = -1; continue; }
            List<Integer> sig = comp.worlds().get(wi).evidenceSignature(sortedDebits);
            wg[wi] = sigMap.computeIfAbsent(sig, s -> sigMap.size());
        }
        int numG = sigMap.size();
        if (numG <= 1) return recurseCompSignatures(prep, belief, compList, pos + 1, revealedByComp, fn);

        double[] gm = new double[numG];
        for (int wi = 0; wi < comp.size(); wi++) if (wg[wi] >= 0) gm[wg[wi]] += cp[wi];

        ExactVal acc = ExactVal.zero();
        for (int g = 0; g < numG; g++) {
            if (gm[g] <= 0.0) continue;
            double[] cond = new double[comp.size()];
            for (int wi = 0; wi < comp.size(); wi++) {
                if (wg[wi] == g) cond[wi] = cp[wi] / gm[g];
            }
            acc = acc.addWeighted(gm[g], recurseCompSignatures(
                    prep, belief.withComponent(compIdx, cond), compList, pos + 1, revealedByComp, fn));
        }
        return acc;
    }

    private static double exactBayesRisk(Prepared prep, FactorizedBelief belief, Objective obj) {
        SpendDistribution sd = FactorizedWorldModel.totalSpendDistribution(
                prep.model().components(), belief, 100_000, 1024, new SplittableRandom(0L));
        return riskFromDist(prep, sd, obj);
    }

    private static double exactOrSampledBayesRisk(
            Prepared prep, FactorizedBelief belief, Objective obj, SplittableRandom rng) {
        SpendDistribution sd = FactorizedWorldModel.totalSpendDistribution(
                prep.model().components(), belief, 4096, 512, rng);
        return riskFromDist(prep, sd, obj);
    }

    private static double riskFromDist(Prepared prep, SpendDistribution sd, Objective obj) {
        BigInteger[] spends = sd.sortedSpends();
        double[] probs = sd.probs();
        if (obj == Objective.PROVISIONAL_ESTIMATE) {
            if (spends.length <= 1) return 0.0;
            double cum = 0.0;
            BigInteger median = spends[spends.length - 1];
            for (int i = 0; i < spends.length; i++) {
                cum += probs[i];
                if (cum >= 0.5 - 1e-12) { median = spends[i]; break; }
            }
            double paise = 0.0;
            for (int i = 0; i < spends.length; i++) {
                paise += probs[i] * spends[i].subtract(median).abs().doubleValue();
            }
            return paise / 100.0;
        }
        double[] pBand = new double[3];
        for (int i = 0; i < spends.length; i++) {
            int lvl = ledger.Model.level(spends[i].add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
            pBand[lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0)] += probs[i];
        }
        if (obj == Objective.STRICT_PARENTAL_ALERT) {
            int minLvl = ledger.Model.level(prep.model().minSpend().add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
            int minBand = minLvl >= 100 ? 2 : (minLvl >= 80 ? 1 : 0);
            double loss = 0.0;
            for (int a = 0; a < 3; a++) {
                if (minBand > a) loss += pBand[a] * prep.cFalsePos;
                else if (minBand < a) loss += pBand[a] * prep.cFalseNeg;
            }
            return loss;
        }
        double best = Double.POSITIVE_INFINITY;
        for (int pred = 0; pred < 3; pred++) {
            double loss = 0.0;
            for (int a = 0; a < 3; a++) {
                if (pred > a) loss += pBand[a] * prep.cFalsePos;
                else if (pred < a) loss += pBand[a] * prep.cFalseNeg;
            }
            if (loss < best) best = loss;
        }
        return best;
    }

    // ---- Helpers for out-of-sample trajectory simulation ----

    private static double realizedTerminalLoss(
            Prepared prep, FactorizedBelief belief, BigInteger trueSpend, Objective obj, SplittableRandom rng) {
        SpendDistribution sd = FactorizedWorldModel.totalSpendDistribution(
                prep.model().components(), belief, 2048, 256, rng);
        BigInteger[] spends = sd.sortedSpends();
        double[] probs = sd.probs();
        if (obj == Objective.PROVISIONAL_ESTIMATE) {
            double cum = 0.0;
            BigInteger median = spends[spends.length - 1];
            for (int i = 0; i < spends.length; i++) {
                cum += probs[i];
                if (cum >= 0.5 - 1e-12) { median = spends[i]; break; }
            }
            return trueSpend.subtract(median).abs().doubleValue() / 100.0;
        }
        double[] pBand = new double[3];
        for (int i = 0; i < spends.length; i++) {
            int lvl = ledger.Model.level(spends[i].add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
            pBand[lvl >= 100 ? 2 : (lvl >= 80 ? 1 : 0)] += probs[i];
        }
        int bestPred = 0;
        double bestExp = Double.POSITIVE_INFINITY;
        for (int pred = 0; pred < 3; pred++) {
            double exp = 0.0;
            for (int a = 0; a < 3; a++) {
                if (pred > a) exp += pBand[a] * prep.cFalsePos;
                else if (pred < a) exp += pBand[a] * prep.cFalseNeg;
            }
            // Deterministic tie-break (lowest alert band 0 < 1 < 2 within 1e-12, matching median tie-break above)
            if (exp < bestExp - 1e-12) { bestExp = exp; bestPred = pred; }
        }
        int trueLvl = ledger.Model.level(trueSpend.add(prep.futureSpendPaise), prep.budgetPaise, Channel.SPEND);
        int trueBand = trueLvl >= 100 ? 2 : (trueLvl >= 80 ? 1 : 0);
        if (bestPred > trueBand) return prep.cFalsePos;
        if (bestPred < trueBand) return prep.cFalseNeg;
        return 0.0;
    }

    private static FactorizedBelief conditionOnTrueWorldEvidence(
            Prepared prep, FactorizedBelief belief, BitSet mask, int[] trueWorldIdx) {
        if (mask.isEmpty()) return belief;
        Map<Integer, Set<String>> revealedByComp = new LinkedHashMap<>();
        for (int e = mask.nextSetBit(0); e >= 0; e = mask.nextSetBit(e + 1)) {
            for (var entry : prep.channels.get(e).compToSortedDebits().entrySet()) {
                revealedByComp.computeIfAbsent(entry.getKey(), k -> new LinkedHashSet<>())
                        .addAll(entry.getValue());
            }
        }
        Map<Integer, double[]> updates = new HashMap<>();
        for (var entry : revealedByComp.entrySet()) {
            int compIdx = entry.getKey();
            Component comp = prep.model().components().get(compIdx);
            double[] cp = belief.probs(compIdx);
            List<String> sortedDebits = new ArrayList<>(entry.getValue());
            Collections.sort(sortedDebits);
            List<Integer> trueSig = comp.worlds().get(trueWorldIdx[compIdx]).evidenceSignature(sortedDebits);

            double[] cond = new double[comp.size()];
            double sum = 0.0;
            for (int wi = 0; wi < comp.size(); wi++) {
                if (cp[wi] > 0.0 && comp.worlds().get(wi).evidenceSignature(sortedDebits).equals(trueSig)) {
                    cond[wi] = cp[wi];
                    sum += cp[wi];
                }
            }
            if (sum > 0.0) {
                for (int wi = 0; wi < comp.size(); wi++) cond[wi] /= sum;
                updates.put(compIdx, cond);
            }
        }
        return belief.withComponents(updates);
    }

    private static FactorizedBelief updateBeliefForAnswer(
            Prepared prep, FactorizedBelief belief, int candIdx, boolean answeredYes) {
        CandSpec c = prep.candidates.get(candIdx);
        double sens = c.profile().sensitivity();
        double spec = c.profile().specificity();
        double[] cp = belief.probs(c.compIdx());
        boolean[] truth = c.localTruth();
        double[] next = new double[cp.length];
        double sum = 0.0;
        for (int wi = 0; wi < cp.length; wi++) {
            double lik = answeredYes
                    ? (truth[wi] ? sens : (1.0 - spec))
                    : (truth[wi] ? (1.0 - sens) : spec);
            next[wi] = cp[wi] * lik;
            sum += next[wi];
        }
        if (sum > 0.0) {
            for (int wi = 0; wi < cp.length; wi++) next[wi] /= sum;
            return belief.withComponent(c.compIdx(), next);
        }
        return belief;
    }

    private static boolean sampleNoisyYes(boolean truth, double sens, double spec, SplittableRandom rng) {
        double pYes = truth ? sens : (1.0 - spec);
        return pYes >= 1.0 || (pYes > 0.0 && rng.nextDouble() < pYes);
    }

    private static int sampleCategorical(double[] probs, double u) {
        double acc = 0.0;
        for (int i = 0; i < probs.length; i++) {
            acc += probs[i];
            if (u <= acc) return i;
        }
        return probs.length - 1;
    }

    private static int findCandidateIndex(Prepared prep, Optional<CandidateId> cid) {
        if (cid.isEmpty()) return -1;
        CandidateId id = cid.get();
        for (int i = 0; i < prep.candidates.size(); i++) {
            if (prep.candidates.get(i).id().equals(id)) return i;
        }
        return -1;
    }

    private static double sampleStdErr(double[] vals, double mean) {
        int n = vals.length;
        if (n <= 1) return 0.0;
        double s = 0.0;
        for (double v : vals) { double d = v - mean; s += d * d; }
        return Math.sqrt((s / (n - 1)) / n);
    }

    private static long usedMemoryBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
}
