package delayedtwostage;

import relevance.RelevanceModel.CandidateId;
import relevance.RelevanceModel.RelevanceReport;
import scheduler.AskWaitSkipModel.*;
import timing.DiscreteArrivalLaw;
import timing.TimingModel.*;
import voi.VoiModel.Objective;
import voi.VoiModel.VoiConfig;

import java.util.*;

/**
 * Immutable data types for the exact finite-horizon delayed-response two-stage
 * sequential questioning oracle ({@code src/delayedtwostage/}).
 *
 * <p>Extends the immediate-response two-stage oracle by allowing student replies to arrive
 * before Stage 2, exactly at Stage 2, after Stage 2 but at or before the terminal deadline,
 * or never, while explicitly tracking outstanding unanswered questions and conditioning on
 * observed silence at Stage 2 via {@link DiscreteArrivalLaw}.
 */
public final class DelayedTwoStageModel {
    private DelayedTwoStageModel() {}

    /** Action taken at a decision opportunity. */
    public enum StageAction {
        ASK,
        WAIT,
        SKIP
    }

    /** Realized outcome of a student confirmation prompt when it arrives. */
    public enum StudentOutcome {
        YES,
        NO,
        NO_REPLY
    }

    /** Status of a Stage 1 question at Stage 2 (t1 = t0 + w). */
    public enum OutstandingStatus {
        /** No question was asked at Stage 1 (Stage 1 chose WAIT). */
        NONE,
        /** Stage 1 question was answered at or before t1 (simultaneous arrivals at t1 count as observed). */
        RESOLVED_BY_REPLY,
        /** Stage 1 question was still unanswered at t1, but passive evidence in (t0, t1] resolved its truth. */
        RESOLVED_BY_EVIDENCE,
        /** Stage 1 question remains unanswered at t1 and may still arrive in (t1, D]. */
        PENDING_OUTSTANDING
    }

    /**
     * Passive-evidence channel resolving one or more transaction IDs simultaneously
     * according to a {@link DiscreteArrivalLaw} anchored at {@code channelOriginSeconds}.
     */
    public record EvidenceChannel(
            String channelId,
            Set<String> coveredTxIds,
            DiscreteArrivalLaw evidenceLaw,
            long channelOriginSeconds) {
        public EvidenceChannel {
            Objects.requireNonNull(channelId, "channelId");
            if (channelId.isBlank()) throw new IllegalArgumentException("channelId must be non-blank");
            Objects.requireNonNull(coveredTxIds, "coveredTxIds");
            if (coveredTxIds.isEmpty()) throw new IllegalArgumentException("coveredTxIds must be non-empty");
            coveredTxIds = Collections.unmodifiableSet(new LinkedHashSet<>(coveredTxIds));
            Objects.requireNonNull(evidenceLaw, "evidenceLaw");
        }
    }

    /**
     * Per-candidate student response-delay law, answer accuracy, and interruption costs.
     *
     * <p>The student's response delay {@code studentLaw} governs whether and when a reply arrives
     * (including immediate mass at step 0, delayed steps {@code k >= 1}, and defective never-reply
     * mass {@code studentLaw.neverArrivalProb()}). Conditional on a reply arriving, {@code sensitivity}
     * is {@code P(YES | X=1)} and {@code specificity} is {@code P(NO | X=0)}.
     */
    public record DelayedCandidateProfile(
            CandidateId candidateId,
            DiscreteArrivalLaw studentLaw,
            double sensitivity,
            double specificity,
            double estimateCostRupees,
            double classificationCost,
            double strictAlertCost) {
        public DelayedCandidateProfile {
            Objects.requireNonNull(candidateId, "candidateId");
            Objects.requireNonNull(studentLaw, "studentLaw");
            checkProb(sensitivity, "sensitivity");
            checkProb(specificity, "specificity");
            checkNonNeg(estimateCostRupees, "estimateCostRupees");
            checkNonNeg(classificationCost, "classificationCost");
            checkNonNeg(strictAlertCost, "strictAlertCost");
        }

        public double cost(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimateCostRupees;
                case PROVISIONAL_CLASSIFICATION -> classificationCost;
                case STRICT_PARENTAL_ALERT -> strictAlertCost;
            };
        }

