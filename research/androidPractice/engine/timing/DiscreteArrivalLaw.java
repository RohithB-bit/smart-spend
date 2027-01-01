package timing;

import timing.TimingModel.WaitState;
import java.util.*;

/**
 * Discrete-time defective survival distribution on elapsed steps {@code k in {0, 1, 2, ..., inf}},
 * where step {@code k} represents elapsed time {@code k * stepSeconds} seconds and {@code inf}
 * represents never arriving (non-response / permanently missing automated evidence).
 *
 * <p>Supports immediate arrival ({@code k = 0}), delayed arrival ({@code k >= 1}), never-arriving
 * probability mass ({@code neverArrivalProb() = 1 - eventualArrivalProb()}), exact conditional
 * waiting probabilities given right-censoring ({@code T > k_a}), and deterministic sampling.
 */
public interface DiscreteArrivalLaw {
    double PROB_TOL = 1e-9;

    /** Discretization granularity in seconds (>= 1). */
    long stepSeconds();

    /** Exact point mass P(T = k * stepSeconds) for k >= 0 (0 for k < 0). */
    double pmfAtStep(long k);

    /** Cumulative arrival probability F(k) = P(T <= k * stepSeconds) for k >= 0 (0 for k < 0). */
    double cdfAtStep(long k);

    /** Survival probability S(k) = P(T > k * stepSeconds) = 1 - F(k) for k >= 0 (1 for k < 0). */
    default double survivalAfterStep(long k) {
        if (k < 0) return 1.0;
        return 1.0 - cdfAtStep(k);
    }

    /** Discrete hazard h(k) = P(T = k | T >= k) for k >= 0 (0 if P(T >= k) == 0). */
    default double hazardAtStep(long k) {
        if (k < 0) return 0.0;
        double atLeastK = survivalAfterStep(k - 1);
        if (atLeastK <= 0.0) return 0.0;
        return pmfAtStep(k) / atLeastK;
    }

    /** Eventual arrival probability P(T < inf) in [0, 1]. Does NOT assume eventual arrival. */
    double eventualArrivalProb();

    /** Probability of never arriving P(T = inf) = 1 - P(T < inf) in [0, 1]. */
    default double neverArrivalProb() {
        return 1.0 - eventualArrivalProb();
    }

    /** Converts non-negative elapsed seconds to discrete step index floor(elapsedSeconds / stepSeconds). */
    default long stepIndex(long elapsedSeconds) {
        if (elapsedSeconds < 0) {
            throw new IllegalArgumentException("elapsedSeconds must be >= 0, got " + elapsedSeconds);
        }
        return elapsedSeconds / stepSeconds();
    }

    /** Cumulative arrival probability by actual elapsed deadline seconds: P(T <= floor(deadline/step) * step). */
    default double cdfBySeconds(long deadlineSeconds) {
        return cdfAtStep(stepIndex(deadlineSeconds));
    }

    /** Survival probability after actual elapsed seconds: P(T > floor(elapsed/step) * step). */
    default double survivalAfterSeconds(long elapsedSeconds) {
        return survivalAfterStep(stepIndex(elapsedSeconds));
    }

    /**
     * Conditioning survival probability P(waitState holds):
     * 1.0 if unconditioned (T >= 0), or S(floor(elapsed/step)) if conditioned on no arrival through elapsed.
     */
    default double conditioningProb(WaitState waitState) {
        Objects.requireNonNull(waitState);
        if (!waitState.conditioned()) return 1.0;
        return survivalAfterSeconds(waitState.elapsedSecondsWithoutArrival());
    }

