package selection;

import ledger.Model.Prefix;
import relevance.RelevanceModel.*;
import scheduler.AskWaitSkipModel.*;
import timing.*;
import timing.TimingModel.*;
import voi.*;
import voi.VoiModel.*;
import java.util.*;

/**
 * Immutable data types and configuration for single-question selection across multiple uncertain
 * transaction candidates ({@code src/selection}).
 *
 * <p>Evaluates the one-step decision problem at {@code decisionEpochSeconds()} under a common
 * terminal decision deadline {@code deadlineEpochSeconds()} where the system may issue at most
 * ONE confirmation question at the current decision opportunity (or {@link SelectionAction#WAIT}
 * for {@code waitSeconds} and issue at most one question if uncertainty remains, or
 * {@link SelectionAction#SKIP}).
 *
 * <p>Preserves the strict causal clock contract from {@code src/scheduler}: in both
 * {@link ClockMode#ABSOLUTE_EPOCH} and {@link ClockMode#RELATIVE_SIMULATION}, the causal cutoff is
 * {@code decisionEpoch = Math.addExact(simulationEpochOriginSeconds, nowSeconds)} and is never
 * inferred from {@code visible.snapshot().clock()}.
 */
public final class CandidateSelectionModel {
    private CandidateSelectionModel() {}

    public enum SelectionAction {
        ASK,
        WAIT,
        SKIP,
        INDETERMINATE
    }

    /**
     * Solver mode for multi-candidate single-question selection.
     */
    public enum SelectionMode {
        /**
         * Exact joint passive-evidence and world-distribution optimization over all joint
         * channel-arrival subsets (tractable for small channel counts {@code k <= 6} and joint
         * worlds {@code |Omega| <= 1024}; returns {@link SelectionAction#INDETERMINATE} if exceeded).
         */
        EXACT_JOINT,

        /**
         * Polynomial-time marginal ASK-WAIT-SKIP decomposition with shared-channel passive-evidence
         * union and connected-component correlation/redundancy grouping.
         */
        MARGINAL_APPROXIMATION,

        /**
         * Uses {@link #EXACT_JOINT} whenever the instance is within exact tractability limits
         * ({@code k <= 6} channels and {@code |Omega| <= 1024} joint worlds), and falls back to
         * {@link #MARGINAL_APPROXIMATION} otherwise (recording {@code exactSolved = false}).
         */
        AUTO
    }

    /**
     * Explicit continuation policy governing how a strategy selects its action at the waiting
     * checkpoint {@code t = now + waitSeconds} after observing realized passive evidence
     * {@code (wMask, z_W)}.
     */
    public enum WaitContinuationPolicy {
        /** Not applicable (strategy did not select WAIT, or instance is INDETERMINATE). */
        NONE,

        /**
         * Exact joint adaptive reselection: chooses
         * {@code argmin_{a in {SKIP, ASK(x_1), ..., ASK(x_m)}} L_exact(a | wMask, z_W)}
         * using exact joint passive-evidence probabilities over {@code (w, H]}.
         */
        EXACT_ADAPTIVE_RESELECTION,

        /**
         * Fixed-candidate waiting: restricted at {@code t = now + w} to {@code {SKIP, ASK(c*)}}
         * for the single candidate {@code c*} recommended at {@code t = now}, decided by the
         * marginal checkpoint rule using only information causally available at {@code t = now + w}.
         */
        FIXED_CANDIDATE,

        /**
         * Adaptive marginal reselection: recomputes the marginal ASK-vs-SKIP decision across all
         * eligible candidates at {@code t = now + w} using only information causally available at
         * {@code t = now + w} (realized passive evidence {@code z_W}, remaining passive-evidence
         * probabilities over {@code (w, H]}, and remaining student reply probabilities).
         */
        MARGINAL_RESELECTION
    }

    /**
     * Ground-truth expected losses of distinct WAIT continuation policies evaluated under the exact
     * joint passive-evidence and world distribution.
     *
     * <p>Present ONLY when {@link ObjectiveSelection#exactSolved()} is {@code true}. Never populated
     * on {@link SelectionMode#MARGINAL_APPROXIMATION} or {@link SelectionMode#AUTO} fallback runs.
     */
    public record ExactContinuationEvaluation(
            double exactAdaptiveWaitLoss,
            double marginalAdaptiveWaitLoss,
            Map<CandidateId, Double> marginalFixedCandidateWaitLoss,
            Map<CandidateId, Double> exactRestrictedFixedCandidateWaitLoss) {
        public ExactContinuationEvaluation {
            Objects.requireNonNull(marginalFixedCandidateWaitLoss);
            Objects.requireNonNull(exactRestrictedFixedCandidateWaitLoss);
            marginalFixedCandidateWaitLoss = Collections.unmodifiableMap(
                    new LinkedHashMap<>(marginalFixedCandidateWaitLoss));
            exactRestrictedFixedCandidateWaitLoss = Collections.unmodifiableMap(
                    new LinkedHashMap<>(exactRestrictedFixedCandidateWaitLoss));
        }
    }

