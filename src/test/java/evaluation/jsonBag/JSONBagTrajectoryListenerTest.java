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
import java.util.Set;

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
        return temporaryFolder.newFolder("out").toPath().resolve(TRAJECTORY_ID + ".jsonl.gz");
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
        if (path.getFileName().toString().endsWith(".part"))
            return FlushedTrajectoryPart.records(path);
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
        assertTrue(part.getFileName().toString().endsWith(".jsonl.gz.part"));
        assertFalse("final .jsonl.gz must only appear on GAME_OVER", Files.exists(trajectoryFile));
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
    public void headerHasExplicitNullJarShaWhenAbsent() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        startedListener(game, trajectoryFile);

        JsonObject header = records(partOf(trajectoryFile)).get(0);
        JsonObject code = header.getAsJsonObject("code");
        assertEquals(COMMIT, code.get("commit").getAsString());
        assertTrue("the frozen header contract always carries jarSha256", code.has("jarSha256"));
        assertTrue("jarSha256 must be explicit JSON null when no jar exists",
                code.get("jarSha256").isJsonNull());
    }

    @Test
    public void refusesExistingFinalFile() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        Files.writeString(trajectoryFile, "existing\n");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> startedListener(game, trajectoryFile));
        assertTrue(e.getMessage(), e.getMessage().contains("already exists"));
        assertEquals("an existing final file must be left untouched", "existing\n",
                Files.readString(trajectoryFile));
        assertFalse("no .part may be opened over an existing final file",
                Files.exists(partOf(trajectoryFile)));
    }

    @Test
    public void refusesExistingPartFile() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        Path part = partOf(trajectoryFile);
        Files.writeString(part, "stale content\n");

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> startedListener(game, trajectoryFile));
        assertTrue(e.getMessage(), e.getMessage().contains("part"));
        assertTrue(e.getMessage(), e.getMessage().contains("already exists"));
        assertEquals("an existing .part must be left untouched", "stale content\n",
                Files.readString(part));
        assertFalse(Files.exists(trajectoryFile));
    }

    @Test
    public void turnOverBeforeAboutToStartIsIgnored() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        listener.setGame(game);
        game.addListener(listener);

        // A game that resolves a turn during setup (Uno's first card) emits this first.
        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, game.getGameState(), 0));
        assertFalse("nothing may be written before the game starts", Files.exists(trajectoryFile));
        assertFalse("no .part may exist when the writer was never opened",
                Files.exists(partOf(trajectoryFile)));

        game.run();
        listener.report();

        List<JsonObject> states = stateRecords(trajectoryFile);
        assertTrue("the trajectory must still hold the played game", states.size() > 2);
        assertEquals("ABOUT_TO_START", states.get(0).get("event").getAsString());
        assertEquals(0, states.get(0).get("step").getAsInt());
        assertEquals("GAME_OVER", states.get(states.size() - 1).get("event").getAsString());
    }

    @Test
    public void gameOverBeforeAboutToStartStillThrows() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        listener.setGame(game);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> listener.onEvent(Event.createEvent(Event.GameEvent.GAME_OVER, game.getGameState())));
        assertTrue(e.getMessage(), e.getMessage().contains("before ABOUT_TO_START"));
        assertFalse(Files.exists(trajectoryFile));
        assertFalse(Files.exists(partOf(trajectoryFile)));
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

    @Test
    public void buffersOneTurnOverUntilTheNextEvent() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();

        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 0));
        assertEquals("a TURN_OVER stays buffered until the next event",
                2, records(partOf(trajectoryFile)).size());

        listener.onEvent(Event.createEvent(Event.GameEvent.ACTION_TAKEN, state, 0));
        List<JsonObject> all = records(partOf(trajectoryFile));
        assertEquals(3, all.size());
        JsonObject turnOver = all.get(2);
        assertEquals("state", turnOver.get("record").getAsString());
        assertEquals("TURN_OVER", turnOver.get("event").getAsString());
        assertEquals(1, turnOver.get("step").getAsInt());
        assertEquals(0, turnOver.get("player").getAsInt());
    }

    @Test
    public void flushesPreviousTurnOverWhenAnotherArrives() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        game.addListener(listener);

        game.oneAction();
        game.oneAction();

        List<JsonObject> turns = turnOverRecords(partOf(trajectoryFile));
        assertEquals(2, turns.size());
        assertNotEquals(turnOverKey(turns.get(0)), turnOverKey(turns.get(1)));
    }

    @Test
    public void rejectsDuplicateRoundTurn() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();
        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 0));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 1)));
        assertTrue(e.getMessage(), e.getMessage().contains("duplicate"));
        assertFalse(Files.exists(trajectoryFile));
    }

    @Test
    public void doesNotDuplicateStatePerPlayer() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        game.addListener(listener);

        game.oneAction();
        game.oneAction();

        List<JsonObject> turns = turnOverRecords(partOf(trajectoryFile));
        assertEquals("exactly one TURN_OVER record per completed turn", 2, turns.size());
        assertEquals(0, turns.get(0).get("player").getAsInt());
        assertEquals(1, turns.get(1).get("player").getAsInt());
    }

    @Test
    public void writesARealGameToCompletion() throws IOException {
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);

        Game.runOne(GameType.Connect4, null,
                List.of(new RandomPlayer(new Random(3)), new RandomPlayer(new Random(4))),
                42L, false, List.of(listener), null, 0);

        assertFalse("the .part must be moved away", Files.exists(partOf(trajectoryFile)));
        assertTrue(Files.exists(trajectoryFile));

        List<JsonObject> states = stateRecords(trajectoryFile);
        assertTrue(states.size() >= 2);
        JsonObject terminal = states.get(states.size() - 1);
        assertEquals("GAME_OVER", terminal.get("event").getAsString());
        assertEquals(-1, terminal.get("player").getAsInt());
        assertEquals(states.size() - 1, terminal.get("step").getAsInt());

        Set<String> keys = new java.util.HashSet<>();
        int gameOverCount = 0;
        for (int i = 0; i < states.size(); i++) {
            JsonObject record = states.get(i);
            assertEquals("steps must be 0,1,2,...", i, record.get("step").getAsInt());
            if ("GAME_OVER".equals(record.get("event").getAsString()))
                gameOverCount++;
            if ("TURN_OVER".equals(record.get("event").getAsString()))
                assertTrue("duplicate round/turn key " + turnOverKey(record), keys.add(turnOverKey(record)));
        }
        assertEquals(1, gameOverCount);

        List<JsonObject> all = records(trajectoryFile);
        JsonObject footer = all.get(all.size() - 1);
        assertEquals("footer", footer.get("record").getAsString());
        assertEquals(states.size(), footer.get("stateCount").getAsInt());
    }

    @Test
    public void finishedFileRoundTripsThroughTrajectoryJsonlReader() throws IOException {
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        Game.runOne(GameType.Connect4, null,
                List.of(new RandomPlayer(new Random(5)), new RandomPlayer(new Random(6))),
                42L, false, List.of(listener), null, 0);

        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(trajectoryFile);
        assertEquals(TRAJECTORY_ID, trajectory.header().trajectoryId());
        assertEquals(CAMPAIGN, trajectory.header().campaign());
        assertEquals(GAME, trajectory.header().game());
        assertEquals(42L, trajectory.header().seed());
        assertEquals(2, trajectory.header().nPlayers());
        assertEquals("ABOUT_TO_START", trajectory.states().get(0).event());
        assertEquals("GAME_OVER", trajectory.states().get(trajectory.states().size() - 1).event());
        assertEquals(trajectory.states().size(), trajectory.footer().stateCount());
        assertEquals(2, trajectory.footer().results().size());
        assertEquals(2, trajectory.footer().scores().size());
    }

    @Test
    public void gameOverReplacesMatchingPendingTurnOverAndKeepsItsStep() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();

        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 0));
        listener.onEvent(Event.createEvent(Event.GameEvent.GAME_OVER, state));

        assertFalse(Files.exists(partOf(trajectoryFile)));
        List<JsonObject> states = stateRecords(trajectoryFile);
        assertEquals(2, states.size());
        assertEquals("ABOUT_TO_START", states.get(0).get("event").getAsString());
        JsonObject terminal = states.get(1);
        assertEquals("GAME_OVER", terminal.get("event").getAsString());
        assertEquals("the terminal record keeps the replaced TURN_OVER step",
                1, terminal.get("step").getAsInt());
        assertEquals(-1, terminal.get("player").getAsInt());

        List<JsonObject> all = records(trajectoryFile);
        assertEquals(2, all.get(all.size() - 1).get("stateCount").getAsInt());
        assertEquals(states.size(), all.get(all.size() - 1).get("stateCount").getAsInt());
    }

    @Test
    public void gameOverAppendsWhenNoMatchingTurnOver() throws IOException {
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = newListener(trajectoryFile);
        Game.runOne(GameType.Connect4, null,
                List.of(new RandomPlayer(new Random(7)), new RandomPlayer(new Random(8))),
                42L, false, List.of(listener), null, 0);

        List<JsonObject> states = stateRecords(trajectoryFile);
        JsonObject terminal = states.get(states.size() - 1);
        assertEquals("GAME_OVER", terminal.get("event").getAsString());
        assertEquals("the terminal record is appended after every turn record",
                states.size() - 1, terminal.get("step").getAsInt());
        assertEquals(states.size() - 2, states.get(states.size() - 2).get("step").getAsInt());
    }

    @Test
    public void footerHasStateCountRoundCountResultsAndScores() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();
        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 0));
        listener.onEvent(Event.createEvent(Event.GameEvent.GAME_OVER, state));

        List<JsonObject> all = records(trajectoryFile);
        JsonObject footer = all.get(all.size() - 1);
        assertEquals("footer", footer.get("record").getAsString());
        assertEquals(stateRecords(trajectoryFile).size(), footer.get("stateCount").getAsInt());
        assertEquals(state.getRoundCounter(), footer.get("ROUND_COUNT").getAsInt());

        JsonArray results = footer.getAsJsonArray("results");
        JsonArray scores = footer.getAsJsonArray("scores");
        assertEquals(2, results.size());
        assertEquals(2, scores.size());
        for (int i = 0; i < 2; i++) {
            assertEquals(state.getPlayerResults()[i].name(), results.get(i).getAsString());
            assertEquals(state.getGameScore(i), scores.get(i).getAsDouble(), 1e-9);
        }
        assertNotNull(footer.get("completedAt"));
    }

    @Test
    public void zeroTurnOverDeletesPartAndThrows() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> listener.onEvent(Event.createEvent(Event.GameEvent.GAME_OVER, game.getGameState())));
        assertTrue(e.getMessage(), e.getMessage().contains(TRAJECTORY_ID));
        assertFalse("the .part must be deleted", Files.exists(partOf(trajectoryFile)));
        assertFalse("no final file on a zero-turn game", Files.exists(trajectoryFile));
    }

    @Test
    public void missingGameOverLeavesPartForDiagnosis() throws IOException {
        Game game = newConnect4();
        Path trajectoryFile = newOutputFile();
        JSONBagTrajectoryListener listener = startedListener(game, trajectoryFile);
        AbstractGameState state = game.getGameState();

        listener.onEvent(Event.createEvent(Event.GameEvent.TURN_OVER, state, 0));
        listener.onEvent(Event.createEvent(Event.GameEvent.ACTION_TAKEN, state, 0));

        Path part = partOf(trajectoryFile);
        assertTrue(Files.exists(part));
        assertFalse(Files.exists(trajectoryFile));
        List<JsonObject> all = records(part);
        assertEquals(3, all.size());
        assertEquals("header", all.get(0).get("record").getAsString());
        assertEquals("ABOUT_TO_START", all.get(1).get("event").getAsString());
        assertEquals("TURN_OVER", all.get(2).get("event").getAsString());
        assertEquals("state", all.get(2).get("record").getAsString());
    }

    private static List<JsonObject> turnOverRecords(Path path) {
        List<JsonObject> result = new ArrayList<>();
        for (JsonObject record : stateRecords(path)) {
            if ("TURN_OVER".equals(record.get("event").getAsString()))
                result.add(record);
        }
        return result;
    }

    private static String turnOverKey(JsonObject record) {
        return record.get("round").getAsInt() + ":" + record.get("turn").getAsInt();
    }
}
