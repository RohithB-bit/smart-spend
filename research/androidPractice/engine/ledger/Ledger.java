package ledger;

import static ledger.Model.*;
import java.util.*;

/** Single writer. All accepted events are immutable. Decision history is append-only. */
public final class Ledger {
    /** Initial alert plus at most one reactivation after explicit correction per period, channel and level. */
    static final int MAX_ALERT_EPISODES = 2;

    private final List<Event> journal=new ArrayList<>();
    private final Set<String> delivered=new HashSet<>();
    private final List<Notice> history=new ArrayList<>();
    // Count of checkpoint events whose historical decisions used the original policy.
    private int legacyCount;
    synchronized int legacyCount() { return legacyCount; }

    private int fixedLimitCount;
    synchronized int fixedLimitCount() { return fixedLimitCount; }

    // Count of checkpoint events decided before alert reactivation after correction was enabled.
    private int noRecoveryCount;
    synchronized int noRecoveryCount() { return noRecoveryCount; }

    // Count of checkpoint events restated under the pre-EventOrdering inclusive same-second rule.
    private int strictRestateCount;
    synchronized int strictRestateCount() { return strictRestateCount; }

    // Count of checkpoint events decided under the pre-ConflictIsolation global credit conflict veto.
    private int globalCreditConflictCount;
    synchronized int globalCreditConflictCount() { return globalCreditConflictCount; }

    static Ledger restore(List<Event> events,int legacyCount,int fixedLimitCount) {
        return restore(events,legacyCount,fixedLimitCount,0,0,0);
    }

    static Ledger restore(List<Event> events,int legacyCount,int fixedLimitCount,int noRecoveryCount) {
        return restore(events,legacyCount,fixedLimitCount,noRecoveryCount,0,0);
    }

    static Ledger restore(List<Event> events,int legacyCount,int fixedLimitCount,
                          int noRecoveryCount,int strictRestateCount) {
        return restore(events,legacyCount,fixedLimitCount,noRecoveryCount,strictRestateCount,0);
    }

    static Ledger restore(List<Event> events,int legacyCount,int fixedLimitCount,
                          int noRecoveryCount,int strictRestateCount,int globalCreditConflictCount) {
        Ledger l=new Ledger();
        for (Event e:events) {
            int idx=l.journal.size();
            l.apply(e,idx<legacyCount,idx<fixedLimitCount,idx<noRecoveryCount,
                    idx<strictRestateCount,idx<globalCreditConflictCount);
        }
        l.fixedLimitCount=fixedLimitCount;
        l.legacyCount=legacyCount;
        l.noRecoveryCount=noRecoveryCount;
        l.strictRestateCount=strictRestateCount;
        l.globalCreditConflictCount=globalCreditConflictCount;
        if ((legacyCount==events.size() && legacyCount>0) ||
                (globalCreditConflictCount==events.size() && globalCreditConflictCount>0))
            l.current=Projection.rebuild(l.journal,l.current.clock());
        return l;
    }

    private Snapshot current=Projection.rebuild(List.of(),0);

    public synchronized Snapshot snapshot() { return current; }
    public synchronized List<Notice> history() { return List.copyOf(history); }
    public synchronized Prefix prefix() { return new Prefix(journal,current,history); }

    /** Returns only new logical issues, never old issues on retry. No external messaging. */
    public synchronized List<Notice> append(Event event) {
        return apply(event,false,false,false,false,false);
    }

    private List<Notice> apply(Event event,boolean legacy,boolean fixedLimits,
                               boolean suppressRecovery,boolean strictRestate,boolean globalCreditConflict) {
        Objects.requireNonNull(event);
        String key=Journal.deliveryIdentity(event);
        if (delivered.contains(key)) return List.of();
        if (event.seen()<current.clock()) throw new IllegalArgumentException("arrival clock went backwards");
        List<Event> next=new ArrayList<>(journal);
        next.add(event);
        Snapshot view=Projection.rebuild(next,event.seen(),legacy,globalCreditConflict);
        List<Notice> issued=decide(next,view,legacy,fixedLimits,suppressRecovery,strictRestate,globalCreditConflict);
        journal.add(event); delivered.add(key); current=view; history.addAll(issued);
        return List.copyOf(issued);
    }

