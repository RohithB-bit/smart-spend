package timing;

import timing.TimingModel.*;
import java.util.*;

/**
 * Nonparametric survival and CDF bounds estimator for right-censored arrival observations.
 *
 * <p>Preserves epistemic uncertainty conservatively when censoring leaves event status unresolved:
 * <ul>
 *   <li>{@code [cdfLower, cdfUpper]} and {@code [survivalLower, survivalUpper]} are exact
 *       assumption-free bounds (making no parametric or non-informative-censoring assumption).</li>
 *   <li>{@code kaplanMeierSurvival} provides the classical product-limit estimate under
 *       non-informative censoring, returning empty when no observations exist or when all
 *       observations have been exhausted by censoring before {@code targetSeconds}.</li>
 * </ul>
 */
public final class CensoredSurvivalEstimator {
    private CensoredSurvivalEstimator() {}

    public static SurvivalBounds estimateAt(List<TimingObservation> observations, long targetSeconds) {
        Objects.requireNonNull(observations);
        if (targetSeconds < 0) {
            throw new IllegalArgumentException("targetSeconds must be >= 0, got " + targetSeconds);
        }
        int n = observations.size();
        if (n == 0) {
            return new SurvivalBounds(
                    targetSeconds, 0, 0, 0, 0,
                    0.0, 1.0, 0.0, 1.0,
                    OptionalDouble.empty(), true);
        }

        int arrivedBy = 0;
        int survivedPast = 0;
        int censoredBy = 0;

        // Group counts by elapsed time for exact Kaplan-Meier product-limit calculation
        TreeMap<Long, int[]> byTime = new TreeMap<>(); // [events, censored]
        for (TimingObservation obs : observations) {
            long t = obs.elapsedSeconds();
            int[] pair = byTime.computeIfAbsent(t, k -> new int[2]);
            if (obs.eventOccurred()) {
                pair[0]++;
                if (t <= targetSeconds) arrivedBy++;
                else survivedPast++;
            } else {
                pair[1]++;
                if (t <= targetSeconds) censoredBy++;
                else survivedPast++;
            }
        }

        double cdfLower = (double) arrivedBy / n;
        double cdfUpper = (double) (arrivedBy + censoredBy) / n;
        double survLower = (double) survivedPast / n;
        double survUpper = (double) (survivedPast + censoredBy) / n;

        // Kaplan-Meier product-limit S_KM(targetSeconds)
        // Standard convention: at equal time t, events occur just before censoring at t.
        int atRisk = n;
        double km = 1.0;
        boolean tailUnidentified = false;
        long maxObservedTime = byTime.lastKey();
        for (var e : byTime.entrySet()) {
            long t = e.getKey();
            if (t > targetSeconds) break;
            int d = e.getValue()[0];
            int c = e.getValue()[1];
            if (d > 0 && atRisk > 0) {
                km *= (1.0 - (double) d / atRisk);
            }
            atRisk -= (d + c);
        }
        // If targetSeconds is beyond the largest observation and survival hasn't hit 0, KM is undefined
        if (targetSeconds > maxObservedTime && km > 0.0) {
            tailUnidentified = true;
        }

        OptionalDouble kmOpt = tailUnidentified ? OptionalDouble.empty() : OptionalDouble.of(km);
        boolean insufficient = (censoredBy == n) || tailUnidentified;

        return new SurvivalBounds(
                targetSeconds, n, arrivedBy, survivedPast, censoredBy,
                cdfLower, cdfUpper, survLower, survUpper,
                kmOpt, insufficient);
    }
}
