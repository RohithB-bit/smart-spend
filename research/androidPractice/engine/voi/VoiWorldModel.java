package voi;

import static ledger.Model.*;
import voi.VoiModel.*;
import static java.math.BigInteger.*;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Read-only component world enumerator and prior-weight builder for VoI scoring.
 * Mirrors the frozen ledger's exact structural semantics without modifying {@code src/ledger}
 * or {@code src/relevance}.
 */
final class VoiWorldModel {
    static final int MAX_WORLDS = 2048;
    static final int MAX_CHOICES = 80;

    record WeightedWorld(
            BigInteger spend,
            Set<String> postedDebits,
            Map<String, Integer> groupOf,
            int disagreements,
            int weakErrors,
            int postingsCount,
            double priorProb) {
        boolean betterThan(WeightedWorld other, int dExtra, int otherDExtra) {
            if (other == null) return true;
            int d1 = disagreements + dExtra, d2 = other.disagreements + otherDExtra;
            if (d1 != d2) return d1 < d2;
            if (weakErrors != other.weakErrors) return weakErrors < other.weakErrors;
            return postingsCount < other.postingsCount;
        }
    }

    record ComponentWorlds(
            boolean touchesTargetPeriod,
            boolean overflow,
            boolean conflicted,
            List<String> targetPeriodDebitIds,
            List<WeightedWorld> worlds,
            BigInteger minSpend,
            BigInteger baselineEstimate,
            Map<String, Answer> answers) {}

    private record Claim(String ref, Rank rank, Status status) {}
    private record Unit(List<Debit> rows, boolean fixedId, boolean required, boolean preferPaid) {
        Debit first() { return rows.get(0); }
    }
    private static final class Group {
        final List<Debit> rows = new ArrayList<>();
        final long amount;
        final YearMonth period;
        Group(Unit unit) {
            rows.addAll(unit.rows()); amount = unit.first().amount(); period = month(unit.first().at());
        }
        boolean accepts(Unit unit) {
            return !unit.fixedId() && amount == unit.first().amount() && period.equals(month(unit.first().at()));
        }
    }
    private static final class Links {
        private final Map<String, String> parents = new HashMap<>();
        String root(String id) {
            String x = id;
            while (parents.containsKey(x)) x = parents.get(x);
            if (!x.equals(id)) parents.put(id, x);
            return x;
        }
        void join(String a, String b) {
            String x = root(a), y = root(b);
            if (!x.equals(y)) parents.put(y, x);
        }
    }

    private VoiWorldModel() {}

    static String answerKey(String target, String other) {
        if (!NONE.equals(other) && target.compareTo(other) > 0) return other + "/" + target;
        return target + "/" + other;
    }

    private static boolean sameCredit(Credit a, Credit b) {
        return a.at() == b.at() && a.amount() == b.amount() && a.kind() == b.kind()
                && a.excessIsIncome() == b.excessIsIncome() && a.shares().equals(b.shares());
    }

    private static boolean sameClassify(ClassifyCredit a, ClassifyCredit b) {
        return a.kind() == b.kind() && a.excessIsIncome() == b.excessIsIncome()
                && a.shares().equals(b.shares());
    }

