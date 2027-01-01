package twostage;

import relevance.RelevanceModel.*;
import scheduler.AskWaitSkipModel.*;
import timing.*;
import timing.TimingModel.*;
import voi.VoiModel.*;
import java.util.*;

/**
 * Immutable data types and configuration for the exact two-stage sequential questioning oracle
 * ({@code src/twostage}).
 *
 * <p>Models two decision opportunities ({@code t0 = now} and {@code t1 = now + waitSeconds}),
 * one common terminal decision deadline ({@code D = now + H}), a maximum question budget
 * {@code maxQuestions in {0, 1, 2}}, immediate (potentially inaccurate or non-responding) student
 * responses, and passive evidence channels arriving between stages and before the deadline.
 *
 * <p>Preserves the strict causal clock contract from {@code src/scheduler}:
 * {@code decisionEpoch = Math.addExact(simulationEpochOriginSeconds, nowSeconds)} in both
 * {@link ClockMode#ABSOLUTE_EPOCH} and {@link ClockMode#RELATIVE_SIMULATION}.
 */
public final class TwoStageModel {
    private TwoStageModel() {}

    public enum StageAction {
        ASK,
        WAIT,
        SKIP,
        INDETERMINATE
    }

    public enum StudentOutcome {
        YES,
        NO,
        NO_REPLY
    }

    /**
     * One independent passive-evidence arrival channel covering one or more debit IDs.
     * Multiple covered debit IDs model shared/batch automatic evidence.
     */
    public record EvidenceChannel(
            String channelId,
            Set<String> coveredDebitIds,
            DiscreteArrivalLaw evidenceLaw,
            long originSeconds) {
        public EvidenceChannel {
            Objects.requireNonNull(channelId);
            if (channelId.isBlank()) throw new IllegalArgumentException("blank channelId");
            Objects.requireNonNull(coveredDebitIds);
            if (coveredDebitIds.isEmpty()) throw new IllegalArgumentException("channel must cover at least one debit");
            coveredDebitIds = Collections.unmodifiableSet(new TreeSet<>(coveredDebitIds));
            Objects.requireNonNull(evidenceLaw);
        }
    }

    /**
     * Optional per-candidate response reliability and interruption cost override.
     */
    public record CandidateProfile(
            CandidateId candidate,
            double replyProbability,
            double truePositiveRate,
            double trueNegativeRate,
            double estimateCostRupees,
            double classificationCost,
            double alertCost) {
        public CandidateProfile {
            Objects.requireNonNull(candidate);
            if (!Double.isFinite(replyProbability) || replyProbability < 0.0 || replyProbability > 1.0
                    || !Double.isFinite(truePositiveRate) || truePositiveRate < 0.0 || truePositiveRate > 1.0
                    || !Double.isFinite(trueNegativeRate) || trueNegativeRate < 0.0 || trueNegativeRate > 1.0) {
                throw new IllegalArgumentException("probabilities must lie in [0, 1]");
            }
            if (!Double.isFinite(estimateCostRupees) || estimateCostRupees < 0.0
                    || !Double.isFinite(classificationCost) || classificationCost < 0.0
                    || !Double.isFinite(alertCost) || alertCost < 0.0) {
                throw new IllegalArgumentException("costs must be finite and non-negative");
            }
        }
    }

    /**
     * Complete, causally protected configuration for the exact two-stage scheduling oracle.
     */
    public record TwoStageConfig(
            VoiConfig baseVoiConfig,
            DiscreteArrivalLaw defaultEvidenceLaw,
            Map<CandidateId, CandidateProfile> candidateOverrides,
            List<EvidenceChannel> explicitChannels,
            long nowSeconds,
            long waitSeconds,
            long deadlineSeconds,
            int maxQuestions,
            IndependenceAssumptions timingAssumptions,
            ClockMode clockMode,
            CausalPolicy causalPolicy,
            long simulationEpochOriginSeconds) {

        public TwoStageConfig {
            Objects.requireNonNull(baseVoiConfig);
            Objects.requireNonNull(defaultEvidenceLaw);
            Objects.requireNonNull(candidateOverrides);
            Objects.requireNonNull(explicitChannels);
            Objects.requireNonNull(timingAssumptions);
            Objects.requireNonNull(clockMode);
            Objects.requireNonNull(causalPolicy);

            candidateOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(candidateOverrides));
            explicitChannels = List.copyOf(explicitChannels);

            if (maxQuestions < 0 || maxQuestions > 2) {
                throw new IllegalArgumentException("maxQuestions must be in [0, 2], got " + maxQuestions);
            }
            if (clockMode == ClockMode.ABSOLUTE_EPOCH && simulationEpochOriginSeconds != 0L) {
                throw new IllegalArgumentException("ABSOLUTE_EPOCH requires simulationEpochOriginSeconds == 0");
            }
            if (deadlineSeconds < nowSeconds) {
                throw new IllegalArgumentException("deadlineSeconds must be >= nowSeconds");
            }
            long rem = Math.subtractExact(deadlineSeconds, nowSeconds);
            if (waitSeconds < 0 || waitSeconds > rem) {
                throw new IllegalArgumentException(
                        "waitSeconds must be in [0, deadline - now] = [0, " + rem + "], got " + waitSeconds);
            }
            long nowEpoch = Math.addExact(simulationEpochOriginSeconds, nowSeconds);
            long deadEpoch = Math.addExact(simulationEpochOriginSeconds, deadlineSeconds);
            if (nowEpoch < 0 || deadEpoch < 0) {
                throw new IllegalArgumentException("Mapped ledger epoch timestamps must be non-negative");
            }
            for (EvidenceChannel ch : explicitChannels) {
                if (ch.originSeconds() > nowSeconds) {
                    throw new IllegalArgumentException(
                            "Channel " + ch.channelId() + " originSeconds exceeds nowSeconds (future leakage)");
                }
                long chElapsed = Math.subtractExact(nowSeconds, ch.originSeconds());
                Math.addExact(chElapsed, waitSeconds);
                long chOriginEpoch = Math.addExact(simulationEpochOriginSeconds, ch.originSeconds());
                if (chOriginEpoch < 0) {
                    throw new IllegalArgumentException("Channel " + ch.channelId() + " mapped origin epoch < 0");
                }
            }
        }

