package selection;

import relevance.RelevanceModel.*;
import selection.CandidateSelectionModel.*;
import java.util.*;

/**
 * Fair baseline candidate-selection strategies evaluated under identical causal information,
 * identical terminal deadline, and the same at-most-one-question budget.
 *
 * <p>Every strategy's actual decision — including its explicit {@link WaitContinuationPolicy} when
 * selecting {@link SelectionAction#WAIT} — is evaluated under the common exact ground-truth
 * passive-evidence and world distribution whenever exact enumeration is available
 * ({@code reference.exactSolved() == true}).
 *
 * <p>Specifically:
 * <ul>
 *   <li>{@link Strategy#SMARTSPEND_EXACT_OR_AUTO}: uses {@link WaitContinuationPolicy#EXACT_ADAPTIVE_RESELECTION}
 *       when exact enumeration succeeds. If {@code AUTO} falls back to marginal approximation, it is
 *       NEVER presented as an exact oracle ({@code exactOracleAvailable == false}, losses and regret
 *       reported as {@code Double.NaN}).</li>
 *   <li>{@link Strategy#SMARTSPEND_MARGINAL}: marginal solver with explicit
 *       {@link WaitContinuationPolicy#FIXED_CANDIDATE} continuation restricted to
 *       {@code {SKIP, ASK(c*)}} for its recommended wait candidate {@code c*}, evaluated under
 *       common ground-truth probabilities using only checkpoint information.</li>
 *   <li>{@link Strategy#SMARTSPEND_MARGINAL_ADAPTIVE_WAIT}: marginal solver with explicit
 *       {@link WaitContinuationPolicy#MARGINAL_RESELECTION} continuation, recomputing the marginal
 *       ASK-vs-SKIP decision across all eligible candidates at {@code t = now + w} using only
 *       information causally available at the waiting checkpoint, scored under common ground-truth
 *       probabilities.</li>
 * </ul>
 */
public final class SelectionBaselines {
    private SelectionBaselines() {}

    public enum Strategy {
        SMARTSPEND_EXACT_OR_AUTO,
        SMARTSPEND_MARGINAL,
        SMARTSPEND_MARGINAL_ADAPTIVE_WAIT,
        HIGHEST_INDIVIDUAL_NET_EVSI,
        LARGEST_UNRESOLVED_AMOUNT,
        OLDEST_UNRESOLVED_FIRST,
        UNIFORM_RANDOM,
        NEVER_ASK
    }

    public record BaselineOutcome(
            Strategy strategy,
            SelectionAction action,
            Optional<CandidateId> chosenCandidate,
            WaitContinuationPolicy continuationPolicy,
            boolean exactOracleAvailable,
            double exactOracleLoss,
            double expectedTotalLoss,
            double regretVsOracle) {
        public BaselineOutcome {
            Objects.requireNonNull(strategy);
            Objects.requireNonNull(action);
            Objects.requireNonNull(chosenCandidate);
            Objects.requireNonNull(continuationPolicy);
        }
    }

