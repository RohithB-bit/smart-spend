package scalable;

import delayedtwostage.DelayedTwoStageModel.OutstandingStatus;
import delayedtwostage.DelayedTwoStageModel.StageAction;
import relevance.RelevanceModel.CandidateId;
import relevance.RelevanceModel.RelevanceReport;
import scheduler.AskWaitSkipModel.CausalResolution;
import voi.VoiModel.Objective;

import java.math.BigInteger;
import java.util.*;

/**
 * Immutable data types and explicit approximation metadata for Phase 3E:
 * the scalable approximation of the delayed-response two-stage questioning oracle
 * ({@code src/scalable/}).
 *
 * <p>Every result explicitly carries {@link ApproximationMetadata} with
 * {@code approximate = true} and standard-error estimates so approximate outputs
 * are never confused with the exact oracle in {@code src/delayedtwostage/}.
 */
public final class ScalableOracleModel {
    private ScalableOracleModel() {}

    /** Approximation algorithm family used by {@link ScalableDelayedOracleEngine}. */
    public enum ApproximationStrategy {
        /**
         * Component-factorized exact posterior beliefs + bounded-support spend
         * convolution/stratified sampling + Common Random Numbers (CRN)
         * Sample-Average Approximation (SAA) two-stage backward induction +
         * synergy-preserving candidate screening.
         */
        FACTORIZED_CRN_SAA_DP
    }

    /**
     * Bounded computational configuration for {@link ScalableDelayedOracleEngine}.
     *
     * <p>All stochastic steps are driven deterministically by {@code seed} via
     * {@link java.util.SplittableRandom}, guaranteeing bit-for-bit reproducibility.
     */
    public record ScalableConfig(
            long seed,
            int stage1EvidenceRollouts,
            int terminalEvidenceRollouts,
            int maxExactSpendSupport,
            int spendSamplesPerEval,
            int stage1CandidateCap,
            int stage2CandidateCap) {

        public ScalableConfig {
            if (stage1EvidenceRollouts < 1) {
                throw new IllegalArgumentException("stage1EvidenceRollouts must be >= 1");
            }
            if (terminalEvidenceRollouts < 1) {
                throw new IllegalArgumentException("terminalEvidenceRollouts must be >= 1");
            }
            if (maxExactSpendSupport < 0) {
                throw new IllegalArgumentException("maxExactSpendSupport must be >= 0");
            }
            if (spendSamplesPerEval < 16) {
                throw new IllegalArgumentException("spendSamplesPerEval must be >= 16");
            }
            if (stage1CandidateCap < 1) {
                throw new IllegalArgumentException("stage1CandidateCap must be >= 1");
            }
            if (stage2CandidateCap < 1) {
                throw new IllegalArgumentException("stage2CandidateCap must be >= 1");
            }
        }

        /** Balanced default: fast, low-regret approximation suitable for 1–20+ candidates. */
        public static ScalableConfig defaults(long seed) {
            return new ScalableConfig(seed, 32, 16, 512, 256, 16, 12);
        }

        /** Higher-precision rollout budget for tighter regret and lower variance. */
        public static ScalableConfig highPrecision(long seed) {
            return new ScalableConfig(seed, 64, 32, 1024, 512, 20, 16);
        }

        /** Fast low-budget configuration for latency-sensitive sweeps. */
        public static ScalableConfig fast(long seed) {
            return new ScalableConfig(seed, 16, 8, 256, 128, 10, 8);
        }

        /** Forces stratified spend sampling even when exact spend convolution would fit. */
        public static ScalableConfig pureSpendSampling(
                long seed, int stage1Rollouts, int terminalRollouts, int spendSamples) {
            return new ScalableConfig(seed, stage1Rollouts, terminalRollouts, 0, spendSamples, 16, 12);
        }

        public ScalableConfig withCandidateCaps(int s1Cap, int s2Cap) {
            return new ScalableConfig(
                    seed, stage1EvidenceRollouts, terminalEvidenceRollouts,
                    maxExactSpendSupport, spendSamplesPerEval, s1Cap, s2Cap);
        }

        public ScalableConfig withSeed(long newSeed) {
            return new ScalableConfig(
                    newSeed, stage1EvidenceRollouts, terminalEvidenceRollouts,
                    maxExactSpendSupport, spendSamplesPerEval, stage1CandidateCap, stage2CandidateCap);
        }
    }

