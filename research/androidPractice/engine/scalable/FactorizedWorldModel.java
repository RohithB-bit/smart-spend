package scalable;

import static ledger.Model.*;
import static java.math.BigInteger.*;
import relevance.RelevanceModel.*;
import voi.VoiModel.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/**
 * Component-factorized read-only world model for {@code src/scalable/}.
 *
 * <p>Mirrors the frozen ledger's exact structural semantics (hard/weak references,
 * restricted-growth partitions, credit allocations, prior answers, and connected-component
 * decomposition) while <b>never constructing the joint Cartesian product</b>
 * $\prod_{c=1}^{C} |W_c|$.
 *
 * <p>Mathematical invariant: because every candidate (both {@code EXISTENCE} and
 * {@code DUPLICATE_PAIR}) lies inside a single connected component and debits in distinct
 * components can never merge into the same group, conditioning on any combination of
 * student replies and passive-evidence arrivals preserves exact factorization across
 * components:
 * $$P(W_1, \dots, W_C \mid \mathcal{H}) = \prod_{c=1}^{C} P_c(W_c \mid \mathcal{H}_c).$$
 * Only the terminal objective (L1 median spend risk or 80%/100% threshold classification
 * risk) couples components through total spend $S = \sum_{c=1}^{C} S_c$.
 */
public final class FactorizedWorldModel {
    static final int MAX_COMPONENT_WORLDS = 2048;

