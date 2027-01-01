package voi;

import ledger.Model.Prefix;
import relevance.DecisionRelevanceEngine;
import relevance.RelevanceModel.*;
import voi.VoiModel.*;
import voi.VoiWorldModel.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import static java.math.BigDecimal.*;
import static voi.VoiWorldModel.MAX_WORLDS;

/** Read-only one-question experiment. No synthetic truth, future evidence or alert actions. */
public final class BayesianVoiEngine {
    public enum Status { SCORED, OPERATIONALLY_INDETERMINATE, SUPPORT_LIMIT, MODEL_MISMATCH, PRIOR_RANGE }
    public record Candidate(CandidateId id, RelevanceStatus relevance, Status status,
                            Optional<BayesRisk.Result> result) {}
    public record Report(RelevanceReport operational, VoiConfig assumptions, List<Candidate> candidates) {
        public Report { candidates = List.copyOf(candidates); }
        public Optional<Candidate> find(CandidateId id) {
            return candidates.stream().filter(c -> c.id().equals(id)).findFirst();
        }
    }

    public Report evaluate(Prefix prefix, VoiConfig config) {
        validate(config);
        RelevanceReport rel = new DecisionRelevanceEngine().assess(prefix);
        if (rel.indeterminate()) return abstain(rel,config,Status.OPERATIONALLY_INDETERMINATE);
        if (rel.candidates().isEmpty()) return new Report(rel,config,List.of());

        List<ComponentWorlds> parts = VoiWorldModel.buildComponents(prefix, rel.period(), config);
        Map<String,Integer> index = new HashMap<>();
        List<Component> components = new ArrayList<>();
        BigInteger low = BigInteger.ZERO, high = BigInteger.ZERO;
        for (ComponentWorlds part : parts) {
            if (part.overflow()) return abstain(rel,config,Status.SUPPORT_LIMIT);
            if (part.conflicted() || part.worlds().isEmpty()) return abstain(rel,config,Status.MODEL_MISMATCH);
            for (String id : part.targetPeriodDebitIds()) index.put(id,components.size());
            Component component = prepare(part,config);
            if (component == null) return abstain(rel,config,Status.PRIOR_RANGE);
            components.add(component);
            low = low.add(component.spend.firstKey());
            high = high.add(component.spend.lastKey());
        }
        var actual = prefix.snapshot().period(rel.period()).spend();
        if (!actual.low().equals(low) || !actual.high().equals(high))
            return abstain(rel,config,Status.MODEL_MISMATCH);

        Map<Integer,Optional<Map<BigInteger,BigDecimal>>> cache = new HashMap<>();
        List<Candidate> out = new ArrayList<>();
        for (CandidateAssessment ca : rel.candidates()) {
            CandidateId id = ca.candidate();
            Integer idx = index.get(id.primaryId());
            if (ca.status()==RelevanceStatus.INDETERMINATE) {
                out.add(skip(ca,Status.OPERATIONALLY_INDETERMINATE));
            } else if (idx == null || (id.kind()==CandidateKind.DUPLICATE_PAIR
                    && !idx.equals(index.get(id.secondaryId())))) {
                out.add(skip(ca,Status.MODEL_MISMATCH));
            } else {
                var others = cache.computeIfAbsent(idx,i -> convolve(components,i));
                if (others.isEmpty()) out.add(skip(ca,Status.SUPPORT_LIMIT));
                else out.add(score(ca,components.get(idx),others.get(),rel.budget(),config));
            }
        }
        return new Report(rel,config,out);
    }

    static void validate(VoiConfig c) {
        for (double x : new double[]{c.weakErrorPenalty(), c.answerDisagreementPenalty(),
                c.falseAlertCost(), c.missedAlertCost(), c.estimateQuestionCostRupees(),
                c.classificationQuestionCost(), c.alertQuestionCost()})
            if (!Double.isFinite(x)) throw new IllegalArgumentException("nonfinite model parameter");
    }

