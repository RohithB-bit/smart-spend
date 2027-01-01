package com.example.smartspend.lab;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.example.smartspend.lab.PaymentStream.Outcome.*;

public class PaymentStreamTest {
    private final PaymentStream stream = new PaymentStream(75000,100000);
    private static final String FIRST = "Rs.100 debited via UPI Ref 101";
    @Test public void delayedRepeatAndSeparateEqualDebits() {
        assertEquals(80,stream.accept(FIRST).newAlert());
        assertEquals(90000,stream.accept("INR 50 paid Ref 102").total());
        assertEquals(new PaymentStream.Result(DUPLICATE,90000,0),stream.accept(FIRST));
        assertEquals(new PaymentStream.Result(COUNTED,100000,100),stream.accept("Rs.100 paid Ref 103"));
        assertEquals(0,stream.accept("Rs.100 paid Ref 104").newAlert());
    }
    @Test public void failureDoesNotReserveReference() {
        assertEquals(new PaymentStream.Result(IGNORED,75000,0),
                stream.accept("UPI failed. Rs.100 not debited Ref 101"));
        assertEquals(85000,stream.accept(FIRST).total());
    }
    @Test public void conflictingOrUncertainRecordsDoNotChangeTotal() {
        stream.accept(FIRST);
        for(String text:new String[]{"Rs.20 paid Ref 101","Rs.50 paid","UPI pending Ref 105",
                "INR 100 reversed Ref 101","Rs.50 paid Ref 105 Ref 106"})
            assertEquals(new PaymentStream.Result(REVIEW,85000,0),stream.accept(text));
    }
    @Test public void separateSessionsAndExistingThreshold() {
        stream.accept(FIRST);
        var other = new PaymentStream(80000,100000);
        assertEquals(new PaymentStream.Result(COUNTED,90000,0),other.accept(FIRST));
    }
}
