package games.catan;

import core.AbstractGameState;
import core.Game;
import core.components.BoardNodeWithEdges;
import core.components.Edge;
import core.components.GraphBoardWithEdges;
import games.GameType;
import games.catan.actions.build.BuildRoad;
import games.catan.actions.build.BuildSettlement;
import games.catan.components.Building;
import games.catan.components.CatanTile;
import org.junit.Before;
import org.junit.Test;
import players.jsonBagPlayers.Tokenizer;
import players.simple.RandomPlayer;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the board projection in {@link CatanGameStateContainer}: the tile grid plus the occupancy
 * that lives on {@code catanGraph} (settlements, cities, roads) has to reach the JSON-Bag tokens, and
 * the serialised form must stay free of the graph's cyclic neighbour maps.
 */
public class CatanGameStateContainerTest {

    private static final long SEED = 20291201L;
    private static final int PLAYERS = 3;

    private Game game;
    private CatanGameState state;

    @Before
    public void setup() {
        game = GameType.Catan.createGameInstance(PLAYERS, SEED);
        game.reset(List.of(new RandomPlayer(), new RandomPlayer(), new RandomPlayer()));
        state = (CatanGameState) game.getGameState();
    }

    @Test
    public void boardProjectionCoversEveryTileWithSixVerticesAndEdges() {
        CatanGameStateContainer container = new CatanGameStateContainer(state);
        int tiles = 0;
        for (CatanTile[] column : state.getBoard()) {
            for (CatanTile tile : column) {
                if (tile != null) tiles++;
            }
        }
        assertEquals(tiles, container.board.size());
        for (CatanGameStateContainer.TileView view : container.board) {
            assertNotNull(view.tileType);
            assertEquals(CatanConstants.HEX_SIDES, view.buildingOwner.length);
            assertEquals(CatanConstants.HEX_SIDES, view.buildingType.length);
            assertEquals(CatanConstants.HEX_SIDES, view.roadOwner.length);
        }
    }

    @Test
    public void freshBoardHasNoOccupancy() {
        CatanGameStateContainer container = new CatanGameStateContainer(state);
        for (CatanGameStateContainer.TileView view : container.board) {
            for (int vertex = 0; vertex < CatanConstants.HEX_SIDES; vertex++) {
                assertEquals(-1, view.buildingOwner[vertex]);
                assertEquals(0, view.buildingType[vertex]);
            }
            for (int edge = 0; edge < CatanConstants.HEX_SIDES; edge++) {
                assertEquals(-1, view.roadOwner[edge]);
            }
        }
    }

    @Test
    public void settlementAppearsOnItsVertex() {
        int[] spot = firstFreeVertex();
        int x = spot[0], y = spot[1], vertex = spot[2];

        assertTrue(new BuildSettlement(x, y, vertex, 1, true).execute(state));

        CatanGameStateContainer.TileView view = viewOf(x, y);
        assertEquals(1, view.buildingOwner[vertex]);
        assertEquals(1, view.buildingType[vertex]);
    }

    @Test
    public void cityIsDistinguishedFromSettlement() {
        int[] spot = firstFreeVertex();
        int x = spot[0], y = spot[1], vertex = spot[2];
        new BuildSettlement(x, y, vertex, 2, true).execute(state);

        Building building = state.getBuilding(state.getBoard()[x][y], vertex);
        building.setBuildingType(Building.Type.City);

        CatanGameStateContainer.TileView view = viewOf(x, y);
        assertEquals(2, view.buildingOwner[vertex]);
        assertEquals(2, view.buildingType[vertex]);
    }

    @Test
    public void roadAppearsOnItsEdge() {
        int[] spot = firstFreeVertex();
        int x = spot[0], y = spot[1];
        new BuildSettlement(x, y, spot[2], 0, true).execute(state);

        CatanTile tile = state.getBoard()[x][y];
        int edgeIndex = 0;
        Integer edgeId = tile.getEdgeIDs()[edgeIndex];
        assertNotNull("every land tile has edge ids", edgeId);
        Edge edge = state.getGraph().getBoardNodes().stream()
                .flatMap(node -> node.getNeighbourEdgeMapping().keySet().stream())
                .filter(candidate -> candidate.getComponentID() == edgeId)
                .findFirst().orElseThrow();

        new BuildRoad(x, y, edgeIndex, 2, true, edge.getComponentID()).execute(state);

        assertEquals(2, viewOf(x, y).roadOwner[edgeIndex]);
    }