    /**
     * One independent passive-evidence arrival channel covering one or more debit observation IDs.
     *
     * <p>A channel covering multiple debit IDs models shared/batch automatic evidence (such as a
     * bank statement sync or batch webhook) that resolves multiple candidates simultaneously.
     */
    public record PassiveEvidenceChannel(
            String channelId,
            Set<String> coveredDebitIds,
            DiscreteArrivalLaw evidenceLaw,
            long originSeconds) {
        public PassiveEvidenceChannel {
            Objects.requireNonNull(channelId);
            if (channelId.isBlank()) throw new IllegalArgumentException("blank channelId");
            Objects.requireNonNull(coveredDebitIds);
            if (coveredDebitIds.isEmpty()) throw new IllegalArgumentException("channel must cover at least one debit");
            coveredDebitIds = Collections.unmodifiableSet(new TreeSet<>(coveredDebitIds));
            Objects.requireNonNull(evidenceLaw);
        }
    }

    /**
     * Optional per-candidate response delay, interruption cost, and response accuracy overrides.
     */
    public record CandidateTimingProfile(
            CandidateId candidate,
            DiscreteArrivalLaw studentLaw,
            double estimateCostRupees,
            double classificationCost,
            double alertCost,
            double truePositiveRate,
            double trueNegativeRate) {
        public CandidateTimingProfile {
            Objects.requireNonNull(candidate);
            Objects.requireNonNull(studentLaw);
            if (!Double.isFinite(estimateCostRupees) || estimateCostRupees < 0.0
                    || !Double.isFinite(classificationCost) || classificationCost < 0.0
                    || !Double.isFinite(alertCost) || alertCost < 0.0) {
                throw new IllegalArgumentException("costs must be finite and non-negative");
            }
            if (!Double.isFinite(truePositiveRate) || truePositiveRate < 0.0 || truePositiveRate > 1.0
                    || !Double.isFinite(trueNegativeRate) || trueNegativeRate < 0.0 || trueNegativeRate > 1.0) {
                throw new IllegalArgumentException("accuracy rates must lie in [0, 1]");
            }
        }
    }

    /**
     * Complete, causally protected configuration for single-question selection across multiple candidates.
     */
    public record SelectionConfig(
            VoiConfig baseVoiConfig,
            DiscreteArrivalLaw defaultStudentLaw,
            DiscreteArrivalLaw defaultEvidenceLaw,
            Map<CandidateId, CandidateTimingProfile> candidateOverrides,
            List<PassiveEvidenceChannel> explicitChannels,
            long nowSeconds,
            long deadlineSeconds,
            long waitSeconds,
            IndependenceAssumptions timingAssumptions,
            ClockMode clockMode,
            CausalPolicy causalPolicy,
            long simulationEpochOriginSeconds,
            SelectionMode selectionMode) {

        public SelectionConfig {
            Objects.requireNonNull(baseVoiConfig);
            Objects.requireNonNull(defaultStudentLaw);
            Objects.requireNonNull(defaultEvidenceLaw);
            Objects.requireNonNull(candidateOverrides);
            Objects.requireNonNull(explicitChannels);
            Objects.requireNonNull(timingAssumptions);
            Objects.requireNonNull(clockMode);
            Objects.requireNonNull(causalPolicy);
            Objects.requireNonNull(selectionMode);

            candidateOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(candidateOverrides));
            explicitChannels = List.copyOf(explicitChannels);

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
            for (PassiveEvidenceChannel ch : explicitChannels) {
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

        public static SelectionConfig absoluteEpoch(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long nowEpochSeconds,
                long deadlineEpochSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    Map.of(), List.of(),
                    nowEpochSeconds, deadlineEpochSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    0L, SelectionMode.AUTO);
        }

        public static SelectionConfig absoluteEpochStrict(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long nowEpochSeconds,
                long deadlineEpochSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    Map.of(), List.of(),
                    nowEpochSeconds, deadlineEpochSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.REJECT_FUTURE,
                    0L, SelectionMode.AUTO);
        }

