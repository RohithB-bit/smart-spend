package com.example.smartspend.lab;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.example.smartspend.lab.Verification.*;

public class VerificationTest {
    static final String SMS="Rs.150 debited via UPI";
    @Test public void customBudgetInput() {
        assertEquals(75005,parseRupees(" 750.05 "));
        assertEquals(0,parseRupees("0"));
        for(String invalid:new String[]{"","-1","1.234","1e4","123456789","."})
            assertEquals(-1,parseRupees(invalid));
    }
    @Test public void customBudgetChangesQuestion() {
        assertFalse(assess(75000,200000,SMS,SMS,Answer.UNKNOWN).askNow());
        assertTrue(assess(75000,120000,SMS,SMS,Answer.UNKNOWN).askNow());
        assertFalse(assess(75000,75000,SMS,SMS,Answer.UNKNOWN).askNow());
    }
    @Test public void laterReferencesOverrideEarlierGuess() {
        assertEquals(90000,assess(75000,100000,SMS+" Ref 101",SMS+" Ref 101",Answer.DISTINCT).high());
        assertEquals(105000,assess(75000,100000,SMS+" Ref 101",SMS+" Ref 102",Answer.REPEAT).low());
    }
    static Decision pair(long start, String second) {
        return assess(start,100000,SMS+" Ref 101",second,Answer.UNKNOWN);
    }
    @Test public void repeatedReference() {
        assertEquals(90000,pair(75000,SMS+" Ref 101").high());
        assertEquals(105000,pair(75000,SMS+" Ref 102").low());
    }
    @Test public void conflictingEvidence() {
        assertEquals(Status.REVIEW,pair(0,"INR 70 debited Ref 101").status());
        assertEquals(Status.REVIEW,pair(0,"INR 150 reversed").status());
    }
    @Test public void balanceAndFailure() {
        assertEquals(15200,pair(0,"Available balance Rs.18. Account debited Rs.2 via UPI").low());
        assertEquals(15000,pair(0,"UPI payment Rs.8 failed. Account not debited.").high());
    }
    @Test public void boundaryAndCorrection() {
        var d=pair(75000,SMS);
        assertTrue(d.askNow());
        assertEquals(80,d.certainBand());
        assertEquals(100,d.possibleBand());
        assertEquals(80,assess(75000,100000,SMS,SMS,Answer.REPEAT).certainBand());
        assertEquals(100,assess(75000,100000,SMS,SMS,Answer.DISTINCT).certainBand());
        assertFalse(pair(10000,SMS).askNow());
    }
    @Test public void allStartingPaise() {
        for(int start=0;start<=100000;start+=137){
            int lo=start+15000,hi=start+30000;
            var d=pair(start,SMS);
            assertEquals(lo,d.low());assertEquals(hi,d.high());
            assertEquals((lo<80000 && hi>=80000)||(lo<100000 && hi>=100000),d.askNow());
        }
        assertTrue(pair(50000,SMS).askNow());
        assertFalse(pair(49999,SMS).askNow());
        assertTrue(pair(70000,SMS).askNow());
    }
}