    static List<ComponentWorlds> buildComponents(Prefix visible, YearMonth targetPeriod, VoiConfig config) {
        long cutoff = visible.snapshot().clock();
        List<Event> input = visible.events();

        Map<String, Event> unique = new TreeMap<>();
        Set<String> collisions = new TreeSet<>();
        for (Event e : input) {
            Event old = unique.putIfAbsent(e.id(), e);
            if (old != null && !old.equals(e)) collisions.add(e.id());
        }
        Set<String> conflicts = new TreeSet<>();
        for (Event e : input)
            if (collisions.contains(e.id()) && !(e instanceof BudgetEntry))
                conflicts.add("event:" + e.id());
        for (String id : collisions) unique.remove(id);

        SortedMap<String, Debit> debits = new TreeMap<>();
        Map<String, List<Claim>> claims = new TreeMap<>();
        SortedMap<String, Credit> cash = new TreeMap<>();
        Map<String, ClassifyCredit> classifications = new TreeMap<>();
        Map<String, List<Credit>> creditVariants = new TreeMap<>();
        Map<String, List<ClassifyCredit>> classifyVariants = new TreeMap<>();
        Map<String, Long> cancelled = new TreeMap<>();
        Map<String, Answer> answers = new TreeMap<>();

        for (Event e : unique.values()) {
            if (e instanceof Debit d && d.at() <= cutoff) {
                debits.put(d.id(), d);
                claims.computeIfAbsent(d.id(), k -> new ArrayList<>())
                        .add(new Claim(d.reference(), d.rank(), d.status()));
            } else if (e instanceof Evidence f) {
                claims.computeIfAbsent(f.target(), k -> new ArrayList<>())
                        .add(new Claim(f.reference(), f.rank(), f.status()));
            } else if (e instanceof Answer a) {
                answers.merge(answerKey(a.target(), a.other()), a, (x, y) -> x.seen() > y.seen() ? x : y);
            } else if (e instanceof Credit c && c.at() <= cutoff) {
                if (NONE.equals(c.key())) continue;
                creditVariants.computeIfAbsent(c.key(), k -> new ArrayList<>()).add(c);
                Credit prev = cash.putIfAbsent(c.key(), c);
                if (prev != null && !sameCredit(prev, c)) conflicts.add("credit:" + c.key());
            } else if (e instanceof ClassifyCredit r) {
                classifyVariants.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(r);
                ClassifyCredit prev = classifications.putIfAbsent(r.key(), r);
                if (prev != null && !sameClassify(prev, r)) conflicts.add("credit:" + r.key());
            } else if (e instanceof CancelCredit r && r.at() <= cutoff) {
                Long at = cancelled.putIfAbsent(r.key(), r.at());
                if (at != null && at != r.at()) conflicts.add("cancel:" + r.key());
            }
        }
        for (var entry : classifications.entrySet()) {
            String key = entry.getKey(); ClassifyCredit r = entry.getValue();
            if (conflicts.contains("credit:" + key)) continue;
            Credit base = cash.get(key);
            if (base == null) continue;
            if (base.kind() == Kind.HELD) {
                cash.put(key, new Credit(base.id(), base.seen(), base.at(), base.key(), base.amount(),
                        r.kind(), r.excessIsIncome(), r.shares()));
            } else if (base.kind() != r.kind() || base.excessIsIncome() != r.excessIsIncome()
                    || !base.shares().equals(r.shares())) {
                conflicts.add("credit:" + key);
            }
        }
        for (String key : cancelled.keySet()) {
            if (cash.containsKey(key) && cancelled.get(key) < cash.get(key).at())
                conflicts.add("cancel:" + key);
        }
        List<Credit> credits = new ArrayList<>();
        for (Credit c : cash.values()) {
            if (conflicts.contains("credit:" + c.key()) || cancelled.containsKey(c.key())) continue;
            credits.add(c);
            for (Share s : c.shares()) {
                Debit d = debits.get(s.debitId());
                if (d != null && d.at() > c.at()) conflicts.add("chronology:" + c.key());
            }
        }
        credits.sort(Comparator.comparingLong(Credit::at).thenComparing(Credit::key));

        Map<String, List<Debit>> buckets = new TreeMap<>();
        for (Debit d : debits.values()) {
            String ref = reference(d, claims, conflicts);
            String key = NONE.equals(ref) ? "U:" + d.id() : "R:" + ref;
            buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(d);
        }
        List<Group> fixedGroups = new ArrayList<>();
        List<Unit> allChoices = new ArrayList<>();
        for (var entry : buckets.entrySet()) {
            List<Debit> rows = entry.getValue();
            Debit first = rows.get(0);
            boolean identified = entry.getKey().startsWith("R:");
            if (rows.stream().anyMatch(d -> d.amount() != first.amount()
                    || !month(d.at()).equals(month(first.at())))) {
                conflicts.add("fields:" + entry.getKey());
                continue;
            }
            Rank top = Rank.APP;
            Set<Status> states = EnumSet.noneOf(Status.class);
            for (Debit d : rows) for (Claim c : claims.get(d.id())) {
                if (c.status() == Status.UNKNOWN || c.rank().compareTo(top) < 0) continue;
                if (c.rank() != top) { top = c.rank(); states.clear(); }
                states.add(c.status());
            }
            boolean strong = top != Rank.APP, posted = states.contains(Status.POSTED);
            boolean negative = states.contains(Status.FAILED) || states.contains(Status.VOID);
            if (strong && posted && negative) {
                conflicts.add("status:" + entry.getKey());
                continue;
            }
            if (strong && negative) continue;
            Unit unit = new Unit(rows, identified, strong && posted, posted && !negative);
            if (unit.required() && identified) fixedGroups.add(new Group(unit));
            else allChoices.add(unit);
        }
        allChoices.sort(Comparator.comparing(Unit::fixedId).reversed().thenComparing(u -> u.first().id()));

        Links links = new Links();
        for (Debit d : debits.values())
            links.join(d.id(), month(d.at()) + ":" + d.amount());
        for (Credit c : credits) for (Share s : c.shares())
            if (debits.containsKey(s.debitId())) links.join("credit:" + c.key(), s.debitId());
        for (String flag : conflicts) {
            if (!flag.startsWith("credit:")) continue;
            String key = flag.substring("credit:".length());
            for (Credit c : creditVariants.getOrDefault(key, List.of()))
                for (Share s : c.shares())
                    if (debits.containsKey(s.debitId())) links.join(flag, s.debitId());
            for (ClassifyCredit r : classifyVariants.getOrDefault(key, List.of()))
                for (Share s : r.shares())
                    if (debits.containsKey(s.debitId())) links.join(flag, s.debitId());
        }
        for (Answer a : answers.values())
            if (debits.containsKey(a.target()) && debits.containsKey(a.other()))
                links.join(a.target(), a.other());

        Map<String, Builder> parts = new TreeMap<>();
        java.util.function.Function<String, Builder> part = id ->
                parts.computeIfAbsent(links.root(id), k -> new Builder(targetPeriod, config));
        for (Debit d : debits.values()) {
            Builder b = part.apply(d.id());
            b.debits.put(d.id(), d);
            if (month(d.at()).equals(targetPeriod)) {
                b.touchesTargetPeriod = true;
                b.targetPeriodDebitIds.add(d.id());
            }
        }
        for (Credit c : credits) {
            Builder b = part.apply("credit:" + c.key());
            b.credits.add(c);
            if (month(c.at()).equals(targetPeriod)) b.touchesTargetPeriod = true;
        }
        for (String flag : conflicts) {
            if (!flag.startsWith("credit:")) continue;
            String key = flag.substring("credit:".length());
            Builder b = part.apply(flag);
            b.conflicted = true;
            for (Credit c : creditVariants.getOrDefault(key, List.of()))
                if (month(c.at()).equals(targetPeriod)) b.touchesTargetPeriod = true;
        }
        for (Group g : fixedGroups) part.apply(g.rows.get(0).id()).groups.add(g);
        for (Unit u : allChoices) part.apply(u.first().id()).choices.add(u);
        answers.forEach((key, a) -> {
            if (debits.containsKey(a.target())) part.apply(a.target()).answers.put(key, a);
        });

        List<ComponentWorlds> out = new ArrayList<>();
        for (Builder b : parts.values()) {
            ComponentWorlds cw = b.build();
            if (cw.touchesTargetPeriod()) out.add(cw);
        }
        return out;
    }

