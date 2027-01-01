package ledger;

import static ledger.Model.*;
import static java.math.BigInteger.*;
import java.math.BigInteger;
import java.time.YearMonth;
import java.util.*;

/** Pure reconstruction from available knowledge, restated at a specified economic cutoff. */
final class Projection {
    private static final int MAX_WORLDS = 2048, MAX_CHOICES = 80;
    private final long cutoff;
    private final boolean restatement;
    private final Set<String> optionalCreditKeys = new HashSet<>();
    private final List<Integer> optionalCreditIndices = new ArrayList<>();
    private boolean[] creditIncluded;
    private final SortedMap<String,Debit> debits = new TreeMap<>();
    private final Map<String,List<Claim>> claims = new TreeMap<>();
    private final SortedMap<String,Credit> cash = new TreeMap<>();
    private final Map<String,ClassifyCredit> classifications = new TreeMap<>();
    private final Map<String,List<Credit>> creditVariants = new TreeMap<>();
    private final Map<String,List<ClassifyCredit>> classifyVariants = new TreeMap<>();
    private final Map<String,Long> cancelled = new TreeMap<>();
    private final Map<YearMonth,Long> budgets = new TreeMap<>();
    private final Map<YearMonth,Long> versions = new TreeMap<>();
    private final Map<String,Answer> answers = new TreeMap<>();
    private final Set<String> conflicts = new TreeSet<>(), pending = new TreeSet<>();
    private final Map<YearMonth,BigInteger> maxDebit = new TreeMap<>(), maxCredit = new TreeMap<>();
    private final Map<YearMonth,BigInteger> unkeyed=new TreeMap<>();
    private final SortedSet<YearMonth> months = new TreeSet<>();
    private final List<Unit> choices = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();
    private final List<Credit> credits = new ArrayList<>();
    private final Map<YearMonth,Bounds> bounds = new TreeMap<>();
    private int worlds;
    private boolean overflow;
    private World selected;

    private record Claim(String ref, Rank rank, Status status) {}
    private record Unit(List<Debit> rows, boolean fixedId, boolean required, boolean preferPaid) {
        Debit first() { return rows.get(0); }
    }
    private static final class Group {
        final List<Debit> rows = new ArrayList<>();
        final long amount;
        final YearMonth period;
        Group(Unit unit) {
            rows.addAll(unit.rows()); amount=unit.first().amount(); period=month(unit.first().at());
        }
        boolean accepts(Unit unit) {
            return !unit.fixedId() && amount==unit.first().amount() && period.equals(month(unit.first().at()));
        }
    }
    private static final class Bounds {
        BigInteger low, high=ZERO, incomeLow, incomeHigh=ZERO;
        void include(BigInteger e, BigInteger i, BigInteger possibleIncome) {
            low = low==null ? e : low.min(e);
            high = high.max(e);
            incomeLow = incomeLow==null ? i : incomeLow.min(i);
            incomeHigh = incomeHigh.max(possibleIncome);
        }
    }
    private record World(Map<YearMonth,BigInteger> spend, Map<YearMonth,BigInteger> income,
                         List<Posting> postings, List<Receipt> receipts, int disagreements,
                         int weakErrors) {
        boolean betterThan(World other) {
            if (other==null) return true;
            if (disagreements!=other.disagreements) return disagreements<other.disagreements;
            if (weakErrors!=other.weakErrors) return weakErrors<other.weakErrors;
            return postings.size()<other.postings.size();
        }
    }

    private Projection(long cutoff,boolean restatement) {
        this.cutoff=cutoff; this.restatement=restatement; months.add(month(cutoff));
    }

    static Snapshot rebuild(List<Event> journal, long cutoff) {
        return rebuild(journal,cutoff,false,false);
    }

    static Snapshot rebuild(List<Event> journal,long cutoff,boolean legacy) {
        return rebuild(journal,cutoff,legacy,false);
    }

    static Snapshot rebuild(List<Event> journal,long cutoff,boolean legacy,boolean globalCreditConflict) {
        return build(journal,cutoff,legacy,false,globalCreditConflict);
    }

    /** Historical restatement at an alert's issue second; same-second credits/cancellations have ambiguous order. */
    static Snapshot restate(List<Event> journal,long cutoff,boolean legacy) {
        return restate(journal,cutoff,legacy,false);
    }