    /**
     * Conditional probability of arriving within {@code remainingDeadlineSeconds >= 0} after
     * {@code waitState}, given {@code waitState} holds.
     *
     * <p>Returns empty if {@code waitState} has zero probability (impossible conditioning event).
     */
    default OptionalDouble conditionalCdfByRemainingSeconds(WaitState waitState, long remainingDeadlineSeconds) {
        Objects.requireNonNull(waitState);
        if (remainingDeadlineSeconds < 0) {
            throw new IllegalArgumentException("remainingDeadlineSeconds must be >= 0, got " + remainingDeadlineSeconds);
        }
        double denom = conditioningProb(waitState);
        if (denom <= 0.0) return OptionalDouble.empty();
        if (!waitState.conditioned()) {
            return OptionalDouble.of(cdfAtStep(stepIndex(remainingDeadlineSeconds)));
        }
        long elapsed = waitState.elapsedSecondsWithoutArrival();
        long baseStep = stepIndex(elapsed);
        long endStep = stepIndex(Math.addExact(elapsed, remainingDeadlineSeconds));
        double num = cdfAtStep(endStep) - cdfAtStep(baseStep);
        return OptionalDouble.of(num / denom);
    }

    /**
     * Conditional probability of never arriving P(T = inf | waitState).
     * Returns empty if {@code waitState} has zero probability.
     */
    default OptionalDouble conditionalNeverProb(WaitState waitState) {
        double denom = conditioningProb(waitState);
        if (denom <= 0.0) return OptionalDouble.empty();
        return OptionalDouble.of(neverArrivalProb() / denom);
    }

    /**
     * Draws one independent arrival step {@code k >= 0}, or returns {@code -1L} if {@code T = inf} (never arrives).
     * Deterministic given the caller's {@link Random} seed.
     */
    long sampleStep(Random rng);

    // ==================== Factory Methods ====================

    /** Degenerate law where the event never arrives: P(T = inf) = 1. */
    static DiscreteArrivalLaw never(long stepSeconds) {
        return new ExplicitFiniteLaw(stepSeconds, new double[]{0.0}, 1.0);
    }

    /** Immediate arrival at step 0 with probability {@code eventualProb}, never arriving with {@code 1 - eventualProb}. */
    static DiscreteArrivalLaw immediate(long stepSeconds, double eventualProb) {
        checkProb(eventualProb, "eventualProb");
        return new ExplicitFiniteLaw(stepSeconds, new double[]{eventualProb}, 1.0 - eventualProb);
    }

    /** Explicit finite-support defective PMF on steps 0..K plus explicit never-arrival mass at infinity. */
    static DiscreteArrivalLaw fromPmf(long stepSeconds, double[] pmf, double neverProb) {
        return new ExplicitFiniteLaw(stepSeconds, pmf, neverProb);
    }

    /**
     * Discrete-time survival law defined by step hazards h_0, ..., h_K in [0, 1], with optional
     * constant tail hazard {@code tailHazard} for steps k > K (set {@code tailHazard = 0.0} so all
     * remaining survival mass after step K never arrives).
     */
    static DiscreteArrivalLaw fromHazards(long stepSeconds, double[] hazards, double tailHazard) {
        return new DiscreteHazardLaw(stepSeconds, hazards, tailHazard);
    }

    /**
     * Cure-rate / defective discrete geometric survival law:
     * <ul>
     *   <li>Never arrives with probability {@code 1 - eventualProb}.</li>
     *   <li>Given eventual arrival, arrives immediately at step 0 with probability {@code immediateGivenEventual},
     *       and otherwise at step {@code k >= 1} with geometric hazard {@code perStepHazard in (0, 1]}.</li>
     * </ul>
     * Exact closed-form CDF and survival for arbitrarily large elapsed times (zero truncation error).
     */
    static DiscreteArrivalLaw defectiveGeometric(
            long stepSeconds, double eventualProb, double immediateGivenEventual, double perStepHazard) {
        return new DefectiveGeometricLaw(stepSeconds, eventualProb, immediateGivenEventual, perStepHazard);
    }

    private static void checkStepSeconds(long stepSeconds) {
        if (stepSeconds <= 0) throw new IllegalArgumentException("stepSeconds must be >= 1, got " + stepSeconds);
    }

    private static void checkProb(double p, String name) {
        if (!Double.isFinite(p) || p < 0.0 || p > 1.0) {
            throw new IllegalArgumentException(name + " must be in [0, 1], got " + p);
        }
    }

    // ==================== Implementations ====================