    private static Candidate skip(CandidateAssessment ca, Status reason) {
        return new Candidate(ca.candidate(),ca.status(),reason,Optional.empty());
    }
    private static Report abstain(RelevanceReport rel, VoiConfig cfg, Status reason) {
        return new Report(rel,cfg,rel.candidates().stream().map(c -> skip(c,reason)).toList());
    }

    private record Component(List<WeightedWorld> worlds, BigDecimal[] weights,
                             NavigableMap<BigInteger,BigDecimal> spend) {}

    // Ignore legacy normalized doubles, including the old all-underflow uniform fallback.
    // Center log weights before exponentiation. Never silently remove a structural world.
    private static Component prepare(ComponentWorlds part, VoiConfig c) {
        var worlds = part.worlds();
        BigDecimal[] weights = new BigDecimal[worlds.size()];
        if (c.priorKind()==PriorKind.UNIFORM) {
            Arrays.fill(weights,ONE);
        } else {
            BigDecimal least = null;
            for (int i=0; i<weights.length; i++) {
                WeightedWorld w=worlds.get(i);
                weights[i]=valueOf(c.weakErrorPenalty()).multiply(valueOf(w.weakErrors()))
                        .add(valueOf(c.answerDisagreementPenalty()).multiply(valueOf(w.disagreements())));
                least = least==null ? weights[i] : least.min(weights[i]);
            }
            for (int i=0; i<weights.length; i++) {
                double relative = weights[i].subtract(least).doubleValue();
                if (relative > 700) return null;
                weights[i] = valueOf(StrictMath.exp(-relative));
            }
        }
        NavigableMap<BigInteger,BigDecimal> spend = new TreeMap<>();
        for (int i=0; i<weights.length; i++)
            spend.merge(worlds.get(i).spend(),weights[i],BigDecimal::add);
        return new Component(worlds,weights,spend);
    }

    private static Optional<Map<BigInteger,BigDecimal>> convolve(List<Component> parts, int exclude) {
        Map<BigInteger,BigDecimal> dist = Map.of(BigInteger.ZERO,ONE);
        for (int i=0; i<parts.size(); i++) {
            if (i==exclude) continue;
            Map<BigInteger,BigDecimal> next = new HashMap<>();
            for (var a : dist.entrySet()) for (var b : parts.get(i).spend.entrySet()) {
                next.merge(a.getKey().add(b.getKey()),a.getValue().multiply(b.getValue()),BigDecimal::add);
                if (next.size()>MAX_WORLDS) return Optional.empty();
            }
            dist = next;
        }
        return Optional.of(dist);
    }

    private static boolean truth(CandidateId id, WeightedWorld w) {
        Integer a = w.groupOf().get(id.primaryId());
        // The complement of SAME includes absent rows. It is wider than ledger DISTINCT.
        return a != null && (id.kind()==CandidateKind.EXISTENCE
                || a.equals(w.groupOf().get(id.secondaryId())));
    }

    private static Candidate score(CandidateAssessment ca, Component local,
                                   Map<BigInteger,BigDecimal> others, long budget, VoiConfig c) {
        Map<BigInteger,BigDecimal> yes=new HashMap<>(), no=new HashMap<>();
        for (int i=0; i<local.worlds.size(); i++) {
            WeightedWorld w=local.worlds.get(i);
            (truth(ca.candidate(),w) ? yes : no).merge(w.spend(),local.weights[i],BigDecimal::add);
        }
        if (yes.isEmpty() || no.isEmpty()) return skip(ca,Status.MODEL_MISMATCH);
        BayesRisk.Joint joint = new BayesRisk.Joint();
        for (boolean positive : new boolean[]{false,true}) {
            for (var a : (positive ? yes : no).entrySet()) for (var b : others.entrySet()) {
                joint.add(a.getKey().add(b.getKey()),positive,a.getValue().multiply(b.getValue()));
                if (joint.size()>MAX_WORLDS) return skip(ca,Status.SUPPORT_LIMIT);
            }
        }
        return new Candidate(ca.candidate(),ca.status(),Status.SCORED,Optional.of(joint.solve(budget,c)));
    }
}
