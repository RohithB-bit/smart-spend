package timing;

import timing.TimingModel.*;
import java.util.*;

/**
 * Discrete-time competing-risks arrival engine for SmartSpend.
 *
 * <p>Computes exact competing-event probabilities between an active student confirmation reply
 * ({@code T_S}) and an independent automated passive-evidence stream ({@code T_E}) over a
 * remaining decision deadline {@code remainingDeadlineSeconds >= 0}, conditioned on arbitrary
 * right-censored waiting histories ({@link WaitState}) with zero future-information leakage.
 *
 * <p>Uses exact residual remaining seconds relative to each process's own clock origin
 * ({@code k * stepSeconds - elapsedSeconds}) via a two-pointer event-time merge, preserving
 * fractional step offsets, exact deadline inclusion, and simultaneous-arrival handling so
 * probability conservation holds as an exact algebraic identity:
 * {@code P(student first) + P(evidence first) + P(simultaneous) + P(neither) == 1}.
 */
public final class CompetingArrivalModel {
    private static final long MAX_HORIZON_STEPS = 100_000L;

    private final DiscreteArrivalLaw studentLaw;
    private final DiscreteArrivalLaw evidenceLaw;
    private final IndependenceAssumptions assumptions;

    public CompetingArrivalModel(
            DiscreteArrivalLaw studentLaw,
            DiscreteArrivalLaw evidenceLaw,
            IndependenceAssumptions assumptions) {
        this.studentLaw = Objects.requireNonNull(studentLaw);
        this.evidenceLaw = Objects.requireNonNull(evidenceLaw);
        this.assumptions = Objects.requireNonNull(assumptions);
        if (studentLaw.stepSeconds() != evidenceLaw.stepSeconds()) {
            throw new IllegalArgumentException(
                    "studentLaw and evidenceLaw must share stepSeconds: "
                            + studentLaw.stepSeconds() + " vs " + evidenceLaw.stepSeconds());
        }
    }

    public CompetingArrivalModel(SyntheticTimingProfile profile) {
        this(profile.studentLaw(), profile.evidenceLaw(), profile.assumptions());
    }

    public DiscreteArrivalLaw studentLaw() { return studentLaw; }
    public DiscreteArrivalLaw evidenceLaw() { return evidenceLaw; }
    public IndependenceAssumptions assumptions() { return assumptions; }
    public long stepSeconds() { return studentLaw.stepSeconds(); }

    /**
     * Evaluates competing-risks probabilities from decision time {@code nowSeconds} to
     * {@code deadlineSeconds}, given when the transaction was observed and (optionally) when a
     * student prompt was already sent. Uses only timestamps {@code <= nowSeconds} (no future leakage).
     *
     * @param transactionObservedAtSeconds when the uncertain transaction was first observed ({@code <= nowSeconds})
     * @param promptSentAtSeconds          when a prompt was sent ({@code <= nowSeconds}), or empty if asking right now
     * @param nowSeconds                   current decision clock
     * @param deadlineSeconds              decision deadline ({@code >= nowSeconds})
     */
    public CompetingOutcome evaluateAtClock(
            long transactionObservedAtSeconds,
            OptionalLong promptSentAtSeconds,
            long nowSeconds,
            long deadlineSeconds) {
        if (transactionObservedAtSeconds > nowSeconds) {
            throw new IllegalArgumentException("transactionObservedAtSeconds cannot exceed nowSeconds (future leakage)");
        }
        if (deadlineSeconds < nowSeconds) {
            throw new IllegalArgumentException("deadlineSeconds must be >= nowSeconds");
        }
        WaitState evidenceWait = (nowSeconds == transactionObservedAtSeconds)
                ? WaitState.unconditioned()
                : WaitState.noArrivalThrough(nowSeconds - transactionObservedAtSeconds);

        WaitState studentWait;
        if (promptSentAtSeconds.isEmpty()) {
            studentWait = WaitState.unconditioned();
        } else {
            long sentAt = promptSentAtSeconds.getAsLong();
            if (sentAt > nowSeconds) {
                throw new IllegalArgumentException("promptSentAtSeconds cannot exceed nowSeconds (future leakage)");
            }
            studentWait = WaitState.noArrivalThrough(nowSeconds - sentAt);
        }
        return evaluate(studentWait, evidenceWait, deadlineSeconds - nowSeconds);
    }

