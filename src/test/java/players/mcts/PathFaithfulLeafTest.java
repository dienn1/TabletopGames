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

    /**
     * Records a COPY of every simulated state, because the search mutates its own state in place.
     * States are grouped per search iteration, which is the only way to tell a real path from the
     * same state pushed over and over.
     */
    static class RecordingHeuristic implements IStateHeuristic {
        final boolean tracksPath;
        final List<List<AbstractGameState>> iterations = new ArrayList<>();
        private final List<AbstractGameState> currentIteration = new ArrayList<>();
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
        public void beginIteration() {
            currentIteration.clear();
        }

        @Override
        public void endIteration() {
            iterations.add(List.copyOf(currentIteration));
        }

        @Override
        public void observeSimulated(AbstractGameState gs) {
            currentIteration.add(gs.copy());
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

        int pushedStates() {
            int total = 0;
            for (List<AbstractGameState> iteration : iterations) total += iteration.size();
            return total;
        }

        /** True when some iteration pushed two states in a row that differ, i.e. the trace moved. */
        boolean traceAdvancesWithinAnIteration() {
            for (List<AbstractGameState> iteration : iterations)
                for (int i = 1; i < iteration.size(); i++)
                    if (differ(iteration.get(i - 1), iteration.get(i))) return true;
            return false;
        }
    }

    private static RecordingHeuristic play(boolean tracksPath, String information,
                                           String opponentTreePolicy, long seed) {
        return play(tracksPath, information, opponentTreePolicy, 0, seed);
    }

    private static RecordingHeuristic play(boolean tracksPath, String information,
                                           String opponentTreePolicy, int rolloutLength, long seed) {
        RecordingHeuristic heuristic = new RecordingHeuristic(tracksPath);
        MCTSParams params = new MCTSParams();
        params.setParameterValue("rolloutLength", rolloutLength);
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
        assertEquals("tracksPath() is false, so nothing should be pushed", 0, heuristic.pushedStates());
        assertEquals("the leaf must be valued through evaluateAll", 0, heuristic.tracedCalls);
        assertTrue("no leaves were valued", heuristic.allCalls > 0);
    }

    @Test
    public void theTraceAdvancesAlongThePath() {
        RecordingHeuristic heuristic = play(true, "Information_Set", null, 11L);
        assertTrue("no states were pushed", heuristic.pushedStates() > 0);
        assertTrue("leaves must be valued through evaluateTraced", heuristic.tracedCalls > 0);
        assertTrue("every pushed state was identical: the path is not advancing",
                heuristic.traceAdvancesWithinAnIteration());
    }

    @Test
    public void multiTreeTracesTheSameWay() {
        RecordingHeuristic heuristic = play(true, "Information_Set", "MultiTree", 13L);
        assertTrue("no states were pushed", heuristic.pushedStates() > 0);
        assertTrue("every pushed state was identical: the path is not advancing",
                heuristic.traceAdvancesWithinAnIteration());
    }

    @Test
    public void closedLoopPushesNothingEvenWhenRolloutsRun() {
        RecordingHeuristic heuristic = play(true, "Closed_Loop", null, 2, 19L);
        assertEquals("a rollout in closed loop must not push states either: the leaf is merged by evaluateAll",
                0, heuristic.pushedStates());
        assertTrue(heuristic.allCalls > 0);
    }

    @Test
    public void closedLoopNeverPushesAndFallsBackToTheWholeLeafValue() {
        RecordingHeuristic heuristic = play(true, "Closed_Loop", null, 17L);
        assertEquals("closed loop does not advance through the search, so nothing may be pushed",
                0, heuristic.pushedStates());
        assertEquals(0, heuristic.tracedCalls);
        assertTrue(heuristic.allCalls > 0);
    }
}
