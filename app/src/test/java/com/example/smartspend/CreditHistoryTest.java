package com.example.smartspend;

import com.example.smartspend.firebase.PendingCredits;
import com.example.smartspend.models.CreditHistory;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class CreditHistoryTest {
    private final String ref="sms_"+"a".repeat(64);
    private final PendingCredits.Entry pending=new PendingCredits.Entry(15000,10);
    @Test public void splitReplacesBothPendingCopies(){
        var ledger=Map.of(ref,Map.of("received",10L,"income",5000L,"paise",10000L));
        var data=CreditHistory.read(ledger,Map.of(ref,pending.fields()),Map.of(ref,pending));
        assertEquals(1,data.rows().size());
        assertEquals(15000,data.rows().get(0).total());
        assertEquals(10000,data.repaid());
        assertEquals(5000,data.income());
        assertEquals(0,data.pending());
    }
    @Test public void newestFirstWithLegacyRepayment(){
        var ledger=Map.of("old",Map.of("received",4L,"paise",1200L),
                "new",Map.of("received",12L,"income",55000L,"paise",0L));
        var data=CreditHistory.read(ledger,Map.of(ref,pending.fields()),Map.of(ref,pending));
        assertEquals(3,data.rows().size());
        assertEquals("External income",data.rows().get(0).title());
        assertEquals("Awaiting review",data.rows().get(1).title());
        assertEquals("Repayment",data.rows().get(2).title());
        assertEquals(15000,data.pending());
        assertEquals(55000,data.income());
    }
    @Test public void offlineAndEmpty(){
        assertTrue(CreditHistory.read(null,null,Map.of()).rows().isEmpty());
        assertEquals(15000,CreditHistory.read(null,null,Map.of(ref,pending)).pending());
    }
}