    /**
     * Evaluates all comparison strategies for one objective against a common exact ground-truth
     * {@link ObjectiveSelection} reference.
     *
     * <p>If {@code reference.exactSolved()} is {@code false} (for example, when {@code AUTO} fell
     * back to marginal approximation because channel or world limits were exceeded), exact oracle
     * loss, ground-truth expected total loss, and regret are reported as {@code Double.NaN} with
     * {@code exactOracleAvailable == false} rather than fabricating oracle scores from an
     * approximate solver.
     */
    public static List<BaselineOutcome> evaluateAll(
            ObjectiveSelection reference,
            ObjectiveSelection marginal) {
        Objects.requireNonNull(reference);
        Objects.requireNonNull(marginal);

        boolean exactAvailable = reference.exactSolved()
                && reference.action() != SelectionAction.INDETERMINATE
                && reference.exactContinuationEvaluation().isPresent();
        double oracleLoss = exactAvailable ? reference.selectedActionExpectedLoss() : Double.NaN;
        ExactContinuationEvaluation contEval = exactAvailable
                ? reference.exactContinuationEvaluation().orElseThrow()
                : null;

        List<CandidateEvaluation> elig = reference.rankedCandidates().stream()
                .filter(CandidateEvaluation::eligible)
                .toList();

        List<BaselineOutcome> out = new ArrayList<>();

        // 1. SmartSpend (EXACT_JOINT or AUTO; never misrepresented as an exact oracle on AUTO fallback)
        Optional<CandidateId> refChosen = (reference.action() == SelectionAction.WAIT
                && reference.waitContinuationPolicy() == WaitContinuationPolicy.FIXED_CANDIDATE)
                ? reference.recommendedWaitContinuation()
                : reference.selectedCandidate();
        out.add(new BaselineOutcome(
                Strategy.SMARTSPEND_EXACT_OR_AUTO,
                reference.action(),
                refChosen,
                reference.waitContinuationPolicy(),
                exactAvailable,
                oracleLoss,
                exactAvailable ? oracleLoss : Double.NaN,
                exactAvailable ? 0.0 : Double.NaN));

        // 2. SmartSpend Marginal Approximation — Fixed-Candidate WAIT continuation
        out.add(evaluateMarginalStrategy(
                Strategy.SMARTSPEND_MARGINAL,
                WaitContinuationPolicy.FIXED_CANDIDATE,
                marginal, reference, exactAvailable, oracleLoss, contEval));

        // 3. SmartSpend Marginal Approximation — Adaptive Marginal Reselection WAIT continuation
        out.add(evaluateMarginalStrategy(
                Strategy.SMARTSPEND_MARGINAL_ADAPTIVE_WAIT,
                WaitContinuationPolicy.MARGINAL_RESELECTION,
                marginal, reference, exactAvailable, oracleLoss, contEval));

        // 4. Highest Individual Static Net EVSI (ignores timing, passive evidence, and WAIT)
        CandidateEvaluation bestStatic = null;
        double bestStaticNet = 0.0;
        for (CandidateEvaluation ce : elig) {
            double net = ce.staticEvsiGivenReply() - ce.interruptionCost();
            if (net > bestStaticNet + 1e-12
                    || (bestStatic != null && Math.abs(net - bestStaticNet) <= 1e-12
                    && CandidateSelectionEngine.compareCandidateIds(ce.candidate(), bestStatic.candidate()) < 0)) {
                bestStaticNet = net;
                bestStatic = ce;
            }
        }
        if (bestStatic == null) {
            out.add(simpleOutcome(Strategy.HIGHEST_INDIVIDUAL_NET_EVSI, SelectionAction.SKIP, Optional.empty(),
                    exactAvailable, oracleLoss, exactAvailable ? reference.skipExpectedLoss() : Double.NaN));
        } else {
            out.add(simpleOutcome(Strategy.HIGHEST_INDIVIDUAL_NET_EVSI, SelectionAction.ASK, Optional.of(bestStatic.candidate()),
                    exactAvailable, oracleLoss, exactAvailable ? bestStatic.askExpectedLoss() : Double.NaN));
        }

        // 5. Largest Unresolved Amount First (always asks the largest eligible debit)
        if (elig.isEmpty()) {
            out.add(simpleOutcome(Strategy.LARGEST_UNRESOLVED_AMOUNT, SelectionAction.SKIP, Optional.empty(),
                    exactAvailable, oracleLoss, exactAvailable ? reference.skipExpectedLoss() : Double.NaN));
        } else {
            CandidateEvaluation largest = elig.stream()
                    .min(Comparator.comparingLong(CandidateEvaluation::candidateAmountPaise).reversed()
                            .thenComparing(CandidateEvaluation::candidate, CandidateSelectionEngine::compareCandidateIds))
                    .orElseThrow();
            out.add(simpleOutcome(Strategy.LARGEST_UNRESOLVED_AMOUNT, SelectionAction.ASK, Optional.of(largest.candidate()),
                    exactAvailable, oracleLoss, exactAvailable ? largest.askExpectedLoss() : Double.NaN));
        }

        // 6. Oldest Unresolved Transaction First (always asks the earliest observed eligible debit)
        if (elig.isEmpty()) {
            out.add(simpleOutcome(Strategy.OLDEST_UNRESOLVED_FIRST, SelectionAction.SKIP, Optional.empty(),
                    exactAvailable, oracleLoss, exactAvailable ? reference.skipExpectedLoss() : Double.NaN));
        } else {
            CandidateEvaluation oldest = elig.stream()
                    .min(Comparator.comparingLong(CandidateEvaluation::earliestObservedEpochSeconds)
                            .thenComparing(CandidateEvaluation::candidate, CandidateSelectionEngine::compareCandidateIds))
                    .orElseThrow();
            out.add(simpleOutcome(Strategy.OLDEST_UNRESOLVED_FIRST, SelectionAction.ASK, Optional.of(oldest.candidate()),
                    exactAvailable, oracleLoss, exactAvailable ? oldest.askExpectedLoss() : Double.NaN));
        }

        // 7. Uniform Random Selection (exact expected loss = mean of L(ASK(x_i)) over eligible candidates)
        if (elig.isEmpty()) {
            out.add(simpleOutcome(Strategy.UNIFORM_RANDOM, SelectionAction.SKIP, Optional.empty(),
                    exactAvailable, oracleLoss, exactAvailable ? reference.skipExpectedLoss() : Double.NaN));
        } else {
            double avgAsk = Double.NaN;
            if (exactAvailable) {
                avgAsk = 0.0;
                for (CandidateEvaluation ce : elig) avgAsk += ce.askExpectedLoss();
                avgAsk /= elig.size();
            }
            out.add(simpleOutcome(Strategy.UNIFORM_RANDOM, SelectionAction.ASK, Optional.empty(),
                    exactAvailable, oracleLoss, avgAsk));
        }

        // 8. Never Ask (always SKIP)
        out.add(simpleOutcome(Strategy.NEVER_ASK, SelectionAction.SKIP, Optional.empty(),
                exactAvailable, oracleLoss, exactAvailable ? reference.skipExpectedLoss() : Double.NaN));

        return out;
    }