    /** Single local world within one connected component. */
    public record LocalWorld(
            BigInteger spend,
            Map<String, Integer> groupOf,
            int disagreements,
            int weakErrors) {

        public boolean truth(CandidateId id) {
            Integer a = groupOf.get(id.primaryId());
            return a != null && (id.kind() == CandidateKind.EXISTENCE
                    || a.equals(groupOf.get(id.secondaryId())));
        }

        /** Canonical passive-evidence signature over a sorted subset of debits in this component. */
        public List<Integer> evidenceSignature(List<String> sortedDebitsInComp) {
            if (sortedDebitsInComp.isEmpty()) return List.of();
            List<Integer> sig = new ArrayList<>(sortedDebitsInComp.size());
            Map<Integer, Integer> remap = new HashMap<>();
            int nextIdx = 0;
            for (String id : sortedDebitsInComp) {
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

    /** Exact enumerated connected component touching the target period. */
    public record Component(
            int index,
            Set<String> debitIds,
            List<LocalWorld> worlds,
            double[] priorProbs,
            BigInteger[] spends,
            BigInteger minSpend,
            BigInteger maxSpend) {

        public int size() {
            return worlds.size();
        }
    }

    /**
     * Exact component-factorized posterior belief state $b = (P_1, \dots, P_C)$.
     *
     * <p>Updating component $c$ copies only the outer array of references ($O(C)$) and
     * replaces $P_c$ ($O(|W_c|)$), leaving all unaffected components shared immutably.
     */
    public static final class FactorizedBelief {
        private final double[][] compProbs;
        private int cachedHash;
        private boolean hashComputed;

        FactorizedBelief(double[][] compProbs) {
            this.compProbs = compProbs;
        }

        public int componentCount() {
            return compProbs.length;
        }

        public double[] probs(int compIdx) {
            return compProbs[compIdx];
        }

        /** Returns a new belief with component {@code compIdx} replaced by {@code newProbs}. */
        public FactorizedBelief withComponent(int compIdx, double[] newProbs) {
            double[][] copy = compProbs.clone();
            copy[compIdx] = newProbs;
            return new FactorizedBelief(copy);
        }

        /** Returns a new belief with multiple components updated simultaneously. */
        public FactorizedBelief withComponents(Map<Integer, double[]> updates) {
            if (updates.isEmpty()) return this;
            double[][] copy = compProbs.clone();
            for (var e : updates.entrySet()) {
                copy[e.getKey()] = e.getValue();
            }
            return new FactorizedBelief(copy);
        }

        @Override
        public int hashCode() {
            if (!hashComputed) {
                int h = 1;
                for (double[] cp : compProbs) {
                    h = 31 * h + Arrays.hashCode(cp);
                }
                cachedHash = h;
                hashComputed = true;
            }
            return cachedHash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof FactorizedBelief other)) return false;
            if (compProbs.length != other.compProbs.length) return false;
            if (hashComputed && other.hashComputed && cachedHash != other.cachedHash) return false;
            for (int c = 0; c < compProbs.length; c++) {
                if (compProbs[c] != other.compProbs[c] && !Arrays.equals(compProbs[c], other.compProbs[c])) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Result of building the factorized world model from a causally resolved prefix. */
    public record ModelResult(
            boolean valid,
            boolean componentOverflow,
            String reason,
            Map<String, Long> debitObservedAt,
            List<Component> components,
            Map<String, Integer> debitToComponent,
            FactorizedBelief priorBelief,
            BigInteger exactJointWorldCount,
            BigInteger minSpend,
            BigInteger maxSpend) {}

    /** Bounded-support discrete spend distribution for computing terminal Bayes risk. */
    public record SpendDistribution(
            BigInteger[] sortedSpends,
            double[] probs,
            boolean sampled) {}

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

    private FactorizedWorldModel() {}

    /**
     * Reconstructs exact connected components from {@code visible} without ever forming
     * the joint Cartesian product across components.
     */
    public static ModelResult build(Prefix visible, YearMonth targetPeriod, VoiConfig config) {
        Map<String, Debit> debits = new LinkedHashMap<>();
        Map<String, List<Claim>> claims = new LinkedHashMap<>();
        Map<String, Answer> answers = new LinkedHashMap<>();
        Map<String, Credit> credits = new LinkedHashMap<>();
        Map<String, ClassifyCredit> classifies = new LinkedHashMap<>();
        Map<String, Long> debitObservedAt = new LinkedHashMap<>();
        Set<String> cancelled = new HashSet<>();
        boolean globalConflict = false;

        for (Event e : visible.events()) {
            if (e instanceof Debit d) {
                debits.put(d.id(), d);
                debitObservedAt.put(d.id(), d.seen());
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
            return invalid(false, "Global ledger conflict in visible prefix.", debitObservedAt);
        }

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
                        return invalid(false, "Conflicting hard reference on debit " + d.id(), debitObservedAt);
                    }
                    bestHardRef = cl.ref();
                }
                if (hard && cl.status() == Status.POSTED) hp = true;
                if (hard && (cl.status() == Status.FAILED || cl.status() == Status.VOID)) hf = true;
                if (!hard && cl.status() == Status.POSTED) wp = true;
            }
            if (hp && hf) {
                return invalid(false, "Hard POSTED and FAILED conflict on debit " + d.id(), debitObservedAt);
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
                        return invalid(false, "Hard reference mismatch between " + prev + " and " + d.id(), debitObservedAt);
                    }
                    links.join(prev, d.id());
                }
            }
        }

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
                return invalid(false, "Conflicting required/failed unit.", debitObservedAt);
            }
            if (fail) continue;
            int idx = units.size();
            units.add(new Unit(rows, fixed, req, pref));
            for (Debit d : rows) debitToUnit.put(d.id(), idx);
        }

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

        List<Component> components = new ArrayList<>();
        Map<String, Integer> debitToComp = new LinkedHashMap<>();
        BigInteger totalMin = ZERO;
        BigInteger totalMax = ZERO;
        BigInteger exactJointCount = ONE;

        for (List<Integer> uIdxs : compUnitIndices.values()) {
            List<Unit> cUnits = new ArrayList<>();
            Set<String> cDebitIds = new LinkedHashSet<>();
            boolean touchesTarget = false;
            for (int ui : uIdxs) {
                Unit u = units.get(ui);
                cUnits.add(u);
                for (Debit d : u.rows()) {
                    cDebitIds.add(d.id());
                    if (month(d.at()).equals(targetPeriod)) touchesTarget = true;
                }
            }
            if (!touchesTarget) continue;

            List<Credit> cCredits = new ArrayList<>();
            for (Credit c : activeCredits) {
                for (Share sh : c.shares()) {
                    if (cDebitIds.contains(sh.debitId())) {
                        cCredits.add(c);
                        break;
                    }
                }
            }

            List<LocalWorld> worlds = new ArrayList<>();
            boolean[] overflow = {false};
            dfs(0, cUnits, new ArrayList<>(), cCredits, answers, targetPeriod, worlds, overflow);
            if (overflow[0]) {
                return invalid(true, "Single connected component exceeded MAX_COMPONENT_WORLDS ("
                        + MAX_COMPONENT_WORLDS + ").", debitObservedAt);
            }
            if (worlds.isEmpty()) {
                return invalid(false, "Connected component has zero feasible worlds.", debitObservedAt);
            }

            worlds.sort(Comparator.comparing(LocalWorld::spend));
            double[] probs = computePriorProbs(worlds, config);
            if (probs == null) {
                return invalid(false, "Prior log-weight range exceeded numeric stability bound.", debitObservedAt);
            }

            BigInteger[] spends = new BigInteger[worlds.size()];
            BigInteger cMin = worlds.get(0).spend();
            BigInteger cMax = worlds.get(worlds.size() - 1).spend();
            for (int i = 0; i < worlds.size(); i++) {
                spends[i] = worlds.get(i).spend();
            }

            int compIdx = components.size();
            components.add(new Component(
                    compIdx, Collections.unmodifiableSet(cDebitIds),
                    Collections.unmodifiableList(worlds), probs, spends, cMin, cMax));
            for (String did : cDebitIds) {
                debitToComp.put(did, compIdx);
            }
            totalMin = totalMin.add(cMin);
            totalMax = totalMax.add(cMax);
            exactJointCount = exactJointCount.multiply(BigInteger.valueOf(worlds.size()));
        }

        double[][] priorArray = new double[components.size()][];
        for (int i = 0; i < components.size(); i++) {
            priorArray[i] = components.get(i).priorProbs();
        }

        return new ModelResult(
                true, false, "",
                Collections.unmodifiableMap(debitObservedAt),
                Collections.unmodifiableList(components),
                Collections.unmodifiableMap(debitToComp),
                new FactorizedBelief(priorArray),
                exactJointCount,
                totalMin, totalMax);
    }

    /**
     * Computes the total spend distribution of $S = \sum_{c=1}^{C} S_c$ under factorized
     * belief {@code belief}.
     *
     * <p>Performs exact component-by-component spend convolution while the distinct spend
     * support remains $\le \text{maxExactSpendSupport}$. If the support would exceed
     * {@code maxExactSpendSupport} (or if {@code maxExactSpendSupport == 0}), falls back to
     * deterministic stratified inverse-CDF sampling of {@code spendSamples} joint spend draws
     * directly from the exact factorized posterior (preserving exact component marginals and
     * all intra-component correlations without particle degeneracy).
     */
    /** Primitive long[] spend distribution for zero-allocation risk computation when spends fit in long. */
    record LongSpendDistribution(long[] sortedSpends, double[] probs, int length, boolean sampled) {}

    /** Returns pre-extracted long[] spends per component if total max spend fits safely in long, else null. */
    static long[][] extractLongSpendsIfSafe(List<Component> components) {
        long sumMax = 0L;
        long[][] out = new long[components.size()][];
        for (int c = 0; c < components.size(); c++) {
            Component comp = components.get(c);
            BigInteger[] sp = comp.spends();
            long[] arr = new long[sp.length];
            long compMax = 0L;
            for (int i = 0; i < sp.length; i++) {
                if (sp[i].signum() < 0 || sp[i].bitLength() > 60) return null;
                long v = sp[i].longValue();
                arr[i] = v;
                if (v > compMax) compMax = v;
            }
            if (Long.MAX_VALUE / 4 - sumMax < compMax) return null;
            sumMax += compMax;
            out[c] = arr;
        }
        return out;
    }

    /**
     * Primitive {@code long[]} sorted two-pointer merge-convolution of component spend distributions.
     * Eliminates {@code HashMap}, {@code Double} boxing, {@code BigInteger} allocations, and sorting
     * while preserving exact mathematical equivalence to {@link #totalSpendDistribution}.
     */
    static LongSpendDistribution totalSpendDistributionLong(
            long[][] compSpends,
            FactorizedBelief belief,
            int maxExactSpendSupport,
            int spendSamples,
            SplittableRandom rng) {
        int nC = compSpends.length;
        if (nC == 0) {
            return new LongSpendDistribution(new long[]{0L}, new double[]{1.0}, 1, false);
        }

        if (maxExactSpendSupport > 0) {
            long[] curS = {0L};
            double[] curP = {1.0};
            int curLen = 1;
            long fixedShift = 0L;
            boolean exceeded = false;

            for (int c = 0; c < nC; c++) {
                double[] cp = belief.probs(c);
                long[] sp = compSpends[c];
                int nW = cp.length;

                // Collapse equal spends into strictly ascending locS[0..m-1] (component worlds need not be sorted)
                long[] locS = null;
                double[] locP = null;
                int m = 0;
                long firstS = -1L;
                double firstP = 0.0;

                for (int i = 0; i < nW; i++) {
                    double p = cp[i];
                    if (p <= 0.0) continue;
                    long s = sp[i];
                    if (m == 0) {
                        firstS = s;
                        firstP = p;
                        m = 1;
                    } else if (m == 1) {
                        if (s == firstS) {
                            firstP += p;
                        } else {
                            locS = new long[nW];
                            locP = new double[nW];
                            if (firstS < s) {
                                locS[0] = firstS; locP[0] = firstP;
                                locS[1] = s;      locP[1] = p;
                            } else {
                                locS[0] = s;      locP[0] = p;
                                locS[1] = firstS; locP[1] = firstP;
                            }
                            m = 2;
                        }
                    } else {
                        // Insertion into strictly ascending locS[0..m-1] (m is tiny: typically 2..5)
                        int pos = m;
                        boolean merged = false;
                        for (int k = m - 1; k >= 0; k--) {
                            if (locS[k] == s) {
                                locP[k] += p;
                                merged = true;
                                break;
                            } else if (locS[k] < s) {
                                pos = k + 1;
                                break;
                            } else {
                                pos = k;
                            }
                        }
                        if (!merged) {
                            for (int k = m; k > pos; k--) {
                                locS[k] = locS[k - 1];
                                locP[k] = locP[k - 1];
                            }
                            locS[pos] = s;
                            locP[pos] = p;
                            m++;
                        }
                    }
                }

                if (m == 0) continue;
                if (m == 1) {
                    fixedShift += firstS;
                    continue;
                }

                if (m == 2) {
                    // Fast O(curLen) two-pointer sorted merge for 2-point component
                    long s0 = locS[0], s1 = locS[1];
                    double p0 = locP[0], p1 = locP[1];
                    int maxOut = Math.min(maxExactSpendSupport + 1, curLen * 2);
                    long[] nextS = new long[maxOut];
                    double[] nextP = new double[maxOut];
                    int i = 0, j = 0, outLen = 0;
                    while (i < curLen && j < curLen) {
                        long a = curS[i] + s0;
                        long b = curS[j] + s1;
                        if (outLen >= maxExactSpendSupport) {
                            exceeded = true;
                            break;
                        }
                        if (a < b) {
                            nextS[outLen] = a;
                            nextP[outLen++] = curP[i++] * p0;
                        } else if (b < a) {
                            nextS[outLen] = b;
                            nextP[outLen++] = curP[j++] * p1;
                        } else {
                            nextS[outLen] = a;
                            nextP[outLen++] = curP[i++] * p0 + curP[j++] * p1;
                        }
                    }
                    while (!exceeded && i < curLen) {
                        if (outLen >= maxExactSpendSupport) { exceeded = true; break; }
                        nextS[outLen] = curS[i] + s0;
                        nextP[outLen++] = curP[i++] * p0;
                    }
                    while (!exceeded && j < curLen) {
                        if (outLen >= maxExactSpendSupport) { exceeded = true; break; }
                        nextS[outLen] = curS[j] + s1;
                        nextP[outLen++] = curP[j++] * p1;
                    }
                    if (exceeded) break;
                    curS = nextS;
                    curP = nextP;
                    curLen = outLen;
                } else {
                    // General m-point sorted merge (m >= 3, e.g. correlated duplicate cluster)
                    long[] accS = new long[curLen];
                    double[] accP = new double[curLen];
                    long s0 = locS[0];
                    double p0 = locP[0];
                    for (int i = 0; i < curLen; i++) {
                        accS[i] = curS[i] + s0;
                        accP[i] = curP[i] * p0;
                    }
                    int accLen = curLen;
                    for (int k = 1; k < m; k++) {
                        long sk = locS[k];
                        double pk = locP[k];
                        int maxOut = Math.min(maxExactSpendSupport + 1, accLen + curLen);
                        long[] nextS = new long[maxOut];
                        double[] nextP = new double[maxOut];
                        int i = 0, j = 0, outLen = 0;
                        while (i < accLen && j < curLen) {
                            long a = accS[i];
                            long b = curS[j] + sk;
                            if (outLen >= maxExactSpendSupport) { exceeded = true; break; }
                            if (a < b) {
                                nextS[outLen] = a;
                                nextP[outLen++] = accP[i++];
                            } else if (b < a) {
                                nextS[outLen] = b;
                                nextP[outLen++] = curP[j++] * pk;
                            } else {
                                nextS[outLen] = a;
                                nextP[outLen++] = accP[i++] + curP[j++] * pk;
                            }
                        }
                        while (!exceeded && i < accLen) {
                            if (outLen >= maxExactSpendSupport) { exceeded = true; break; }
                            nextS[outLen] = accS[i];
                            nextP[outLen++] = accP[i++];
                        }
                        while (!exceeded && j < curLen) {
                            if (outLen >= maxExactSpendSupport) { exceeded = true; break; }
                            nextS[outLen] = curS[j] + sk;
                            nextP[outLen++] = curP[j++] * pk;
                        }
                        if (exceeded) break;
                        accS = nextS;
                        accP = nextP;
                        accLen = outLen;
                    }
                    if (exceeded) break;
                    curS = accS;
                    curP = accP;
                    curLen = accLen;
                }
            }

            if (!exceeded) {
                double sum = 0.0;
                for (int i = 0; i < curLen; i++) {
                    if (fixedShift != 0L) curS[i] += fixedShift;
                    sum += curP[i];
                }
                if (sum > 0.0 && Math.abs(sum - 1.0) > 1e-15) {
                    for (int i = 0; i < curLen; i++) curP[i] /= sum;
                }
                return new LongSpendDistribution(curS, curP, curLen, false);
            }
        }

        // Deterministic stratified inverse-CDF sampling fallback (primitive long[])
        long[] totals = new long[spendSamples];
        long[] compDraws = new long[spendSamples];
        for (int c = 0; c < nC; c++) {
            double[] cp = belief.probs(c);
            long[] sp = compSpends[c];
            int activeIdx = -1;
            int activeCount = 0;
            for (int i = 0; i < cp.length; i++) {
                if (cp[i] > 0.0) {
                    activeIdx = i;
                    activeCount++;
                    if (activeCount > 1) break;
                }
            }
            if (activeCount == 1) {
                long s = sp[activeIdx];
                if (s != 0L) {
                    for (int m = 0; m < spendSamples; m++) totals[m] += s;
                }
                continue;
            }
            double[] cdf = new double[cp.length];
            double acc = 0.0;
            for (int i = 0; i < cp.length; i++) {
                acc += cp[i];
                cdf[i] = acc;
            }
            cdf[cp.length - 1] = 1.0;

            int ptr = 0;
            for (int m = 0; m < spendSamples; m++) {
                double u = (m + rng.nextDouble()) / spendSamples;
                while (ptr < cdf.length - 1 && cdf[ptr] < u) ptr++;
                compDraws[m] = sp[ptr];
            }
            for (int m = spendSamples - 1; m > 0; m--) {
                int swap = rng.nextInt(m + 1);
                long tmp = compDraws[m];
                compDraws[m] = compDraws[swap];
                compDraws[swap] = tmp;
            }
            for (int m = 0; m < spendSamples; m++) {
                totals[m] += compDraws[m];
            }
        }
        Arrays.sort(totals);
        double[] probs = new double[spendSamples];
        Arrays.fill(probs, 1.0 / spendSamples);
        return new LongSpendDistribution(totals, probs, spendSamples, true);
    }

    public static SpendDistribution totalSpendDistribution(
            List<Component> components,
            FactorizedBelief belief,
            int maxExactSpendSupport,
            int spendSamples,
            SplittableRandom rng) {
        if (components.isEmpty()) {
            return new SpendDistribution(new BigInteger[]{ZERO}, new double[]{1.0}, false);
        }
        long[][] longSpends = extractLongSpendsIfSafe(components);
        if (longSpends != null) {
            LongSpendDistribution lsd = totalSpendDistributionLong(
                    longSpends, belief, maxExactSpendSupport, spendSamples, rng);
            BigInteger[] sp = new BigInteger[lsd.length];
            double[] pr = lsd.probs.length == lsd.length ? lsd.probs : Arrays.copyOf(lsd.probs, lsd.length);
            for (int i = 0; i < lsd.length; i++) sp[i] = BigInteger.valueOf(lsd.sortedSpends[i]);
            return new SpendDistribution(sp, pr, lsd.sampled);
        }
        return totalSpendDistributionBigInteger(components, belief, maxExactSpendSupport, spendSamples, rng);
    }

    private static SpendDistribution totalSpendDistributionBigInteger(
            List<Component> components,
            FactorizedBelief belief,
            int maxExactSpendSupport,
            int spendSamples,
            SplittableRandom rng) {
        if (components.isEmpty()) {
            return new SpendDistribution(new BigInteger[]{ZERO}, new double[]{1.0}, false);
        }

        if (maxExactSpendSupport > 0) {
            Map<BigInteger, Double> dist = new HashMap<>();
            dist.put(ZERO, 1.0);
            BigInteger fixedShift = ZERO;
            boolean exceeded = false;

            for (int c = 0; c < components.size(); c++) {
                Component comp = components.get(c);
                double[] cp = belief.probs(c);
                BigInteger[] sp = comp.spends();
                // Fast check for deterministic single-spend component
                BigInteger firstSpend = null;
                boolean singleSpend = true;
                for (int i = 0; i < cp.length; i++) {
                    if (cp[i] > 0.0) {
                        if (firstSpend == null) firstSpend = sp[i];
                        else if (!firstSpend.equals(sp[i])) { singleSpend = false; break; }
                    }
                }
                if (firstSpend == null) continue;
                if (singleSpend) {
                    fixedShift = fixedShift.add(firstSpend);
                    continue;
                }
                Map<BigInteger, Double> localSpend = new HashMap<>();
                for (int i = 0; i < cp.length; i++) {
                    if (cp[i] > 0.0) {
                        localSpend.merge(sp[i], cp[i], Double::sum);
                    }
                }
                Map<BigInteger, Double> next = new HashMap<>(Math.min(maxExactSpendSupport * 2, dist.size() * localSpend.size() * 2));
                for (var a : dist.entrySet()) {
                    for (var b : localSpend.entrySet()) {
                        next.merge(a.getKey().add(b.getKey()), a.getValue() * b.getValue(), Double::sum);
                        if (next.size() > maxExactSpendSupport) {
                            exceeded = true;
                            break;
                        }
                    }
                    if (exceeded) break;
                }
                if (exceeded) break;
                dist = next;
            }

            if (!exceeded) {
                BigInteger[] sortedKeys = dist.keySet().toArray(new BigInteger[0]);
                Arrays.sort(sortedKeys);
                BigInteger[] shifted = new BigInteger[sortedKeys.length];
                double[] probs = new double[sortedKeys.length];
                double sum = 0.0;
                for (int i = 0; i < sortedKeys.length; i++) {
                    shifted[i] = fixedShift.equals(ZERO) ? sortedKeys[i] : sortedKeys[i].add(fixedShift);
                    probs[i] = dist.get(sortedKeys[i]);
                    sum += probs[i];
                }
                if (sum > 0.0) {
                    for (int i = 0; i < probs.length; i++) probs[i] /= sum;
                }
                return new SpendDistribution(shifted, probs, false);
            }
        }

        // Deterministic stratified sampling from exact factorized posterior (P_1, ..., P_C)
        BigInteger[] totals = new BigInteger[spendSamples];
        Arrays.fill(totals, ZERO);

        BigInteger[] compDraws = new BigInteger[spendSamples];
        for (int c = 0; c < components.size(); c++) {
            Component comp = components.get(c);
            double[] cp = belief.probs(c);
            BigInteger[] spends = comp.spends();

            // Fast path: deterministic component (single positive-mass world)
            int activeIdx = -1;
            int activeCount = 0;
            for (int i = 0; i < cp.length; i++) {
                if (cp[i] > 0.0) {
                    activeIdx = i;
                    activeCount++;
                    if (activeCount > 1) break;
                }
            }
            if (activeCount == 1) {
                BigInteger s = spends[activeIdx];
                if (!s.equals(ZERO)) {
                    for (int m = 0; m < spendSamples; m++) {
                        totals[m] = totals[m].add(s);
                    }
                }
                continue;
            }

            // Stratified inverse-CDF draw of size spendSamples for component c
            double[] cdf = new double[cp.length];
            double acc = 0.0;
            for (int i = 0; i < cp.length; i++) {
                acc += cp[i];
                cdf[i] = acc;
            }
            cdf[cp.length - 1] = 1.0;

            int ptr = 0;
            for (int m = 0; m < spendSamples; m++) {
                double u = (m + rng.nextDouble()) / spendSamples;
                while (ptr < cdf.length - 1 && cdf[ptr] < u) ptr++;
                compDraws[m] = spends[ptr];
            }
            // Independent deterministic Fisher-Yates shuffle across components
            for (int m = spendSamples - 1; m > 0; m--) {
                int swap = rng.nextInt(m + 1);
                BigInteger tmp = compDraws[m];
                compDraws[m] = compDraws[swap];
                compDraws[swap] = tmp;
            }
            for (int m = 0; m < spendSamples; m++) {
                totals[m] = totals[m].add(compDraws[m]);
            }
        }

        Arrays.sort(totals);
        double[] probs = new double[spendSamples];
        double w = 1.0 / spendSamples;
        Arrays.fill(probs, w);
        return new SpendDistribution(totals, probs, true);
    }

    private static double[] computePriorProbs(List<LocalWorld> worlds, VoiConfig config) {
        int n = worlds.size();
        BigDecimal[] weights = new BigDecimal[n];
        if (config.priorKind() == PriorKind.UNIFORM) {
            Arrays.fill(weights, BigDecimal.ONE);
        } else {
            BigDecimal least = null;
            for (int i = 0; i < n; i++) {
                LocalWorld w = worlds.get(i);
                weights[i] = BigDecimal.valueOf(config.weakErrorPenalty()).multiply(BigDecimal.valueOf(w.weakErrors()))
                        .add(BigDecimal.valueOf(config.answerDisagreementPenalty()).multiply(BigDecimal.valueOf(w.disagreements())));
                least = least == null ? weights[i] : least.min(weights[i]);
            }
            for (int i = 0; i < n; i++) {
                double rel = weights[i].subtract(least).doubleValue();
                if (rel > 700.0) return null;
                weights[i] = BigDecimal.valueOf(StrictMath.exp(-rel));
            }
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal w : weights) sum = sum.add(w);
        double sumD = sum.doubleValue();
        double[] probs = new double[n];
        for (int i = 0; i < n; i++) {
            probs[i] = weights[i].doubleValue() / sumD;
        }
        return probs;
    }

    private static void dfs(
            int idx, List<Unit> units, List<Group> groups, List<Credit> credits,
            Map<String, Answer> answers, YearMonth targetPeriod, List<LocalWorld> out, boolean[] overflow) {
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
        if (!u.required()) {
            dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
            if (overflow[0]) return;
        }
        for (Group g : groups) {
            if (g.accepts(u)) {
                int before = g.rows.size();
                g.rows.addAll(u.rows());
                dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
                g.rows.subList(before, g.rows.size()).clear();
                if (overflow[0]) return;
            }
        }
        groups.add(new Group(u));
        dfs(idx + 1, units, groups, credits, answers, targetPeriod, out, overflow);
        groups.remove(groups.size() - 1);
    }

    private static void evaluateWorld(
            List<Unit> units, List<Group> groups, List<Credit> credits,
            Map<String, Answer> answers, YearMonth targetPeriod, List<LocalWorld> out) {
        Map<String, Integer> groupOf = new HashMap<>();
        long[] outstanding = new long[groups.size()];
        for (int gi = 0; gi < groups.size(); gi++) {
            Group g = groups.get(gi);
            outstanding[gi] = g.amount;
            for (Debit d : g.rows) groupOf.put(d.id(), gi);
        }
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
        int weakErrors = 0;
        for (Unit u : units) {
            if (u.preferPaid() && !groupOf.containsKey(u.first().id())) weakErrors++;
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
        out.add(new LocalWorld(spend, Collections.unmodifiableMap(groupOf), disagreements, weakErrors));
    }

    private static ModelResult invalid(boolean overflow, String reason, Map<String, Long> debitObservedAt) {
        return new ModelResult(
                false, overflow, reason,
                Collections.unmodifiableMap(debitObservedAt),
                List.of(), Map.of(),
                new FactorizedBelief(new double[0][]),
                ZERO, ZERO, ZERO);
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
