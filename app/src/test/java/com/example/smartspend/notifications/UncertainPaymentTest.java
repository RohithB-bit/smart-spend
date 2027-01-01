package com.example.smartspend.notifications;
import org.junit.Test;
import static org.junit.Assert.*;

public class UncertainPaymentTest {
    @Test public void singleAmountAndStableReference(){
        String text="UPI INR 85 credited to A/c XX12 via UPI Ref 876501 pending";
        var clue=UncertainPayment.inspect("s",text);
        assertEquals("Possible credit",clue.direction());
        assertEquals(8500,clue.hint());
        assertEquals(PracticePayment.key("s","876501"),clue.id());
        assertNotEquals(clue.id(),UncertainPayment.inspect("t",text).id());
        assertEquals(PracticePayment.Action.REVIEW,PracticePayment.evaluate("s","9000000000","9000000000",text).action());
    }
    @Test public void mixedOrMalformedEvidence(){
        var mixed=UncertainPayment.inspect("s","UPI INR 3 paid Ref 1 and Rs.50 credited Ref 2");
        assertEquals("Unknown",mixed.direction());
        assertEquals(0,mixed.hint());
        assertEquals("",mixed.id());
        assertEquals("",UncertainPayment.inspect("s","UPI INR 3 paid Ref 1/8").id());
        assertEquals(0,UncertainPayment.inspect("s","UPI balance Rs.55").hint());
        assertEquals(PracticePayment.key("s","005"),UncertainPayment.inspect("s","UPI Rs.4 paid UTR 005").id());
    }
    @Test public void explicitAmountValidation(){
        assertEquals(105,UncertainPayment.paise("1.05"));
        for(String invalid:new String[]{"","0","-1","12.000","2e5","999999999","NaN"})
            assertEquals(0,UncertainPayment.paise(invalid));
    }
}