        /** Immediate-response profile with the same eventual reply probability, accuracy, and costs. */
        public DelayedCandidateProfile asImmediateAssumption() {
            DiscreteArrivalLaw imm = DiscreteArrivalLaw.immediate(
                    studentLaw.stepSeconds(), studentLaw.eventualArrivalProb());
            return new DelayedCandidateProfile(
                    candidateId, imm, sensitivity, specificity,
                    estimateCostRupees, classificationCost, strictAlertCost);
        }
    }

    /**
     * Complete configuration for the exact delayed-response two-stage oracle.
     *
     * <p>Simultaneous-event and deadline inclusion contract:
     * <ul>
     *   <li>Stage 1 occurs at {@code nowSeconds} ($t_0$); Stage 2 occurs at {@code t1 = t0 + waitSeconds};
     *       terminal evaluation occurs at {@code deadlineSeconds} ($D$).</li>
     *   <li>Events arriving at or before $t_1$ (including simultaneous arrivals at $t_1$) are observed
     *       <em>before</em> the Stage 2 decision is taken.</li>
     *   <li>Events arriving at or before $D$ (including simultaneous arrivals at $D$) are observed
     *       <em>before</em> the terminal decision.</li>
     *   <li>If {@code t1 > D}, Stage 2 occurs strictly after the terminal deadline; any question asked
     *       at Stage 2 has zero probability of arriving by $D$ and provides zero terminal information value.</li>
     * </ul>
     */
    public record DelayedTwoStageConfig(
            VoiConfig baseVoiConfig,
            DiscreteArrivalLaw defaultStudentLaw,
            DiscreteArrivalLaw defaultEvidenceLaw,
            long nowSeconds,
            long waitSeconds,
            long deadlineSeconds,
            int maxQuestions,
            IndependenceAssumptions timingAssumptions,
            ClockMode clockMode,
            CausalPolicy causalPolicy,
            long simulationEpochOriginSeconds,
            List<EvidenceChannel> channels,
            Map<CandidateId, DelayedCandidateProfile> candidateOverrides) {

        public DelayedTwoStageConfig {
            Objects.requireNonNull(baseVoiConfig, "baseVoiConfig");
            Objects.requireNonNull(defaultStudentLaw, "defaultStudentLaw");
            Objects.requireNonNull(defaultEvidenceLaw, "defaultEvidenceLaw");
            Objects.requireNonNull(timingAssumptions, "timingAssumptions");
            Objects.requireNonNull(clockMode, "clockMode");
            Objects.requireNonNull(causalPolicy, "causalPolicy");
            if (waitSeconds < 0) throw new IllegalArgumentException("waitSeconds must be >= 0");
            if (deadlineSeconds < nowSeconds) {
                throw new IllegalArgumentException("deadlineSeconds must be >= nowSeconds");
            }
            if (maxQuestions < 0 || maxQuestions > 2) {
                throw new IllegalArgumentException("maxQuestions must be in {0, 1, 2}, got " + maxQuestions);
            }
            if (clockMode == ClockMode.ABSOLUTE_EPOCH && simulationEpochOriginSeconds != 0L) {
                throw new IllegalArgumentException("ABSOLUTE_EPOCH requires simulationEpochOriginSeconds == 0");
            }
            channels = channels == null ? List.of() : List.copyOf(channels);
            candidateOverrides = candidateOverrides == null
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(candidateOverrides));
        }

        public long stage2Seconds() {
            return Math.addExact(nowSeconds, waitSeconds);
        }

        public long horizonSeconds() {
            return Math.subtractExact(deadlineSeconds, nowSeconds);
        }

        public static DelayedTwoStageConfig absoluteEpoch(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long nowSeconds,
                long waitSeconds,
                long deadlineSeconds,
                int maxQuestions,
                IndependenceAssumptions timingAssumptions) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    0L, List.of(), Map.of());
        }

        public static DelayedTwoStageConfig relativeSimulation(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long relativeNow,
                long waitSeconds,
                long relativeDeadline,
                int maxQuestions,
                IndependenceAssumptions timingAssumptions,
                long simulationEpochOriginSeconds) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    relativeNow, waitSeconds, relativeDeadline, maxQuestions,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    simulationEpochOriginSeconds, List.of(), Map.of());
        }

        public DelayedTwoStageConfig withChannels(List<EvidenceChannel> newChannels) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds,
                    newChannels, candidateOverrides);
        }

        public DelayedTwoStageConfig withCandidateOverrides(Map<CandidateId, DelayedCandidateProfile> overrides) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds,
                    channels, overrides);
        }

        public DelayedTwoStageConfig withMaxQuestions(int newMaxQuestions) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, newMaxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds,
                    channels, candidateOverrides);
        }

        public DelayedTwoStageConfig withCausalPolicy(CausalPolicy policy) {
            return new DelayedTwoStageConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, policy, simulationEpochOriginSeconds,
                    channels, candidateOverrides);
        }

        /** Returns an equivalent config where all student laws are replaced with immediate arrival of same eventual probability. */
        public DelayedTwoStageConfig asImmediateAssumption() {
            DiscreteArrivalLaw immDefault = DiscreteArrivalLaw.immediate(
                    defaultStudentLaw.stepSeconds(), defaultStudentLaw.eventualArrivalProb());
            Map<CandidateId, DelayedCandidateProfile> immOverrides = new LinkedHashMap<>();
            for (var e : candidateOverrides.entrySet()) {
                immOverrides.put(e.getKey(), e.getValue().asImmediateAssumption());
            }
            return new DelayedTwoStageConfig(
                    baseVoiConfig, immDefault, defaultEvidenceLaw,
                    nowSeconds, waitSeconds, deadlineSeconds, maxQuestions,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds,
                    channels, immOverrides);
        }
    }

    /** Exact metrics for asking a specific candidate at Stage 1 followed by optimal Stage 2 play. */
    public record ActionMetrics(
            CandidateId candidateId,
            double expectedTotalLoss,
            double expectedTerminalRisk,
            double expectedInterruptionCost,
            double expectedQuestions,
            double probZeroQuestions,
            double probOneQuestion,
            double probTwoQuestions,
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding) {
        /** Conditional probability P(Q2 asked at Stage 2 | Q1 outstanding at Stage 2), or empty if P(Q1 outstanding) == 0. */
        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    /**
     * Optimal exact delayed-response two-stage plan for a single objective.
     *
     * <p>{@code probFirstOutstandingAtStage2} is the marginal probability $P(Q_1\text{ outstanding at } t_1)$
     * that a Stage 1 question remains unanswered and unresolved by passive evidence at Stage 2.
     * {@code probSecondWhileFirstOutstanding} is the <em>joint</em> probability
     * $P(Q_2\text{ asked at } t_1 \land Q_1\text{ outstanding at } t_1)$.
     * Use {@link #condProbSecondGivenFirstOutstanding()} for the conditional probability
     * $P(Q_2\text{ asked at } t_1 \mid Q_1\text{ outstanding at } t_1)$.
     */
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
            double probFirstOutstandingAtStage2,
            double probSecondWhileFirstOutstanding,
            double skipExpectedLoss,
            double waitExpectedLoss,
            List<ActionMetrics> stage1AskEvaluations,
            String rationale) {
        public ObjectivePlan {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(stage1Action);
            Objects.requireNonNull(stage1Candidate);
            stage1AskEvaluations = List.copyOf(stage1AskEvaluations);
            Objects.requireNonNull(rationale);
        }

        /** Conditional probability P(Q2 asked at Stage 2 | Q1 outstanding at Stage 2), or empty if P(Q1 outstanding) == 0. */
        public OptionalDouble condProbSecondGivenFirstOutstanding() {
            return probFirstOutstandingAtStage2 > 1e-12
                    ? OptionalDouble.of(probSecondWhileFirstOutstanding / probFirstOutstandingAtStage2)
                    : OptionalDouble.empty();
        }
    }

    /** Complete result returned by {@link DelayedTwoStageOracleEngine#solve}. */
    public record DelayedTwoStageDecision(
            boolean determinate,
            String indeterminacyReason,
            CausalResolution causalResolution,
            RelevanceReport relevanceReport,
            int jointWorldCount,
            int eligibleCandidateCount,
            int activeChannelCount,
            ObjectivePlan estimatePlan,
            ObjectivePlan classificationPlan,
            ObjectivePlan strictAlertPlan) {

        public ObjectivePlan planFor(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimatePlan;
                case PROVISIONAL_CLASSIFICATION -> classificationPlan;
                case STRICT_PARENTAL_ALERT -> strictAlertPlan;
            };
        }
    }

    private static void checkProb(double p, String name) {
        if (!Double.isFinite(p) || p < 0.0 || p > 1.0) {
            throw new IllegalArgumentException(name + " must be in [0, 1], got " + p);
        }
    }

    private static void checkNonNeg(double v, String name) {
        if (!Double.isFinite(v) || v < 0.0) {
            throw new IllegalArgumentException(name + " must be finite >= 0, got " + v);
        }
    }
}
