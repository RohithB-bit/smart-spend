package voi;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import static java.math.BigDecimal.*;
import static java.math.MathContext.DECIMAL128;
import static voi.VoiModel.*;

/** Finite experiment on (spend in paise, candidate truth). No ledger writes or certification. */
public final class BayesRisk {
    private BayesRisk() {}

    /** A structural outcome. Zero prior mass does not remove a possibility from strict support. */
    public record Atom(BigInteger paise, boolean truth, BigDecimal weight) {
        public Atom {
            if (paise.signum() < 0 || weight.signum() < 0)
                throw new IllegalArgumentException("negative spend or weight");
        }
    }

    /** Three integrated loss numerators over ONE common mass. Round only at the API boundary. */
    public record Risk(BigDecimal mass, BigDecimal before, BigDecimal after,
                       BigDecimal resolved, BigDecimal cost) {
        public Risk {
            if (mass.signum() <= 0 || cost.signum() < 0 || resolved.signum() < 0
                    || after.compareTo(resolved) < 0 || before.compareTo(after) < 0)
                throw new IllegalArgumentException("inconsistent risks for candidate-only channel");
        }
        private BigDecimal mean(BigDecimal n) { return n.divide(mass, DECIMAL128); }
        public BigDecimal r0() { return mean(before); }
        public BigDecimal r1() { return mean(after); }
        public BigDecimal candidateRisk() { return mean(resolved); }
        public BigDecimal evsi() { return mean(before.subtract(after)); }
        public BigDecimal evppi() { return mean(before.subtract(resolved)); }
        public BigDecimal evpi() { return r0(); } // exact spend and true band are admissible
        private BigDecimal netNumerator() { return before.subtract(after).subtract(mass.multiply(cost)); }
        public BigDecimal net() { return mean(netNumerator()); }
        public BenefitVerdict verdict() {
            return switch (netNumerator().signum()) {
                case 1 -> BenefitVerdict.POSITIVE;
                case -1 -> BenefitVerdict.NEGATIVE;
                default -> BenefitVerdict.ZERO;
            };
        }
        public Risk withCost(double price) { return new Risk(mass,before,after,resolved,valueOf(price)); }
    }

    /** Fixed support-minimum band diagnostic. Hard gains change the evidence constraint. */
    public record Strict(int supportBand, BigDecimal risk, BigDecimal cost,
                         BigDecimal hardCandidateGain, BigDecimal hardFullGain) {
        public BigDecimal afterSoftAnswer() { return risk; }
        public BigDecimal gross() { return ZERO; }
        public BigDecimal net() { return cost.negate(); }
    }
    public record Action(BigInteger estimatePaise, int provisionalBand) {}
    public record Result(Risk estimate, Risk classification, Strict strict, BigDecimal positivePrior,
                         Action baseline, Optional<Action> onYes, Optional<Action> onNo) {}

    /** Explicit joint prior for offline experiments, including dependent or reweighted worlds.
     * The weights already encode the prior. Config's component penalties are not reapplied. */
    public static Result evaluate(List<Atom> atoms, long budget, VoiConfig config) {
        BayesianVoiEngine.validate(config);
        if (atoms.isEmpty() || budget <= 0) throw new IllegalArgumentException("empty support or missing budget");
        Joint joint = new Joint();
        for (Atom a : atoms) joint.add(a.paise(), a.truth(), a.weight());
        return joint.solve(budget, config);
    }

    static final class Joint {
        private final TreeMap<BigInteger,BigDecimal[]> rows = new TreeMap<>();
        private final BigInteger[] low = new BigInteger[2];

        int size() { return rows.size(); }

        void add(BigInteger spend, boolean truth, BigDecimal weight) {
            int i = truth ? 1 : 0;
            var pair = rows.computeIfAbsent(spend, k -> new BigDecimal[]{ZERO,ZERO});
            pair[i] = pair[i].add(weight);
            if (low[i] == null || spend.compareTo(low[i]) < 0) low[i] = spend;
        }