        public static TwoStageConfig absoluteEpoch(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long nowEpochSeconds,
                long waitSeconds,
                long deadlineEpochSeconds,
                int maxQuestions,
                IndependenceAssumptions timingAssumptions) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, Map.of(), List.of(),
                    nowEpochSeconds, waitSeconds, deadlineEpochSeconds, maxQuestions,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.RECONSTRUCT_HISTORICAL, 0L);
        }

        public static TwoStageConfig relativeSimulation(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long simulationEpochOriginSeconds,
                long nowRelativeSeconds,
                long waitSeconds,
                long deadlineRelativeSeconds,
                int maxQuestions,
                IndependenceAssumptions timingAssumptions) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, Map.of(), List.of(),
                    nowRelativeSeconds, waitSeconds, deadlineRelativeSeconds, maxQuestions,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    simulationEpochOriginSeconds);
        }

        public TwoStageConfig withChannels(List<EvidenceChannel> channels) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, candidateOverrides, channels,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds);
        }

        public TwoStageConfig withCandidateOverrides(Map<CandidateId, CandidateProfile> overrides) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, overrides, explicitChannels,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds);
        }

        public TwoStageConfig withMaxQuestions(int newMax) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, candidateOverrides, explicitChannels,
                    nowSeconds, waitSeconds, deadlineSeconds, newMax,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds);
        }

        public TwoStageConfig withCausalPolicy(CausalPolicy policy) {
            return new TwoStageConfig(
                    baseVoiConfig, defaultEvidenceLaw, candidateOverrides, explicitChannels,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, policy, simulationEpochOriginSeconds);
        }

        public long decisionEpochSeconds() {
            return Math.addExact(simulationEpochOriginSeconds, nowSeconds);
        }

        public long deadlineEpochSeconds() {
            return Math.addExact(simulationEpochOriginSeconds, deadlineSeconds);
        }

        public long remainingDeadlineSeconds() {
            return Math.subtractExact(deadlineSeconds, nowSeconds);
        }
    }

    /** Exact expected performance metrics of a Stage-1 action (or full policy). */
    public record ActionMetrics(
            StageAction action,
            Optional<CandidateId> candidate,
            double expectedTotalLoss,
            double expectedTerminalRisk,
            double expectedInterruptionCost,
            double expectedQuestions,
            double probZeroQuestions,
            double probOneQuestion,
            double probTwoQuestions,
            String rationale) {
        public ActionMetrics {
            Objects.requireNonNull(action);
            Objects.requireNonNull(candidate);
            Objects.requireNonNull(rationale);
        }
    }

    /** Complete optimal two-stage plan for one separated objective. */
    public record ObjectivePlan(
            Objective objective,
            StageAction stage1Action,
            Optional<CandidateId> stage1Candidate,
            double expectedTotalLoss,
            double expectedTerminalRisk,
            double expectedInterruptionCost,
            double expectedQuestions,
            double probZeroQuestions,
            double probOneQuestion,
            double probTwoQuestions,
            double skipExpectedLoss,
            double waitExpectedLoss,
            List<ActionMetrics> askEvaluations,
            String rationale) {
        public ObjectivePlan {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(stage1Action);
            Objects.requireNonNull(stage1Candidate);
            askEvaluations = List.copyOf(askEvaluations);
            Objects.requireNonNull(rationale);
        }

        public static ObjectivePlan indeterminate(Objective obj, String reason) {
            return new ObjectivePlan(
                    obj, StageAction.INDETERMINATE, Optional.empty(),
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    List.of(), reason);
        }
    }

    /** Top-level exact two-stage oracle decision across all three separated objectives. */
    public record TwoStageDecision(
            CausalResolution causalResolution,
            boolean periodIndeterminate,
            IndeterminateReason indeterminateReason,
            boolean decided,
            int activeEvidenceChannels,
            int jointWorldCount,
            int eligibleCandidateCount,
            int maxQuestions,
            ObjectivePlan estimatePlan,
            ObjectivePlan classificationPlan,
            ObjectivePlan strictAlertPlan) {
        public TwoStageDecision {
            Objects.requireNonNull(causalResolution);
            Objects.requireNonNull(indeterminateReason);
            Objects.requireNonNull(estimatePlan);
            Objects.requireNonNull(classificationPlan);
            Objects.requireNonNull(strictAlertPlan);
        }

        public ObjectivePlan plan(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimatePlan;
                case PROVISIONAL_CLASSIFICATION -> classificationPlan;
                case STRICT_PARENTAL_ALERT -> strictAlertPlan;
            };
        }
    }
}
