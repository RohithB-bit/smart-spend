package scheduler;

import ledger.Model.Prefix;
import relevance.RelevanceModel.*;
import timing.*;
import timing.TimingModel.*;
import voi.*;
import voi.VoiModel.*;
import java.util.*;

/**
 * Immutable data types and configuration for the single-candidate ASK-WAIT-SKIP decision engine.
 *
 * <p>Compares all three actions fairly under a single common terminal decision deadline:
 * <ul>
 *   <li>{@link Action#ASK}: issue one confirmation request immediately at {@code nowSeconds},
 *       paying interruption cost unconditionally while independent passive evidence remains available
 *       until {@code deadlineSeconds}.</li>
 *   <li>{@link Action#WAIT}: wait {@code waitSeconds} to let passive evidence arrive at zero cost;
 *       if still unresolved at {@code nowSeconds + waitSeconds}, optimally choose between asking
 *       later and skipping later.</li>
 *   <li>{@link Action#SKIP}: never ask; rely solely on current and subsequently arriving passive
 *       evidence up to {@code deadlineSeconds}.</li>
 * </ul>
 *
 * <p>Clock alignment and causal prefix enforcement are explicit via {@link ClockMode},
 * {@code simulationEpochOriginSeconds}, and {@link CausalPolicy}. In both clock modes, the
 * causal decision epoch is deterministically {@code Math.addExact(simulationEpochOriginSeconds, nowSeconds)}
 * and is never inferred from {@code visible.snapshot().clock()}.
 */
public final class AskWaitSkipModel {
    private AskWaitSkipModel() {}

    public enum Action {
        ASK,
        WAIT,
        SKIP,
        INDETERMINATE
    }

    public enum ContinuationAction {
        ASK_LATER,
        SKIP_LATER,
        NONE
    }

    /**
     * Defines how scheduler timestamps ({@code transactionObservedAtSeconds}, {@code nowSeconds},
     * {@code deadlineSeconds}) map to ledger UTC epoch observation timestamps ({@code Event.seen()}).
     */
    public enum ClockMode {
        /**
         * Scheduler timestamps are absolute UTC epoch seconds on the same observation timeline as
         * {@code Event.seen()}, {@code Notice.issued()}, and {@code Snapshot.clock()}
         * ({@code simulationEpochOriginSeconds == 0}).
         */
        ABSOLUTE_EPOCH,

        /**
         * Scheduler timestamps are relative simulation offsets mapped onto the ledger observation
         * timeline via an explicit {@code simulationEpochOriginSeconds}:
         * {@code decisionEpoch = simulationEpochOriginSeconds + nowSeconds}.
         */
        RELATIVE_SIMULATION
    }

    /**
     * Defines how {@link CausalPrefixResolver} handles a ledger {@link Prefix} containing
     * information observed after {@code decisionEpochSeconds()}.
     */
    public enum CausalPolicy {
        /**
         * Safely reconstruct the authentic historical {@link Prefix} containing only events with
         * {@code seen <= decisionEpochSeconds()}, verifying that replayed historical notices match
         * the supplied prefix's notices up to {@code decisionEpochSeconds()}.
         */
        RECONSTRUCT_HISTORICAL,

        /**
         * Reject any {@link Prefix} containing events with {@code seen > decisionEpochSeconds()},
         * notices with {@code issued > decisionEpochSeconds()}, or
         * {@code snapshot.clock() > decisionEpochSeconds()}.
         */
        REJECT_FUTURE
    }

    /**
     * Result of enforcing the causal decision-time and ledger-prefix contract.
     */
    public record CausalResolution(
            Prefix effectivePrefix,
            ClockMode clockMode,
            CausalPolicy causalPolicy,
            long decisionEpochSeconds,
            boolean reconstructedFromFuture,
            int excludedFutureEvents,
            int excludedFutureNotices) {
        public CausalResolution {
            Objects.requireNonNull(effectivePrefix);
            Objects.requireNonNull(clockMode);
            Objects.requireNonNull(causalPolicy);
            if (excludedFutureEvents < 0 || excludedFutureNotices < 0) {
                throw new IllegalArgumentException("excluded counts must be non-negative");
            }
        }
    }

