package com.example.smartspend.advisor;
import org.junit.Test;
import static org.junit.Assert.*;
public class CountReviewTest {
    private CountReview review(long... amounts){return new CountReview(0,100000,amounts,1767199800L);}
    @Test public void screenshots(){
        for(int paid=0;paid<=2;paid++){
            var p=review(6000,7000,15000,15000);
            assertEquals(15000,p.repeated());
            assertEquals(java.util.List.of(2,3),p.group());
            p.count(paid);
            assertEquals(1,p.original(p.result().first()));
            p.answer(true);
            assertEquals(-1,p.result().first());
            assertEquals(paid*15000+7000,p.result().estimate());
            assertEquals(paid*15000+13000,p.result().maximum());
        }
    }
    @Test public void isolated(){
        for(int n=0;n<=2;n++){
            var p=review(15000,15000);
            p.count(n);
            assertEquals(n*15000,p.result().estimate());
            assertEquals(-1,p.result().first());
            assertThrows(IllegalArgumentException.class,()->p.count(1));
        }
    }
    @Test public void triples(){
        var p=review(15000,7000,15000,15000);
        assertEquals(3,p.group().size());
        assertThrows(IllegalArgumentException.class,()->p.count(4));
        p.count(2);
        assertEquals(1,p.original(p.result().first()));
        p.answer(false);
        assertEquals(30000,p.result().estimate());
    }
    @Test public void cap(){
        var p=review(1000,2000,1000,2000,3000,3000);
        assertEquals(3000,p.repeated());
        p.count(1);
        assertEquals(2000,p.repeated());
        p.count(2);
        assertEquals(-1,p.result().first());
        assertEquals(7000,p.result().minimum());
        assertEquals(9000,p.result().maximum());
    }
    @Test public void differentAmounts(){
        var p=review(6000,7000);
        assertEquals(0,p.repeated());
        p.answer(true);p.answer(true);
        assertEquals(13000,p.result().estimate());
    }
}