    /** Exact finite-horizon defective PMF on steps 0..pmf.length-1 plus neverProb at infinity. */
    final class ExplicitFiniteLaw implements DiscreteArrivalLaw {
        private final long stepSeconds;
        private final double[] pmf;
        private final double[] cdf;
        private final double[] survival;
        private final double eventualProb;
        private final double neverProb;

        public ExplicitFiniteLaw(long stepSeconds, double[] pmf, double neverProb) {
            checkStepSeconds(stepSeconds);
            Objects.requireNonNull(pmf);
            if (pmf.length == 0) throw new IllegalArgumentException("pmf must be non-empty");
            checkProb(neverProb, "neverProb");
            this.stepSeconds = stepSeconds;
            this.pmf = pmf.clone();
            this.cdf = new double[pmf.length];
            this.survival = new double[pmf.length];
            double sum = 0.0;
            for (int i = 0; i < pmf.length; i++) {
                checkProb(this.pmf[i], "pmf[" + i + "]");
                sum += this.pmf[i];
                this.cdf[i] = sum;
            }
            if (Math.abs(sum + neverProb - 1.0) > PROB_TOL) {
                throw new IllegalArgumentException(
                        "Probability conservation violated: sum(pmf)=" + sum + ", neverProb=" + neverProb);
            }
            double tail = neverProb;
            for (int i = pmf.length - 1; i >= 0; i--) {
                this.survival[i] = tail;
                tail += this.pmf[i];
            }
            this.eventualProb = sum;
            this.neverProb = neverProb;
        }

        @Override public long stepSeconds() { return stepSeconds; }
        @Override public double eventualArrivalProb() { return eventualProb; }
        @Override public double neverArrivalProb() { return neverProb; }

        @Override
        public double pmfAtStep(long k) {
            if (k < 0 || k >= pmf.length) return 0.0;
            return pmf[(int) k];
        }

        @Override
        public double cdfAtStep(long k) {
            if (k < 0) return 0.0;
            if (k >= cdf.length) return eventualProb;
            return cdf[(int) k];
        }

        @Override
        public double survivalAfterStep(long k) {
            if (k < 0) return 1.0;
            if (k >= survival.length) return neverProb;
            return survival[(int) k];
        }

        @Override
        public long sampleStep(Random rng) {
            double u = rng.nextDouble();
            double cum = 0.0;
            for (int i = 0; i < pmf.length; i++) {
                cum += pmf[i];
                if (u < cum) return i;
            }
            return -1L;
        }
    }

    /** Exact closed-form cure-rate / defective discrete geometric survival law. */
    final class DefectiveGeometricLaw implements DiscreteArrivalLaw {
        private final long stepSeconds;
        private final double eventualProb;
        private final double immediateGivenEventual;
        private final double perStepHazard;

        public DefectiveGeometricLaw(
                long stepSeconds, double eventualProb, double immediateGivenEventual, double perStepHazard) {
            checkStepSeconds(stepSeconds);
            checkProb(eventualProb, "eventualProb");
            checkProb(immediateGivenEventual, "immediateGivenEventual");
            if (!Double.isFinite(perStepHazard) || perStepHazard <= 0.0 || perStepHazard > 1.0) {
                throw new IllegalArgumentException("perStepHazard must be in (0, 1], got " + perStepHazard);
            }
            this.stepSeconds = stepSeconds;
            this.eventualProb = eventualProb;
            this.immediateGivenEventual = immediateGivenEventual;
            this.perStepHazard = perStepHazard;
        }

        @Override public long stepSeconds() { return stepSeconds; }
        @Override public double eventualArrivalProb() { return eventualProb; }

        @Override
        public double pmfAtStep(long k) {
            if (k < 0 || eventualProb == 0.0) return 0.0;
            if (k == 0) return eventualProb * immediateGivenEventual;
            double delayedMass = eventualProb * (1.0 - immediateGivenEventual);
            if (delayedMass == 0.0) return 0.0;
            return delayedMass * Math.pow(1.0 - perStepHazard, k - 1) * perStepHazard;
        }