    /**
     * Exact discrete convolution of spend distributions across all components except {@code excludeIndex}.
     * Returns null if support exceeds {@link #MAX_WORLDS}.
     */
    static Map<BigInteger, Double> convolveOtherSpends(List<ComponentWorlds> comps, int excludeIndex) {
        Map<BigInteger, Double> dist = new TreeMap<>();
        dist.put(ZERO, 1.0);
        for (int i = 0; i < comps.size(); i++) {
            if (i == excludeIndex) continue;
            ComponentWorlds cw = comps.get(i);
            Map<BigInteger, Double> compDist = new TreeMap<>();
            for (WeightedWorld w : cw.worlds())
                compDist.merge(w.spend(), w.priorProb(), Double::sum);
            if (compDist.isEmpty()) continue;
            Map<BigInteger, Double> next = new TreeMap<>();
            for (var e1 : dist.entrySet()) {
                for (var e2 : compDist.entrySet()) {
                    next.merge(e1.getKey().add(e2.getKey()), e1.getValue() * e2.getValue(), Double::sum);
                    if (next.size() > MAX_WORLDS) return null;
                }
            }
            dist = next;
        }
        return dist;
    }

    private static String reference(Debit d, Map<String, List<Claim>> claims, Set<String> conflicts) {
        for (Rank r : List.of(Rank.VERIFIED, Rank.BANK)) {
            Set<String> ids = new TreeSet<>();
            for (Claim c : claims.get(d.id())) if (c.rank() == r && !NONE.equals(c.ref())) ids.add(c.ref());
            if (ids.size() > 1) { conflicts.add("identity:" + d.id()); return NONE; }
            if (ids.size() == 1) return ids.iterator().next();
        }
        return NONE;
    }

    private static final class Builder {
        final YearMonth targetPeriod;
        final VoiConfig config;
        final SortedMap<String, Debit> debits = new TreeMap<>();
        final List<Credit> credits = new ArrayList<>();
        final List<Group> groups = new ArrayList<>();
        final List<Unit> choices = new ArrayList<>();
        final Map<String, Answer> answers = new TreeMap<>();
        final List<String> targetPeriodDebitIds = new ArrayList<>();
        final List<RawWorld> raw = new ArrayList<>();
        boolean touchesTargetPeriod;
        boolean conflicted;
        boolean overflow;

        private record RawWorld(BigInteger spend, Set<String> posted, Map<String, Integer> groupOf,
                                int disagreements, int weakErrors, int postingsCount) {}

        Builder(YearMonth targetPeriod, VoiConfig config) {
            this.targetPeriod = targetPeriod;
            this.config = config;
        }