    static Snapshot restate(List<Event> journal,long cutoff,boolean legacy,boolean globalCreditConflict) {
        return build(journal,cutoff,legacy,true,globalCreditConflict);
    }

    private static Snapshot build(List<Event> journal,long cutoff,boolean legacy,boolean restatement,
                                  boolean globalCreditConflict) {
        Projection p=new Projection(cutoff,restatement);
        p.read(journal);
        p.prepare();
        return p.withBudgets(p.project(legacy,globalCreditConflict));
    }

    // Apply limit metadata after matching and allocation. A disputed denominator
    // must never widen monetary ranges or contaminate another month's limits.
    private Snapshot withBudgets(Snapshot raw) {
        Map<YearMonth,Period> result=new TreeMap<>(raw.periods());
        Set<String> flags=new TreeSet<>(raw.quarantine());
        versions.forEach((m,v)->{
            Period p=raw.period(m);
            long amount=budgets.get(m);
            if (amount==0) flags.add("budget:"+m);
            result.put(m,new Period(amount,p.spend(),p.income(),v));
        });
        return new Snapshot(cutoff,result,raw.postings(),raw.receipts(),raw.unresolved(),
                flags,raw.worlds(),raw.overflow());
    }

    private void acceptLimit(BudgetEntry b,boolean invalidId) {
        YearMonth m=b.period();
        months.add(m);
        long current=versions.getOrDefault(m,0L);
        if (b.version()<current) return;
        boolean disputed=invalidId || (b.version()==current && budgets.get(m)!=b.amount());
        versions.put(m,b.version());
        budgets.put(m,disputed?0L:b.amount());
    }

    private boolean canIsolateConflicts() {
        for (String flag:conflicts) {
            if (!flag.startsWith("credit:")) return false;
            String key=flag.substring("credit:".length());
            List<Credit> raw=creditVariants.get(key);
            if (raw==null || raw.isEmpty()) return false;
        }
        return true;
    }

    private Snapshot project(boolean legacy,boolean globalCreditConflict) {
        if (!conflicts.isEmpty()) {
            if (!legacy && !globalCreditConflict && canIsolateConflicts()) return isolated();
            return search();
        }
        if (legacy || months.size()==1) return search();
        Set<String> originalPending=new TreeSet<>(pending);
        int anchors=groups.size();
        Snapshot result=search();
        if (!result.overflow()) return result;
        // Undo the depth-guard representative and held flags of the abandoned search.
        groups.subList(anchors,groups.size()).clear();
        pending.clear();
        pending.addAll(originalPending);
        return isolated();
    }

    private Snapshot search() {
        optionalCreditIndices.clear();
        creditIncluded=new boolean[credits.size()];
        Arrays.fill(creditIncluded,true);
        for (int i=0;i<credits.size();i++)
            if (optionalCreditKeys.contains(credits.get(i).key())) optionalCreditIndices.add(i);
        if (choices.size()+optionalCreditIndices.size()>MAX_CHOICES) {
            overflow=true;
            for (Unit u:choices) if (u.required() || u.preferPaid()) groups.add(new Group(u));
            evaluate(0); // one admissible representative, never used to certify
        } else walk(0,0);
        return finish();
    }

    // Partition into independent dependency components for multi-period overflow or
    // isolated credit conflicts. Equal-price observations within a month can merge;
    // ordered splits, quarantined credit variants/classifications and pair answers
    // link dependent records transitively across months.
    private static final class Links {
        private final Map<String,String> parents=new HashMap<>();
        String root(String id) {
            String x=id;
            while (parents.containsKey(x)) x=parents.get(x);
            if (!x.equals(id)) parents.put(id,x);
            return x;
        }
        void join(String a,String b) {
            String x=root(a), y=root(b);
            if (!x.equals(y)) parents.put(y,x);
        }
    }