        @Override
        public double cdfAtStep(long k) {
            if (k < 0 || eventualProb == 0.0) return 0.0;
            double immediate = eventualProb * immediateGivenEventual;
            if (k == 0) return immediate;
            double delayedMass = eventualProb * (1.0 - immediateGivenEventual);
            return immediate + delayedMass * (1.0 - Math.pow(1.0 - perStepHazard, k));
        }

        @Override
        public long sampleStep(Random rng) {
            double u = rng.nextDouble();
            if (u >= eventualProb) return -1L; // never arrives
            double uCond = u / eventualProb;
            if (uCond < immediateGivenEventual) return 0L; // immediate
            if (perStepHazard == 1.0) return 1L;
            double uTail = (uCond - immediateGivenEventual) / (1.0 - immediateGivenEventual);
            // Inverse CDF of geometric(perStepHazard) on {1, 2, ...}: ceil(log(1 - uTail) / log(1 - q))
            double oneMinusU = Math.max(Double.MIN_VALUE, 1.0 - uTail);
            long k = 1L + (long) Math.floor(Math.log(oneMinusU) / Math.log(1.0 - perStepHazard));
            return Math.max(1L, k);
        }
    }

    /** Discrete-time hazard law with explicit step hazards h_0..h_K and constant tail hazard for k > K. */
    final class DiscreteHazardLaw implements DiscreteArrivalLaw {
        private final long stepSeconds;
        private final double[] pmf;
        private final double[] cdf;
        private final double survivalAfterPrefix;
        private final double tailHazard;
        private final double eventualProb;

        public DiscreteHazardLaw(long stepSeconds, double[] hazards, double tailHazard) {
            checkStepSeconds(stepSeconds);
            Objects.requireNonNull(hazards);
            if (hazards.length == 0) throw new IllegalArgumentException("hazards must be non-empty");
            checkProb(tailHazard, "tailHazard");
            this.stepSeconds = stepSeconds;
            this.tailHazard = tailHazard;
            this.pmf = new double[hazards.length];
            this.cdf = new double[hazards.length];
            double surv = 1.0;
            double cum = 0.0;
            for (int i = 0; i < hazards.length; i++) {
                checkProb(hazards[i], "hazards[" + i + "]");
                double p = surv * hazards[i];
                this.pmf[i] = p;
                cum += p;
                this.cdf[i] = cum;
                surv *= (1.0 - hazards[i]);
            }
            this.survivalAfterPrefix = surv;
            this.eventualProb = tailHazard > 0.0 ? 1.0 : cum;
        }

        @Override public long stepSeconds() { return stepSeconds; }
        @Override public double eventualArrivalProb() { return eventualProb; }

        @Override
        public double pmfAtStep(long k) {
            if (k < 0) return 0.0;
            if (k < pmf.length) return pmf[(int) k];
            if (tailHazard == 0.0 || survivalAfterPrefix == 0.0) return 0.0;
            long extra = k - pmf.length;
            return survivalAfterPrefix * Math.pow(1.0 - tailHazard, extra) * tailHazard;
        }

        @Override
        public double cdfAtStep(long k) {
            if (k < 0) return 0.0;
            if (k < cdf.length) return cdf[(int) k];
            if (tailHazard == 0.0 || survivalAfterPrefix == 0.0) return cdf[cdf.length - 1];
            long extra = k - cdf.length + 1;
            return 1.0 - survivalAfterPrefix * Math.pow(1.0 - tailHazard, extra);
        }

        @Override
        public long sampleStep(Random rng) {
            double u = rng.nextDouble();
            for (int i = 0; i < cdf.length; i++) {
                if (u < cdf[i]) return i;
            }
            if (tailHazard == 0.0 || survivalAfterPrefix == 0.0) return -1L;
            if (tailHazard == 1.0) return cdf.length;
            double rem = (u - cdf[cdf.length - 1]) / survivalAfterPrefix;
            double oneMinus = Math.max(Double.MIN_VALUE, 1.0 - rem);
            long extra = (long) Math.floor(Math.log(oneMinus) / Math.log(1.0 - tailHazard));
            return cdf.length + Math.max(0L, extra);
        }
    }
}
