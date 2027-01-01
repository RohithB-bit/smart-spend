package com.example.smartspend;

import com.example.smartspend.firebase.PendingCredits;
import com.example.smartspend.firebase.Repayments;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class PendingCreditsTest {
    private static final String A="sms_"+"a".repeat(64), B="sms_"+"b".repeat(64);
    private final Map<String,Map<String,Long>> pending=Map.of(
            A,new PendingCredits.Entry(15000,10).fields(),
            B,new PendingCredits.Entry(55000,30).fields());
    @Test public void unresolvedTotalsDoNotIncreaseIncome() {
        assertEquals(new PendingCredits.Summary(2,70000), PendingCredits.summary(pending,null));
        assertEquals(0,Repayments.income(pending,0,50,"Daily").total());
    }
    @Test public void splitIsExcludedFromQueueEvenIfOldCopyRemains() {
        var ledger=Map.of(A,Map.of("received",10L,"debit","d","paise",10000L,"income",5000L));
        assertEquals(new PendingCredits.Summary(1,55000),PendingCredits.summary(pending,ledger));
        assertEquals(5000,Repayments.income(ledger,0,50,"Daily").total());
        assertEquals(0,new Repayments(ledger).remaining("d",10000));
    }
    @Test public void malformedAndResolvedEntriesAreIgnored() {
        assertEquals(0,PendingCredits.summary(Map.of(A,Map.of("amount",-1L,"received",1L)),null).count());
        assertEquals(0,PendingCredits.summary(pending,Map.of(A,Map.of(),B,Map.of())).count());
        assertEquals(0,PendingCredits.summary(null,null).amount());
    }
}