    private static boolean usable(Snapshot s,boolean legacy,boolean fixedLimits,boolean globalCreditConflict) {
        // Old checkpoints used a global veto for budget disputes and credit conflicts.
        for (String problem:s.quarantine()) {
            if (problem.startsWith("budget:")) {
                if (fixedLimits) return false;
                continue;
            }
            if (problem.startsWith("credit:")) {
                if (globalCreditConflict || legacy) return false;
                continue;
            }
            return false;
        }
        return !s.overflow() || (!legacy && s.periods().size()>1);
    }

    private List<Notice> decide(List<Event> next, Snapshot view,boolean legacy,boolean fixedLimits,
                                boolean suppressRecovery,boolean strictRestate,boolean globalCreditConflict) {
        List<Notice> out=new ArrayList<>();
        if (!usable(view,legacy,fixedLimits,globalCreditConflict)) return out;
        var now=month(view.clock());
        var budget=view.period(now).budget();
        Set<Integer> corrected=new HashSet<>();
        for (Notice n:history)
            if (n.action()==Action.CORRECTION) corrected.add(n.corrects());

        Map<Long,Snapshot> restatements=new HashMap<>();
        for (Notice n:history) {
            if (n.action()!=Action.ALERT || corrected.contains(n.number())) continue;
            // Use today's evidence about yesterday, but no cash that moved after the alert.
            // Migrated pre-EventOrdering prefixes preserve their historical inclusive same-second restatement.
            Snapshot then=restatements.computeIfAbsent(n.issued(),
                    t->strictRestate
                            ? Projection.rebuild(next,t,legacy,globalCreditConflict)
                            : Projection.restate(next,t,legacy,globalCreditConflict));
            if (!usable(then,legacy,fixedLimits,globalCreditConflict)) continue;
            var high=then.period(n.period()).range(n.channel()).high();
            int ceiling=level(high,n.budget(),n.channel());
            if (ceiling<n.level()) {
                out.add(new Notice(history.size()+out.size()+1,Action.CORRECTION,view.clock(),
                        n.period(),n.channel(),n.level(),n.budget(),n.number(),n.budgetVersion(),false));
                corrected.add(n.number());
            }
        }

        // Track active valid threshold coverage separately from historical issued assertions.
        // An uncorrected alert remains active across refunds, repayments and budget increases.
        // An explicitly corrected alert no longer covers its threshold, permitting at most one
        // subsequent reactivation per period, channel and level to prevent oscillation spam.
        EnumMap<Channel,Integer> activeCovered=new EnumMap<>(Channel.class);
        EnumMap<Channel,Map<Integer,Integer>> episodes=new EnumMap<>(Channel.class);
        for (Notice n:history) {
            if (n.action()!=Action.ALERT || !n.period().equals(now)) continue;
            episodes.computeIfAbsent(n.channel(),k->new HashMap<>()).merge(n.level(),1,Integer::sum);
            if (suppressRecovery || !corrected.contains(n.number()))
                activeCovered.merge(n.channel(),n.level(),Math::max);
        }

        // Retain the active monthly high-water mark across revisions. A changed limit
        // changes utilization now, never the denominator of an old assertion.
        long version=view.period(now).budgetVersion();
        boolean changed=next.get(next.size()-1) instanceof BudgetUpdate u &&
                u.period().equals(now) && u.version()==version && current.period(now).budget()!=budget;
        if (budget>0) for (Channel ch:Channel.values()) {
            int known=level(view.period(now).range(ch).low(),budget,ch);
            if (known>activeCovered.getOrDefault(ch,0)) {
                int prior=episodes.getOrDefault(ch,Map.of()).getOrDefault(known,0);
                if (suppressRecovery || prior<MAX_ALERT_EPISODES)
                    out.add(new Notice(history.size()+out.size()+1,Action.ALERT,view.clock(),
                            now,ch,known,budget,0,version,changed));
            }
        }
        return out;
    }

    /** A new ledger rebuilt sequentially. The caller receives no old dispatch requests. */
    public static Ledger replay(Iterable<? extends Event> events) {
        Ledger ledger=new Ledger();
        for (Event event:events) ledger.append(event);
        return ledger;
    }
}