        public static SelectionConfig relativeSimulation(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long simulationEpochOriginSeconds,
                long nowRelativeSeconds,
                long deadlineRelativeSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    Map.of(), List.of(),
                    nowRelativeSeconds, deadlineRelativeSeconds, waitSeconds,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    simulationEpochOriginSeconds, SelectionMode.AUTO);
        }

        public static SelectionConfig relativeSimulationStrict(
                VoiConfig baseVoiConfig,
                DiscreteArrivalLaw defaultStudentLaw,
                DiscreteArrivalLaw defaultEvidenceLaw,
                long simulationEpochOriginSeconds,
                long nowRelativeSeconds,
                long deadlineRelativeSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    Map.of(), List.of(),
                    nowRelativeSeconds, deadlineRelativeSeconds, waitSeconds,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.REJECT_FUTURE,
                    simulationEpochOriginSeconds, SelectionMode.AUTO);
        }

        public SelectionConfig withChannels(List<PassiveEvidenceChannel> channels) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    candidateOverrides, channels,
                    nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds, selectionMode);
        }

        public SelectionConfig withCandidateOverrides(Map<CandidateId, CandidateTimingProfile> overrides) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    overrides, explicitChannels,
                    nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds, selectionMode);
        }

        public SelectionConfig withSelectionMode(SelectionMode mode) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    candidateOverrides, explicitChannels,
                    nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, clockMode, causalPolicy, simulationEpochOriginSeconds, mode);
        }

        public SelectionConfig withCausalPolicy(CausalPolicy policy) {
            return new SelectionConfig(
                    baseVoiConfig, defaultStudentLaw, defaultEvidenceLaw,
                    candidateOverrides, explicitChannels,
                    nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, clockMode, policy, simulationEpochOriginSeconds, selectionMode);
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

    /** Per-candidate evaluation breakdown under one objective. */
    public record CandidateEvaluation(
            CandidateId candidate,
            int componentId,
            List<CandidateId> correlatedSiblings,
            boolean eligible,
            boolean redundantSibling,
            long earliestObservedEpochSeconds,
            long candidateAmountPaise,
            double pEvidenceByWait,
            double pEvidenceByDeadline,
            double pStudentByDeadline,
            double pStudentAfterWaitByDeadline,
            double staticEvsiGivenReply,
            double askExpectedLoss,
            double incrementalGainOverSkip,
            double waitThenAskExpectedLoss,
            double interruptionCost,
            String rationale) {
        public CandidateEvaluation {
            Objects.requireNonNull(candidate);
            correlatedSiblings = List.copyOf(correlatedSiblings);
            Objects.requireNonNull(rationale);
        }
    }

    /** Complete selection outcome for one objective (never merged across objectives). */
    public record ObjectiveSelection(
            Objective objective,
            SelectionAction action,
            Optional<CandidateId> selectedCandidate,
            Optional<CandidateId> recommendedWaitContinuation,
            WaitContinuationPolicy waitContinuationPolicy,
            boolean exactSolved,
            double skipExpectedLoss,
            double selectedActionExpectedLoss,
            double waitExpectedLoss,
            double incrementalGainOverSkip,
            List<CandidateEvaluation> rankedCandidates,
            Optional<ExactContinuationEvaluation> exactContinuationEvaluation,
            String rationale) {
        public ObjectiveSelection {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(action);
            Objects.requireNonNull(selectedCandidate);
            Objects.requireNonNull(recommendedWaitContinuation);
            Objects.requireNonNull(waitContinuationPolicy);
            rankedCandidates = List.copyOf(rankedCandidates);
            Objects.requireNonNull(exactContinuationEvaluation);
            Objects.requireNonNull(rationale);
        }

        public static ObjectiveSelection indeterminate(Objective obj, String reason) {
            return new ObjectiveSelection(
                    obj, SelectionAction.INDETERMINATE, Optional.empty(), Optional.empty(),
                    WaitContinuationPolicy.NONE, false,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    List.of(), Optional.empty(), reason);
        }
    }

    /** Top-level multi-candidate single-question selection result across all three separated objectives. */
    public record SelectionDecision(
            CausalResolution causalResolution,
            boolean periodIndeterminate,
            IndeterminateReason indeterminateReason,
            boolean decided,
            boolean exactJointUsed,
            int activeEvidenceChannels,
            int jointWorldCount,
            ObjectiveSelection estimateSelection,
            ObjectiveSelection classificationSelection,
            ObjectiveSelection strictAlertSelection) {
        public SelectionDecision {
            Objects.requireNonNull(causalResolution);
            Objects.requireNonNull(indeterminateReason);
            Objects.requireNonNull(estimateSelection);
            Objects.requireNonNull(classificationSelection);
            Objects.requireNonNull(strictAlertSelection);
        }

        public ObjectiveSelection selection(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimateSelection;
                case PROVISIONAL_CLASSIFICATION -> classificationSelection;
                case STRICT_PARENTAL_ALERT -> strictAlertSelection;
            };
        }
    }
}
