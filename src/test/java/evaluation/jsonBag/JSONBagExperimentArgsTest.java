package evaluation.jsonBag;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

public class JSONBagExperimentArgsTest {

    @Test
    public void seedBaseProducesAnArithmeticSequence() {
        long[] seeds = JSONBagValueFunctionExperiments.seeds(5, 20291201L);
        assertArrayEquals(new long[]{20291201L, 20291202L, 20291203L, 20291204L, 20291205L}, seeds);
    }

    @Test
    public void repeatedCallsWithABaseAreIdentical() {
        assertArrayEquals(JSONBagValueFunctionExperiments.seeds(50, 7L),
                JSONBagValueFunctionExperiments.seeds(50, 7L));
    }

    @Test
    public void zeroBaseAsksTheCallerToDrawFreshSeeds() {
        assertNull("a zero base must not return a fixed sequence", JSONBagValueFunctionExperiments.seeds(8, 0L));
        long[] first = JSONBagValueFunctionExperiments.randomSeeds(8);
        long[] second = JSONBagValueFunctionExperiments.randomSeeds(8);
        assertEquals(8, first.length);
        assertNotEquals("a zero base must not produce a fixed sequence", first[0], first[1]);
        boolean differs = false;
        for (int i = 0; i < first.length; i++)
            if (first[i] != second[i])
                differs = true;
        assertEquals(true, differs);
    }
}