    private Snapshot isolated() {
        Links links=new Links();
        for (Debit d:debits.values())
            links.join(d.id(),month(d.at())+":"+d.amount());
        for (Credit c:credits) for (Share s:c.shares())
            if (debits.containsKey(s.debitId())) links.join("credit:"+c.key(),s.debitId());
        for (String flag:conflicts) {
            if (!flag.startsWith("credit:")) continue;
            String key=flag.substring("credit:".length());
            for (Credit c:creditVariants.getOrDefault(key,List.of()))
                for (Share s:c.shares())
                    if (debits.containsKey(s.debitId())) links.join(flag,s.debitId());
            for (ClassifyCredit r:classifyVariants.getOrDefault(key,List.of()))
                for (Share s:r.shares())
                    if (debits.containsKey(s.debitId())) links.join(flag,s.debitId());
        }
        for (Answer a:answers.values())
            if (debits.containsKey(a.target()) && debits.containsKey(a.other()))
                links.join(a.target(),a.other());

        Map<String,Projection> parts=new TreeMap<>();
        java.util.function.Function<String,Projection> part=id->
                parts.computeIfAbsent(links.root(id),k->new Projection(cutoff,restatement));
        for (Debit d:debits.values()) {
            Projection q=part.apply(d.id());
            q.debits.put(d.id(),d);
            q.months.add(month(d.at()));
            q.maxDebit.merge(month(d.at()),valueOf(d.amount()),BigInteger::add);
        }
        for (Credit c:credits) {
            Projection q=part.apply("credit:"+c.key());
            q.credits.add(c);
            if (optionalCreditKeys.contains(c.key())) q.optionalCreditKeys.add(c.key());
            q.months.add(month(c.at()));
            q.maxCredit.merge(month(c.at()),valueOf(c.amount()),BigInteger::add);
        }
        for (String flag:conflicts) {
            if (!flag.startsWith("credit:")) continue;
            String key=flag.substring("credit:".length());
            Projection q=part.apply(flag);
            q.conflicts.add(flag);
            for (Credit c:creditVariants.getOrDefault(key,List.of())) {
                q.months.add(month(c.at()));
                q.maxCredit.merge(month(c.at()),valueOf(c.amount()),BigInteger::add);
            }
        }
        for (Group g:groups) part.apply(g.rows.get(0).id()).groups.add(g);
        for (Unit u:choices) part.apply(u.first().id()).choices.add(u);
        answers.forEach((key,a)->{
            if (debits.containsKey(a.target())) part.apply(a.target()).answers.put(key,a);
        });

        // Independent supports form a Cartesian product, so extrema add exactly.
        // A capped or conflicted component contributes only its own conservative outer bounds.
        Map<YearMonth,Period> totals=new TreeMap<>();
        Range zero=new Range(ZERO,ZERO,ZERO);
        for (YearMonth m:months) totals.put(m,new Period(budgets.getOrDefault(m,0L),zero,
                new Range(ZERO,ZERO,unkeyed.getOrDefault(m,ZERO))));
        List<Posting> postings=new ArrayList<>();
        List<Receipt> receipts=new ArrayList<>();
        int examined=0;
        boolean capped=false;
        for (Projection q:parts.values()) {
            for (YearMonth m:q.months) q.bounds.put(m,new Bounds());
            Snapshot local=q.search();
            examined=Math.addExact(examined,local.worlds());
            capped |= local.overflow();
            postings.addAll(local.postings());
            receipts.addAll(local.receipts());
            pending.addAll(local.unresolved());
            local.periods().forEach((m,p)->totals.compute(m,(k,prev)->new Period(prev.budget(),
                    plus(prev.spend(),p.spend()),plus(prev.income(),p.income()))));
        }
        Map<String,Integer> order=new HashMap<>();
        for (int i=0;i<credits.size();i++) order.put(credits.get(i).key(),i);
        receipts.sort(Comparator.comparingInt(r->order.get(r.key())));
        return new Snapshot(cutoff,totals,postings,receipts,pending,conflicts,examined,capped);
    }

    private static Range plus(Range a,Range b) {
        return new Range(a.low().add(b.low()),a.estimate().add(b.estimate()),a.high().add(b.high()));
    }

