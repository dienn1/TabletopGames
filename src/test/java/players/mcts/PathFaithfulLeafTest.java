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

    static class RecordingHeuristic implements IStateHeuristic {
        final boolean tracksPath;
        final List<List<AbstractGameState>> paths = new ArrayList<>();
        final List<AbstractGameState> leaves = new ArrayList<>();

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
        public double[] evaluatePath(AbstractGameState leaf, List<AbstractGameState> path) {
            leaves.add(leaf);
            paths.add(List.copyOf(path));
            return new double[leaf.getNPlayers()];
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

    @Test
    public void aStatelessLeafDoesNotBuildAPath() {
        RecordingHeuristic heuristic = play(false, "Information_Set", null, 11L);
        assertFalse("no iterations ran", heuristic.paths.isEmpty());
        for (List<AbstractGameState> path : heuristic.paths)
            assertTrue("tracksPath() is false, so no path should be built", path.isEmpty());
    }

    @Test
    public void multiTreeValuesLeavesWithThePathWhenAsked() {
        RecordingHeuristic heuristic = play(true, "Information_Set", "MultiTree", 13L);
        assertFalse("no iterations ran", heuristic.paths.isEmpty());
        boolean sawANonEmptyPath = false;
        for (int i = 0; i < heuristic.paths.size(); i++) {
            List<AbstractGameState> path = heuristic.paths.get(i);
            if (path.isEmpty()) continue;
            sawANonEmptyPath = true;
            assertSame(heuristic.leaves.get(i), path.get(path.size() - 1));
        }
        assertTrue(sawANonEmptyPath);
    }

    @Test
    public void everyPathEndsAtTheLeafItValues() {
        RecordingHeuristic heuristic = play(true, "Information_Set", null, 11L);
        assertFalse("no iterations ran", heuristic.paths.isEmpty());
        boolean sawANonEmptyPath = false;
        for (int i = 0; i < heuristic.paths.size(); i++) {
            List<AbstractGameState> path = heuristic.paths.get(i);
            if (path.isEmpty()) continue;
            sawANonEmptyPath = true;
            assertSame("the last path state must be the leaf being valued",
                    heuristic.leaves.get(i), path.get(path.size() - 1));
        }
        assertTrue("the search never descended, so this test proves nothing", sawANonEmptyPath);
    }
}