    /**
     * Explicit, leak-free configuration for one single-candidate ASK-WAIT-SKIP decision.
     *
     * <p>Strictly separates response <b>accuracy</b> ({@code voiAssumptions.responseModel().truePositiveRate()}
     * and {@code trueNegativeRate()}) from response <b>timing</b> ({@code studentLaw} and {@code evidenceLaw}).
     * The static {@code replyProbability} field inside {@code voiAssumptions.responseModel()} is ignored
     * so response probability is never double-counted; {@code studentLaw} solely governs whether and
     * when a student reply arrives by the deadline.
     */
    public record ScheduleConfig(
            VoiConfig voiAssumptions,
            DiscreteArrivalLaw studentLaw,
            DiscreteArrivalLaw evidenceLaw,
            long transactionObservedAtSeconds,
            long nowSeconds,
            long deadlineSeconds,
            long waitSeconds,
            IndependenceAssumptions timingAssumptions,
            ClockMode clockMode,
            CausalPolicy causalPolicy,
            long simulationEpochOriginSeconds) {

        /**
         * Backward-compatible constructor defaulting to {@link ClockMode#ABSOLUTE_EPOCH} and
         * {@link CausalPolicy#RECONSTRUCT_HISTORICAL} ({@code simulationEpochOriginSeconds = 0}).
         * For relative simulation clocks, use {@link #relativeSimulation} with an explicit
         * {@code simulationEpochOriginSeconds}.
         */
        public ScheduleConfig(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long transactionObservedAtSeconds,
                long nowSeconds,
                long deadlineSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            this(voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtSeconds, nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.RECONSTRUCT_HISTORICAL, 0L);
        }

        public ScheduleConfig {
            Objects.requireNonNull(voiAssumptions);
            Objects.requireNonNull(studentLaw);
            Objects.requireNonNull(evidenceLaw);
            Objects.requireNonNull(timingAssumptions);
            Objects.requireNonNull(clockMode);
            Objects.requireNonNull(causalPolicy);
            if (studentLaw.stepSeconds() != evidenceLaw.stepSeconds()) {
                throw new IllegalArgumentException("studentLaw and evidenceLaw must share stepSeconds");
            }
            if (clockMode == ClockMode.ABSOLUTE_EPOCH && simulationEpochOriginSeconds != 0L) {
                throw new IllegalArgumentException("ABSOLUTE_EPOCH requires simulationEpochOriginSeconds == 0");
            }
            if (transactionObservedAtSeconds > nowSeconds) {
                throw new IllegalArgumentException("transactionObservedAtSeconds cannot exceed nowSeconds (future leakage)");
            }
            if (deadlineSeconds < nowSeconds) {
                throw new IllegalArgumentException("deadlineSeconds must be >= nowSeconds");
            }

            // Overflow-safe validation of all elapsed, remaining, and mapped epoch timestamps
            long elapsedObs = Math.subtractExact(nowSeconds, transactionObservedAtSeconds);
            long rem = Math.subtractExact(deadlineSeconds, nowSeconds);
            if (waitSeconds < 0 || waitSeconds > rem) {
                throw new IllegalArgumentException(
                        "waitSeconds must be in [0, deadline - now] = [0, " + rem + "], got " + waitSeconds);
            }
            Math.addExact(elapsedObs, waitSeconds); // ensures post-wait elapsed time does not overflow

            long obsEpoch = Math.addExact(simulationEpochOriginSeconds, transactionObservedAtSeconds);
            long nowEpoch = Math.addExact(simulationEpochOriginSeconds, nowSeconds);
            long deadEpoch = Math.addExact(simulationEpochOriginSeconds, deadlineSeconds);
            if (obsEpoch < 0 || nowEpoch < 0 || deadEpoch < 0) {
                throw new IllegalArgumentException(
                        "Mapped ledger epoch timestamps must be non-negative (obsEpoch="
                                + obsEpoch + ", nowEpoch=" + nowEpoch + ", deadEpoch=" + deadEpoch + ")");
            }
        }

        public static ScheduleConfig absoluteEpoch(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long transactionObservedAtEpochSeconds,
                long nowEpochSeconds,
                long deadlineEpochSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtEpochSeconds, nowEpochSeconds, deadlineEpochSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.RECONSTRUCT_HISTORICAL, 0L);
        }