    private void read(List<Event> input) {
        Map<String,Event> unique = new TreeMap<>();
        Set<String> collisions = new TreeSet<>();
        for (Event e : input) {
            Event old = unique.putIfAbsent(e.id(),e);
            if (old!=null && !old.equals(e)) collisions.add(e.id());
            // Outer bounds include all observed variants even if identity is in dispute.
            if (e instanceof Debit d && d.at()<=cutoff)
                maxDebit.merge(month(d.at()),valueOf(d.amount()),BigInteger::add);
            if (e instanceof Credit c && c.at()<=cutoff)
                maxCredit.merge(month(c.at()),valueOf(c.amount()),BigInteger::add);
        }
        // A reused ID confined to budget entries invalidates their affected revisions.
        // A collision involving financial data still requires global quarantine.
        Set<String> financialCollisions=new TreeSet<>();
        for (Event e:input) if (collisions.contains(e.id()) && !(e instanceof BudgetEntry))
            financialCollisions.add(e.id());
        for (Event e:input) if (e instanceof BudgetEntry b)
            acceptLimit(b,collisions.contains(e.id()));
        for (String id:collisions) unique.remove(id);
        for (String id:financialCollisions) conflicts.add("event:"+id);
        months.addAll(maxDebit.keySet()); months.addAll(maxCredit.keySet());
        for (Event e:unique.values()) {
            if (e instanceof Debit d && d.at()<=cutoff) {
                debits.put(d.id(),d);
                add(d.id(),new Claim(d.reference(),d.rank(),d.status()));
            } else if (e instanceof Evidence f) {
                add(f.target(),new Claim(f.reference(),f.rank(),f.status()));
            } else if (e instanceof Answer a) {
                String key = a.target()+"/"+a.other();
                if (!a.other().equals(NONE) && a.target().compareTo(a.other())>0)
                    key=a.other()+"/"+a.target();
                answers.merge(key,a,(x,y) -> x.seen()>y.seen() ? x : y);
            } else if (e instanceof Credit c && c.at()<=cutoff) {
                if (NONE.equals(c.key())) {
                    // Keep unkeyed credits visible without inventing distinct cash movements.
                    pending.add("unkeyed:"+c.id());
                    unkeyed.merge(month(c.at()),valueOf(c.amount()),BigInteger::add);
                    continue;
                }
                creditVariants.computeIfAbsent(c.key(),k->new ArrayList<>()).add(c);
                Credit previous=cash.putIfAbsent(c.key(),c);
                if (previous!=null && !previous.equivalent(c)) conflicts.add("credit:"+c.key());
            } else if (e instanceof ClassifyCredit r) {
                classifyVariants.computeIfAbsent(r.key(),k->new ArrayList<>()).add(r);
                ClassifyCredit previous=classifications.putIfAbsent(r.key(),r);
                if (previous!=null && !previous.equivalent(r)) conflicts.add("credit:"+r.key());
            } else if (e instanceof CancelCredit r && r.at()<=cutoff) {
                Long at=cancelled.putIfAbsent(r.key(),r.at());
                if (at!=null && at!=r.at()) conflicts.add("cancel:"+r.key());
            }
        }
        for (var entry:classifications.entrySet()) {
            String key=entry.getKey(); ClassifyCredit r=entry.getValue();
            if (conflicts.contains("credit:"+key)) continue;
            Credit base=cash.get(key);
            if (base==null) { pending.add("classify:"+key); continue; }
            if (base.kind()==Kind.HELD) {
                cash.put(key,new Credit(base.id(),base.seen(),base.at(),base.key(),base.amount(),
                        r.kind(),r.excessIsIncome(),r.shares()));
            } else if (base.kind()!=r.kind() || base.excessIsIncome()!=r.excessIsIncome() ||
                    !base.shares().equals(r.shares())) {
                conflicts.add("credit:"+key);
            }
        }
        for (String id:claims.keySet()) if (!debits.containsKey(id)) pending.add("missing:"+id);
        for (String key:cancelled.keySet()) {
            if (!cash.containsKey(key)) pending.add("cancel:"+key);
            else if (cancelled.get(key)<cash.get(key).at()) conflicts.add("cancel:"+key);
        }
        for (Credit c:cash.values()) {
            if (conflicts.contains("credit:"+c.key())) continue;
            Long cancelAt=cancelled.get(c.key());
            if (cancelAt!=null) {
                if (!restatement || cancelAt<cutoff) continue;
                optionalCreditKeys.add(c.key());
            } else if (restatement && c.at()==cutoff) {
                optionalCreditKeys.add(c.key());
            }
            credits.add(c);
            for (Share s:c.shares()) {
                Debit d=debits.get(s.debitId());
                if (d==null) pending.add("link:"+c.key());
                else if (d.at()>c.at()) conflicts.add("chronology:"+c.key());
            }
        }
        credits.sort(Comparator.comparingLong(Credit::at).thenComparing(Credit::key));
    }

