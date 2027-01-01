package com.example.smartspend;

import com.example.smartspend.firebase.Repayments;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class RepaymentsTest {
    @Test public void excessIsIncome() {
        var empty=new Repayments(null);
        assertEquals(new Repayments.Split(10000,5000),empty.split("d",10000,15000));
        assertEquals(new Repayments.Split(5995,9005),ledger.split("d1",10000,15000));
        assertEquals(new Repayments.Split(0,15000),empty.split(null,0,15000));
        assertEquals(new Repayments.Split(8000,0),empty.split("d",10000,8000));
    }
    @Test public void cumulativeAlerts() {
        var income=new Repayments.Income(40000,0);
        assertEquals(0,income.crossing(9999,100000));
        assertEquals(50,income.crossing(10000,100000));
        assertEquals(50,income.crossing(20000,100000));
        assertEquals(100,income.crossing(60000,100000));
        assertEquals(0,new Repayments.Income(60000,50).crossing(39999,100000));
        assertEquals(100,new Repayments.Income(60000,50).crossing(40000,100000));
        assertEquals(0,new Repayments.Income(100000,100).crossing(1,100000));
        assertEquals(0,income.crossing(0,10000));
        assertEquals(0,income.crossing(10000,100001));
    }
    @Test public void resetAndLegacyEntries() {
        var rows=Map.of("c1",Map.of("debit","a","paise",300L,"received",4L),
                "c2",Map.of("received",5L,"income",55000L,"incomeAlert",50L,"period","Daily"));
        assertEquals(new Repayments.Income(55000,50),Repayments.income(rows,4,6,"Daily"));
        assertEquals(new Repayments.Income(0,0),Repayments.income(rows,6,7,"Daily"));
        assertEquals(new Repayments.Income(55000,0),Repayments.income(rows,1,6,"Weekly"));
    }
    private final Repayments ledger=new Repayments(Map.of("c1",Map.of("debit","d1","paise",4005L)));
    @Test public void partialReturnsOnlyReduceOriginalDebit() {
        assertEquals(59.95,ledger.net("d1",100),0.0001);
        assertEquals(100,ledger.net("d2",100),0);
        assertEquals(100,new Repayments(null).net("d1",100),0);
    }
    @Test public void rejectDuplicatesAndOverpayments() {
        assertFalse(ledger.accepts("c1","d2",4005,10000,2,1));
        assertFalse(ledger.accepts("c2","d1",5996,10000,2,1));
        assertFalse(ledger.accepts("d1","d1",100,10000,2,1));
        assertFalse(ledger.accepts("c2","d1",100,10000,1,2));
        assertTrue(ledger.accepts("c2","d1",5995,10000,2,1));
    }
    @Test public void fullReturnNeverCreatesExtraAllowance() {
        var full=new Repayments(Map.of("c1",Map.of("debit","d1","paise",4005L),
                "c2",Map.of("debit","d1","paise",5995L)));
        assertEquals(0,full.remaining("d1",10000));
        assertEquals(0,full.remaining("d1",9000));
        assertFalse(full.accepts("c3","d1",1,10000,3,1));
    }
}
