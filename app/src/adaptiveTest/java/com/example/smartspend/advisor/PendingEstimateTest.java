package com.example.smartspend.advisor;
import org.junit.Test;
import static org.junit.Assert.*;
public class PendingEstimateTest {
    private static PendingEstimate plan(long... amounts){
        return new PendingEstimate(75000,100000,amounts,1767225600L);
    }
    @Test public void twoSteps(){
        var p=plan(6000,7000);
        int first=p.view().first();
        assertTrue(first==0 || first==1);
        p.answer(true);
        assertEquals(1-first,p.view().first());
        p.answer(true);
        assertEquals(88000,p.view().estimate());
        assertEquals(75000,p.view().minimum());
        assertEquals(2,p.view().questions());
        assertThrows(IllegalStateException.class,()->p.answer(true));
    }
    @Test public void noSave(){
        var p=plan(7000);
        assertEquals(0,p.view().first());
        p.answer(false);
        assertEquals(75000,p.view().estimate());
        assertEquals(82000,p.view().maximum());
        var q=plan(7000);
        q.answer(true);
        assertEquals(82000,q.view().estimate());
    }
    @Test public void duplicateAndBoundaries(){
        for(long[] amounts:new long[][]{{15000,15000},{1},{75000},{100,200,300,400,500,600}}){
            var p=plan(amounts);
            for(int i=0;i<2 && p.view().first()>=0;i++)p.answer(true);
            assertEquals(-1,p.view().first());
            assertEquals(75000,p.view().minimum());
            assertTrue(p.view().maximum()>=p.view().estimate());
        }
        assertEquals(0,plan(1).view().questions());
    }
    @Test public void invalid(){
        assertThrows(IllegalArgumentException.class,()->plan());
        assertThrows(IllegalArgumentException.class,()->plan(0));
        assertThrows(IllegalArgumentException.class,()->plan(1,2,3,4,5,6,7));
    }
}

