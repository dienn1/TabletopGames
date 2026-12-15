package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class TrajectoryJsonlReaderTest {

    private static final String TRAJECTORY_ID = "c-Connect4-s7-g0001";
    private static final String DESCRIPTOR = "json/players/random.json";
    private static final String DESCRIPTOR_SHA = "abc";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private JsonObject header() {
        JsonObject header = new JsonObject();
        header.addProperty("record", "header");
        header.addProperty("format", "jsonbag-trajectory/1");
        header.addProperty("trajectoryId", TRAJECTORY_ID);
        header.addProperty("campaign", "c");
        header.addProperty("game", "Connect4");
        header.addProperty("gameID", 1);
        header.addProperty("seed", 7L);
        header.addProperty("ordinal", 1);
        header.addProperty("nPlayers", 2);

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", DESCRIPTOR);
        valueFunction.addProperty("sha256", DESCRIPTOR_SHA);
        header.add("valueFunction", valueFunction);

        JsonArray agents = new JsonArray();
        for (int seat = 0; seat < 2; seat++)
            agents.add(agent(seat));
        header.add("agents", agents);

        header.addProperty("snapshotEvent", "TURN_OVER");
        header.addProperty("terminalEvent", "GAME_OVER");
        header.addProperty("includeInitialState", true);

        JsonObject tokenizer = new JsonObject();
        tokenizer.addProperty("version", "1");
        tokenizer.add("options", TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT));
        header.add("tokenizer", tokenizer);

        JsonObject code = new JsonObject();
        code.addProperty("commit", COMMIT);
        code.add("jarSha256", JsonNull.INSTANCE);
        header.add("code", code);

        header.addProperty("createdAt", "2026-11-27T00:00:00Z");
        return header;
    }

    private JsonObject agent(int seat) {
        JsonObject agent = new JsonObject();
        agent.addProperty("seat", seat);
        agent.addProperty("descriptor", DESCRIPTOR);
        agent.addProperty("sha256", DESCRIPTOR_SHA);
        return agent;
    }

    private JsonObject state(int step, String event, int tick, int round, int turn, int player) {
        JsonObject state = new JsonObject();
        state.addProperty("record", "state");
        state.addProperty("step", step);
        state.addProperty("event", event);
        state.addProperty("tick", tick);
        state.addProperty("round", round);
        state.addProperty("turn", turn);
        state.addProperty("player", player);
        JsonObject payload = new JsonObject();
        payload.addProperty("a", step);
        state.add("state", payload);
        return state;
    }

    private JsonObject footer(int stateCount) {
        JsonObject footer = new JsonObject();
        footer.addProperty("record", "footer");
        footer.addProperty("stateCount", stateCount);
        footer.addProperty("ROUND_COUNT", 3);
        JsonArray results = new JsonArray();
        results.add("WIN_GAME");
        results.add("LOSE_GAME");
        footer.add("results", results);
        JsonArray scores = new JsonArray();
        scores.add(1.0);
        scores.add(0.0);
        footer.add("scores", scores);
        footer.addProperty("completedAt", "2026-11-27T00:01:00Z");
        return footer;
    }

    private List<JsonObject> validTrajectory() {
        List<JsonObject> records = new ArrayList<>();
        records.add(header());
        records.add(state(0, "ABOUT_TO_START", 0, 0, 0, -1));
        records.add(state(1, "TURN_OVER", 0, 0, 0, 0));
        records.add(state(2, "TURN_OVER", 0, 0, 1, 1));
        records.add(state(3, "GAME_OVER", 0, 0, 2, -1));
        records.add(footer(4));
        return records;
    }

    private Path write(String filename, List<JsonObject> records) throws IOException {
        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        Path path = temporaryFolder.getRoot().toPath().resolve(filename);
        Files.writeString(path, content.toString(), StandardCharsets.UTF_8);
        return path;
    }

    private Path writeValid(String filename) throws IOException {
        return write(filename, validTrajectory());
    }

    private IllegalArgumentException expectRejected(Path path) {
        try {
            TrajectoryJsonlReader.read(path);
        } catch (IllegalArgumentException expected) {
            return expected;
        }
        fail("Expected trajectory to be rejected: " + path.getFileName());
        return null;
    }

    @Test
    public void readsHeaderInitialTwoTurnOversTerminalAndFooter() throws IOException {
        Path path = writeValid(TRAJECTORY_ID + ".jsonl");

        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(path);

        assertEquals(TRAJECTORY_ID, trajectory.header().trajectoryId());
        assertEquals("c", trajectory.header().campaign());
        assertEquals("Connect4", trajectory.header().game());
        assertEquals(7L, trajectory.header().seed());
        assertEquals(1, trajectory.header().ordinal());
        assertEquals(2, trajectory.header().nPlayers());
        assertEquals(DESCRIPTOR, trajectory.header().descriptor());
        assertEquals(DESCRIPTOR_SHA, trajectory.header().descriptorSha256());
        assertEquals(PipelineJson.COMPACT.toJson(header()),
                PipelineJson.COMPACT.toJson(trajectory.header().raw()));

        assertEquals(4, trajectory.states().size());
        assertEquals("ABOUT_TO_START", trajectory.states().get(0).event());
        assertEquals(0, trajectory.states().get(0).step());
        assertEquals(-1, trajectory.states().get(0).player());
        assertEquals("TURN_OVER", trajectory.states().get(1).event());
        assertEquals("TURN_OVER", trajectory.states().get(2).event());
        assertEquals("GAME_OVER", trajectory.states().get(3).event());
        assertEquals(3, trajectory.states().get(3).step());

        assertEquals(4, trajectory.footer().stateCount());
        assertEquals(3, trajectory.footer().roundCount());
        assertEquals(List.of("WIN_GAME", "LOSE_GAME"), trajectory.footer().results());
        assertEquals(List.of(1.0, 0.0), trajectory.footer().scores());
    }

    @Test
    public void rejectsMissingFooter() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.remove(records.size() - 1);
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().toLowerCase().contains("footer"));
    }

    @Test
    public void rejectsStateAfterFooter() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.add(records.size() - 1, state(4, "TURN_OVER", 0, 0, 3, 0));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        expectRejected(path);
    }

    @Test
    public void rejectsStateCountMismatch() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.set(records.size() - 1, footer(5));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("stateCount"));
    }

    @Test
    public void rejectsAgentDescriptorMismatch() throws IOException {
        List<JsonObject> records = validTrajectory();
        JsonObject header = records.get(0);
        header.getAsJsonArray("agents").get(1).getAsJsonObject().addProperty("sha256", "def");
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        expectRejected(path);
    }

    @Test
    public void rejectsAFileEndingInPart() throws IOException {
        Path path = writeValid(TRAJECTORY_ID + ".jsonl.part");

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains(".part"));
    }

    @Test
    public void rejectsTrajectoryIdThatDoesNotMatchFilename() throws IOException {
        Path path = writeValid("other-Connect4-s7-g0001.jsonl");

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("filename")
                || error.getMessage().contains("trajectoryId"));
    }

    @Test
    public void rejectsDuplicateTurnOverKeys() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.set(3, state(2, "TURN_OVER", 0, 0, 0, 1));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("TURN_OVER"));
    }

    @Test
    public void rejectsStateAfterGameOver() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.add(records.size() - 1, state(4, "TURN_OVER", 0, 0, 3, 0));
        records.set(records.size() - 1, footer(5));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        expectRejected(path);
    }

    @Test
    public void rejectsMultipleGameOver() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.add(records.size() - 1, state(4, "GAME_OVER", 0, 0, 3, -1));
        records.set(records.size() - 1, footer(5));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("GAME_OVER"));
    }

    @Test
    public void rejectsIncludeInitialStateFalseOrWrongFormat() throws IOException {
        List<JsonObject> withoutInitialState = validTrajectory();
        withoutInitialState.get(0).addProperty("includeInitialState", false);
        Path noInitial = write(TRAJECTORY_ID + ".jsonl", withoutInitialState);
        IllegalArgumentException first = expectRejected(noInitial);
        assertTrue(first.getMessage(), first.getMessage().contains("includeInitialState"));

        List<JsonObject> wrongFormat = validTrajectory();
        wrongFormat.get(0).addProperty("format", "jsonbag-trajectory/2");
        Path formatPath = write(TRAJECTORY_ID + ".jsonl", wrongFormat);
        IllegalArgumentException second = expectRejected(formatPath);
        assertTrue(second.getMessage(), second.getMessage().contains("format"));
    }

    @Test
    public void rejectsANonEmptyFilterSet() throws IOException {
        List<JsonObject> records = validTrajectory();
        JsonObject options = records.get(0).getAsJsonObject("tokenizer").getAsJsonObject("options");
        options.getAsJsonArray("filterSet").add("alpha");
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("filterSet"));
    }

    @Test
    public void rejectsAMissingAgentOrWrongResultLength() throws IOException {
        List<JsonObject> missingAgent = validTrajectory();
        missingAgent.get(0).getAsJsonArray("agents").remove(0);
        Path missingAgentPath = write(TRAJECTORY_ID + ".jsonl", missingAgent);
        IllegalArgumentException first = expectRejected(missingAgentPath);
        assertTrue(first.getMessage(), first.getMessage().contains("agents"));

        List<JsonObject> wrongResults = validTrajectory();
        JsonObject footer = wrongResults.get(wrongResults.size() - 1);
        footer.getAsJsonArray("results").add("LOSE_GAME");
        footer.getAsJsonArray("scores").add(0.0);
        Path wrongResultsPath = write(TRAJECTORY_ID + ".jsonl", wrongResults);
        IllegalArgumentException second = expectRejected(wrongResultsPath);
        assertTrue(second.getMessage(), second.getMessage().contains("results"));
    }

    @Test
    public void rejectsSplitFieldInHeader() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.get(0).addProperty("split", "train");
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("split"));
    }

    @Test
    public void rejectsFractionalSeed() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.get(0).addProperty("seed", 7.5);
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("seed"));
        assertTrue(error.getMessage(), error.getMessage().contains("7.5"));
    }

    @Test
    public void rejectsFractionalNPlayers() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.get(0).addProperty("nPlayers", 2.5);
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("nPlayers"));
        assertTrue(error.getMessage(), error.getMessage().contains("2.5"));
    }

    @Test
    public void rejectsGameOverWithAPlayerSeat() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.set(4, state(3, "GAME_OVER", 0, 0, 2, 0));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("GAME_OVER"));
    }

    @Test
    public void rejectsStepsThatAreNotConsecutiveFromZero() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.set(3, state(4, "TURN_OVER", 0, 0, 1, 1));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("step"));
    }

    @Test
    public void rejectsACommitThatIsNotFortyLowercaseHexCharacters() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.get(0).getAsJsonObject("code").addProperty("commit", "0123456789abcdef");
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("commit"));
    }

    @Test
    public void rejectsACreatedAtThatIsNotAnInstant() throws IOException {
        List<JsonObject> records = validTrajectory();
        records.get(0).addProperty("createdAt", "27/11/2026 00:00");
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        IllegalArgumentException error = expectRejected(path);

        assertTrue(error.getMessage(), error.getMessage().contains("createdAt"));
    }

    @Test
    public void headerAndFooterOnlyReadsMatchTheFullRead() throws IOException {
        Path path = writeValid(TRAJECTORY_ID + ".jsonl");
        TrajectoryJsonlReader.Trajectory full = TrajectoryJsonlReader.read(path);

        TrajectoryJsonlReader.Header header = TrajectoryJsonlReader.readHeader(path);
        TrajectoryJsonlReader.Footer footer = TrajectoryJsonlReader.readFooter(path);

        assertEquals(full.header().trajectoryId(), header.trajectoryId());
        assertEquals(full.header().game(), header.game());
        assertEquals(full.header().nPlayers(), header.nPlayers());
        assertEquals(full.header().seed(), header.seed());
        assertEquals(PipelineJson.COMPACT.toJson(full.header().tokenizer()),
                PipelineJson.COMPACT.toJson(header.tokenizer()));
        assertEquals(full.footer().stateCount(), footer.stateCount());
        assertEquals(full.footer().results(), footer.results());
        assertEquals(full.footer().scores(), footer.scores());
    }

    @Test
    public void footerReadWorksWithoutATrailingNewline() throws IOException {
        List<JsonObject> records = validTrajectory();
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < records.size(); i++) {
            if (i > 0)
                content.append('\n');
            content.append(PipelineJson.COMPACT.toJson(records.get(i)));
        }
        Path path = temporaryFolder.getRoot().toPath().resolve(TRAJECTORY_ID + ".jsonl");
        Files.writeString(path, content.toString(), StandardCharsets.UTF_8);

        assertEquals(4, TrajectoryJsonlReader.readFooter(path).stateCount());
    }

    @Test
    public void footerReadWidensTheWindowForALongFooterLine() throws IOException {
        List<JsonObject> records = validTrajectory();
        StringBuilder huge = new StringBuilder("WIN_GAME");
        for (int i = 0; i < 12000; i++)
            huge.append('x');
        JsonArray results = records.get(records.size() - 1).getAsJsonObject().getAsJsonArray("results");
        results.set(0, new com.google.gson.JsonPrimitive(huge.toString()));
        Path path = write(TRAJECTORY_ID + ".jsonl", records);

        TrajectoryJsonlReader.Footer footer = TrajectoryJsonlReader.readFooter(path);
        assertEquals(huge.length(), footer.results().get(0).length());
    }

    @Test
    public void footerReadRejectsAnEmptyFile() throws IOException {
        Path path = temporaryFolder.getRoot().toPath().resolve(TRAJECTORY_ID + ".jsonl");
        Files.writeString(path, "", StandardCharsets.UTF_8);

        try {
            TrajectoryJsonlReader.readFooter(path);
            fail("expected an empty trajectory to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("missing footer"));
        }
    }
}
