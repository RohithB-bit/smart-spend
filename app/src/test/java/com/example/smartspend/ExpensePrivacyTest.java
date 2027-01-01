package com.example.smartspend;

import com.example.smartspend.firebase.BudgetThreshold;
import com.example.smartspend.firebase.Repayments;
import com.example.smartspend.models.ExpensePrivacy;
import com.example.smartspend.models.SpendTransaction;
import com.example.smartspend.utils.DateUtils;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ExpensePrivacyTest {
    private static final long DAY=1700000000000L;
    private SpendTransaction expense(String id,double amount,long time) {
        return new SpendTransaction(id,"student",amount,"Shopping","Private example",time,time);
    }
    @Test public void noFreeTextLeavesDevice() {
        var original=expense("a",20,DAY);
        var normal=ExpensePrivacy.shared(original,false).toMap();
        assertEquals("",normal.get("description"));
        assertEquals("Shopping",normal.get("category"));
        assertEquals("Private example",original.getDescription());
        var hidden=ExpensePrivacy.shared(original,true).toMap();
        assertFalse(hidden.containsValue("Shopping"));
        assertFalse(hidden.containsValue("Private example"));
        assertEquals("Private",hidden.get("category"));
        assertEquals(original.getTransactionDate(),hidden.get("transactionDate"));
    }
    @Test public void netDaysAreSortedAndRepaidExactlyOnce() {
        var expenses=List.of(expense("a",100.25,DAY),expense("b",20.75,DAY),
                expense("c",50,DAY+86400000L));
        var ledger=new Repayments(Map.of("x",Map.of("debit","a","paise",4001L)));
        var days=ExpensePrivacy.daily(expenses,ledger);
        assertEquals(2,days.size());
        assertEquals(5000,days.get(0).net());
        assertEquals(new ExpensePrivacy.Day(DateUtils.getStartOfDay(DAY),12100,8099),days.get(1));
    }
    @Test public void privacyPreservesAlertThresholds() {
        for(int n:new int[]{79999,80000,80001,99999,100000,100001}) {
            var original=expense("a",n/100.0,DAY);
            for(boolean hidden:new boolean[]{true,false}){
                var safe=ExpensePrivacy.shared(original,hidden);
                assertEquals(n,Math.round(safe.getAmount()*100));
                assertEquals(n>=100000?100:n>=80000?80:0,BudgetThreshold.next(safe.getAmount(),1000,0));
            }
        }
    }
}
