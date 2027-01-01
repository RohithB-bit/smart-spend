package ledger;

import java.math.BigInteger;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Public immutable protocol. One ledger covers one account, currency and reference namespace. */
public final class Model {
    private Model() {}
    public static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    public static final String NONE = "-";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_]{1,64}");

    public static YearMonth month(long seconds) {
        if (seconds < 0 || seconds > 253402280999L) throw new IllegalArgumentException("epoch seconds");
        return YearMonth.from(Instant.ofEpochSecond(seconds).atZone(ZONE));
    }
    static void token(String s) {
        if (s == null || !TOKEN.matcher(s).matches()) throw new IllegalArgumentException("identifier: " + s);
    }
    static void positive(long value) {
        if (value <= 0) throw new IllegalArgumentException("positive paise required");
    }
    static void check(String id, long seen, long at) {
        token(id); month(seen); month(at);
        if (seen < at) throw new IllegalArgumentException("future economic event");
    }

    public enum Rank { APP, BANK, VERIFIED }
    public enum Status { UNKNOWN, PENDING, POSTED, FAILED, VOID }
    public enum AnswerKind { PAID, NOT_PAID, SAME, DISTINCT, UNSURE }
    public enum Kind { INCOME, REPAYMENT, REFUND, REVERSAL, HELD }
    public enum Channel { SPEND, INCOME }
    public enum Action { ALERT, CORRECTION }

    public sealed interface Event permits BudgetEntry, Debit, Evidence, Answer, Credit, ClassifyCredit, CancelCredit, Tick {
        String id();
        long seen(); // arrival time in UTC epoch seconds
    }
    public sealed interface BudgetEntry extends Event permits Budget, BudgetUpdate {
        YearMonth period();
        long version();
        long amount();
    }
    public record Budget(String id, long seen, YearMonth period, long amount) implements BudgetEntry {
        public long version() { return 1; }
        public Budget {
            check(id,seen,seen); Objects.requireNonNull(period); positive(amount);
        }
    }
    /** Full replacement amount from the authoritative parent stream, effective on receipt. */
    public record BudgetUpdate(String id,long seen,YearMonth period,long version,long amount)
            implements BudgetEntry {
        public BudgetUpdate {
            check(id,seen,seen); Objects.requireNonNull(period); positive(amount);
            if (version<2) throw new IllegalArgumentException("budget revision must exceed 1");
        }
    }
    public record Debit(String id, long seen, long at, long amount, String reference,
                        Rank rank, Status status) implements Event {
        public Debit {
            check(id,seen,at); positive(amount); validateClaim(reference,rank,status);
        }
    }
    // A restatement about the original attempt, never a later cash movement.
    public record Evidence(String id, long seen, String target, String reference,
                           Rank rank, Status status) implements Event {
        public Evidence {
            check(id,seen,seen); token(target); validateClaim(reference,rank,status);
        }
    }
    private static void validateClaim(String ref, Rank rank, Status status) {
        if (!NONE.equals(ref)) token(ref);
        Objects.requireNonNull(rank); Objects.requireNonNull(status);
    }
    public record Answer(String id, long seen, String target, AnswerKind kind, String other)
            implements Event {
        public Answer {
            check(id,seen,seen); token(target); Objects.requireNonNull(kind);
            if (kind == AnswerKind.SAME || kind == AnswerKind.DISTINCT) {
                token(other);
                if (target.equals(other)) throw new IllegalArgumentException("self comparison");
            } else if (!NONE.equals(other)) throw new IllegalArgumentException("unexpected second target");
        }
    }

    public record Share(String debitId, long max) {
        public Share { token(debitId); positive(max); }
    }
    /** Settled credit. key identifies the cash movement independently of delivery id.
     * Shares are ordered, independently verified caps. An unverified credit is HELD. */
    public record Credit(String id, long seen, long at, String key, long amount, Kind kind,
                         boolean excessIsIncome, List<Share> shares) implements Event {
        public Credit {
            check(id,seen,at); if (!NONE.equals(key)) token(key); positive(amount); Objects.requireNonNull(kind);
            shares = List.copyOf(shares);
            if ((kind == Kind.INCOME || kind == Kind.HELD) && !shares.isEmpty())
                throw new IllegalArgumentException("no allocation for ordinary or held credit");
            if (kind != Kind.REPAYMENT && excessIsIncome)
                throw new IllegalArgumentException("only verified repayment excess can be external");
        }
        boolean equivalent(Credit b) {
            return at == b.at && amount == b.amount && kind == b.kind &&
                    excessIsIncome == b.excessIsIncome && shares.equals(b.shares);
        }
    }
    /** Explicit classification update for an existing keyed credit (e.g. HELD to INCOME, REPAYMENT or REFUND). */
    public record ClassifyCredit(String id, long seen, String key, Kind kind,
                                 boolean excessIsIncome, List<Share> shares) implements Event {
        public ClassifyCredit {
            check(id,seen,seen); token(key); Objects.requireNonNull(kind);
            if (kind == Kind.HELD) throw new IllegalArgumentException("classification target cannot be HELD");
            shares = List.copyOf(shares);
            if (kind == Kind.INCOME && !shares.isEmpty())
                throw new IllegalArgumentException("no allocation for ordinary income credit");
            if (kind != Kind.REPAYMENT && excessIsIncome)
                throw new IllegalArgumentException("only verified repayment excess can be external");
        }
        boolean equivalent(ClassifyCredit b) {
            return kind == b.kind && excessIsIncome == b.excessIsIncome && shares.equals(b.shares);
        }
    }
    /** Reversal of a settled credit, economically effective at 'at'. */
    public record CancelCredit(String id, long seen, long at, String key) implements Event {
        public CancelCredit { check(id,seen,at); token(key); }
    }
    public record Tick(String id, long seen) implements Event {
        public Tick { check(id,seen,seen); }
    }

    public record Range(BigInteger low, BigInteger estimate, BigInteger high) {
        public Range {
            if (low.signum() < 0 || low.compareTo(estimate)>0 || estimate.compareTo(high)>0)
                throw new IllegalArgumentException("invalid range");
        }
        /** Guaranteed amount across the modeled worlds, conditional on the evidence. */
        public BigInteger confirmed() { return low; }
        public BigInteger unresolved() { return high.subtract(low); }
    }
    public record Period(long budget, Range spend, Range income, long budgetVersion) {
        public Period(long budget,Range spend,Range income) { this(budget,spend,income,budget==0?0:1); }
        /** Display only. Never use rounded percentages for alerts. */
        public Optional<java.math.BigDecimal> utilizationPercent(Channel channel) {
            if (budget==0) return Optional.empty();
            return Optional.of(new java.math.BigDecimal(range(channel).estimate()).movePointRight(2)
                    .divide(java.math.BigDecimal.valueOf(budget),2,java.math.RoundingMode.HALF_UP));
        }
        public Range range(Channel channel) { return channel == Channel.SPEND ? spend : income; }
    }
    /** Remaining balances keyed by a canonical observation ID, shares by credit and group. */
    public record Allocation(String group, long amount) {}
    public record Receipt(String key, long amount, List<Allocation> applied, long external, long held) {
        public Receipt { applied = List.copyOf(applied); }
    }
    public record Posting(String group, List<String> observations, long original, long outstanding) {
        public Posting { observations = List.copyOf(observations); }
    }
    public record Snapshot(long clock, Map<YearMonth,Period> periods, List<Posting> postings,
                           List<Receipt> receipts, Set<String> unresolved, Set<String> quarantine,
                           int worlds, boolean overflow) {
        public Snapshot {
            periods = Collections.unmodifiableMap(new TreeMap<>(periods));
            postings = List.copyOf(postings); receipts = List.copyOf(receipts);
            unresolved = Collections.unmodifiableSet(new TreeSet<>(unresolved));
            quarantine = Collections.unmodifiableSet(new TreeSet<>(quarantine));
        }
        public boolean safe() { return !overflow && quarantine.isEmpty(); }
        public Period period(YearMonth m) {
            var z = new Range(BigInteger.ZERO,BigInteger.ZERO,BigInteger.ZERO);
            return periods.getOrDefault(m,new Period(0,z,z));
        }
    }
    public record Notice(int number, Action action, long issued, YearMonth period, Channel channel,
                         int level, long budget, int corrects, long budgetVersion, boolean triggeredByUpdate) {
        public Notice(int number,Action action,long issued,YearMonth period,Channel channel,
                      int level,long budget,int corrects) {
            this(number,action,issued,period,channel,level,budget,corrects,1,false);
        }
    }
    /** A future policy receives this immutable prefix only. No truth or response generator. */
    public record Prefix(List<Event> events, Snapshot snapshot, List<Notice> history) {
        public Prefix { events=List.copyOf(events); history=List.copyOf(history); }
    }
    @FunctionalInterface public interface ReviewPolicy {
        Optional<String> chooseObservation(Prefix visible);
    }
    public static int level(BigInteger amount, long budget, Channel channel) {
        positive(budget);
        if (amount.signum()<0) throw new IllegalArgumentException("negative amount");
        var b=BigInteger.valueOf(budget);
        if (amount.compareTo(b)>=0) return 100;
        int threshold = channel == Channel.SPEND ? 80 : 50;
        return amount.multiply(BigInteger.valueOf(100)).compareTo(b.multiply(BigInteger.valueOf(threshold)))>=0
                ? threshold : 0;
    }
}
