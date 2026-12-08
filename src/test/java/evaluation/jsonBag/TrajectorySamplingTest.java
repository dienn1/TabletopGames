package evaluation.jsonBag;

import com.google.gson.JsonPrimitive;
import org.junit.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TrajectorySamplingTest {

    private static TrajectoryJsonlReader.State state(int step, String event, int round, int turn) {
        int player = "TURN_OVER".equals(event) ? turn : -1;
        return new TrajectoryJsonlReader.State(step, event, step, round, turn, player, new JsonPrimitive(step));
    }

    /**
     * Two full rounds of a four-player game: initial state, eight turn-over states, terminal state.
     */
    private static List<TrajectoryJsonlReader.State> fourPlayerTrajectory() {
        List<TrajectoryJsonlReader.State> states = new ArrayList<>();
        states.add(state(0, "ABOUT_TO_START", 0, 0));
        int step = 1;
        for (int round = 0; round < 2; round++)
            for (int turn = 0; turn < 4; turn++)
                states.add(state(step++, "TURN_OVER", round, turn));
        states.add(state(step, "GAME_OVER", 2, 0));
        return states;
    }

    @Test
    public void fullSelectsEveryState() {
        List<TrajectoryJsonlReader.State> states = fourPlayerTrajectory();
        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.FULL, 1L);
        for (boolean value : selected)
            assertTrue(value);
    }

    @Test
    public void intervalSelectsEveryNthTurnOverByOrdinal() {
        List<TrajectoryJsonlReader.State> states = fourPlayerTrajectory();
        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.INTERVAL, 1L);

        assertFalse("the initial state is not after n turns", selected[0]);
        for (int i = 1; i <= 8; i++)
            assertEquals("TURN_OVER ordinal " + i + " is selected only every fourth time", i % 4 == 0, selected[i]);
        assertTrue("terminal state must always be selected", selected[9]);
        assertEquals(3, count(selected));
    }

    @Test
    public void intervalIgnoresTheTurnCounter() {
        // CantStop and Dots and Boxes never advance the game's turn counter per player, and Sea Salt and Paper
        // advances it per phase; the ordinal rule must not depend on it.
        List<TrajectoryJsonlReader.State> states = new ArrayList<>();
        states.add(state(0, "ABOUT_TO_START", 0, 0));
        for (int i = 1; i <= 12; i++)
            states.add(state(i, "TURN_OVER", 0, 0));
        states.add(state(13, "GAME_OVER", 0, 0));

        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.INTERVAL, 1L);

        assertEquals(List.of(4, 8, 12, 13), selectedIndices(selected));
    }

    @Test
    public void intervalIncludesTerminalWhenTheGameEndsMidRound() {
        List<TrajectoryJsonlReader.State> states = List.of(
                state(0, "ABOUT_TO_START", 0, 0),
                state(1, "TURN_OVER", 0, 0),
                state(2, "TURN_OVER", 0, 1),
                state(3, "GAME_OVER", 0, 2));
        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.INTERVAL, 1L);
        assertFalse(selected[1]);
        assertFalse(selected[2]);
        assertTrue(selected[3]);
        assertEquals(1, count(selected));
    }

    @Test
    public void randomIsDeterministicForTheSameSeed() {
        List<TrajectoryJsonlReader.State> states = longTrajectory(400);
        boolean[] first = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.RANDOM, 42L);
        boolean[] second = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.RANDOM, 42L);
        boolean[] other = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.RANDOM, 43L);
        assertTrue(java.util.Arrays.equals(first, second));
        assertFalse(java.util.Arrays.equals(first, other));
    }

    @Test
    public void randomDensityApproachesOneOverNPlayers() {
        List<TrajectoryJsonlReader.State> states = longTrajectory(8000);
        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.RANDOM, 7L);
        double density = count(selected) / (double) selected.length;
        assertEquals(0.25, density, 0.03);
    }

    @Test
    public void randomAlwaysIncludesTheTerminalState() {
        List<TrajectoryJsonlReader.State> states = longTrajectory(10);
        boolean[] selected = TrajectorySampling.select(states, 4, TrajectorySampling.Mode.RANDOM, 3L);
        assertTrue("the terminal state must be selected whatever the draw", selected[selected.length - 1]);
    }

    @Test
    public void randomSeedDependsOnTrajectoryId() {
        assertTrue(TrajectorySampling.seedFor("a") != TrajectorySampling.seedFor("b"));
        assertEquals(TrajectorySampling.seedFor("a"), TrajectorySampling.seedFor("a"));
    }

    @Test
    public void filterKeepsOrderOfSelectedStates() {
        List<TrajectoryJsonlReader.State> states = fourPlayerTrajectory();
        List<TrajectoryJsonlReader.State> filtered = TrajectorySampling.filter(
                states, 4, TrajectorySampling.Mode.INTERVAL, "traj", null);
        assertEquals(List.of(4, 8, 9), filtered.stream().map(TrajectoryJsonlReader.State::step).toList());
        assertSame("a full mode filter is the identity", states, TrajectorySampling.filter(
                states, 4, TrajectorySampling.Mode.FULL, "traj", null));
    }

    @Test
    public void maskIsAllTrueForLegacyMode() {
        List<TrajectoryJsonlReader.State> states = fourPlayerTrajectory();
        boolean[] mask = TrajectorySampling.mask(states, 4, null, "traj", null);
        for (boolean value : mask)
            assertTrue(value);
    }

    @Test
    public void rejectsUnknownMode() {
        try {
            TrajectorySampling.parseMode("sometimes");
            fail("expected the mode to be rejected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("sometimes"));
        }
    }

    @Test
    public void optionsRequireSamplingForPaths() {
        try {
            TrajectorySampling.Options.parse(new String[]{"game", "--out", "x"}, 1);
            fail("expected --out without --sampling to be rejected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("--sampling"));
        }
    }

    @Test
    public void optionsParseSamplingAndPaths() {
        TrajectorySampling.Options options = TrajectorySampling.Options.parse(
                new String[]{"game", "--sampling", "interval", "--out", "o", "--prototypes", "p", "--seed", "s"}, 1);
        assertEquals(TrajectorySampling.Mode.INTERVAL, options.mode());
        assertEquals(Path.of("o"), options.out());
        assertEquals(Path.of("p"), options.prototypes());
        assertEquals("s", options.seedText());
    }

    private static List<TrajectoryJsonlReader.State> longTrajectory(int turnOverStates) {
        List<TrajectoryJsonlReader.State> states = new ArrayList<>();
        states.add(state(0, "ABOUT_TO_START", 0, 0));
        int step = 1;
        for (int i = 0; i < turnOverStates; i++)
            states.add(state(step++, "TURN_OVER", i / 4, i % 4));
        states.add(state(step, "GAME_OVER", turnOverStates / 4, 0));
        return states;
    }

    private static int count(boolean[] values) {
        int total = 0;
        for (boolean value : values)
            if (value)
                total++;
        return total;
    }

    private static List<Integer> selectedIndices(boolean[] values) {
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < values.length; i++)
            if (values[i])
                indices.add(i);
        return indices;
    }
}
