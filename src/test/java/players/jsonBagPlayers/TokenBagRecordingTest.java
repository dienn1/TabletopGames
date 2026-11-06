package players.jsonBagPlayers;

import org.junit.Before;
import org.junit.Test;

import java.util.Iterator;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * The recording log only covers {@code add(int, int)}. Every other mutator must refuse to run inside a scope,
 * because rollback could not undo it.
 */
public class TokenBagRecordingTest {

    TokenDictionary dict;
    TokenBag bag;
    int alpha, beta;

    @Before
    public void setup() {
        dict = new TokenDictionary();
        alpha = dict.idOfRaw("alpha");
        beta = dict.idOfRaw("beta");
        bag = new TokenBag(dict);
        bag.add(alpha, 2);
        bag.add(beta, 1);
    }

    private void assertRefused(String what, Runnable mutation) {
        bag.startRecording();
        try {
            mutation.run();
            fail(what + " should have been refused inside a recording scope");
        } catch (IllegalStateException e) {
            assertTrue("message must name the scope: " + e.getMessage(),
                    e.getMessage().contains("recording scope"));
            assertEquals("the refused " + what + " must not have changed the bag", 2, bag.count(alpha));
            assertEquals("the refused " + what + " must not have changed the bag", 1, bag.count(beta));
        } finally {
            bag.rollback();
        }
        assertEquals("rollback after a refused mutation must still restore the bag", 2, bag.count(alpha));
        assertEquals(1, bag.count(beta));
    }

    @Test
    public void putIsRefusedInsideAScope() {
        assertRefused("put", () -> bag.put("alpha", 5));
    }

    @Test
    public void removeIsRefusedInsideAScope() {
        assertRefused("remove", () -> bag.remove("beta"));
    }

    @Test
    public void removingThroughTheEntrySetIsRefusedInsideAScope() {
        bag.startRecording();
        try {
            Iterator<Map.Entry<String, Integer>> iterator = bag.entrySet().iterator();
            iterator.next();
            iterator.remove();
            fail("the entry-set iterator must not remove inside a recording scope");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("recording scope"));
        } finally {
            bag.rollback();
        }
        assertEquals("the refused removal must not have changed the bag", 2, bag.count(alpha));
        assertEquals(1, bag.count(beta));
    }

    @Test
    public void clearIsRefusedInsideAScope() {
        assertRefused("clear", bag::clear);
    }

    @Test
    public void addAllIsRefusedInsideAScope() {
        TokenBag other = new TokenBag(dict);
        other.add(alpha, 1);
        assertRefused("addAll", () -> bag.addAll(other));
    }

    @Test
    public void addStillWorksInsideAScopeAndRollsBack() {
        bag.startRecording();
        bag.add(alpha, 3);
        assertEquals("add is the logged path and must be allowed", 5, bag.count(alpha));
        bag.rollback();
        assertEquals(2, bag.count(alpha));
    }
}
