package com.example.smartspend.notifications;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.example.smartspend.notifications.PracticePayment.*;

public class PracticePaymentTest {
    private static final String PHONE="9000000000", BODY="UPI Rs.10 debited Ref 501";
    private Decision check(String text) { return evaluate("a",PHONE,"+91 "+PHONE,text); }
    @Test public void onlyClearMissingReferenceCanBeConfirmed() {
        assertEquals(new Decision(Action.REVIEW,15000,""),check("UPI Rs.150 debited"));
        for(String text:new String[]{"UPI Rs.150 debited Ref 1 Ref 2","UPI Rs.150 debited pending",
                "UPI Rs.150 debited Ref 1a","UPI failed. Rs.150 not debited","UPI Rs.150 reversed",
                "UPI Rs.150 debited Ref 42 reversed","UPI Rs.150 debited OTP"})
            assertEquals(0,check(text).paise());
    }
    @Test public void adaptiveThresholds() {
        assertEquals(0,ReviewPolicy.crossing(64999,100000,15000));
        assertEquals(80,ReviewPolicy.crossing(65000,100000,15000));
        assertEquals(0,ReviewPolicy.crossing(80000,100000,15000));
        assertEquals(100,ReviewPolicy.crossing(85000,100000,15000));
        assertEquals(100,ReviewPolicy.crossing(70000,100000,15000+15000));
        assertEquals(0,ReviewPolicy.crossing(100000,100000,15000));
        assertEquals(0,ReviewPolicy.crossing(10000,0,15000));
    }
    @Test public void reportedMessageAndMerchantVariant() {
        var first = check("UPI Rs.100 debited Ref 101");
        assertEquals(Action.SAVE,first.action());
        assertEquals(10000,first.paise());
        assertEquals(first,evaluate("a",PHONE,"0"+PHONE,"Rs.100 debited to Zomato via UPI Ref 101"));
        assertEquals(Action.REVIEW,check("Rs.100 debited to Zomato via UPI").action());
        assertEquals(Action.SKIP,check("Rs.100 debited via SUPI Ref 101").action());
    }
    @Test public void senderMustBeEnabledAndMatch(){
        for(String enabled:new String[]{"","8000000000"})
            assertEquals(Action.SKIP,evaluate("a",enabled,PHONE,BODY).action());
        assertEquals(Action.SKIP,evaluate("a",PHONE,"XX-BANK",BODY).action());
        assertEquals(Action.SKIP,check("Rs.10 debited Ref 501").action());
    }
    @Test public void referenceIsScopedToStudentAndStableAcrossConflicts(){
        var first=check(BODY);
        assertEquals(Action.SAVE,first.action());
        assertEquals(1000,first.paise());
        assertEquals(first.key(),check("UPI INR 12.50 paid Reference: 501").key());
        assertNotEquals(first.key(),check(BODY+"0").key());
        assertNotEquals(first.key(),evaluate("b",PHONE,PHONE,BODY).key());
    }
    @Test public void failuresAndSensitiveMessages(){
        for(String msg:new String[]{"UPI failed. Rs.100 not debited Ref 103","UPI OTP Rs.1 paid Ref 1",
                "UPI INR 5 credited Ref 501 OTP","UPI SmartSpend Rs.10 paid Ref 501"})
            assertEquals(Action.SKIP,check(msg).action());
    }
    @Test public void creditsNeverAutomaticallySaveAsDebits() {
        var credit=check("UPI Rs.40.05 credited Ref 9802");
        assertEquals(Action.CREDIT,credit.action());
        assertEquals(4005,credit.paise());
        assertEquals(Action.CREDIT,check("UPI INR 5 credited Ref 501").action());
        assertEquals(new Decision(Action.REVIEW,0,""),check("UPI INR 5 credited Ref 501 pending"));
        assertEquals(Action.SKIP,check("UPI Rs.40 credited").action());
        assertEquals(Action.SKIP,check("UPI Rs.0 credited Ref 9802").action());
        assertEquals(Action.SKIP,evaluate("a",PHONE,"8000000000","UPI Rs.40 credited Ref 9802").action());
    }
    @Test public void creditVariantsUseThePaymentAmountAndSameReference(){
        var expected=check("UPI Rs.100.09 credited Ref 710");
        assertEquals(Action.CREDIT,expected.action());
        assertEquals(10009,expected.paise());
        for(String body:new String[]{"UPI Rs.100.09 credited Ref 710. Balance INR 500",
                "INR 100.09 credited via UPI Ref 710","UPI received Rs.100.09 Ref 710",
                "UPI INR 100.09 received from Ravi Ref 710","UPI account credited by INR 100.09 Ref 710"})
            assertEquals(body,expected,check(body));
    }
    @Test public void incompleteAndMixedEvidenceCannotPost(){
        for(String body:new String[]{"UPI Rs.10 debited? Ref 71","UPI INR 20 not paid Ref 71",
                "UPI Rs.10 paid and INR 20 sent to vendor Ref 71","UPI Rs.50 credited Ref 71/22",
                "UPI Rs.10 credited Ref 71 UTR 25","UPI INR 80 received Ref 71 failed",
                "UPI INR 50 credited Ref 71. Balance Rs.20 debited","UPI Rs.2 credited Ref 71 pending",
                "UPI INR 3.005 credited Ref 71","UPI INR 1 debited Ref 71 sample only",
                "UPI INR 50 paid Ref 71 scheduled","UPI Rs.8 paid Ref 71 and Rs.4 received Ref 72"}){
            var d=check(body);
            assertTrue(body,d.action()==Action.SKIP||d.action()==Action.REVIEW);
            assertEquals(body,0,d.paise());
        }
    }
    @Test public void newReferencesMatchAcrossFormats(){
        var credit=check("UPI INR 85 credited Ref 0019");
        assertEquals(credit,check("UPI INR 85 credited to A/c XX12 via UPI Ref 0019"));
        assertEquals(credit,check("UPI received Rs.85 from Ravi Kumar. UTR 0019"));
        assertEquals(credit,check("UPI INR 85 credited RRN: 0019. Available balance INR 905"));
        var debit=check("UPI INR 85 paid Ref 0019");
        assertEquals(Action.SAVE,debit.action());
        assertEquals(debit,check("Rs.85 paid to Food Court via UPI. UTR 0019"));
        assertEquals(debit,check("UPI successful payment INR 85 RRN 0019"));
        assertNotEquals(debit.key(),check("UPI successful payment INR 85 RRN 19").key());
    }
    @Test public void namesAndReferenceVariantsCannotOverrideConflicts(){
        for(String m:new String[]{"UPI INR 85 received from Ravi Failed Ref 71",
                "UPI INR 85 paid to Tea House RRN 71 reversed",
                "UPI received INR 85 from Ravi paid UTR 71",
                "UPI INR 85 credited Ref 71 RRN 71",
                "UPI INR 85 credited UTR 71. Available balance INR 10 paid",
                "UPI INR 85 paid to Food Court UTR 71-2",
                "UPI INR 85 received from Ravi Kumar RRN 71 pending"}){
            assertEquals(m,new Decision(Action.REVIEW,0,""),check(m));
        }
    }
    @Test public void ambiguousEvidence(){
        for(String msg:new String[]{"UPI Rs.20 paid","UPI Rs.20 paid Ref 501a","UPI Rs.10 paid Ref 1 Ref 2",
                "UPI Rs.10 paid Ref 1 reversed","UPI Rs.10 debited Ref 1 pending"})
            assertEquals(Action.REVIEW,check(msg).action());
    }
}

