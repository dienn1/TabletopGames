package players.mcts;

import core.AbstractGameState;
import core.AbstractPlayer;
import core.Game;
import core.interfaces.IStateHeuristic;
import games.GameType;
import org.junit.Test;
import players.PlayerConstants;
import players.simple.RandomPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

public class PathFaithfulLeafTest {

    /** Records a COPY of every simulated state, because the search mutates its own state in place. */
    static class RecordingHeuristic implements IStateHeuristic {
        final boolean tracksPath;
        final List<AbstractGameState> observed = new ArrayList<>();
        int tracedCalls, allCalls;

        RecordingHeuristic(boolean tracksPath) {
            this.tracksPath = tracksPath;
        }

        @Override
        public boolean tracksPath() {
            return tracksPath;
        }

        @Override
        public double evaluateState(AbstractGameState gs, int playerId) {
            return 0;
        }

        @Override
        public void observeSimulated(AbstractGameState gs) {
            observed.add(gs.copy());
        }

        @Override
        public double[] evaluateTraced(AbstractGameState leaf) {
            tracedCalls++;
            return new double[leaf.getNPlayers()];
        }

        @Override
        public double[] evaluateAll(AbstractGameState gs) {
            allCalls++;
            return new double[gs.getNPlayers()];
        }
    }

    private static RecordingHeuristic play(boolean tracksPath, String information,
                                           String opponentTreePolicy, long seed) {
        RecordingHeuristic heuristic = new RecordingHeuristic(tracksPath);
        MCTSParams params = new MCTSParams();
        params.setParameterValue("rolloutLength", 0);
        params.setParameterValue("information", information);
        if (opponentTreePolicy != null)
            params.setParameterValue("opponentTreePolicy", opponentTreePolicy);
        params.setParameterValue("budgetType", PlayerConstants.BUDGET_ITERATIONS);
        params.setParameterValue("budget", 30);
        params.setParameterValue("heuristic", heuristic);

        List<AbstractPlayer> players = new ArrayList<>();
        players.add(new MCTSPlayer(params));
        players.add(new RandomPlayer(new Random(5)));
        Game.runOne(GameType.Connect4, null, players, seed, false, null, null, 0);
        return heuristic;
    }

    /** True if two recorded states differ in the parts a Connect4 move changes. */
    private static boolean differ(AbstractGameState a, AbstractGameState b) {
        return a.getTurnCounter() != b.getTurnCounter() || a.getCurrentPlayer() != b.getCurrentPlayer();
    }

    @Test
    public void aStatelessLeafDoesNotBuildAPath() {
        RecordingHeuristic heuristic = play(false, "Information_Set", null, 11L);
        assertTrue("tracksPath() is false, so nothing should be pushed", heuristic.observed.isEmpty());
        assertEquals("the leaf must be valued through evaluateAll", 0, heuristic.tracedCalls);
        assertTrue("no leaves were valued", heuristic.allCalls > 0);
    }

    @Test
    public void theTraceAdvancesAlongThePath() {
        RecordingHeuristic heuristic = play(true, "Information_Set", null, 11L);
        assertFalse("no states were pushed", heuristic.observed.isEmpty());
        assertTrue("leaves must be valued through evaluateTraced", heuristic.tracedCalls > 0);
        boolean sawProgression = false;
        for (int i = 1; i < heuristic.observed.size(); i++)
            if (differ(heuristic.observed.get(i - 1), heuristic.observed.get(i))) sawProgression = true;
        assertTrue("every pushed state was identical: the path is not advancing", sawProgression);
    }

    @Test
    public void multiTreeTracesTheSameWay() {
        RecordingHeuristic heuristic = play(true, "Information_Set", "MultiTree", 13L);
        assertFalse("no states were pushed", heuristic.observed.isEmpty());
        boolean sawProgression = false;
        for (int i = 1; i < heuristic.observed.size(); i++)
            if (differ(heuristic.observed.get(i - 1), heuristic.observed.get(i))) sawProgression = true;
        assertTrue(sawProgression);
    }

    @Test
    public void closedLoopFallsBackToTheWholeLeafValue() {
        RecordingHeuristic heuristic = play(true, "Closed_Loop", null, 17L);
        assertTrue("closed loop does not advance through advanceState, so nothing is pushed", heuristic.observed.isEmpty());
        assertEquals(0, heuristic.tracedCalls);
        assertTrue(heuristic.allCalls > 0);
    }
}