        Result solve(long budget, VoiConfig c) {
            Table table = new Table(rows, budget, c);
            Choice prior = table.choose(ONE,ONE);
            if (prior.action == null) throw new IllegalArgumentException("zero total weight");
            Choice positive = table.choose(ZERO,ONE), negative = table.choose(ONE,ZERO);
            ResponseModel rm = c.responseModel();
            BigDecimal r = valueOf(rm.replyProbability());
            BigDecimal tp = valueOf(rm.truePositiveRate()), tn = valueOf(rm.trueNegativeRate());
            // Conditional on replying. A zero-probability observation contributes no decision or risk.
            Choice yes = r.signum()==0 ? EMPTY : table.choose(ONE.subtract(tn), tp);
            Choice no  = r.signum()==0 ? EMPTY : table.choose(tn, ONE.subtract(tp));
            BigDecimal total = table.mass[0].add(table.mass[1]);
            Risk estimate = risk(total, prior.rupees, yes.rupees.add(no.rupees),
                    positive.rupees.add(negative.rupees), r, c.estimateQuestionCostRupees());
            Risk classification = risk(total, prior.loss, yes.loss.add(no.loss),
                    positive.loss.add(negative.loss), r, c.classificationQuestionCost());
            int certified = table.band(rows.firstKey());
            BigDecimal strictBase = ZERO, hard = ZERO;
            for (int i=0; i<2; i++) {
                if (low[i] == null) continue;
                strictBase = strictBase.add(table.loss(certified, table.bands[i]));
                hard = hard.add(table.loss(table.band(low[i]), table.bands[i]));
            }
            BigDecimal baseRisk = strictBase.divide(total,DECIMAL128);
            Strict strict = new Strict(certified,baseRisk,valueOf(c.alertQuestionCost()),
                    strictBase.subtract(hard).divide(total,DECIMAL128),baseRisk);
            return new Result(estimate,classification,strict,table.mass[1].divide(total,DECIMAL128),
                    prior.action,Optional.ofNullable(yes.action),Optional.ofNullable(no.action));
        }
    }

    private static Risk risk(BigDecimal total, BigDecimal prior, BigDecimal reply,
                             BigDecimal perfect, BigDecimal r, double price) {
        BigDecimal posterior = reply.multiply(r).add(prior.multiply(ONE.subtract(r)));
        return new Risk(total,prior,posterior,perfect,valueOf(price));
    }

    private record Choice(Action action, BigDecimal rupees, BigDecimal loss) {}
    private static final Choice EMPTY = new Choice(null,ZERO,ZERO);

    /** Prefix sums of mass and first moment allow a binary search for each weighted median. */
    private static final class Table {
        final BigDecimal[] amount;
        final BigDecimal[][] cumulative, moment;
        final BigDecimal[] mass;
        final BigDecimal[][] bands = {{ZERO,ZERO,ZERO},{ZERO,ZERO,ZERO}};
        final BigDecimal over, under;
        final BigInteger shift;
        final long budget;

        Table(TreeMap<BigInteger,BigDecimal[]> rows, long budget, VoiConfig c) {
            this.budget = budget;
            shift = BigInteger.valueOf(c.futureSpendPaise());
            over = valueOf(c.falseAlertCost());
            under = valueOf(c.missedAlertCost());
            int n = rows.size();
            amount = new BigDecimal[n];
            cumulative = new BigDecimal[n][2];
            moment = new BigDecimal[n][2];
            int k = 0;
            for (var entry : rows.entrySet()) {
                amount[k] = new BigDecimal(entry.getKey());
                int b = band(entry.getKey());
                for (int i=0; i<2; i++) {
                    BigDecimal m = entry.getValue()[i];
                    bands[i][b] = bands[i][b].add(m);
                    cumulative[k][i] = m.add(k==0 ? ZERO : cumulative[k-1][i]);
                    moment[k][i] = m.multiply(amount[k]).add(k==0 ? ZERO : moment[k-1][i]);
                }
                k++;
            }
            mass = cumulative[n-1];
        }

        int band(BigInteger s) { return DecisionVoiEngine.band(s,shift,budget); }

        BigDecimal loss(int action, BigDecimal[] p) {
            return switch (action) {
                case 0 -> under.multiply(p[1].add(p[2]));
                case 1 -> over.multiply(p[0]).add(under.multiply(p[2]));
                case 2 -> over.multiply(p[0].add(p[1]));
                default -> throw new IllegalArgumentException("band");
            };
        }

        private static BigDecimal mix(BigDecimal[] pair, BigDecimal f, BigDecimal t) {
            return f.multiply(pair[0]).add(t.multiply(pair[1]));
        }

        Choice choose(BigDecimal f, BigDecimal t) {
            BigDecimal total = mix(mass,f,t);
            if (total.signum()==0) return EMPTY;
            int lo=0, hi=amount.length-1;
            while (lo<hi) {
                int mid=(lo+hi)>>>1;
                BigDecimal m = mix(cumulative[mid],f,t);
                if (m.add(m).compareTo(total)>=0) hi=mid;
                else lo=mid+1;
            }
            BigDecimal left = mix(cumulative[lo],f,t);
            BigDecimal leftSum = mix(moment[lo],f,t);
            BigDecimal absolute = mix(moment[amount.length-1],f,t)
                    .subtract(leftSum.add(leftSum))
                    .add(amount[lo].multiply(left.add(left).subtract(total)));
            BigDecimal[] p = new BigDecimal[3];
            for (int b=0; b<3; b++) p[b]=f.multiply(bands[0][b]).add(t.multiply(bands[1][b]));
            int best=0;
            BigDecimal minimum=loss(0,p);
            for (int b=1; b<=2; b++) {
                BigDecimal v=loss(b,p);
                if (v.compareTo(minimum)<0) { minimum=v; best=b; }
            }
            return new Choice(new Action(amount[lo].toBigIntegerExact(),best),
                    absolute.movePointLeft(2),minimum);
        }
    }
}
