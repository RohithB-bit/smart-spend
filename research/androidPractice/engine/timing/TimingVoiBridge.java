package timing;

import timing.TimingModel.*;
import voi.VoiModel.ResponseModel;
import java.util.*;

/**
 * Clean read-only integration interface between the timing module ({@code src/timing}) and the
 * Bayesian VoI engine ({@code src/voi}).
 *
 * <p>Strictly separates <b>when</b> information arrives ({@link CompetingOutcome}) from
 * <b>how accurate</b> a student answer is ({@code truePositiveRate}, {@code trueNegativeRate}),
 * producing an effective deadline-bounded {@link ResponseModel} without modifying {@code src/voi}.
 */
public final class TimingVoiBridge {
    private TimingVoiBridge() {}

    /**
     * Effective decision-time summary ready for future Ask-Wait-Skip schedulers combining timing
     * probabilities with Bayesian VoI accuracy parameters.
     */
    public record TimedResponseProjection(
            boolean valid,
            Optional<ResponseModel> effectiveStudentResponseModel,
            double studentActionableBeforeEvidenceProb,
            double passiveEvidenceResolvesProb,
            double unresolvedByDeadlineProb,
            SimultaneousTiePolicy tiePolicy,
            CompetingOutcome competingOutcome) {
        public TimedResponseProjection {
            Objects.requireNonNull(effectiveStudentResponseModel);
            Objects.requireNonNull(tiePolicy);
            Objects.requireNonNull(competingOutcome);
        }
    }

    /**
     * Projects a {@link CompetingOutcome} and independent student accuracy parameters onto a
     * deadline-effective {@link ResponseModel} for {@link voi.BayesianVoiEngine}.
     *
     * <p>Under {@link SimultaneousTiePolicy#EVIDENCE_DOMINATES_TIE} (SmartSpend ledger semantics),
     * a student reply is actionable only when it arrives strictly before automated evidence and by
     * the deadline ({@code studentStrictlyFirstProb}), because simultaneous hard evidence supersedes
     * soft student input.
     */
    public static TimedResponseProjection projectForBayesianVoi(
            CompetingOutcome outcome,
            double truePositiveRate,
            double trueNegativeRate,
            SimultaneousTiePolicy tiePolicy) {
        Objects.requireNonNull(outcome);
        Objects.requireNonNull(tiePolicy);
        if (!outcome.conditioningValid()) {
            return new TimedResponseProjection(
                    false, Optional.empty(), Double.NaN, Double.NaN, Double.NaN, tiePolicy, outcome);
        }

        double studentActionable = switch (tiePolicy) {
            case EVIDENCE_DOMINATES_TIE -> outcome.studentStrictlyFirstProb();
            case STUDENT_COUNTS_ON_TIE -> outcome.studentStrictlyFirstProb() + outcome.simultaneousProb();
        };
        double passiveResolves = switch (tiePolicy) {
            case EVIDENCE_DOMINATES_TIE -> outcome.evidenceStrictlyFirstProb() + outcome.simultaneousProb();
            case STUDENT_COUNTS_ON_TIE -> outcome.evidenceStrictlyFirstProb();
        };

        // Clamp only microscopic IEEE-754 overshoot (e.g. 1.0 + 1e-16) for ResponseModel constructor
        double safeReplyProb = Math.min(1.0, Math.max(0.0, studentActionable));
        ResponseModel rm = new ResponseModel(safeReplyProb, truePositiveRate, trueNegativeRate);
        return new TimedResponseProjection(
                true, Optional.of(rm), studentActionable, passiveResolves,
                outcome.neitherByDeadlineProb(), tiePolicy, outcome);
    }
}
