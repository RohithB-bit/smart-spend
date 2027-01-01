package timing;

import java.util.*;

/**
 * Immutable data types, explicit assumption records, and synthetic configuration presets for the
 * SmartSpend discrete-time response-delay and passive-evidence timing module.
 *
 * <p><b>Scientific disclaimer:</b> All timing parameters provided here are configurable synthetic
 * simulation assumptions. They do not represent empirically measured student or bank-rail behaviour.
 */
public final class TimingModel {
    private TimingModel() {}

    /** Provenance tag making synthetic vs. externally calibrated assumptions explicit in outputs. */
    public enum ParameterProvenance {
        SYNTHETIC_ASSUMPTION,
        USER_CONFIGURED
    }

    /** Policy for how simultaneous student-reply and passive-evidence arrivals at the same step are classified. */
    public enum SimultaneousTiePolicy {
        /** SmartSpend ledger semantics: hard bank/verified evidence supersedes a soft student answer. */
        EVIDENCE_DOMINATES_TIE,
        /** Counts simultaneous arrival toward student availability (e.g., for marginal reply tracking). */
        STUDENT_COUNTS_ON_TIE
    }

    /**
     * Explicit record of structural independence assumptions made by {@link CompetingArrivalModel}.
     * Carried on every forecast so downstream schedulers and papers can audit exact preconditions.
     */
    public record IndependenceAssumptions(
            boolean studentAndEvidenceDelaysIndependent,
            boolean delayIndependentOfAnswerAccuracy,
            boolean delayIndependentOfTrueTransactionState,
            boolean nonInformativeRightCensoring,
            ParameterProvenance provenance,
            String note) {
        public IndependenceAssumptions {
            Objects.requireNonNull(provenance);
            Objects.requireNonNull(note);
        }

        public static IndependenceAssumptions standardSynthetic() {
            return new IndependenceAssumptions(
                    true, true, true, true,
                    ParameterProvenance.SYNTHETIC_ASSUMPTION,
                    "Configurable synthetic timing assumptions; T_S perp T_E, delay perp accuracy, non-informative censoring.");
        }
    }

    /**
     * Right-censoring state for a single arrival process at decision time.
     *
     * <p>Distinguishes cleanly between:
     * <ul>
     *   <li>{@link #unconditioned()}: process starts now (immediate arrival at elapsed = 0 is still possible, T >= 0).</li>
     *   <li>{@link #noArrivalThrough(long)}: elapsedSeconds >= 0 have passed with no arrival yet (T > floor(elapsed/step)).</li>
     * </ul>
     */
    public record WaitState(boolean conditioned, long elapsedSecondsWithoutArrival) {
        public WaitState {
            if (elapsedSecondsWithoutArrival < 0) {
                throw new IllegalArgumentException("elapsedSecondsWithoutArrival must be >= 0, got " + elapsedSecondsWithoutArrival);
            }
            if (!conditioned && elapsedSecondsWithoutArrival != 0) {
                throw new IllegalArgumentException("unconditioned WaitState must have elapsedSecondsWithoutArrival == 0");
            }
        }

        /** Process has not been censored yet (starts at t = 0; immediate arrival at step 0 is possible). */
        public static WaitState unconditioned() {
            return new WaitState(false, 0L);
        }

        /** Process has been observed for {@code elapsedSeconds} with no arrival yet (T > floor(elapsed/step)). */
        public static WaitState noArrivalThrough(long elapsedSeconds) {
            return new WaitState(true, elapsedSeconds);
        }
    }