    @Test
    public void robberIsVisibleOnItsTile() {
        CatanTile tile = state.getBoard()[0][0];
        assertFalse(viewOf(0, 0).robber);
        tile.placeRobber();
        assertTrue(viewOf(0, 0).robber);
    }

    @Test
    public void tokensCarryTheBoardAndNotTheGraphObjectGraph() {
        Map<String, Integer> bag = Tokenizer.tokenize((AbstractGameState) state);

        assertTrue("board tokens are present", bag.keySet().stream().anyMatch(key -> key.startsWith(".board")));
        assertTrue("terrain reaches the tokens",
                bag.keySet().stream().anyMatch(key -> key.contains(".tileType.")));
        assertTrue("vertex occupancy reaches the tokens",
                bag.keySet().stream().anyMatch(key -> key.contains(".buildingOwner[")));
        assertTrue("edge occupancy reaches the tokens",
                bag.keySet().stream().anyMatch(key -> key.contains(".roadOwner[")));
        assertFalse("the cyclic graph must not be serialised",
                bag.keySet().stream().anyMatch(key -> key.contains("neighbourEdgeMapping") || key.contains("getBoardNodes")));
    }

    @Test
    public void tokenizedBoardChangesWhenAPieceIsPlaced() {
        Map<String, Integer> before = Tokenizer.tokenize((AbstractGameState) state);
        int[] spot = firstFreeVertex();
        new BuildSettlement(spot[0], spot[1], spot[2], 2, true).execute(state);
        Map<String, Integer> after = Tokenizer.tokenize((AbstractGameState) state);

        assertFalse("placing a settlement must change the bag", before.equals(after));
    }

    @Test
    public void countersAreProjectedToTheirValue() {
        CatanGameStateContainer container = new CatanGameStateContainer(state);
        assertEquals(PLAYERS, container.playerResources.size());
        assertEquals(PLAYERS, container.exchangeRates.size());
        container.playerResources.forEach(resources -> resources.values()
                .forEach(value -> assertTrue("resource counts stay small, got " + value, value >= 0 && value < 1000)));
        container.exchangeRates.forEach(rates -> rates.values()
                .forEach(rate -> assertEquals(4, rate.intValue())));
    }

    @Test
    public void tokenBagCarriesNoCounterBounds() {
        Map<String, Integer> bag = Tokenizer.tokenize((AbstractGameState) state);
        assertFalse("counter bounds must not reach the tokens",
                bag.keySet().stream().anyMatch(key -> key.endsWith(".maximum") || key.endsWith(".minimum")));
        assertTrue("no token may be counted with a huge numeric value",
                bag.values().stream().allMatch(count -> count < 10_000));
    }

    // ------------------------------------------------------------------ helpers

    private int[] firstFreeVertex() {
        for (int x = 0; x < state.getBoard().length; x++) {
            for (int y = 0; y < state.getBoard()[x].length; y++) {
                CatanTile tile = state.getBoard()[x][y];
                if (tile == null || tile.getTileType() == CatanTile.TileType.SEA) continue;
                for (int vertex = 0; vertex < CatanConstants.HEX_SIDES; vertex++) {
                    Integer nodeId = tile.getVerticesBoardNodeIDs()[vertex];
                    if (nodeId == null || nodeId < 0) continue;
                    BoardNodeWithEdges node = state.getGraph().getNodeByID(nodeId);
                    if (node instanceof Building && node.getOwnerId() < 0) {
                        return new int[]{x, y, vertex};
                    }
                }
            }
        }
        throw new AssertionError("no free building vertex on the board");
    }

    private CatanGameStateContainer.TileView viewOf(int x, int y) {
        return new CatanGameStateContainer(state).board.stream()
                .filter(view -> view.x == x && view.y == y)
                .findFirst().orElseThrow();
    }
}