    private void add(String id, Claim claim) {
        claims.computeIfAbsent(id,k->new ArrayList<>()).add(claim);
    }
    /** Reference and lifecycle have separate reliability rankings. */
    private String reference(Debit d) {
        for (Rank r:List.of(Rank.VERIFIED,Rank.BANK)) {
            Set<String> ids=new TreeSet<>();
            for (Claim c:claims.get(d.id())) if (c.rank()==r && !NONE.equals(c.ref())) ids.add(c.ref());
            if (ids.size()>1) { conflicts.add("identity:"+d.id()); return NONE; }
            if (ids.size()==1) return ids.iterator().next();
        }
        return NONE;
    }

    private void prepare() {
        Map<String,List<Debit>> buckets=new TreeMap<>();
        for (Debit d:debits.values()) {
            String ref=reference(d);
            String key=NONE.equals(ref) ? "U:"+d.id() : "R:"+ref;
            buckets.computeIfAbsent(key,k->new ArrayList<>()).add(d);
        }
        for (var entry:buckets.entrySet()) {
            List<Debit> rows=entry.getValue();
            Debit first=rows.get(0);
            boolean identified=entry.getKey().startsWith("R:");
            if (rows.stream().anyMatch(d->d.amount()!=first.amount() ||
                    !month(d.at()).equals(month(first.at())))) {
                conflicts.add("fields:"+entry.getKey()); continue;
            }
            Rank top=Rank.APP;
            Set<Status> states=EnumSet.noneOf(Status.class);
            for (Debit d:rows) for (Claim c:claims.get(d.id())) {
                if (c.status()==Status.UNKNOWN || c.rank().compareTo(top)<0) continue;
                if (c.rank()!=top) { top=c.rank(); states.clear(); }
                states.add(c.status());
            }
            boolean strong=top!=Rank.APP, posted=states.contains(Status.POSTED);
            boolean negative=states.contains(Status.FAILED) || states.contains(Status.VOID);
            if (strong && posted && negative) {
                conflicts.add("status:"+entry.getKey()); continue;
            }
            if (strong && negative) continue;
            Unit unit=new Unit(rows,identified,strong && posted,posted && !negative);
            if (unit.required() && identified) groups.add(new Group(unit));
            else {
                choices.add(unit);
                for (Debit d:rows) pending.add(d.id());
            }
        }
        // All reference anchors are created before anonymous observations can join them.
        choices.sort(Comparator.comparing(Unit::fixedId).reversed().thenComparing(u->u.first().id()));
        for (YearMonth m:months) bounds.put(m,new Bounds());
    }

    /** Restricted growth enumeration of partitions, with a separate absent option. */
    private void walk(int index,int weakErrors) {
        if (overflow) return;
        if (index==choices.size()) {
            walkCredits(0,weakErrors); return;
        }
        Unit unit=choices.get(index);
        if (!unit.required()) walk(index+1,weakErrors+(unit.preferPaid()?1:0));
        if (overflow) return;
        int errors=weakErrors+(unit.preferPaid()?0:1);
        for (int i=0;i<groups.size();i++) {
            Group g=groups.get(i);
            if (!g.accepts(unit)) continue;
            int old=g.rows.size();
            g.rows.addAll(unit.rows());
            walk(index+1,errors);
            g.rows.subList(old,g.rows.size()).clear();
            if (overflow) return;
        }
        groups.add(new Group(unit));
        walk(index+1,errors);
        groups.remove(groups.size()-1);
    }

    private void walkCredits(int optIndex,int weakErrors) {
        if (overflow) return;
        if (optIndex==optionalCreditIndices.size()) {
            if (worlds==MAX_WORLDS) { overflow=true; return; }
            evaluate(weakErrors); return;
        }
        int ci=optionalCreditIndices.get(optIndex);
        creditIncluded[ci]=true;
        walkCredits(optIndex+1,weakErrors);
        if (overflow) return;
        creditIncluded[ci]=false;
        walkCredits(optIndex+1,weakErrors);
        creditIncluded[ci]=true;
    }

