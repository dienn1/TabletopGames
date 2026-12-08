package games.catan;

import core.AbstractGameState;
import core.AbstractGameStateContainer;
import core.actions.AbstractAction;
import core.components.BoardNodeWithEdges;
import core.components.Counter;
import core.components.Deck;
import core.components.Edge;
import core.components.GraphBoardWithEdges;
import games.catan.actions.build.BuyAction;
import games.catan.components.Building;
import games.catan.components.CatanCard;
import games.catan.components.CatanTile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static games.catan.CatanConstants.HEX_SIDES;

public class CatanGameStateContainer extends AbstractGameStateContainer {
    protected int[] scores; // score for each player
    protected int[] victoryPoints; // secret points from victory cards
    protected int[] knights, roadLengths; // knight count and road length for each player
    protected int largestArmyOwner; // playerID of the player currently holding the largest army
    protected int longestRoadOwner; // playerID of the player currently holding the longest road
    protected int longestRoadLength, largestArmySize;

    List<Map<CatanParameters.Resource, Integer>> playerResources;
    List<Map<BuyAction.BuyType, Integer>> playerTokens;
    List<Deck<CatanCard>> playerDevCards;
    Map<CatanParameters.Resource, Integer> resourcePool;
    Deck<CatanCard> devCards;
    /** Bank exchange rate per resource, per player: the port a player has settled changes this. */
    List<Map<CatanParameters.Resource, Integer>> exchangeRates;
//    boolean developmentCardPlayed; // Tracks whether a player has played a development card this turn

    AbstractAction tradeOffer;

    /**
     * The board and the occupancy that lives on {@code catanGraph}: one view per tile, in board order.
     * <p>
     * Neither object can be serialised directly. {@link CatanTile} extends {@code BoardNode}, whose
     * neighbour maps point at other nodes, and {@code GraphBoardWithEdges} holds its nodes the same way,
     * so Gson would follow those references until the stack overflowed; the component IDs that would let
     * a reader rebuild the links are {@code transient} and never reach the JSON either. This projection
     * keeps what the links carry — which vertex holds whose settlement or city, which edge holds whose
     * road — as plain arrays in the tile's own vertex and edge order.
     */
    public final List<TileView> board;

//    public int nTradesThisTurn;
    public CatanGameStateContainer(CatanGameState gs) {
        super(gs);
        scores = gs.scores; // score for each player
        victoryPoints = gs.victoryPoints; // secret points from victory cards
        knights = gs.knights;
        roadLengths = gs.roadLengths; // knight count and road length for each player
        largestArmyOwner = gs.largestArmyOwner; // playerID of the player currently holding the largest army
        longestRoadOwner = gs.longestRoadOwner; // playerID of the player currently holding the longest road
        longestRoadLength = gs.longestRoadLength;
        largestArmySize = gs.largestArmySize;

        playerResources = values(gs.playerResources);
        playerTokens = values(gs.playerTokens);
        playerDevCards = gs.playerDevCards;
        resourcePool = values(gs.resourcePool);
        devCards = gs.devCards;
        exchangeRates = values(gs.exchangeRates);

        tradeOffer = gs.tradeOffer;
        board = tileViews(gs);
    }

    /**
     * One tile's public state: terrain, production number, robber, and who owns each of its six vertices
     * and six edges.
     */
    public static final class TileView {
        public final int x, y;
        public final String tileType;
        public final int number;
        public final boolean robber;
        /** Owner id of the settlement or city on each vertex; {@code -1} when the vertex is empty. */
        public final int[] buildingOwner;
        /** Per vertex: 0 = empty, 1 = settlement, 2 = city. */
        public final int[] buildingType;
        /** Owner id of the road on each edge; {@code -1} when the edge is empty. */
        public final int[] roadOwner;

        private TileView(CatanTile tile, GraphBoardWithEdges graph, Map<Integer, Edge> edges) {
            this.x = tile.x;
            this.y = tile.y;
            this.tileType = tile.getTileType() == null ? "NONE" : tile.getTileType().name();
            this.number = tile.getNumber();
            this.robber = tile.hasRobber();
            this.buildingOwner = new int[HEX_SIDES];
            this.buildingType = new int[HEX_SIDES];
            this.roadOwner = new int[HEX_SIDES];
            Arrays.fill(buildingOwner, -1);
            Arrays.fill(roadOwner, -1);

            Integer[] vertices = tile.getVerticesBoardNodeIDs();
            for (int vertex = 0; vertex < HEX_SIDES; vertex++) {
                Building building = building(graph, vertices[vertex]);
                if (building == null)
                    continue;
                buildingOwner[vertex] = building.getOwnerId();
                // Empty vertices still carry a Building node (owner -1); only a built piece has a type.
                if (building.getOwnerId() >= 0)
                    buildingType[vertex] = building.getBuildingType() == Building.Type.City ? 2 : 1;
            }

            Integer[] edgeIds = tile.getEdgeIDs();
            for (int edge = 0; edge < HEX_SIDES; edge++) {
                Edge road = edgeIds[edge] == null ? null : edges.get(edgeIds[edge]);
                if (road != null)
                    roadOwner[edge] = road.getOwnerId();
            }
        }

        private static Building building(GraphBoardWithEdges graph, Integer nodeId) {
            if (graph == null || nodeId == null || nodeId < 0)
                return null;
            BoardNodeWithEdges node = graph.getNodeByID(nodeId);
            return node instanceof Building ? (Building) node : null;
        }
    }

    private static List<TileView> tileViews(CatanGameState gs) {
        List<TileView> views = new ArrayList<>();
        CatanTile[][] tiles = gs.getBoard();
        if (tiles == null)
            return views;
        GraphBoardWithEdges graph = gs.getGraph();
        Map<Integer, Edge> edges = graph == null ? Map.of() : edgeIndex(graph);
        for (CatanTile[] column : tiles)
            for (CatanTile tile : column)
                if (tile != null)
                    views.add(new TileView(tile, graph, edges));
        return views;
    }

    /** Component id to edge, collected once from the graph's nodes; a node's edge map is the only index. */
    private static Map<Integer, Edge> edgeIndex(GraphBoardWithEdges graph) {
        Map<Integer, Edge> edges = new HashMap<>();
        for (BoardNodeWithEdges node : graph.getBoardNodes())
            for (Edge edge : node.getNeighbourEdgeMapping().keySet())
                edges.putIfAbsent(edge.getComponentID(), edge);
        return edges;
    }

    /**
     * Counters are projected to their value. A serialised {@code Counter} carries its bounds, and the
     * tokenizer counts a positive integer as a token frequency — a bound of {@code Integer.MAX_VALUE}
     * would add two billion counts for a constant field and swamp the state.
     */
    private static <K extends Comparable<? super K>> Map<K, Integer> values(Map<K, Counter> counters) {
        Map<K, Integer> out = new TreeMap<>();
        if (counters != null)
            counters.forEach((key, counter) -> out.put(key, counter.getValue()));
        return out;
    }

    private static <K extends Comparable<? super K>> List<Map<K, Integer>> values(List<Map<K, Counter>> perPlayer) {
        List<Map<K, Integer>> out = new ArrayList<>();
        if (perPlayer != null)
            for (Map<K, Counter> counters : perPlayer)
                out.add(values(counters));
        return out;
    }
}
