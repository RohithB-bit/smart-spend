package relevance;

import ledger.Model;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Immutable data types and public interface for deterministic transaction decision-relevance analysis.
 * Consumes only {@link Model.Prefix} available at decision time (never future ground truth).
 */
public final class RelevanceModel {
    private RelevanceModel() {}

    public enum CandidateKind {
        /** Whether a single uncertain debit observation actually posted or did not post. */
        EXISTENCE,
        /** Whether two uncertain debit observations represent the same payment or distinct payments. */
        DUPLICATE_PAIR
    }

    public enum RelevanceStatus {
        /** Resolving this candidate can immediately change a strict threshold decision (at future spend = 0). */
        CURRENTLY_RELEVANT,
        /** Cannot change a strict threshold at future spend = 0, but can change a decision for some future spend > 0 or separate threshold bands. */
        POTENTIALLY_RELEVANT,
        /** Cannot change any remaining open threshold decision for any non-negative future expenditure. */
        IRRELEVANT,
        /** Relevance cannot be certified or ruled out due to missing/disputed budget, conflict quarantine, or computational overflow. */
        INDETERMINATE
    }

    public enum IndeterminateReason {
        NONE,
        NO_ACTIVE_BUDGET,
        COMPUTATIONAL_OVERFLOW,
        CONFLICT_QUARANTINE
    }

    /** Canonical identifier for an uncertain verification candidate. */
    public record CandidateId(CandidateKind kind, String primaryId, String secondaryId)
            implements Comparable<CandidateId> {
        public CandidateId {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(primaryId);
            Objects.requireNonNull(secondaryId);
            if (kind == CandidateKind.EXISTENCE && !Model.NONE.equals(secondaryId))
                throw new IllegalArgumentException("EXISTENCE candidate must use NONE as secondaryId");
            if (kind == CandidateKind.DUPLICATE_PAIR) {
                if (Model.NONE.equals(secondaryId) || primaryId.equals(secondaryId))
                    throw new IllegalArgumentException("DUPLICATE_PAIR requires two distinct debit IDs");
                if (primaryId.compareTo(secondaryId) > 0) {
                    String tmp = primaryId;
                    primaryId = secondaryId;
                    secondaryId = tmp;
                }
            }
        }

        public static CandidateId existence(String debitId) {
            return new CandidateId(CandidateKind.EXISTENCE, debitId, Model.NONE);
        }

        public static CandidateId duplicatePair(String a, String b) {
            return new CandidateId(CandidateKind.DUPLICATE_PAIR, a, b);
        }

        @Override
        public int compareTo(CandidateId o) {
            int c = kind.compareTo(o.kind);
            if (c != 0) return c;
            c = primaryId.compareTo(o.primaryId);
            if (c != 0) return c;
            return secondaryId.compareTo(o.secondaryId);
        }
    }

    /**
     * Half-open integer paise interval [minFuturePaise, maxExclusiveFuturePaise) of non-negative
     * future confirmed expenditures d >= 0 for which resolving a candidate changes a decision.
     */
    public record ExpenditureInterval(BigInteger minFuturePaise, BigInteger maxExclusiveFuturePaise) {
        public static final ExpenditureInterval EMPTY = new ExpenditureInterval(BigInteger.ZERO, BigInteger.ZERO);

        public ExpenditureInterval {
            Objects.requireNonNull(minFuturePaise);
            Objects.requireNonNull(maxExclusiveFuturePaise);
            if (minFuturePaise.signum() < 0 || maxExclusiveFuturePaise.compareTo(minFuturePaise) < 0)
                throw new IllegalArgumentException("invalid expenditure interval");
        }

        public static ExpenditureInterval of(BigInteger lowInclusive, BigInteger highExclusive) {
            BigInteger lo = lowInclusive.max(BigInteger.ZERO);
            BigInteger hi = highExclusive.max(BigInteger.ZERO);
            return hi.compareTo(lo) <= 0 ? EMPTY : new ExpenditureInterval(lo, hi);
        }

        public boolean isEmpty() {
            return maxExclusiveFuturePaise.compareTo(minFuturePaise) <= 0;
        }

        public boolean contains(BigInteger futureSpendPaise) {
            if (isEmpty() || futureSpendPaise.signum() < 0) return false;
            return futureSpendPaise.compareTo(minFuturePaise) >= 0
                    && futureSpendPaise.compareTo(maxExclusiveFuturePaise) < 0;
        }

        public boolean contains(long futureSpendPaise) {
            return contains(BigInteger.valueOf(futureSpendPaise));
        }

        public boolean containsZero() {
            return contains(BigInteger.ZERO);
        }
    }

    /** Exact decision-relevance geometry for one spending threshold level (80 or 100). */
    public record ThresholdRelevance(
            int level,
            BigInteger thresholdPaise,
            boolean open,
            ExpenditureInterval certificationInterval,
            ExpenditureInterval exclusionInterval,
            ExpenditureInterval estimateInterval) {
        public ThresholdRelevance {
            Objects.requireNonNull(thresholdPaise);
            Objects.requireNonNull(certificationInterval);
            Objects.requireNonNull(exclusionInterval);
            Objects.requireNonNull(estimateInterval);
        }
    }