        ComponentWorlds build() {
            if (!touchesTargetPeriod) {
                return new ComponentWorlds(false, false, conflicted, List.of(), List.of(), ZERO, ZERO, Map.of());
            }
            if (conflicted || choices.size() > MAX_CHOICES) {
                return new ComponentWorlds(true, !conflicted, conflicted, List.copyOf(targetPeriodDebitIds),
                        List.of(), ZERO, ZERO, Map.copyOf(answers));
            }
            walk(0, 0);
            if (overflow) {
                return new ComponentWorlds(true, true, false, List.copyOf(targetPeriodDebitIds),
                        List.of(), ZERO, ZERO, Map.copyOf(answers));
            }
            double[] weights = new double[raw.size()];
            double sumW = 0.0;
            for (int i = 0; i < raw.size(); i++) {
                RawWorld rw = raw.get(i);
                double w = config.priorKind() == PriorKind.UNIFORM ? 1.0
                        : Math.exp(-config.weakErrorPenalty() * rw.weakErrors()
                                - config.answerDisagreementPenalty() * rw.disagreements());
                weights[i] = w;
                sumW += w;
            }
            List<WeightedWorld> weighted = new ArrayList<>(raw.size());
            BigInteger min = null;
            WeightedWorld best = null;
            for (int i = 0; i < raw.size(); i++) {
                RawWorld rw = raw.get(i);
                double prob = sumW > 0.0 ? weights[i] / sumW : 1.0 / raw.size();
                WeightedWorld ww = new WeightedWorld(rw.spend(), rw.posted(), rw.groupOf(),
                        rw.disagreements(), rw.weakErrors(), rw.postingsCount(), prob);
                weighted.add(ww);
                min = min == null ? ww.spend() : min.min(ww.spend());
                if (ww.betterThan(best, 0, 0)) best = ww;
            }
            return new ComponentWorlds(true, false, false, List.copyOf(targetPeriodDebitIds),
                    List.copyOf(weighted), min == null ? ZERO : min,
                    best == null ? ZERO : best.spend(), Map.copyOf(answers));
        }

        private void walk(int index, int weakErrors) {
            if (overflow) return;
            if (index == choices.size()) {
                if (raw.size() == MAX_WORLDS) { overflow = true; return; }
                evaluate(weakErrors);
                return;
            }
            Unit unit = choices.get(index);
            if (!unit.required()) walk(index + 1, weakErrors + (unit.preferPaid() ? 1 : 0));
            if (overflow) return;
            int errors = weakErrors + (unit.preferPaid() ? 0 : 1);
            for (int i = 0; i < groups.size(); i++) {
                Group g = groups.get(i);
                if (!g.accepts(unit)) continue;
                int old = g.rows.size();
                g.rows.addAll(unit.rows());
                walk(index + 1, errors);
                g.rows.subList(old, g.rows.size()).clear();
                if (overflow) return;
            }
            groups.add(new Group(unit));
            walk(index + 1, errors);
            groups.remove(groups.size() - 1);
        }

        private void evaluate(int weakErrors) {
            Map<String, Integer> owner = new HashMap<>();
            long[] balance = new long[groups.size()];
            for (int i = 0; i < groups.size(); i++) {
                Group g = groups.get(i);
                balance[i] = g.amount;
                for (Debit d : g.rows) owner.put(d.id(), i);
            }
            for (Credit c : credits) {
                long left = c.amount();
                for (Share share : c.shares()) {
                    if (left == 0) break;
                    Integer idx = owner.get(share.debitId());
                    long cap = Math.min(left, share.max());
                    if (idx == null || debits.get(share.debitId()).at() > c.at()) {
                        left -= cap;
                        continue;
                    }
                    long x = Math.min(cap, balance[idx]);
                    if (x > 0) {
                        balance[idx] -= x;
                        left -= x;
                    }
                }
            }
            BigInteger spend = ZERO;
            for (int i = 0; i < groups.size(); i++)
                if (groups.get(i).period.equals(targetPeriod))
                    spend = spend.add(valueOf(balance[i]));
            int errors = 0;
            for (Answer a : answers.values()) {
                if (!debits.containsKey(a.target())
                        || (!NONE.equals(a.other()) && !debits.containsKey(a.other()))) continue;
                Integer i = owner.get(a.target()), j = owner.get(a.other());
                boolean agrees = switch (a.kind()) {
                    case PAID -> i != null;
                    case NOT_PAID -> i == null;
                    case SAME -> i != null && i.equals(j);
                    case DISTINCT -> i != null && j != null && !i.equals(j);
                    case UNSURE -> true;
                };
                if (!agrees) errors++;
            }
            raw.add(new RawWorld(spend, Set.copyOf(owner.keySet()), Map.copyOf(owner),
                    errors, weakErrors, groups.size()));
        }
    }
}