        public static ScheduleConfig absoluteEpoch(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long transactionObservedAtEpochSeconds,
                long nowEpochSeconds,
                long deadlineEpochSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions,
                CausalPolicy causalPolicy) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtEpochSeconds, nowEpochSeconds, deadlineEpochSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, causalPolicy, 0L);
        }

        public static ScheduleConfig absoluteEpochStrict(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long transactionObservedAtEpochSeconds,
                long nowEpochSeconds,
                long deadlineEpochSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtEpochSeconds, nowEpochSeconds, deadlineEpochSeconds, waitSeconds,
                    timingAssumptions, ClockMode.ABSOLUTE_EPOCH, CausalPolicy.REJECT_FUTURE, 0L);
        }

        public static ScheduleConfig relativeSimulation(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long simulationEpochOriginSeconds,
                long transactionObservedAtRelativeSeconds,
                long nowRelativeSeconds,
                long deadlineRelativeSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtRelativeSeconds, nowRelativeSeconds, deadlineRelativeSeconds, waitSeconds,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.RECONSTRUCT_HISTORICAL,
                    simulationEpochOriginSeconds);
        }

        public static ScheduleConfig relativeSimulation(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long simulationEpochOriginSeconds,
                long transactionObservedAtRelativeSeconds,
                long nowRelativeSeconds,
                long deadlineRelativeSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions,
                CausalPolicy causalPolicy) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtRelativeSeconds, nowRelativeSeconds, deadlineRelativeSeconds, waitSeconds,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, causalPolicy,
                    simulationEpochOriginSeconds);
        }

        public static ScheduleConfig relativeSimulationStrict(
                VoiConfig voiAssumptions,
                DiscreteArrivalLaw studentLaw,
                DiscreteArrivalLaw evidenceLaw,
                long simulationEpochOriginSeconds,
                long transactionObservedAtRelativeSeconds,
                long nowRelativeSeconds,
                long deadlineRelativeSeconds,
                long waitSeconds,
                IndependenceAssumptions timingAssumptions) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtRelativeSeconds, nowRelativeSeconds, deadlineRelativeSeconds, waitSeconds,
                    timingAssumptions, ClockMode.RELATIVE_SIMULATION, CausalPolicy.REJECT_FUTURE,
                    simulationEpochOriginSeconds);
        }

        public ScheduleConfig withCausalPolicy(CausalPolicy policy) {
            return new ScheduleConfig(
                    voiAssumptions, studentLaw, evidenceLaw,
                    transactionObservedAtSeconds, nowSeconds, deadlineSeconds, waitSeconds,
                    timingAssumptions, clockMode, policy, simulationEpochOriginSeconds);
        }

        /** Causal decision time on the ledger UTC epoch timeline (overflow-safe). */
        public long decisionEpochSeconds() {
            return Math.addExact(simulationEpochOriginSeconds, nowSeconds);
        }

        /** Mapped transaction observation time on the ledger UTC epoch timeline (overflow-safe). */
        public long transactionObservedEpochSeconds() {
            return Math.addExact(simulationEpochOriginSeconds, transactionObservedAtSeconds);
        }

        /** Mapped terminal decision deadline on the ledger UTC epoch timeline (overflow-safe). */
        public long deadlineEpochSeconds() {
            return Math.addExact(simulationEpochOriginSeconds, deadlineSeconds);
        }

        public long remainingDeadlineSeconds() {
            return Math.subtractExact(deadlineSeconds, nowSeconds);
        }

        public long elapsedSinceObservationSeconds() {
            return Math.subtractExact(nowSeconds, transactionObservedAtSeconds);
        }

        public WaitState evidenceWaitState() {
            long elapsed = elapsedSinceObservationSeconds();
            return elapsed == 0L
                    ? WaitState.unconditioned()
                    : WaitState.noArrivalThrough(elapsed);
        }
    }

    /** Exact timing quantities derived from {@link DiscreteArrivalLaw} and {@link CompetingArrivalModel}. */
    public record TimingSummary(
            boolean valid,
            long remainingDeadlineSeconds,
            long waitSeconds,
            double pEvidenceByWait,
            double pEvidenceByDeadline,
            double pEvidenceAfterWaitGivenNoArrivalByWait,
            double pStudentByDeadline,
            double pStudentAfterWaitByDeadline,
            double pStudentTerminallyNeededAskNow,
            double pStudentTerminallyNeededAfterWait,
            CompetingOutcome askNowCompeting,
            CompetingOutcome waitThenAskCompeting) {}

    /** Exact expected total loss comparison for one objective under the common terminal deadline. */
    public record ObjectiveDecision(
            Objective objective,
            Action optimalAction,
            ContinuationAction waitContinuation,
            double skipExpectedLoss,
            double askExpectedLoss,
            double waitExpectedLoss,
            double waitThenAskExpectedLoss,
            double interruptionCost,
            double priorRisk,
            double answeredRisk,
            double resolvedRisk,
            double evsiGivenReply,
            double evppi,
            double netGainAskOverSkip,
            double netGainWaitOverSkip,
            double netGainWaitOverAsk,
            String rationale) {
        public ObjectiveDecision {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(optimalAction);
            Objects.requireNonNull(waitContinuation);
            Objects.requireNonNull(rationale);
        }

        public static ObjectiveDecision indeterminate(Objective obj, double cost, String reason) {
            return new ObjectiveDecision(
                    obj, Action.INDETERMINATE, ContinuationAction.NONE,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, cost,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, Double.NaN, reason);
        }
    }

    /** Complete single-candidate ASK-WAIT-SKIP decision across all three separated objectives. */
    public record CandidateDecision(
            CandidateId candidate,
            RelevanceStatus relevanceStatus,
            BayesianVoiEngine.Status voiStatus,
            boolean decided,
            TimingSummary timing,
            ObjectiveDecision estimateDecision,
            ObjectiveDecision classificationDecision,
            ObjectiveDecision strictAlertDecision) {
        public CandidateDecision {
            Objects.requireNonNull(candidate);
            Objects.requireNonNull(relevanceStatus);
            Objects.requireNonNull(voiStatus);
            Objects.requireNonNull(estimateDecision);
            Objects.requireNonNull(classificationDecision);
            Objects.requireNonNull(strictAlertDecision);
        }

        public ObjectiveDecision decision(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimateDecision;
                case PROVISIONAL_CLASSIFICATION -> classificationDecision;
                case STRICT_PARENTAL_ALERT -> strictAlertDecision;
            };
        }
    }
}
