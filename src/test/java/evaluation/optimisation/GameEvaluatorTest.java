package evaluation.optimisation;

import core.AbstractGameState;
import core.AbstractPlayer;
import core.actions.AbstractAction;
import games.GameType;
import org.junit.Before;
import org.junit.Test;
import players.mcts.MCTSPlayer;
import players.mcts.MCTSParams;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class GameEvaluatorTest {

    NTBEAParameters params;
    ITPSearchSpace<AbstractPlayer> searchSpace;
    int[] settings;

    @Before
    public void setup() {
        params = new NTBEAParameters();
        params.mode = NTBEAParameters.Mode.NTBEA;
        params.seed = 424242;
        params.budget = 0;
        params.tuningGame = false;
        params.nPlayers = 2;

        searchSpace = new ITPSearchSpace<>(new MCTSParams(),
                "src/test/java/evaluation/MCTSSearch_HeuristicSample.json");
        params.searchSpace = searchSpace;
        settings = new int[searchSpace.nDims()];
    }

    @Test
    public void twoPlayerPoolRotatesAcrossGames() throws Exception {
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"));
        GameEvaluator evaluator = evaluator(2, opponents, true);
        Set<String> observed = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            List<AbstractPlayer> players = setupPlayers(evaluator, 0, 2);
            observed.add(players.get(1).toString());
        }
        assertEquals("observed " + observed, Set.of("opp0", "opp1", "opp2"), observed);
    }

    @Test
    public void fourPlayerOpponentsAreDistinct() throws Exception {
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"));
        GameEvaluator evaluator = evaluator(GameType.LoveLetter, 4, opponents, true);
        List<AbstractPlayer> players = setupPlayers(evaluator, 0, 4);
        Set<String> names = new HashSet<>();
        for (int i = 1; i < 4; i++) {
            names.add(players.get(i).toString());
        }
        assertEquals(3, names.size());
        assertEquals(Set.of("opp0", "opp1", "opp2"), names);
    }

    @Test
    public void fourPlayerPoolRotatesAcrossFourOpponents() throws Exception {
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"),
                new NamedPlayer("opp3"));
        GameEvaluator evaluator = evaluator(GameType.LoveLetter, 4, opponents, true);
        Set<String> observed = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            List<AbstractPlayer> players = setupPlayers(evaluator, 0, 4);
            for (int slot = 1; slot < 4; slot++) {
                observed.add(players.get(slot).toString());
            }
        }
        assertEquals("observed " + observed,
                Set.of("opp0", "opp1", "opp2", "opp3"), observed);
    }

    @Test
    public void singleOpponentStillWorks() throws Exception {
        List<AbstractPlayer> opponents = List.of(new NamedPlayer("only"));
        GameEvaluator evaluator = evaluator(2, opponents, true);
        List<AbstractPlayer> players = setupPlayers(evaluator, 0, 2);
        assertEquals("only", players.get(1).toString());
    }

    @Test
    public void tunedPlayerOccupiesItsSlot() throws Exception {
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"));
        GameEvaluator evaluator = evaluator(2, opponents, true);
        List<AbstractPlayer> players = setupPlayers(evaluator, 0, 2);
        assertTrue(players.get(0) instanceof MCTSPlayer);
    }

    @Test
    public void gameTuningRequiresOneOpponentPerPlayer() {
        params.tuningGame = true;
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"));
        assertThrows(AssertionError.class,
                () -> evaluator(GameType.LoveLetter, 4, opponents, true));
    }

    @Test
    public void gameTuningWithEnoughOpponentsWorks() throws Exception {
        params.tuningGame = true;
        List<AbstractPlayer> opponents = List.of(
                new NamedPlayer("opp0"),
                new NamedPlayer("opp1"),
                new NamedPlayer("opp2"),
                new NamedPlayer("opp3"));
        GameEvaluator evaluator = evaluator(GameType.LoveLetter, 4, opponents, true);
        List<AbstractPlayer> players = setupPlayers(evaluator, -99, 4);
        Set<String> names = new HashSet<>();
        for (AbstractPlayer player : players) {
            names.add(player.toString());
        }
        assertEquals(4, names.size());
    }

    private GameEvaluator evaluator(int nPlayers, List<AbstractPlayer> opponents, boolean avoidDuplicates) {
        return evaluator(GameType.Connect4, nPlayers, opponents, avoidDuplicates);
    }

    private GameEvaluator evaluator(GameType game, int nPlayers, List<AbstractPlayer> opponents,
                                    boolean avoidDuplicates) {
        return new GameEvaluator(game, params, nPlayers, opponents,
                null, null, avoidDuplicates);
    }

    @SuppressWarnings("unchecked")
    private List<AbstractPlayer> setupPlayers(GameEvaluator evaluator, int teamIndex, int nTeams) throws Exception {
        Method method = GameEvaluator.class.getDeclaredMethod("setupPlayers", int.class, int.class, int[].class);
        method.setAccessible(true);
        return (List<AbstractPlayer>) method.invoke(evaluator, teamIndex, nTeams, settings);
    }

    private static class NamedPlayer extends AbstractPlayer {
        private final String label;

        private NamedPlayer(String label) {
            super(null, label);
            this.label = label;
        }

        @Override
        public AbstractAction _getAction(AbstractGameState gameState, List<AbstractAction> possibleActions) {
            return null;
        }

        @Override
        public AbstractPlayer copy() {
            return new NamedPlayer(label);
        }

        @Override
        public String toString() {
            return label;
        }
    }
}