    private static BaselineOutcome evaluateMarginalStrategy(
            Strategy strategy,
            WaitContinuationPolicy waitPolicy,
            ObjectiveSelection marginal,
            ObjectiveSelection reference,
            boolean exactAvailable,
            double oracleLoss,
            ExactContinuationEvaluation contEval) {
        SelectionAction act = marginal.action();
        if (act == SelectionAction.WAIT) {
            Optional<CandidateId> chosen = (waitPolicy == WaitContinuationPolicy.FIXED_CANDIDATE)
                    ? marginal.recommendedWaitContinuation()
                    : Optional.empty();
            if (!exactAvailable) {
                return new BaselineOutcome(strategy, act, chosen, waitPolicy, false,
                        Double.NaN, Double.NaN, Double.NaN);
            }
            double trueLoss;
            if (waitPolicy == WaitContinuationPolicy.FIXED_CANDIDATE) {
                trueLoss = chosen
                        .map(c -> contEval.marginalFixedCandidateWaitLoss()
                                .getOrDefault(c, reference.skipExpectedLoss()))
                        .orElse(reference.skipExpectedLoss());
            } else {
                trueLoss = contEval.marginalAdaptiveWaitLoss();
            }
            return new BaselineOutcome(strategy, act, chosen, waitPolicy, true,
                    oracleLoss, trueLoss, Math.max(0.0, trueLoss - oracleLoss));
        }
        double trueLoss = exactAvailable
                ? trueNonWaitLossOf(act, marginal.selectedCandidate(), reference)
                : Double.NaN;
        double regret = (exactAvailable && !Double.isNaN(trueLoss))
                ? Math.max(0.0, trueLoss - oracleLoss)
                : Double.NaN;
        return new BaselineOutcome(strategy, act, marginal.selectedCandidate(),
                WaitContinuationPolicy.NONE, exactAvailable, oracleLoss, trueLoss, regret);
    }

    private static BaselineOutcome simpleOutcome(
            Strategy strategy,
            SelectionAction action,
            Optional<CandidateId> chosen,
            boolean exactAvailable,
            double oracleLoss,
            double loss) {
        double regret = (exactAvailable && !Double.isNaN(loss))
                ? Math.max(0.0, loss - oracleLoss)
                : Double.NaN;
        return new BaselineOutcome(strategy, action, chosen, WaitContinuationPolicy.NONE,
                exactAvailable, oracleLoss, loss, regret);
    }

    private static double trueNonWaitLossOf(
            SelectionAction action, Optional<CandidateId> chosen, ObjectiveSelection reference) {
        return switch (action) {
            case SKIP -> reference.skipExpectedLoss();
            case ASK -> reference.rankedCandidates().stream()
                    .filter(c -> c.candidate().equals(chosen.orElse(null)))
                    .findFirst()
                    .map(CandidateEvaluation::askExpectedLoss)
                    .orElse(reference.skipExpectedLoss());
            case WAIT, INDETERMINATE -> Double.NaN;
        };
    }
}