    /**
     * Explicit provenance and resource-accounting metadata distinguishing approximate
     * solver outputs from exact enumeration.
     */
    public record ApproximationMetadata(
            boolean approximate,
            ApproximationStrategy strategy,
            long seed,
            BigInteger exactJointWorldCount,
            int componentCount,
            int maxComponentWorlds,
            int activeChannelCount,
            int totalEligibleCandidates,
            int stage1CandidatesEvaluated,
            int synergyCandidatesRetained,
            boolean usedSpendSampling,
            boolean usedEvidenceSampling,
            long runtimeNanos,
            long estimatedMemoryBytes) {

        public ApproximationMetadata {
            Objects.requireNonNull(strategy, "strategy");
            Objects.requireNonNull(exactJointWorldCount, "exactJointWorldCount");
        }

        public double runtimeMillis() {
            return runtimeNanos / 1_000_000.0;
        }

        public double estimatedMemoryKb() {
            return estimatedMemoryBytes / 1024.0;
        }
    }

    /** Approximate evaluation metrics for asking a specific candidate at Stage 1. */
    public record ScalableActionMetrics(
            CandidateId candidateId,
            double estimatedTotalLoss,
            double estimatedTerminalRisk,
            double estimatedInterruptionCost,
            double estimatedQuestions,
            double probZeroQuestions,
            double probOneQuestion,
            double probTwoQuestions,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding,
            double lossStdErr,
            boolean retainedAsSynergyCandidate) {

        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    /**
     * Approximate delayed-response two-stage plan for a single objective.
     *
     * <p>All numeric loss/risk values are explicitly labeled as approximate estimates
     * ({@code estimatedTotalLoss}, {@code lossStdErr}) rather than exact DP values.
     */
    public record ScalableObjectivePlan(
            Objective objective,
            boolean approximate,
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            double estimatedTotalLoss,
            double estimatedTerminalRisk,
            double estimatedInterruptionCost,
            double estimatedQuestions,
            double probZeroQuestions,
            double probOneQuestion,
            double probTwoQuestions,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding,
            double lossStdErr,
            double skipEstimatedLoss,
            double waitEstimatedLoss,
            List<ScalableActionMetrics> stage1AskEvaluations,
            String rationale) {

        public ScalableObjectivePlan {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(stage1Action);
            Objects.requireNonNull(stage1Candidate);
            stage1AskEvaluations = List.copyOf(stage1AskEvaluations);
            Objects.requireNonNull(rationale);
        }

        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    /** Complete decision returned by {@link ScalableDelayedOracleEngine#solve}. */
    public record ScalableDecision(
            boolean determinate,
            String indeterminacyReason,
            CausalResolution causalResolution,
            RelevanceReport relevanceReport,
            ApproximationMetadata metadata,
            ScalableObjectivePlan estimatePlan,
            ScalableObjectivePlan classificationPlan,
            ScalableObjectivePlan strictAlertPlan) {

        public ScalableObjectivePlan planFor(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimatePlan;
                case PROVISIONAL_CLASSIFICATION -> classificationPlan;
                case STRICT_PARENTAL_ALERT -> strictAlertPlan;
            };
        }
    }

    /**
     * Executable Stage 2 decision rule returned by the scalable solver for independent
     * exact or out-of-sample policy evaluation.
     */
    @FunctionalInterface
    public interface Stage2Policy {
        /**
         * Selects the candidate index to ask at Stage 2, or {@code -1} to SKIP.
         *
         * @param belief factorized posterior belief at Stage 2
         * @param arrivedChannels bitset of passive-evidence channels arrived by Stage 2
         * @param askedS1 candidate index asked at Stage 1, or {@code -1} if Stage 1 chose WAIT
         * @param status outstanding status of Stage 1 question at Stage 2
         * @param remBudget remaining question budget at Stage 2
         * @return candidate index in {@code [0, K-1]} (never equal to {@code askedS1}), or {@code -1} for SKIP
         */
        int chooseStage2(
                FactorizedWorldModel.FactorizedBelief belief,
                BitSet arrivedChannels,
                int askedS1,
                OutstandingStatus status,
                int remBudget);
    }
}
