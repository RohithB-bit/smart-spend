package voi;

import ledger.Model;
import relevance.RelevanceModel.*;
import java.time.YearMonth;
import java.util.*;

/**
 * Immutable data types and public interface for the transaction Value of Information (VoI) engine.
 *
 * <p>All probabilistic inputs are explicitly labelled configurable simulation assumptions; no
 * empirical probabilities are invented. Evaluates three strictly separated objectives:
 * <ol>
 *   <li>{@link Objective#PROVISIONAL_ESTIMATE}: expected absolute expenditure estimation error (rupees).</li>
 *   <li>{@link Objective#PROVISIONAL_CLASSIFICATION}: expected asymmetric budget-band classification loss.</li>
 *   <li>{@link Objective#STRICT_PARENTAL_ALERT}: expected asymmetric band loss under the frozen ledger's
 *       strict support-only alert gate (where soft student answers have zero gross value).</li>
 * </ol>
 */
public final class VoiModel {
    private VoiModel() {}

    public enum Objective {
        PROVISIONAL_ESTIMATE,
        PROVISIONAL_CLASSIFICATION,
        STRICT_PARENTAL_ALERT
    }

    public enum BenefitVerdict {
        /** Expected net value of asking is strictly positive (> epsilon). */
        POSITIVE,
        /** Expected net value of asking is zero (within floating-point tolerance). */
        ZERO,
        /** Expected net value of asking is strictly negative (unnecessary burden or harmful unreliable replies). */
        NEGATIVE,
        /** Operational overflow, conflict quarantine, or missing budget prevents reliable scoring. */
        INDETERMINATE
    }

    public enum PriorKind {
        /** Simulation assumption: uniform prior over all structurally admissible worlds in each component. */
        UNIFORM,
        /** Simulation assumption: log-linear weight exp(-weakPenalty * weakErrors - answerPenalty * disagreements). */
        LOG_WEIGHT_PENALTY
    }

    /**
     * Configurable simulation model for student response probability and reliability.
     * Silence and UNSURE are treated as uninformative (leaving the ledger estimate unchanged).
     */
    public record ResponseModel(double replyProbability, double truePositiveRate, double trueNegativeRate) {
        public ResponseModel {
            checkProb(replyProbability, "replyProbability");
            checkProb(truePositiveRate, "truePositiveRate");
            checkProb(trueNegativeRate, "trueNegativeRate");
        }

        public static ResponseModel symmetric(double replyProbability, double accuracy) {
            return new ResponseModel(replyProbability, accuracy, accuracy);
        }

        private static void checkProb(double p, String name) {
            if (Double.isNaN(p) || p < 0.0 || p > 1.0)
                throw new IllegalArgumentException(name + " must be in [0, 1], got " + p);
        }
    }

    /**
     * Explicitly labelled configurable simulation assumptions for VoI scoring.
     * Each objective uses its own consistent loss/cost unit:
     * <ul>
     *   <li>Estimate objective: rupees (paise / 100.0) and {@code estimateQuestionCostRupees}.</li>
     *   <li>Classification &amp; strict alert objectives: asymmetric band loss ({@code falseAlertCost},
     *       {@code missedAlertCost}) and {@code classificationQuestionCost} / {@code alertQuestionCost}.</li>
     * </ul>
     */
    public record VoiConfig(
            PriorKind priorKind,
            double weakErrorPenalty,
            double answerDisagreementPenalty,
            ResponseModel responseModel,
            long futureSpendPaise,
            double falseAlertCost,
            double missedAlertCost,
            double estimateQuestionCostRupees,
            double classificationQuestionCost,
            double alertQuestionCost) {
        public VoiConfig {
            Objects.requireNonNull(priorKind);
            Objects.requireNonNull(responseModel);
            if (futureSpendPaise < 0) throw new IllegalArgumentException("futureSpendPaise must be >= 0");
            if (Double.isNaN(weakErrorPenalty) || weakErrorPenalty < 0)
                throw new IllegalArgumentException("weakErrorPenalty must be >= 0");
            if (Double.isNaN(answerDisagreementPenalty) || answerDisagreementPenalty < 0)
                throw new IllegalArgumentException("answerDisagreementPenalty must be >= 0");
            if (Double.isNaN(falseAlertCost) || falseAlertCost < 0)
                throw new IllegalArgumentException("falseAlertCost must be >= 0");
            if (Double.isNaN(missedAlertCost) || missedAlertCost < 0)
                throw new IllegalArgumentException("missedAlertCost must be >= 0");
            if (Double.isNaN(estimateQuestionCostRupees) || estimateQuestionCostRupees < 0)
                throw new IllegalArgumentException("estimateQuestionCostRupees must be >= 0");
            if (Double.isNaN(classificationQuestionCost) || classificationQuestionCost < 0)
                throw new IllegalArgumentException("classificationQuestionCost must be >= 0");
            if (Double.isNaN(alertQuestionCost) || alertQuestionCost < 0)
                throw new IllegalArgumentException("alertQuestionCost must be >= 0");
        }

        /** Standard simulation baseline matching proposal defaults (C_F = 4, C_M = 1, c_q = 0.04, uniform prior). */
        public static VoiConfig simulationDefaults(ResponseModel responseModel, long futureSpendPaise,
                                                   double estimateQuestionCostRupees,
                                                   double classificationQuestionCost) {
            return new VoiConfig(PriorKind.UNIFORM, 0.0, 0.0, responseModel, futureSpendPaise,
                    4.0, 1.0, estimateQuestionCostRupees, classificationQuestionCost, classificationQuestionCost);
        }
    }

