package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import core.AbstractGameState;
import core.Game;
import evaluation.metrics.Event;
import games.GameType;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;
import players.simple.RandomPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

public class JSONBagTrajectoryListenerTest {

    private static final String CAMPAIGN = "c";
    private static final String GAME = "Connect4";
    private static final String TRAJECTORY_ID = "c-Connect4-s42-g0001";
    private static final String DESCRIPTOR = "json/players/random.json";
    private static final String DESCRIPTOR_SHA = "abc";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final List<JSONBagTrajectoryListener> openedListeners = new ArrayList<>();

    @After
    public void closeListeners() {
        for (JSONBagTrajectoryListener listener : openedListeners) {
            try {
                listener.report();
            } catch (RuntimeException ignored) {
                // The test's own assertion is the useful failure.
            }
        }
    }

    private Game newConnect4() {
        Game game = GameType.Connect4.createGameInstance(2, 42L);
        game.reset(List.of(new RandomPlayer(new Random(1)), new RandomPlayer(new Random(2))));
        return game;
    }

    private Path newOutputFile() throws IOException {
        return temporaryFolder.newFolder("out").toPath().resolve(TRAJECTORY_ID + ".jsonl");
    }

    private static Path partOf(Path trajectoryFile) {
        return trajectoryFile.resolveSibling(trajectoryFile.getFileName() + ".part");
    }

    private static JsonObject tokenizerJson() {
        JsonObject tokenizer = new JsonObject();
        tokenizer.addProperty("version", "1");
        tokenizer.add("options", TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT));
        return tokenizer;
    }

    private static TrajectoryContext context(Path trajectoryFile) {
        return new TrajectoryContext(CAMPAIGN, GAME, 42L, 1, 2, DESCRIPTOR, DESCRIPTOR_SHA,
                tokenizerJson(), COMMIT, null, trajectoryFile);
    }

    private JSONBagTrajectoryListener newListener(Path trajectoryFile) {
        JSONBagTrajectoryListener listener = new JSONBagTrajectoryListener(context(trajectoryFile));
        openedListeners.add(listener);
        return listener;
    }

    private JSONBagTrajectoryListener startedListener(Game game, Path trajectoryFile) {
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        listener.setGame(game);
        listener.onEvent(Event.createEvent(Event.GameEvent.ABOUT_TO_START, game.getGameState()));
        return listener;
    }

    private static List<JsonObject> records(Path path) {
        return PipelineJson.readJsonLines(path);
    }

    private static List<JsonObject> stateRecords(Path path) {
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject record : records(path)) {
            if ("state".equals(record.get("record").getAsString()))
                result.add(record);
        }
        return result;
    }

    @Test
    public void fileDoesNotExistUntilAboutToStartCompletes() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        listener.setGame(game);

        assertFalse("final file must not exist before ABOUT_TO_START", Files.exists(trajectoryFile));
        assertFalse(".part file must not exist before ABOUT_TO_START", Files.exists(partOf(trajectoryFile)));

        listener.onEvent(Event.createEvent(Event.GameEvent.ABOUT_TO_START, game.getGameState()));

        assertTrue(".part must exist after ABOUT_TO_START", Files.exists(partOf(trajectoryFile)));
    }

    @Test
    public void createsPartFileNotFinalFile() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        startedListener(game, trajectoryFile);

        Path part = partOf(trajectoryFile);
        assertTrue(Files.exists(part));
        assertTrue(part.getFileName().toString().endsWith(".jsonl.part"));
        assertFalse("final .jsonl must only appear on GAME_OVER", Files.exists(trajectoryFile));
    }

    @Test
    public void headerRecordsTrajectoryMetadata() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        startedListener(game, trajectoryFile);

        JsonObject header = records(partOf(trajectoryFile)).get(0);
        assertEquals("header", header.get("record").getAsString());
        assertEquals(TrajectoryJsonlReader.FORMAT, header.get("format").getAsString());
        assertEquals(TRAJECTORY_ID, header.get("trajectoryId").getAsString());
        assertEquals(CAMPAIGN, header.get("campaign").getAsString());
        assertEquals(GAME, header.get("game").getAsString());
        assertEquals(game.getGameState().getGameID(), header.get("gameID").getAsInt());
        assertEquals(42L, header.get("seed").getAsLong());
        assertEquals(1, header.get("ordinal").getAsInt());
        assertEquals(2, header.get("nPlayers").getAsInt());
        assertEquals("TURN_OVER", header.get("snapshotEvent").getAsString());
        assertEquals("GAME_OVER", header.get("terminalEvent").getAsString());
        assertTrue(header.get("includeInitialState").getAsBoolean());

        JsonObject valueFunction = header.getAsJsonObject("valueFunction");
        assertEquals(DESCRIPTOR, valueFunction.get("descriptor").getAsString());
        assertEquals(DESCRIPTOR_SHA, valueFunction.get("sha256").getAsString());

        JsonArray agents = header.getAsJsonArray("agents");
        assertEquals(2, agents.size());
        for (int seat = 0; seat < 2; seat++) {
            JsonObject agent = agents.get(seat).getAsJsonObject();
            assertEquals(seat, agent.get("seat").getAsInt());
            assertEquals(DESCRIPTOR, agent.get("descriptor").getAsString());
            assertEquals(DESCRIPTOR_SHA, agent.get("sha256").getAsString());
        }

        JsonObject tokenizer = header.getAsJsonObject("tokenizer");
        assertEquals("1", tokenizer.get("version").getAsString());
        assertTrue(tokenizer.has("options"));

        JsonObject code = header.getAsJsonObject("code");
        assertEquals(COMMIT, code.get("commit").getAsString());
        assertNotNull(header.get("createdAt"));
    }

    @Test
    public void initialStateRecordIsAboutToStartWithConnect4Container() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();

        List<JsonObject> states = stateRecords(partOf(trajectoryFile));
        assertEquals(1, states.size());
        JsonObject record = states.get(0);

        assertEquals("state", record.get("record").getAsString());
        assertEquals(state.getGameTick(), record.get("tick").getAsInt());
        assertEquals(state.getRoundCounter(), record.get("round").getAsInt());
        assertEquals(state.getTurnCounter(), record.get("turn").getAsInt());
        assertEquals(0, record.get("step").getAsInt());
        assertEquals("ABOUT_TO_START", record.get("event").getAsString());
        assertEquals(-1, record.get("player").getAsInt());

        JsonObject container = record.getAsJsonObject("state");
        assertNotNull(container);
        assertEquals("Connect4", container.get("gameType").getAsString());
        assertTrue("state must be the Connect4 container with a gridBoard",
                container.has("gridBoard") && container.get("gridBoard").isJsonObject());
        JsonElement gridBoard = container.get("gridBoard");
        JsonObject board = gridBoard.getAsJsonObject();
        assertEquals(7, board.get("width").getAsInt());
        assertEquals(6, board.get("height").getAsInt());
        assertTrue(board.get("grid").isJsonArray());
    }

    @Test
    public void getGameReturnsTheGamePassedToSetGame() throws IOException {
        Game game = newConnect4();
        JSONBagTrajectoryListener listener = newListener(newOutputFile());
        listener.setGame(game);
        assertSame(game, listener.getGame());
    }
}
