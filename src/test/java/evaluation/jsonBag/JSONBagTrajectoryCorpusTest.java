package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JSONBagTrajectoryCorpusTest {

    private static final String CAMPAIGN = "c";
    private static final String GAME = "Connect4";
    private static final String DESCRIPTOR = "json/players/random.json";
    private static final String DESCRIPTOR_SHA = "abc";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path gameDir;
    private final Map<String, String> splitAssignments = new LinkedHashMap<>();

    @Before
    public void setup() throws IOException {
        gameDir = temporaryFolder.newFolder("game").toPath();
        Files.createDirectories(gameDir.resolve("trajectories"));
    }

    // ------------------------------------------------------------------ fixtures

    private void writeTrajectory(String id, long seed, String split) {
        writeTrajectory(id, seed, split, false);
    }

    private void writeTrajectory(String id, long seed, String split, boolean gzip) {
        List<JsonObject> records = new ArrayList<>();
        records.add(header(id, seed));
        records.add(stateRecord(0, "ABOUT_TO_START", -1));
        records.add(stateRecord(1, "TURN_OVER", 0));
        records.add(stateRecord(2, "GAME_OVER", -1));

        JsonObject footer = new JsonObject();
        footer.addProperty("record", "footer");
        footer.addProperty("stateCount", 3);
        footer.addProperty("ROUND_COUNT", 1);
        JsonArray results = new JsonArray();
        results.add("WIN_GAME");
        results.add("LOSE_GAME");
        footer.add("results", results);
        JsonArray scores = new JsonArray();
        scores.add(1);
        scores.add(0);
        footer.add("scores", scores);
        footer.addProperty("completedAt", "2026-01-01T00:00:00Z");
        records.add(footer);

        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        try {
            Path target = gameDir.resolve("trajectories").resolve(id + (gzip ? ".jsonl.gz" : ".jsonl"));
            if (gzip) {
                try (OutputStream out = new GZIPOutputStream(
                        new BufferedOutputStream(Files.newOutputStream(target)))) {
                    out.write(content.toString().getBytes(StandardCharsets.UTF_8));
                }
            } else {
                Files.writeString(target, content, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        splitAssignments.put(id, split);
    }

    private JsonObject header(String id, long seed) {
        JsonObject header = new JsonObject();
        header.addProperty("record", "header");
        header.addProperty("format", TrajectoryJsonlReader.FORMAT);
        header.addProperty("trajectoryId", id);
        header.addProperty("campaign", CAMPAIGN);
        header.addProperty("game", GAME);
        header.addProperty("gameID", 1);
        header.addProperty("seed", seed);
        header.addProperty("ordinal", 1);
        header.addProperty("nPlayers", 2);

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", DESCRIPTOR);
        valueFunction.addProperty("sha256", DESCRIPTOR_SHA);
        header.add("valueFunction", valueFunction);

        JsonArray agents = new JsonArray();
        for (int seat = 0; seat < 2; seat++) {
            JsonObject agent = new JsonObject();
            agent.addProperty("seat", seat);
            agent.addProperty("descriptor", DESCRIPTOR);
            agent.addProperty("sha256", DESCRIPTOR_SHA);
            agents.add(agent);
        }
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
        code.addProperty("jarSha256", "def");
        header.add("code", code);
        header.addProperty("createdAt", "2026-01-01T00:00:00Z");
        return header;
    }

    private static JsonObject stateRecord(int step, String event, int player) {
        JsonObject record = new JsonObject();
        record.addProperty("record", "state");
        record.addProperty("step", step);
        record.addProperty("event", event);
        record.addProperty("tick", step);
        record.addProperty("round", 0);
        record.addProperty("turn", step);
        record.addProperty("player", player);
        JsonObject state = new JsonObject();
        state.addProperty("x", step);
        record.add("state", state);
        return record;
    }

    private void writeSplits(JsonArray reservedTestSeeds) {
        JsonObject json = baseSplits();
        json.add("reservedTestSeeds", reservedTestSeeds);
        writeSplits(json);
    }

    private JsonObject baseSplits() {
        JsonObject json = new JsonObject();
        json.addProperty("format", "jsonbag-splits/1");
        json.addProperty("campaign", CAMPAIGN);
        json.addProperty("game", GAME);
        return json;
    }

    private void writeSplits(JsonObject json) {
        JsonObject trajectories = new JsonObject();
        splitAssignments.forEach(trajectories::addProperty);
        json.add("trajectories", trajectories);
        PipelineJson.writeAtomic(gameDir.resolve("splits.json"), json);
    }

    private static JsonArray reserved(long... seeds) {
        JsonArray array = new JsonArray();
        for (long seed : seeds)
            array.add(seed);
        return array;
    }

    private IllegalArgumentException assertRejected(JsonArray reservedTestSeeds, String... fragments) {
        writeSplits(reservedTestSeeds);
        return assertSplitsRejected(fragments);
    }

    private IllegalArgumentException assertSplitsRejected(String... fragments) {
        try {
            JSONBagTrajectoryCorpus.load(gameDir);
            fail("expected the corpus to reject splits.json");
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            assertTrue("message was: " + message, message != null);
            for (String fragment : fragments)
                assertTrue("message '" + message + "' should contain '" + fragment + "'",
                        message.contains(fragment));
            return e;
        }
        throw new AssertionError("unreachable");
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void acceptsReservedSeedWithTestTrajectory() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeSplits(reserved(7));

        JSONBagTrajectoryCorpus corpus = JSONBagTrajectoryCorpus.load(gameDir);

        assertEquals(1, corpus.entries().size());
        assertEquals(SplitAssigner.Split.TEST, corpus.entries().get(0).split());
    }

    @Test
    public void rejectsReservedSeedMarkedTrain() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "train");

        assertRejected(reserved(7), "reserved", "7", "train");
    }

    @Test
    public void acceptsUnreservedTrainSeedAlongsideReservedTestSeed() {
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train");
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeSplits(reserved(7));

        JSONBagTrajectoryCorpus corpus = JSONBagTrajectoryCorpus.load(gameDir);

        assertEquals(2, corpus.entries().size());
        assertEquals(SplitAssigner.Split.TRAIN, corpus.entries().get(0).split());
        assertEquals(SplitAssigner.Split.TEST, corpus.entries().get(1).split());
    }

    @Test
    public void rejectsEmptyReservedTestSeeds() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");

        assertRejected(reserved(), "reservedTestSeeds", "empty");
    }

    @Test
    public void rejectsTestSeedNotListedInReservedTestSeeds() {
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train");
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeTrajectory("c-Connect4-s8-g0001", 8L, "test");

        assertRejected(reserved(7), "8", "test split", "not listed", "reservedTestSeeds");
    }

    @Test
    public void rejectsMissingReservedTestSeeds() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeSplits(baseSplits());

        assertSplitsRejected("reservedTestSeeds");
    }

    @Test
    public void rejectsNullReservedTestSeeds() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        JsonObject json = baseSplits();
        json.add("reservedTestSeeds", JsonNull.INSTANCE);
        writeSplits(json);

        assertSplitsRejected("reservedTestSeeds");
    }

    @Test
    public void rejectsNonArrayReservedTestSeeds() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        JsonObject json = baseSplits();
        json.addProperty("reservedTestSeeds", "7");
        writeSplits(json);

        assertSplitsRejected("reservedTestSeeds", "array");
    }

    @Test
    public void rejectsReservedSeedWithoutTestTrajectory() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "train");

        assertRejected(reserved(9), "Reserved test seed", "9", "test");
    }

    @Test
    public void rejectsUppercaseSplitToken() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "TRAIN");

        assertRejected(reserved(7), "TRAIN", "lowercase");
    }

    @Test
    public void rejectsDuplicateReservedSeeds() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");

        assertRejected(reserved(7, 7), "duplicate", "7");
    }

    @Test
    public void streamedEntriesMatchLoad() {
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train");
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeSplits(reserved(7));

        JSONBagTrajectoryCorpus loaded = JSONBagTrajectoryCorpus.load(gameDir);
        List<String> streamed = new ArrayList<>();
        JSONBagTrajectoryCorpus.Meta meta = JSONBagTrajectoryCorpus.open(gameDir)
                .forEach((m, entry) -> streamed.add(entry.trajectoryId()));

        assertEquals(2, loaded.entries().size());
        assertEquals(List.of("c-Connect4-s3-g0001", "c-Connect4-s7-g0001"), streamed);
        assertEquals(loaded.game(), meta.game());
        assertEquals(loaded.nPlayers(), meta.nPlayers());
        assertEquals(PipelineJson.COMPACT.toJson(loaded.tokenizer()),
                PipelineJson.COMPACT.toJson(meta.tokenizer()));
    }

    @Test
    public void rejectsNonIntegerReservedSeed() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");

        JsonArray invalid = new JsonArray();
        invalid.add(7.5);

        assertRejected(invalid, "reservedTestSeeds", "integer");
    }

    @Test
    public void readsAndStreamsGzipTrajectories() {
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", true);
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test", true);
        writeSplits(reserved(7));

        JSONBagTrajectoryCorpus loaded = JSONBagTrajectoryCorpus.load(gameDir);
        List<String> streamed = new ArrayList<>();
        JSONBagTrajectoryCorpus.open(gameDir).forEach((meta, entry) -> streamed.add(entry.trajectoryId()));

        assertEquals(2, loaded.entries().size());
        assertEquals(List.of("c-Connect4-s3-g0001", "c-Connect4-s7-g0001"), streamed);
        assertTrue(loaded.entries().get(0).trajectory().path().getFileName().toString().endsWith(".jsonl.gz"));
    }

    @Test
    public void rejectsAmbiguousPlainAndGzipFilesForOneTrajectory() {
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test");
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test", true);

        assertRejected(reserved(7), "has both trajectory files", "c-Connect4-s7-g0001");
    }

    @Test
    public void readsMixedPlainAndGzipTrajectories() {
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train");
        writeTrajectory("c-Connect4-s7-g0001", 7L, "test", true);
        writeSplits(reserved(7));

        JSONBagTrajectoryCorpus loaded = JSONBagTrajectoryCorpus.load(gameDir);

        assertEquals(2, loaded.entries().size());
        assertTrue(loaded.entries().get(0).trajectory().path().getFileName().toString().endsWith(".jsonl"));
        assertTrue(loaded.entries().get(1).trajectory().path().getFileName().toString().endsWith(".jsonl.gz"));
    }
}