    /** Decision-theoretic Value of Information breakdown for one objective. */
    public record ObjectiveScore(
            Objective objective,
            double expectedLossWithoutAsking,
            double expectedLossAfterAsking,
            double questionCost,
            double grossValueOfAsking,
            double netValueOfAsking,
            double expectedLossWithPerfectInfo,
            double valueOfPerfectInfo,
            BenefitVerdict verdict) {
        public ObjectiveScore {
            Objects.requireNonNull(objective);
            Objects.requireNonNull(verdict);
        }

        public static ObjectiveScore indeterminate(Objective obj, double questionCost) {
            return new ObjectiveScore(obj, Double.NaN, Double.NaN, questionCost,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, BenefitVerdict.INDETERMINATE);
        }
    }

    /** Complete Value of Information assessment for a single uncertain candidate. */
    public record CandidateVoi(
            CandidateId candidate,
            RelevanceStatus operationalRelevance,
            boolean scored,
            IndeterminateReason indeterminateReason,
            double positiveBranchProbability,
            double negativeBranchProbability,
            ObjectiveScore estimateObjective,
            ObjectiveScore classificationObjective,
            ObjectiveScore strictAlertObjective) {
        public CandidateVoi {
            Objects.requireNonNull(candidate);
            Objects.requireNonNull(operationalRelevance);
            Objects.requireNonNull(indeterminateReason);
            Objects.requireNonNull(estimateObjective);
            Objects.requireNonNull(classificationObjective);
            Objects.requireNonNull(strictAlertObjective);
        }

        public ObjectiveScore score(Objective objective) {
            return switch (objective) {
                case PROVISIONAL_ESTIMATE -> estimateObjective;
                case PROVISIONAL_CLASSIFICATION -> classificationObjective;
                case STRICT_PARENTAL_ALERT -> strictAlertObjective;
            };
        }
    }

    /** Complete VoI report for the current period of a visible {@link Model.Prefix}. */
    public record VoiReport(
            YearMonth period,
            long clock,
            long budget,
            boolean indeterminate,
            IndeterminateReason reason,
            VoiConfig assumptions,
            List<CandidateVoi> candidates) {
        public VoiReport {
            Objects.requireNonNull(period);
            Objects.requireNonNull(reason);
            Objects.requireNonNull(assumptions);
            candidates = List.copyOf(candidates);
        }

        public Optional<CandidateVoi> find(CandidateId id) {
            for (CandidateVoi c : candidates)
                if (c.candidate().equals(id)) return Optional.of(c);
            return Optional.empty();
        }
    }

    /** Extension point for future delay-aware Ask-Wait-Skip schedulers. */
    @FunctionalInterface
    public interface ValueOfInformationEngine {
        VoiReport evaluate(Model.Prefix visible, VoiConfig config);
    }
}