    /**
     * Conditional competing-risks outcome between student response (T_S) and automated passive
     * evidence (T_E) over a remaining decision window {@code remainingDeadlineSeconds >= 0}.
     *
     * <p>When {@code conditioningValid} is true, the four mutually exclusive and exhaustive
     * competing outcomes satisfy exact probability conservation:
     * {@code studentStrictlyFirstProb + evidenceStrictlyFirstProb + simultaneousProb + neitherByDeadlineProb == 1}.
     */
    public record CompetingOutcome(
            long stepSeconds,
            long remainingDeadlineSeconds,
            long horizonSteps,
            WaitState studentWaitState,
            WaitState evidenceWaitState,
            boolean conditioningValid,
            double studentByDeadlineProb,
            double evidenceByDeadlineProb,
            double studentStrictlyFirstProb,
            double evidenceStrictlyFirstProb,
            double simultaneousProb,
            double neitherByDeadlineProb,
            double studentNeverProbConditional,
            double evidenceNeverProbConditional,
            OptionalDouble expectedFirstArrivalSecondsGivenByDeadline,
            IndependenceAssumptions assumptions) {
        public CompetingOutcome {
            Objects.requireNonNull(studentWaitState);
            Objects.requireNonNull(evidenceWaitState);
            Objects.requireNonNull(expectedFirstArrivalSecondsGivenByDeadline);
            Objects.requireNonNull(assumptions);
        }

        public double anyResolutionByDeadlineProb() {
            return conditioningValid ? (studentStrictlyFirstProb + evidenceStrictlyFirstProb + simultaneousProb) : Double.NaN;
        }

        public double probabilitySum() {
            return conditioningValid
                    ? (studentStrictlyFirstProb + evidenceStrictlyFirstProb + simultaneousProb + neitherByDeadlineProb)
                    : Double.NaN;
        }

        public static CompetingOutcome invalidConditioning(
                long stepSeconds, long remainingDeadlineSeconds, long horizonSteps,
                WaitState studentWait, WaitState evidenceWait, IndependenceAssumptions assumptions) {
            return new CompetingOutcome(
                    stepSeconds, remainingDeadlineSeconds, horizonSteps,
                    studentWait, evidenceWait, false,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, OptionalDouble.empty(), assumptions);
        }
    }

    /**
     * Single historical timing observation (completed arrival or right-censored observation).
     * Never contains future arrival information beyond {@code elapsedSeconds}.
     */
    public record TimingObservation(long elapsedSeconds, boolean eventOccurred) {
        public TimingObservation {
            if (elapsedSeconds < 0) {
                throw new IllegalArgumentException("elapsedSeconds must be >= 0, got " + elapsedSeconds);
            }
        }

        public static TimingObservation arrivedAt(long elapsedSeconds) {
            return new TimingObservation(elapsedSeconds, true);
        }

        public static TimingObservation censoredAt(long elapsedSeconds) {
            return new TimingObservation(elapsedSeconds, false);
        }
    }

    /**
     * Conservative nonparametric survival and CDF bounds at a target elapsed time under right-censoring.
     * Preserves epistemic uncertainty when censored observations prevent exact point identification.
     */
    public record SurvivalBounds(
            long targetSeconds,
            int totalObservations,
            int arrivedByTarget,
            int survivedPastTarget,
            int censoredByTarget,
            double cdfLower,
            double cdfUpper,
            double survivalLower,
            double survivalUpper,
            OptionalDouble kaplanMeierSurvival,
            boolean insufficientEvidence) {}

    /**
     * Named synthetic timing profiles for reproducible simulation experiments.
     * All parameters are explicitly synthetic assumptions, not empirical measurements.
     */
    public record SyntheticTimingProfile(
            String name,
            DiscreteArrivalLaw studentLaw,
            DiscreteArrivalLaw evidenceLaw,
            IndependenceAssumptions assumptions) {
        public SyntheticTimingProfile {
            Objects.requireNonNull(name);
            Objects.requireNonNull(studentLaw);
            Objects.requireNonNull(evidenceLaw);
            Objects.requireNonNull(assumptions);
            if (studentLaw.stepSeconds() != evidenceLaw.stepSeconds()) {
                throw new IllegalArgumentException("studentLaw and evidenceLaw must share stepSeconds");
            }
        }
    }
}