    private void evaluate(int weakErrors) {
        worlds++;
        Map<String,Integer> owner=new HashMap<>();
        long[] balance=new long[groups.size()];
        for (int i=0;i<groups.size();i++) {
            Group g=groups.get(i);
            balance[i]=g.amount;
            for (Debit d:g.rows) owner.put(d.id(),i);
        }
        Map<YearMonth,BigInteger> spend=new HashMap<>(), income=new HashMap<>(), possible=new HashMap<>();
        List<Receipt> receipts=new ArrayList<>();
        for (int ci=0;ci<credits.size();ci++) {
            if (creditIncluded!=null && !creditIncluded[ci]) continue;
            Credit c=credits.get(ci);
            List<Allocation> applied=new ArrayList<>();
            long left=c.amount(), held=0;
            for (Share share:c.shares()) {
                if (left==0) break;
                Integer index=owner.get(share.debitId());
                long cap=Math.min(left,share.max());
                if (index==null || debits.get(share.debitId()).at()>c.at()) {
                    held+=cap; left-=cap; continue; // reserve unavailable target's share
                }
                long x=Math.min(cap,balance[index]);
                if (x>0) {
                    balance[index]-=x; left-=x;
                    applied.add(new Allocation(groups.get(index).rows.get(0).id(),x));
                }
            }
            long external=(c.kind()==Kind.INCOME ||
                    (c.excessIsIncome() && !c.shares().isEmpty())) ? left : 0;
            held+=left-external;
            if (held>0) pending.add("held:"+c.key());
            receipts.add(new Receipt(c.key(),c.amount(),applied,external,held));
            income.merge(month(c.at()),valueOf(external),BigInteger::add);
            // Held funds could be reclassified later. This upper envelope is conservative.
            possible.merge(month(c.at()),valueOf(external+held),BigInteger::add);
        }
        List<Posting> postings=new ArrayList<>();
        for (int i=0;i<groups.size();i++) {
            Group g=groups.get(i);
            spend.merge(g.period,valueOf(balance[i]),BigInteger::add);
            postings.add(new Posting(g.rows.get(0).id(),g.rows.stream().map(Debit::id).toList(),
                                     g.amount,balance[i]));
        }
        for (YearMonth m:months) bounds.get(m).include(spend.getOrDefault(m,ZERO),
                income.getOrDefault(m,ZERO),possible.getOrDefault(m,ZERO));
        int errors=0;
        for (Answer a:answers.values()) {
            if (!debits.containsKey(a.target()) ||
                    (!NONE.equals(a.other()) && !debits.containsKey(a.other()))) continue;
            Integer i=owner.get(a.target()), j=owner.get(a.other());
            boolean agrees=switch(a.kind()) {
                case PAID -> i!=null;
                case NOT_PAID -> i==null;
                case SAME -> i!=null && i.equals(j);
                case DISTINCT -> i!=null && j!=null && !i.equals(j);
                case UNSURE -> true;
            };
            if (!agrees) errors++;
        }
        World w=new World(spend,income,postings,receipts,errors,weakErrors);
        if (w.betterThan(selected)) selected=w;
    }

    private Snapshot finish() {
        Map<YearMonth,Period> result=new TreeMap<>();
        boolean wide=overflow || !conflicts.isEmpty();
        for (YearMonth m:months) {
            Bounds b=bounds.get(m);
            Range e=new Range(wide?ZERO:b.low,selected.spend().getOrDefault(m,ZERO),
                    wide?maxDebit.getOrDefault(m,ZERO):b.high);
            Range i=new Range(wide?ZERO:b.incomeLow,selected.income().getOrDefault(m,ZERO),
                    wide?maxCredit.getOrDefault(m,ZERO):b.incomeHigh.add(unkeyed.getOrDefault(m,ZERO)));
            result.put(m,new Period(budgets.getOrDefault(m,0L),e,i));
        }
        return new Snapshot(cutoff,result,selected.postings(),selected.receipts(),pending,conflicts,worlds,overflow);
    }
}