    /** Support summary for one outcome branch (e.g., PAID/SAME vs NOT_PAID/DISTINCT). */
    public record BranchSummary(
            int worldCount,
            BigInteger minSpend,
            BigInteger maxSpend,
            BigInteger estimateOnAnswer) {
        public BranchSummary {
            Objects.requireNonNull(minSpend);
            Objects.requireNonNull(maxSpend);
            Objects.requireNonNull(estimateOnAnswer);
        }
    }

    /**
     * Explicit separation between theoretical perfect resolution and an unreliable soft student Answer
     * under the actual operational frozen ledger.
     *
     * <p>Under the frozen ledger's strict support-only parental alert gate, {@code canChangeStrictAlert}
     * is always false. During operational overflow or indeterminacy, {@code operationalEstimateKnown}
     * and {@code canChangeEstimate} are false so the engine never claims an operational estimate change
     * that replay cannot establish.
     */
    public record StudentAnswerEffect(
            boolean canChangeStrictAlert,
            boolean canChangeEstimate,
            boolean operationalEstimateKnown,
            BigInteger positiveAnswerEstimate,
            BigInteger negativeAnswerEstimate) {
        public StudentAnswerEffect {
            if (operationalEstimateKnown) {
                Objects.requireNonNull(positiveAnswerEstimate);
                Objects.requireNonNull(negativeAnswerEstimate);
            }
        }

        public static StudentAnswerEffect unknownOperational() {
            return new StudentAnswerEffect(false, false, false, null, null);
        }
    }

    /**
     * Exact component-level theoretical analysis preserved separately from operational ledger behaviour.
     * Non-null whenever every individual dependency component touching the target period is unconflicted
     * and within enumeration caps, even if the frozen ledger's single-period global search overflowed.
     */
    public record TheoreticalAnalysis(
            RelevanceStatus status,
            BranchSummary positiveBranch,
            BranchSummary negativeBranch,
            List<ThresholdRelevance> thresholds,
            boolean answerCanChangeEstimate,
            BigInteger positiveAnswerEstimate,
            BigInteger negativeAnswerEstimate) {
        public TheoreticalAnalysis {
            Objects.requireNonNull(status);
            Objects.requireNonNull(positiveBranch);
            Objects.requireNonNull(negativeBranch);
            thresholds = List.copyOf(thresholds);
            Objects.requireNonNull(positiveAnswerEstimate);
            Objects.requireNonNull(negativeAnswerEstimate);
        }

        public Optional<ThresholdRelevance> threshold(int level) {
            for (ThresholdRelevance tr : thresholds)
                if (tr.level() == level) return Optional.of(tr);
            return Optional.empty();
        }
    }

    /** Decision-relevance assessment for a single uncertain candidate. */
    public record CandidateAssessment(
            CandidateId candidate,
            RelevanceStatus status,
            IndeterminateReason reason,
            BranchSummary positiveBranch,
            BranchSummary negativeBranch,
            List<ThresholdRelevance> thresholds,
            StudentAnswerEffect studentAnswerEffect,
            TheoreticalAnalysis theoretical) {
        public CandidateAssessment {
            Objects.requireNonNull(candidate);
            Objects.requireNonNull(status);
            Objects.requireNonNull(reason);
            thresholds = List.copyOf(thresholds);
            Objects.requireNonNull(studentAnswerEffect);
        }

        /** True iff perfectly resolving this candidate flips strict certification of {@code level} at {@code d}. */
        public boolean isDecisiveAt(BigInteger futureSpendPaise, int level) {
            if (status == RelevanceStatus.INDETERMINATE) return false;
            for (ThresholdRelevance tr : thresholds)
                if (tr.level() == level && tr.open() && tr.certificationInterval().contains(futureSpendPaise))
                    return true;
            return false;
        }

        public boolean isDecisiveAt(long futureSpendPaise, int level) {
            return isDecisiveAt(BigInteger.valueOf(futureSpendPaise), level);
        }

        /** True iff perfectly resolving this candidate flips strict certification of any open threshold at {@code d}. */
        public boolean isDecisiveForAnyOpenThresholdAt(BigInteger futureSpendPaise) {
            if (status == RelevanceStatus.INDETERMINATE) return false;
            for (ThresholdRelevance tr : thresholds)
                if (tr.open() && tr.certificationInterval().contains(futureSpendPaise)) return true;
            return false;
        }

        public Optional<ThresholdRelevance> threshold(int level) {
            for (ThresholdRelevance tr : thresholds)
                if (tr.level() == level) return Optional.of(tr);
            return Optional.empty();
        }
    }

    /** Complete deterministic relevance report for the current period of a visible {@link Model.Prefix}. */
    public record RelevanceReport(
            YearMonth period,
            long clock,
            long budget,
            int activeCoveredLevel,
            boolean indeterminate,
            IndeterminateReason reason,
            int worldsExamined,
            List<CandidateAssessment> candidates) {
        public RelevanceReport {
            Objects.requireNonNull(period);
            Objects.requireNonNull(reason);
            candidates = List.copyOf(candidates);
        }

        public Optional<CandidateAssessment> find(CandidateId id) {
            for (CandidateAssessment c : candidates)
                if (c.candidate().equals(id)) return Optional.of(c);
            return Optional.empty();
        }
    }

    /** Extension point for future delay-aware Ask-Wait-Skip schedulers. */
    @FunctionalInterface
    public interface RelevanceEngine {
        RelevanceReport assess(Model.Prefix visible);
    }
}
