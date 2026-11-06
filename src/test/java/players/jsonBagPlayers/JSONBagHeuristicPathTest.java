package players.jsonBagPlayers;

import core.AbstractGameState;
import core.CoreConstants;
import org.json.simple.JSONObject;
import games.GameType;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.List;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class JSONBagHeuristicPathTest {

    List<Map<String, Integer>> prototypes;
    AbstractGameState root;
    AbstractGameState oneStep;
    AbstractGameState leaf;

    @Before
    public void setup() {
        core.Game template = GameType.Connect4.createGameInstance(2, 21L);
        AbstractGameState rootState = template.getGameState();
        Map<String, Integer> p0 = new HashMap<>(Tokenizer.tokenize(rootState));
        Map<String, Integer> p1 = new HashMap<>(p0);
        p1.put(".syntheticTokenForPlayerOne", 1);
        prototypes = List.of(p0, p1);

        root = rootState.copy();
        oneStep = root.copy();
        template.getForwardModel().next(oneStep, template.getForwardModel().computeAvailableActions(oneStep).get(0));
        leaf = oneStep.copy();
        template.getForwardModel().next(leaf, template.getForwardModel().computeAvailableActions(leaf).get(0));
    }

    private JSONBagHeuristic heuristic() {
        return new JSONBagHeuristic(prototypes);
    }

    @Test
    public void aTracedValueEqualsTheBagBuiltFromTheSameStates() {
        JSONBagHeuristic traced = heuristic();
        traced.reset(root);
        traced.beginIteration();
        traced.observeSimulated(oneStep);
        traced.observeSimulated(leaf);
        double[] values = traced.evaluateTraced(leaf);
        traced.endIteration();

        JSONBagHeuristic reference = heuristic();
        reference.reset(root);
        reference.observe(oneStep);
        assertEquals(reference.evaluateState(leaf, 0), values[0], 1e-12);
        assertEquals(reference.evaluateState(leaf, 1), values[1], 1e-12);
    }

    @Test
    public void endingTheIterationRestoresTheObservedBag() {
        JSONBagHeuristic heuristic = heuristic();
        heuristic.reset(root);
        heuristic.beginIteration();
        heuristic.observeSimulated(oneStep);
        heuristic.observeSimulated(leaf);
        heuristic.evaluateTraced(leaf);
        heuristic.endIteration();

        JSONBagHeuristic fresh = heuristic();
        fresh.reset(root);
        fresh.beginIteration();
        double[] expected = fresh.evaluateTraced(root);
        fresh.endIteration();

        heuristic.beginIteration();
        double[] afterRollback = heuristic.evaluateTraced(root);
        heuristic.endIteration();
        assertArrayEquals("the simulated states must not survive endIteration", expected, afterRollback, 1e-12);
    }

    @Test
    public void aTerminalPlayerKeepsTheShortCircuitWhenTraced() {
        JSONBagHeuristic heuristic = heuristic();
        heuristic.reset(root);
        heuristic.beginIteration();
        leaf.setPlayerResult(CoreConstants.GameResult.LOSE_GAME, 0);
        leaf.setPlayerResult(CoreConstants.GameResult.WIN_GAME, 1);
        double[] values = heuristic.evaluateTraced(leaf);
        heuristic.endIteration();
        assertEquals(0.0, values[0], 0.0);
        assertEquals(1.0, values[1], 0.0);
    }

    @Test
    public void pathFaithfulDefaultsToTrueAndTheDescriptorCanTurnItOff() {
        assertTrue(heuristic().tracksPath());

        String prototypeDir = "Experiments/valueFuncTest2/Connect4/prototype100_0_allSegFS_seg4_cum";
        assumeTrue("the shipped prototypes are not part of the repository",
                java.nio.file.Files.isDirectory(java.nio.file.Path.of(prototypeDir)));

        JSONObject json = new JSONObject();
        json.put("prototypeDir", prototypeDir);
        json.put("nPrototypes", 2);
        json.put("fullPrototypes", true);
        JSONObject off = new JSONObject();
        off.putAll(json);
        off.put("pathFaithful", false);
        assertFalse(new JSONBagHeuristic(off).tracksPath());
    }
}
