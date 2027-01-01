package practice;

import static org.junit.Assert.*;
import static practice.PracticeSession.*;
import org.junit.Test;

public class PracticeSessionTest {
    @Test public void confirmationCannotCertify() {
        var s=new PracticeSession(Case.TWO_PAYMENTS,75000,100000);
        assertEquals("travel",s.view().target());
        s.advance(Reply.YES);
        assertEquals("food",s.view().target());
        s.advance(Reply.YES);
        assertEquals(88000,s.view().estimate());
        assertEquals(0,s.view().alert());
        s.reveal(false);
        assertEquals(81000,s.view().estimate());
        assertEquals(80,s.view().alert());
    }
    @Test public void lateReplyDoesNotCountTwice(){
        var s=new PracticeSession(Case.TWO_PAYMENTS,75000,100000);
        s.advance(Reply.SILENT);
        assertEquals("travel",s.pending());
        if(s.view().action().equals("ASK")) s.advance(Reply.YES);
        long before=s.view().estimate();
        s.lateReply(true);
        assertTrue(s.view().estimate()>before);
        assertEquals(0,s.view().alert());
        assertThrows(IllegalStateException.class,()->s.lateReply(false));
    }
    @Test public void bankWait(){
        var s=new PracticeSession(Case.BANK_UPDATE,75000,100000);
        assertEquals("WAIT",s.view().action());
        s.advance(Reply.NONE);
        assertEquals("food",s.view().target());
        s.advance(Reply.NO);
        assertEquals(1,s.view().questions());
        s.reveal(true);
        assertEquals(88600,s.view().low());
        assertEquals(80,s.view().alert());
    }
    @Test public void skipNoisy(){
        var s=new PracticeSession(Case.NOISY,75000,100000);
        assertEquals("SKIP",s.view().action());
        s.reveal(true);
        assertEquals(0,s.view().questions());
        assertEquals(88000,s.view().estimate());
    }
    @Test public void fullLimitOnlyAfterEvidence(){
        var s=new PracticeSession(Case.TWO_PAYMENTS,93000,100000);
        assertEquals(80,s.view().alert());
        s.advance(Reply.YES);
        s.advance(Reply.YES);
        assertEquals(80,s.view().alert());
        s.reveal(true);
        assertEquals(106000,s.view().estimate());
        assertEquals(100,s.view().alert());
        assertThrows(IllegalStateException.class,()->s.reveal(false));
    }
    @Test public void noCrossSessionState(){
        for(Case mode:Case.values())for(long base:new long[]{75000,93000})
            for(Reply a:new Reply[]{Reply.YES,Reply.NO,Reply.SILENT})
                for(Reply b:new Reply[]{Reply.YES,Reply.NO,Reply.SILENT}){
                    var s=new PracticeSession(mode,base,100000);
                    if(s.view().action().equals("WAIT"))s.advance(Reply.NONE);
                    if(s.view().action().equals("ASK"))s.advance(a);
                    if(s.view().action().equals("ASK"))s.advance(b);
                    assertTrue(s.view().questions()<=2);
                    assertEquals(base,s.view().low());
                    assertEquals(base==75000?0:80,s.view().alert());
                    s.reveal(false);
                    assertEquals(base+s.amount("food"),s.view().estimate());
                }
    }
}
