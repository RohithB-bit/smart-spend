package selection;

import static ledger.Model.*;
import relevance.RelevanceModel.*;
import voi.VoiModel.*;
import static java.math.BigInteger.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Read-only joint world snapshot builder for exact small-case multi-candidate selection.
 *
 * <p>Mirrors the frozen ledger's exact structural semantics (references, ranks, restricted-growth
 * partitions, credit allocations, and component decomposition) using only the causally resolved
 * public {@link Prefix}, and exposes:
 * <ul>
 *   <li>Exact connected-component IDs for correlation and redundancy detection across all candidates.</li>
 *   <li>Exact joint world distribution {@code (spend, groupOf, weight)} across all components
 *       touching {@code targetPeriod}, capped at {@link #MAX_JOINT_WORLDS} for tractable exact
 *       passive-evidence conditioning.</li>
 * </ul>
 */
final class JointWorldSnapshot {
    static final int MAX_COMPONENT_WORLDS = 2048;
    static final int MAX_JOINT_WORLDS = 1024;
    static final int MAX_CHOICES = 80;

    record JointWorld(
            BigInteger spend,
            Map<String, Integer> groupOf,
            BigDecimal weight) {
        boolean truth(CandidateId id) {
            Integer a = groupOf.get(id.primaryId());
            return a != null && (id.kind() == CandidateKind.EXISTENCE
                    || a.equals(groupOf.get(id.secondaryId())));
        }

        /**
         * Canonical passive-evidence signature over a sorted list of revealed debit IDs:
         * {@code -1} for not posted, or canonical group index {@code 0, 1, ...} in first-seen order.
         */
        List<Integer> evidenceSignature(List<String> sortedRevealedDebits) {
            if (sortedRevealedDebits.isEmpty()) return List.of();
            List<Integer> sig = new ArrayList<>(sortedRevealedDebits.size());
            Map<Integer, Integer> remap = new HashMap<>();
            int nextIdx = 0;
            for (String id : sortedRevealedDebits) {
                Integer g = groupOf.get(id);
                if (g == null) {
                    sig.add(-1);
                } else {
                    Integer mapped = remap.get(g);
                    if (mapped == null) {
                        mapped = nextIdx++;
                        remap.put(g, mapped);
                    }
                    sig.add(mapped);
                }
            }
            return sig;
        }
    }

    record SnapshotResult(
            boolean valid,
            boolean jointLimitExceeded,
            Map<String, Integer> debitComponentId,
            Map<String, Long> debitObservedAt,
            Map<String, Long> debitAmountPaise,
            List<JointWorld> jointWorlds,
            BigInteger minSpend,
            BigInteger maxSpend) {}

    private record Claim(String ref, Rank rank, Status status) {}
    private record Unit(List<Debit> rows, boolean fixedId, boolean required, boolean preferPaid) {
        Debit first() { return rows.get(0); }
    }
    private static final class Group {
        final List<Debit> rows = new ArrayList<>();
        final long amount;
        final YearMonth period;
        Group(Unit u) {
            rows.addAll(u.rows());
            amount = u.first().amount();
            period = month(u.first().at());
        }
        boolean accepts(Unit u) {
            return !u.fixedId() && amount == u.first().amount() && period.equals(month(u.first().at()));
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
    private record CompWorld(BigInteger spend, Map<String, Integer> groupOf, int disagreements, int weakErrors) {}
    private record CompResult(boolean touches, boolean overflow, boolean conflicted,
                              List<String> targetDebits, List<CompWorld> worlds, BigDecimal[] weights) {}

    private JointWorldSnapshot() {}

    static SnapshotResult build(Prefix visible, YearMonth targetPeriod, VoiConfig config, boolean buildJointProduct) {
        Map<String, Debit> debits = new LinkedHashMap<>();
        Map<String, List<Claim>> claims = new LinkedHashMap<>();
        Map<String, Answer> answers = new LinkedHashMap<>();
        Map<String, Credit> credits = new LinkedHashMap<>();
        Map<String, ClassifyCredit> classifies = new LinkedHashMap<>();
        Map<String, Long> debitObservedAt = new LinkedHashMap<>();
        Map<String, Long> debitAmountPaise = new LinkedHashMap<>();
        Set<String> cancelled = new HashSet<>();
        boolean globalConflict = false;

        for (Event e : visible.events()) {
            if (e instanceof Debit d) {
                debits.put(d.id(), d);
                debitObservedAt.put(d.id(), d.seen());
                debitAmountPaise.put(d.id(), d.amount());
                claims.computeIfAbsent(d.id(), k -> new ArrayList<>())
                        .add(new Claim(d.reference(), d.rank(), d.status()));
            } else if (e instanceof Evidence ev) {
                if (debits.containsKey(ev.target())) {
                    claims.computeIfAbsent(ev.target(), k -> new ArrayList<>())
                            .add(new Claim(ev.reference(), ev.rank(), ev.status()));
                } else {
                    globalConflict = true;
                }
            } else if (e instanceof Answer a) {
                if (debits.containsKey(a.target()) && (NONE.equals(a.other()) || debits.containsKey(a.other()))) {
                    answers.put(answerKey(a.target(), a.other()), a);
                } else {
                    globalConflict = true;
                }
            } else if (e instanceof Credit c) {
                if (!NONE.equals(c.key())) {
                    Credit prev = credits.putIfAbsent(c.key(), c);
                    if (prev != null && !sameCredit(prev, c)) globalConflict = true;
                }
            } else if (e instanceof ClassifyCredit cl) {
                ClassifyCredit prev = classifies.putIfAbsent(cl.key(), cl);
                if (prev != null && !sameClassify(prev, cl)) globalConflict = true;
            } else if (e instanceof CancelCredit cc) {
                cancelled.add(cc.key());
            }
        }

        // Resolve effective credits
        List<Credit> activeCredits = new ArrayList<>();
        for (Credit c : credits.values()) {
            if (cancelled.contains(c.key())) continue;
            ClassifyCredit cl = classifies.get(c.key());
            if (cl != null) {
                if (c.kind() != Kind.HELD && (c.kind() != cl.kind()
                        || c.excessIsIncome() != cl.excessIsIncome()
                        || !c.shares().equals(cl.shares()))) {
                    globalConflict = true;
                } else {
                    activeCredits.add(new Credit(c.id(), c.seen(), c.at(), c.key(), c.amount(),
                            cl.kind(), cl.excessIsIncome(), cl.shares()));
                }
            } else {
                activeCredits.add(c);
            }
        }

        if (globalConflict) {
            return new SnapshotResult(false, false, Map.of(), debitObservedAt, debitAmountPaise,
                    List.of(), ZERO, ZERO);
        }

        // Build units (shared hard refs merge into one unit)
        Links links = new Links();
        Map<String, String> byHardRef = new HashMap<>();
        Map<String, Boolean> hasHardPost = new HashMap<>();
        Map<String, Boolean> hasHardFail = new HashMap<>();
        Map<String, Boolean> hasWeakPaid = new HashMap<>();
        Map<String, Boolean> hasHardRef = new HashMap<>();

        for (Debit d : debits.values()) {
            String bestHardRef = NONE;
            boolean hp = false, hf = false, wp = false;
            for (Claim cl : claims.getOrDefault(d.id(), List.of())) {
                boolean hard = cl.rank() != Rank.APP;
                if (hard && !NONE.equals(cl.ref())) {
                    if (!NONE.equals(bestHardRef) && !bestHardRef.equals(cl.ref())) {
                        return new SnapshotResult(false, false, Map.of(), debitObservedAt, debitAmountPaise,
                                List.of(), ZERO, ZERO);
                    }
                    bestHardRef = cl.ref();
                }
                if (hard && cl.status() == Status.POSTED) hp = true;
                if (hard && (cl.status() == Status.FAILED || cl.status() == Status.VOID)) hf = true;
                if (!hard && cl.status() == Status.POSTED) wp = true;
            }
            if (hp && hf) {
                return new SnapshotResult(false, false, Map.of(), debitObservedAt, debitAmountPaise,
                        List.of(), ZERO, ZERO);
            }
            hasHardPost.put(d.id(), hp);
            hasHardFail.put(d.id(), hf);
            hasWeakPaid.put(d.id(), wp);
            hasHardRef.put(d.id(), !NONE.equals(bestHardRef));
            if (!NONE.equals(bestHardRef)) {
                String prev = byHardRef.putIfAbsent(bestHardRef, d.id());
                if (prev != null) {
                    Debit other = debits.get(prev);
                    if (other.amount() != d.amount() || !month(other.at()).equals(month(d.at()))) {
                        return new SnapshotResult(false, false, Map.of(), debitObservedAt, debitAmountPaise,
                                List.of(), ZERO, ZERO);
                    }
                    links.join(prev, d.id());
                }
            }
        }

        // Group debits into units
        Map<String, List<Debit>> unitBuckets = new LinkedHashMap<>();
        for (Debit d : debits.values()) {
            unitBuckets.computeIfAbsent(links.root(d.id()), k -> new ArrayList<>()).add(d);
        }
        List<Unit> units = new ArrayList<>();
        Map<String, Integer> debitToUnit = new HashMap<>();
        for (List<Debit> rows : unitBuckets.values()) {
            boolean fixed = false, req = false, fail = false, pref = false;
            for (Debit d : rows) {
                if (hasHardRef.get(d.id())) fixed = true;
                if (hasHardPost.get(d.id())) req = true;
                if (hasHardFail.get(d.id())) fail = true;
                if (hasWeakPaid.get(d.id())) pref = true;
            }
            if (req && fail) {
                return new SnapshotResult(false, false, Map.of(), debitObservedAt, debitAmountPaise,
                        List.of(), ZERO, ZERO);
            }
            if (fail) continue; // hard failed unit cannot post
            int idx = units.size();
            units.add(new Unit(rows, fixed, req, pref));
            for (Debit d : rows) debitToUnit.put(d.id(), idx);
        }

        // Connect units into independent components:
        // 1. Same amount + same month anonymous units can merge -> same component
        // 2. Credit allocations linking debits -> same component
        // 3. Pair answers linking debits -> same component
        Links compLinks = new Links();
        Map<String, String> anonBucket = new HashMap<>();
        for (int i = 0; i < units.size(); i++) {
            Unit u = units.get(i);
            String uKey = "U" + i;
            if (!u.fixedId()) {
                String ak = u.first().amount() + "|" + month(u.first().at());
                String prev = anonBucket.putIfAbsent(ak, uKey);
                if (prev != null) compLinks.join(prev, uKey);
            }
        }
        for (Credit c : activeCredits) {
            if (c.shares().isEmpty()) continue;
            String firstU = null;
            for (Share sh : c.shares()) {
                Integer ui = debitToUnit.get(sh.debitId());
                if (ui == null) continue;
                String uk = "U" + ui;
                if (firstU == null) firstU = uk;
                else compLinks.join(firstU, uk);
            }
        }
        for (Answer a : answers.values()) {
            if (!NONE.equals(a.other())) {
                Integer u1 = debitToUnit.get(a.target());
                Integer u2 = debitToUnit.get(a.other());
                if (u1 != null && u2 != null) compLinks.join("U" + u1, "U" + u2);
            }
        }

        Map<String, List<Integer>> compUnitIndices = new LinkedHashMap<>();
        for (int i = 0; i < units.size(); i++) {
            compUnitIndices.computeIfAbsent(compLinks.root("U" + i), k -> new ArrayList<>()).add(i);
        }

        Map<String, Integer> debitComponentId = new LinkedHashMap<>();
        int nextCompId = 0;
        List<CompResult> targetComps = new ArrayList<>();

        for (List<Integer> uIdxs : compUnitIndices.values()) {
            int cid = nextCompId++;
            List<Unit> cUnits = new ArrayList<>();
            Set<String> cDebitIds = new HashSet<>();
            List<String> targetDebits = new ArrayList<>();
            for (int ui : uIdxs) {
                Unit u = units.get(ui);
                cUnits.add(u);
                for (Debit d : u.rows()) {
                    debitComponentId.put(d.id(), cid);
                    cDebitIds.add(d.id());
                    if (month(d.at()).equals(targetPeriod)) targetDebits.add(d.id());
                }
            }
            if (!buildJointProduct || targetDebits.isEmpty()) continue;

            List<Credit> cCredits = new ArrayList<>();
            for (Credit c : activeCredits) {
                boolean touches = false;
                for (Share sh : c.shares()) {
                    if (cDebitIds.contains(sh.debitId())) {
                        touches = true;
                        break;
                    }
                }
                if (touches) cCredits.add(c);
            }

            CompResult cr = enumerateComponent(cUnits, cCredits, answers, targetPeriod, config, targetDebits);
            if (cr.overflow() || cr.conflicted() || cr.worlds().isEmpty()) {
                return new SnapshotResult(false, cr.overflow(), debitComponentId, debitObservedAt, debitAmountPaise,
                        List.of(), ZERO, ZERO);
            }
            targetComps.add(cr);
        }

        if (!buildJointProduct) {
            return new SnapshotResult(true, false, debitComponentId, debitObservedAt, debitAmountPaise,
                    List.of(), ZERO, ZERO);
        }

        // Cartesian product across target components (capped at MAX_JOINT_WORLDS)
        List<JointWorld> joint = new ArrayList<>();
        joint.add(new JointWorld(ZERO, Map.of(), BigDecimal.ONE));
        int groupOffset = 0;

        for (CompResult cr : targetComps) {
            if ((long) joint.size() * cr.worlds().size() > MAX_JOINT_WORLDS) {
                return new SnapshotResult(false, true, debitComponentId, debitObservedAt, debitAmountPaise,
                        List.of(), ZERO, ZERO);
            }
            List<JointWorld> next = new ArrayList<>(joint.size() * cr.worlds().size());
            int maxLocalGroup = 0;
            for (CompWorld cw : cr.worlds()) {
                for (int g : cw.groupOf().values()) {
                    if (g + 1 > maxLocalGroup) maxLocalGroup = g + 1;
                }
            }
            for (JointWorld jw : joint) {
                for (int i = 0; i < cr.worlds().size(); i++) {
                    CompWorld cw = cr.worlds().get(i);
                    BigDecimal w = jw.weight().multiply(cr.weights()[i]);
                    Map<String, Integer> merged = new HashMap<>(jw.groupOf().size() + cw.groupOf().size());
                    merged.putAll(jw.groupOf());
                    for (var e : cw.groupOf().entrySet()) {
                        merged.put(e.getKey(), e.getValue() + groupOffset);
                    }
                    next.add(new JointWorld(jw.spend().add(cw.spend()), Collections.unmodifiableMap(merged), w));
                }
            }
            groupOffset += Math.max(1, maxLocalGroup);
            joint = next;
        }

        BigInteger minS = null, maxS = null;
        for (JointWorld jw : joint) {
            minS = minS == null ? jw.spend() : minS.min(jw.spend());
            maxS = maxS == null ? jw.spend() : maxS.max(jw.spend());
        }
        if (minS == null) { minS = ZERO; maxS = ZERO; }

        return new SnapshotResult(true, false, debitComponentId, debitObservedAt, debitAmountPaise,
                Collections.unmodifiableList(joint), minS, maxS);
    }

    private static CompResult enumerateComponent(
            List<Unit> units,
            List<Credit> credits,
            Map<String, Answer> answers,
            YearMonth targetPeriod,
            VoiConfig config,
            List<String> targetDebits) {
        List<CompWorld> worlds = new ArrayList<>();
        boolean[] overflow = {false};
        List<Group> groups = new ArrayList<>();
        dfs(0, units, groups, credits, answers, targetPeriod, worlds, overflow);
        if (overflow[0]) {
            return new CompResult(true, true, false, targetDebits, List.of(), new BigDecimal[0]);
        }
        if (worlds.isEmpty()) {
            return new CompResult(true, false, true, targetDebits, List.of(), new BigDecimal[0]);
        }
        BigDecimal[] weights = new BigDecimal[worlds.size()];
        if (config.priorKind() == PriorKind.UNIFORM) {
            Arrays.fill(weights, BigDecimal.ONE);
        } else {
            BigDecimal least = null;
            for (int i = 0; i < worlds.size(); i++) {
                CompWorld w = worlds.get(i);
                weights[i] = BigDecimal.valueOf(config.weakErrorPenalty()).multiply(BigDecimal.valueOf(w.weakErrors()))
                        .add(BigDecimal.valueOf(config.answerDisagreementPenalty()).multiply(BigDecimal.valueOf(w.disagreements())));
                least = least == null ? weights[i] : least.min(weights[i]);
            }
            for (int i = 0; i < worlds.size(); i++) {
                double rel = weights[i].subtract(least).doubleValue();
                if (rel > 700.0) {
                    return new CompResult(true, false, true, targetDebits, List.of(), new BigDecimal[0]);
                }
                weights[i] = BigDecimal.valueOf(StrictMath.exp(-rel));
            }
        }
        return new CompResult(true, false, false, targetDebits, worlds, weights);
    }

    private static void dfs(
            int idx,
            List<Unit> units,
            List<Group> groups,
            List<Credit> credits,
            Map<String, Answer> answers,
            YearMonth targetPeriod,
            List<CompWorld> out,
            boolean[] overflow) {
        if (overflow[0]) return;
        if (idx == units.size()) {
            if (out.size() >= MAX_COMPONENT_WORLDS) {
                overflow[0] = true;
                return;
            }
            evaluateWorld(units, groups, credits, answers, targetPeriod, out);
            return;
        }
        Unit u = units.get(idx);
        // Option 1: omit (if not required)
        if (!u.required()) {
            dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
            if (overflow[0]) return;
        }
        // Option 2: merge into an existing compatible group
        for (Group g : groups) {
            if (g.accepts(u)) {
                int before = g.rows.size();
                g.rows.addAll(u.rows());
                dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
                g.rows.subList(before, g.rows.size()).clear();
                if (overflow[0]) return;
            }
        }
        // Option 3: start a new group
        Group fresh = new Group(u);
        groups.add(fresh);
        dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
        groups.remove(groups.size() - 1);
    }

    private static void evaluateWorld(
            List<Unit> units,
            List<Group> groups,
            List<Credit> credits,
            Map<String, Answer> answers,
            YearMonth targetPeriod,
            List<CompWorld> out) {
        Map<String, Integer> groupOf = new HashMap<>();
        long[] outstanding = new long[groups.size()];
        for (int gi = 0; gi < groups.size(); gi++) {
            Group g = groups.get(gi);
            outstanding[gi] = g.amount;
            for (Debit d : g.rows) groupOf.put(d.id(), gi);
        }

        // Apply credits
        for (Credit c : credits) {
            if (c.kind() == Kind.HELD || c.kind() == Kind.INCOME) continue;
            long rem = c.amount();
            for (Share sh : c.shares()) {
                Integer gi = groupOf.get(sh.debitId());
                if (gi == null) continue;
                long take = Math.min(rem, Math.min(sh.max(), outstanding[gi]));
                outstanding[gi] -= take;
                rem -= take;
            }
        }

        BigInteger spend = ZERO;
        for (int gi = 0; gi < groups.size(); gi++) {
            if (groups.get(gi).period.equals(targetPeriod)) {
                spend = spend.add(BigInteger.valueOf(outstanding[gi]));
            }
        }

        // Weak errors & answer disagreements
        int weakErrors = 0;
        for (Unit u : units) {
            boolean posted = groupOf.containsKey(u.first().id());
            if (u.preferPaid() && !posted) weakErrors++;
        }
        int disagreements = 0;
        for (Answer a : answers.values()) {
            Integer g1 = groupOf.get(a.target());
            boolean p1 = g1 != null;
            if (NONE.equals(a.other())) {
                if (a.kind() == AnswerKind.PAID && !p1) disagreements++;
                else if (a.kind() == AnswerKind.NOT_PAID && p1) disagreements++;
            } else {
                Integer g2 = groupOf.get(a.other());
                if (g1 != null && g2 != null) {
                    boolean same = g1.equals(g2);
                    if (a.kind() == AnswerKind.SAME && !same) disagreements++;
                    else if (a.kind() == AnswerKind.DISTINCT && same) disagreements++;
                }
            }
        }
        out.add(new CompWorld(spend, Collections.unmodifiableMap(groupOf), disagreements, weakErrors));
    }

    private static String answerKey(String target, String other) {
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
}