    /**
     * Evaluates competing-risks probabilities over {@code remainingDeadlineSeconds >= 0} given
     * explicit right-censoring states {@code studentWait} and {@code evidenceWait}.
     */
    public CompetingOutcome evaluate(
            WaitState studentWait,
            WaitState evidenceWait,
            long remainingDeadlineSeconds) {
        Objects.requireNonNull(studentWait);
        Objects.requireNonNull(evidenceWait);
        if (remainingDeadlineSeconds < 0) {
            throw new IllegalArgumentException("remainingDeadlineSeconds must be >= 0, got " + remainingDeadlineSeconds);
        }

        long step = stepSeconds();
        long horizon = remainingDeadlineSeconds / step;
        if (horizon > MAX_HORIZON_STEPS) {
            throw new IllegalArgumentException(
                    "horizonSteps " + horizon + " exceeds cap " + MAX_HORIZON_STEPS + "; use coarser stepSeconds");
        }

        double denomS = studentLaw.conditioningProb(studentWait);
        double denomE = evidenceLaw.conditioningProb(evidenceWait);
        if (denomS <= 0.0 || denomE <= 0.0) {
            return CompetingOutcome.invalidConditioning(
                    step, remainingDeadlineSeconds, horizon, studentWait, evidenceWait, assumptions);
        }

        long elapsedS = studentWait.elapsedSecondsWithoutArrival();
        long elapsedE = evidenceWait.elapsedSecondsWithoutArrival();
        long baseS = studentWait.conditioned() ? studentLaw.stepIndex(elapsedS) : -1L;
        long baseE = evidenceWait.conditioned() ? evidenceLaw.stepIndex(elapsedE) : -1L;

        long kMinS = baseS + 1L;
        long kMinE = baseE + 1L;
        long kMaxS = studentLaw.stepIndex(Math.addExact(elapsedS, remainingDeadlineSeconds));
        long kMaxE = evidenceLaw.stepIndex(Math.addExact(elapsedE, remainingDeadlineSeconds));

        long countS = kMaxS >= kMinS ? (kMaxS - kMinS + 1L) : 0L;
        long countE = kMaxE >= kMinE ? (kMaxE - kMinE + 1L) : 0L;
        if (countS > MAX_HORIZON_STEPS + 1L || countE > MAX_HORIZON_STEPS + 1L) {
            throw new IllegalArgumentException(
                    "event count exceeds cap " + MAX_HORIZON_STEPS + "; use coarser stepSeconds");
        }

        double studentFirst = 0.0;
        double evidenceFirst = 0.0;
        double simultaneous = 0.0;
        double expectedTimeWeighted = 0.0;

        long kS = kMinS;
        long kE = kMinE;
        double survS = 1.0; // Conditional survival strictly before current kS
        double survE = 1.0; // Conditional survival strictly before current kE

        while (kS <= kMaxS || kE <= kMaxE) {
            long tS = kS <= kMaxS ? Math.multiplyExact(kS, step) - elapsedS : Long.MAX_VALUE;
            long tE = kE <= kMaxE ? Math.multiplyExact(kE, step) - elapsedE : Long.MAX_VALUE;

            if (tS < tE) {
                double pS = studentLaw.pmfAtStep(kS) / denomS;
                double nextSurvS = studentLaw.survivalAfterStep(kS) / denomS;
                double winS = pS * survE;
                studentFirst += winS;
                expectedTimeWeighted += winS * (double) tS;
                survS = nextSurvS;
                kS++;
            } else if (tE < tS) {
                double pE = evidenceLaw.pmfAtStep(kE) / denomE;
                double nextSurvE = evidenceLaw.survivalAfterStep(kE) / denomE;
                double winE = pE * survS;
                evidenceFirst += winE;
                expectedTimeWeighted += winE * (double) tE;
                survE = nextSurvE;
                kE++;
            } else {
                double pS = studentLaw.pmfAtStep(kS) / denomS;
                double pE = evidenceLaw.pmfAtStep(kE) / denomE;
                double nextSurvS = studentLaw.survivalAfterStep(kS) / denomS;
                double nextSurvE = evidenceLaw.survivalAfterStep(kE) / denomE;
                double winS = pS * nextSurvE;
                double winE = pE * nextSurvS;
                double tie = pS * pE;
                studentFirst += winS;
                evidenceFirst += winE;
                simultaneous += tie;
                expectedTimeWeighted += (winS + winE + tie) * (double) tS;
                survS = nextSurvS;
                survE = nextSurvE;
                kS++;
                kE++;
            }
        }

        double survSAtDeadline = kMaxS >= baseS ? (studentLaw.survivalAfterStep(kMaxS) / denomS) : 1.0;
        double survEAtDeadline = kMaxE >= baseE ? (evidenceLaw.survivalAfterStep(kMaxE) / denomE) : 1.0;
        double neither = survSAtDeadline * survEAtDeadline;
        double anyByDeadline = studentFirst + evidenceFirst + simultaneous;

        OptionalDouble expectedFirstSec = anyByDeadline > 0.0
                ? OptionalDouble.of(expectedTimeWeighted / anyByDeadline)
                : OptionalDouble.empty();

        return new CompetingOutcome(
                step,
                remainingDeadlineSeconds,
                horizon,
                studentWait,
                evidenceWait,
                true,
                1.0 - survSAtDeadline,
                1.0 - survEAtDeadline,
                studentFirst,
                evidenceFirst,
                simultaneous,
                neither,
                studentLaw.neverArrivalProb() / denomS,
                evidenceLaw.neverArrivalProb() / denomE,
                expectedFirstSec,
                assumptions);
    }
}
