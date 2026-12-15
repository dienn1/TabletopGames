package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.Tokenizer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JSONBagFeatureMatrixBuilderTest {

    private static final String CAMPAIGN = "c";
    private static final String GAME = "Connect4";
    private static final String DESCRIPTOR = "json/players/random.json";
    private static final String DESCRIPTOR_SHA = "abc";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String RESERVED_TEST_ID = "c-Connect4-s999-g0001";
    private static final long RESERVED_TEST_SEED = 999L;

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path gameDir;
    private final Map<String, String> splitAssignments = new LinkedHashMap<>();
    private final Map<String, Long> trajectorySeeds = new LinkedHashMap<>();
    private int corpusPlayers = -1;
    private TokenizeOptions corpusOptions = TokenizeOptions.DEFAULT;

    @Before
    public void setup() throws IOException {
        gameDir = temporaryFolder.newFolder("game").toPath();
        Files.createDirectories(gameDir.resolve("trajectories"));
    }

    // ------------------------------------------------------------------ trajectory fixtures

    private Path writeTrajectory(String id, long seed, String split, List<String> results, int totalStates) {
        List<JsonObject> states = new ArrayList<>();
        for (int step = 0; step < totalStates; step++) {
            JsonObject state = new JsonObject();
            state.addProperty("x", step);
            states.add(state);
        }
        return writeTrajectory(id, seed, split, results, states, TokenizeOptions.DEFAULT, true);
    }

    private Path writeTrajectory(String id, long seed, String split, List<String> results,
                                 List<JsonObject> states) {
        return writeTrajectory(id, seed, split, results, states, TokenizeOptions.DEFAULT, true);
    }

    private Path writeTrajectory(String id, long seed, String split, List<String> results,
                                 List<JsonObject> states, TokenizeOptions options) {
        return writeTrajectory(id, seed, split, results, states, options, true);
    }

    private Path writeTrajectory(String id, long seed, String split, List<String> results,
                                 List<JsonObject> states, TokenizeOptions options, boolean withFooter) {
        int nPlayers = results.size();
        List<JsonObject> records = new ArrayList<>();
        records.add(header(id, seed, nPlayers, options));
        for (int step = 0; step < states.size(); step++) {
            String event;
            int player;
            if (step == 0) {
                event = "ABOUT_TO_START";
                player = -1;
            } else if (step == states.size() - 1) {
                event = "GAME_OVER";
                player = -1;
            } else {
                event = "TURN_OVER";
                player = step % nPlayers;
            }
            JsonObject record = new JsonObject();
            record.addProperty("record", "state");
            record.addProperty("step", step);
            record.addProperty("event", event);
            record.addProperty("tick", step);
            record.addProperty("round", step);
            record.addProperty("turn", 0);
            record.addProperty("player", player);
            record.add("state", states.get(step));
            records.add(record);
        }
        if (withFooter) {
            JsonObject footer = new JsonObject();
            footer.addProperty("record", "footer");
            footer.addProperty("stateCount", states.size());
            footer.addProperty("ROUND_COUNT", states.size());
            JsonArray resultArray = new JsonArray();
            results.forEach(resultArray::add);
            footer.add("results", resultArray);
            JsonArray scoreArray = new JsonArray();
            for (int i = 0; i < nPlayers; i++)
                scoreArray.add(i == 0 ? 1 : 0);
            footer.add("scores", scoreArray);
            footer.addProperty("completedAt", "2026-01-01T00:00:00Z");
            records.add(footer);
        }

        Path file = gameDir.resolve("trajectories").resolve(id + ".jsonl");
        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        try {
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        splitAssignments.put(id, split);
        trajectorySeeds.put(id, seed);
        if (corpusPlayers < 0) {
            corpusPlayers = nPlayers;
            corpusOptions = options;
        }
        return file;
    }

    private JsonObject header(String id, long seed, int nPlayers, TokenizeOptions options) {
        JsonObject header = new JsonObject();
        header.addProperty("record", "header");
        header.addProperty("format", TrajectoryJsonlReader.FORMAT);
        header.addProperty("trajectoryId", id);
        header.addProperty("campaign", CAMPAIGN);
        header.addProperty("game", GAME);
        header.addProperty("gameID", 1);
        header.addProperty("seed", seed);
        header.addProperty("ordinal", 1);
        header.addProperty("nPlayers", nPlayers);

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", DESCRIPTOR);
        valueFunction.addProperty("sha256", DESCRIPTOR_SHA);
        header.add("valueFunction", valueFunction);

        JsonArray agents = new JsonArray();
        for (int seat = 0; seat < nPlayers; seat++) {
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
        tokenizer.add("options", TokenizeOptionsJson.toJson(options));
        header.add("tokenizer", tokenizer);

        JsonObject code = new JsonObject();
        code.addProperty("commit", COMMIT);
        code.addProperty("jarSha256", "def");
        header.add("code", code);
        header.addProperty("createdAt", "2026-01-01T00:00:00Z");
        return header;
    }

    private void writeSplits() {
        ensureReservedTestTrajectory();
        JsonObject json = new JsonObject();
        json.addProperty("format", "jsonbag-splits/1");
        json.addProperty("campaign", CAMPAIGN);
        json.addProperty("game", GAME);
        List<Long> reservedSeeds = new ArrayList<>();
        splitAssignments.forEach((id, split) -> {
            if ("test".equals(split))
                reservedSeeds.add(trajectorySeeds.get(id));
        });
        reservedSeeds.sort(Long::compareTo);
        JsonArray reserved = new JsonArray();
        reservedSeeds.forEach(reserved::add);
        json.add("reservedTestSeeds", reserved);
        JsonObject trajectories = new JsonObject();
        splitAssignments.forEach(trajectories::addProperty);
        json.add("trajectories", trajectories);
        PipelineJson.writeAtomic(gameDir.resolve("splits.json"), json);
    }

    /**
     * A SplitAssigner assignment always reserves at least one test seed, so a valid corpus always has a test
     * trajectory. Fixtures that do not exercise the test split get a minimal one; the matrix builder excludes it
     * before collecting rows or vocabulary.
     */
    private void ensureReservedTestTrajectory() {
        if (splitAssignments.containsValue("test"))
            return;
        int nPlayers = corpusPlayers < 2 ? 2 : corpusPlayers;
        List<JsonObject> states = new ArrayList<>();
        for (int step = 0; step < 5; step++)
            states.add(new JsonObject());
        writeTrajectory(RESERVED_TEST_ID, RESERVED_TEST_SEED, "test",
                Collections.nCopies(nPlayers, "LOSE_GAME"), states, corpusOptions);
    }

    private void writePrototype(int seat, Map<String, Integer> counts) {
        JsonObject json = new JsonObject();
        counts.forEach(json::addProperty);
        PipelineJson.writeAtomic(gameDir.resolve("prototypes/full_prototype" + seat + ".json"), json);
    }

    private Map<String, Integer> allTrajectoryTokens() {
        Map<String, Integer> union = new TreeMap<>();
        for (String id : splitAssignments.keySet()) {
            Path file = gameDir.resolve("trajectories").resolve(id + ".jsonl");
            if (!Files.isRegularFile(file))
                continue;
            union.putAll(tokenize(file));
        }
        return union;
    }

    private void writePrototypesCoveringAllTrajectories(int nPlayers) {
        Map<String, Integer> union = allTrajectoryTokens();
        for (int seat = 0; seat < nPlayers; seat++)
            writePrototype(seat, union);
    }

    private static Map<String, Integer> tokenize(Path trajectoryFile) {
        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(trajectoryFile);
        TokenizeOptions options = TokenizeOptionsJson.fromJson(
                trajectory.header().tokenizer().getAsJsonObject("options"));
        return Tokenizer.tokenizeTrajectory(
                trajectory.states().stream().map(TrajectoryJsonlReader.State::state).toList(), options);
    }

    private static JsonObject dummyState(int value) {
        JsonObject state = new JsonObject();
        state.addProperty("x", value);
        return state;
    }

    private static List<JsonObject> uniqueStates(int n) {
        List<JsonObject> states = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            JsonObject state = new JsonObject();
            state.addProperty("s" + i, 0);
            states.add(state);
        }
        return states;
    }

    // ------------------------------------------------------------------ output readers

    private static List<JsonObject> readRows(Path matrixDir) {
        return PipelineJson.readJsonLines(matrixDir.resolve("rows.jsonl"));
    }

    private static JsonArray readTokens(Path matrixDir) throws IOException {
        return JsonParser.parseString(Files.readString(matrixDir.resolve("tokens.json"),
                StandardCharsets.UTF_8)).getAsJsonArray();
    }

    private static JsonObject readMeta(Path matrixDir) throws IOException {
        return JsonParser.parseString(Files.readString(matrixDir.resolve("matrix-meta.json"),
                StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static Matrix readMatrix(Path matrixDir) {
        try {
            List<String> lines = Files.readAllLines(matrixDir.resolve("matrix.mtx"), StandardCharsets.UTF_8);
            String[] dimensions = lines.get(1).split(" ");
            List<long[]> values = new ArrayList<>();
            for (int i = 2; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank())
                    continue;
                String[] parts = line.split(" ");
                values.add(new long[]{Long.parseLong(parts[0]), Long.parseLong(parts[1]),
                        Long.parseLong(parts[2])});
            }
            return new Matrix(lines.get(0), Long.parseLong(dimensions[0]),
                    Long.parseLong(dimensions[1]), Long.parseLong(dimensions[2]), values);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Set<Long> columnsInRow(Matrix matrix, int rowIndex) {
        Set<Long> columns = new HashSet<>();
        for (long[] value : matrix.values)
            if (value[0] == rowIndex + 1)
                columns.add(value[1]);
        return columns;
    }

    private static JsonObject rowForSegment(List<JsonObject> rows, String trajectoryId, int segment) {
        for (JsonObject row : rows) {
            if (trajectoryId.equals(row.get("trajectoryId").getAsString())
                    && row.get("segment").getAsInt() == segment)
                return row;
        }
        throw new AssertionError("no row for " + trajectoryId + " segment " + segment);
    }

    private record Matrix(String header, long rows, long columns, long entries, List<long[]> values) {
    }

    // ------------------------------------------------------------------ 4.1 tests

    @Test
    public void writesOnlyTrainAndValidationRows() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "test", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        List<JsonObject> rows = readRows(gameDir.resolve("features/full"));
        assertEquals(2, rows.size());
        for (JsonObject row : rows) {
            String split = row.get("split").getAsString();
            assertTrue(split.equals("train") || split.equals("validation"));
            assertNotEquals("c-Connect4-s3-g0001", row.get("trajectoryId").getAsString());
        }
    }

    @Test
    public void labelsAreWinningSeatIndexes() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train",
                List.of("LOSE_GAME", "WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation",
                List.of("LOSE_GAME", "LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(3);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        List<JsonObject> rows = readRows(gameDir.resolve("features/full"));
        Map<String, Integer> labels = new LinkedHashMap<>();
        rows.forEach(row -> labels.put(row.get("trajectoryId").getAsString(), row.get("label").getAsInt()));
        assertEquals(Integer.valueOf(1), labels.get("c-Connect4-s1-g0001"));
        assertEquals(Integer.valueOf(2), labels.get("c-Connect4-s2-g0001"));
    }

    @Test
    public void excludesDrawsAndMultipleWinnersAndCountsThem() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("DRAW_GAME", "DRAW_GAME"), 5);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", List.of("WIN_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.BuildReport report = JSONBagFeatureMatrixBuilder.buildAndReport(gameDir);

        assertEquals(1, report.excludedDraws());
        assertEquals(1, report.excludedMultipleWinners());
        List<JsonObject> rows = readRows(gameDir.resolve("features/full"));
        assertEquals(1, rows.size());
        assertEquals("c-Connect4-s1-g0001", rows.get(0).get("trajectoryId").getAsString());

        JsonObject meta = readMeta(gameDir.resolve("features/full"));
        JsonObject excluded = meta.getAsJsonObject("excluded");
        assertEquals(1, excluded.get("draws").getAsInt());
        assertEquals(1, excluded.get("multipleWinners").getAsInt());
        assertEquals(1, excluded.get("test").getAsInt());
    }

    @Test
    public void matrixColumnsAreSubsetOfPrototypeUnion() throws IOException {
        Path train = writeTrajectory("c-Connect4-s1-g0001", 1L, "train",
                List.of("WIN_GAME", "LOSE_GAME"), 5);
        List<JsonObject> validationStates = new ArrayList<>();
        for (int step = 0; step < 5; step++)
            validationStates.add(dummyState(1000 + step));
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation",
                List.of("LOSE_GAME", "WIN_GAME"), validationStates);
        writeSplits();
        Map<String, Integer> trainTokens = tokenize(train);
        writePrototype(0, trainTokens);
        writePrototype(1, trainTokens);

        JSONBagFeatureMatrixBuilder.BuildReport report = JSONBagFeatureMatrixBuilder.buildAndReport(gameDir);

        JsonArray tokens = readTokens(gameDir.resolve("features/full"));
        List<String> names = new ArrayList<>();
        tokens.forEach(token -> names.add(token.getAsString()));
        assertFalse(names.contains(".x.1000"));
        assertEquals(trainTokens.size(), names.size());
        assertEquals(5, report.prunedNotInPrototype());
        assertEquals(5, readMeta(gameDir.resolve("features/full"))
                .get("prunedNotInPrototype").getAsInt());
    }

    @Test
    public void rejectsMissingPrototypes() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("prototype"));
        }
        assertFalse(Files.exists(gameDir.resolve("features/full")));
        assertFalse(Files.exists(gameDir.resolve("features/seg4")));
    }

    @Test
    public void rejectsEmptyPrototypeVocabulary() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();
        writePrototype(0, Map.of());
        writePrototype(1, Map.of());

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("prototype"));
        }
        assertFalse(Files.exists(gameDir.resolve("features/full")));
        assertFalse(Files.exists(gameDir.resolve("features/seg4")));
    }

    @Test
    public void rejectsTrajectoryWithoutFooter() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                List.of(dummyState(0), dummyState(1), dummyState(2), dummyState(3), dummyState(4)),
                TokenizeOptions.DEFAULT, false);
        writeSplits();

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("footer"));
        }
        assertFalse(Files.exists(gameDir.resolve("features/full")));
    }

    @Test
    public void rejectsMixedTokenizerOptions() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        TokenizeOptions differing = new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH,
                false, false, false, false, Set.of(), false);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(5), differing);
        writeSplits();

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("tokenizer"));
        }
    }

    // ------------------------------------------------------------------ 4.2 tests

    @Test
    public void writesFullAndSegmentedDirectories() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            Path dir = gameDir.resolve("features/" + mode);
            assertTrue(Files.isRegularFile(dir.resolve("matrix.mtx")));
            assertTrue(Files.isRegularFile(dir.resolve("tokens.json")));
            assertTrue(Files.isRegularFile(dir.resolve("rows.jsonl")));
        }
    }

    @Test
    public void segmentedHasFourRowsPerIncludedTrajectory() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        assertEquals(2, readRows(gameDir.resolve("features/full")).size());
        assertEquals(8, readRows(gameDir.resolve("features/seg4")).size());
    }

    @Test
    public void rejectsFewerThanFourStateRecordsForSegmentedMode() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 3);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("four"));
        }
        assertFalse(Files.exists(gameDir.resolve("features/full")));
        assertFalse(Files.exists(gameDir.resolve("features/seg4")));
    }

    @Test
    public void excludedTrajectoriesProduceNoFullOrSeg4RowsAndMatchingCounts() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("DRAW_GAME", "DRAW_GAME"), 5);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", List.of("WIN_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s4-g0001", 4L, "test", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.BuildReport report = JSONBagFeatureMatrixBuilder.buildAndReport(gameDir);

        List<JsonObject> fullRows = readRows(gameDir.resolve("features/full"));
        List<JsonObject> segRows = readRows(gameDir.resolve("features/seg4"));
        assertEquals(1, fullRows.size());
        assertEquals(4, segRows.size());
        for (JsonObject row : concat(fullRows, segRows))
            assertEquals("c-Connect4-s1-g0001", row.get("trajectoryId").getAsString());

        JsonObject meta = readMeta(gameDir.resolve("features/full"));
        JsonObject excluded = meta.getAsJsonObject("excluded");
        assertEquals(report.excludedDraws(), excluded.get("draws").getAsInt());
        assertEquals(report.excludedMultipleWinners(), excluded.get("multipleWinners").getAsInt());
        assertEquals(report.testExcluded(), excluded.get("test").getAsInt());
        assertEquals(1, excluded.get("draws").getAsInt());
        assertEquals(1, excluded.get("multipleWinners").getAsInt());
        assertEquals(1, excluded.get("test").getAsInt());
    }

    @Test
    public void segmentEndsAreBalancedForFiveStates() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                uniqueStates(5));
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(5));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        Matrix matrix = readMatrix(gameDir.resolve("features/seg4"));
        List<Integer> sizes = new ArrayList<>();
        for (int segment = 0; segment < 4; segment++) {
            JsonObject row = rowForSegment(readRows(gameDir.resolve("features/seg4")),
                    "c-Connect4-s1-g0001", segment);
            sizes.add(columnsInRow(matrix, row.get("rowId").getAsInt()).size());
        }
        assertEquals(1, sizes.get(0).intValue());
        assertEquals(2, sizes.get(1).intValue());
        assertEquals(3, sizes.get(2).intValue());
        assertEquals(5, sizes.get(3).intValue());
        // Five states split 1,1,1,2 across the four cumulative segments.
        assertEquals(1, sizes.get(1) - sizes.get(0));
        assertEquals(1, sizes.get(2) - sizes.get(1));
        assertEquals(2, sizes.get(3) - sizes.get(2));
    }

    @Test
    public void segmentRowTokenCountsAreCumulative() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                uniqueStates(5));
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(5));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        Matrix segmented = readMatrix(gameDir.resolve("features/seg4"));
        Matrix full = readMatrix(gameDir.resolve("features/full"));
        List<JsonObject> segRows = readRows(gameDir.resolve("features/seg4"));
        List<JsonObject> fullRows = readRows(gameDir.resolve("features/full"));

        JsonObject row0 = rowForSegment(segRows, "c-Connect4-s1-g0001", 0);
        JsonObject row1 = rowForSegment(segRows, "c-Connect4-s1-g0001", 1);
        JsonObject row3 = rowForSegment(segRows, "c-Connect4-s1-g0001", 3);
        Set<Long> columns0 = columnsInRow(segmented, row0.get("rowId").getAsInt());
        Set<Long> columns1 = columnsInRow(segmented, row1.get("rowId").getAsInt());
        Set<Long> columns3 = columnsInRow(segmented, row3.get("rowId").getAsInt());
        assertTrue("segment 0 must be a subset of segment 1", columns1.containsAll(columns0));
        assertTrue("segment 3 must be a subset of the full row",
                columnsInRow(full, fullRows.get(0).get("rowId").getAsInt()).containsAll(columns3));
        assertEquals(columnsInRow(full, fullRows.get(0).get("rowId").getAsInt()), columns3);
    }

    @Test
    public void fullRowIncludesInitialState() {
        List<JsonObject> states = new ArrayList<>();
        states.add(namedState("initial"));
        states.add(namedState("a"));
        states.add(namedState("b"));
        states.add(namedState("terminal"));
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), states);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(5));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        Matrix full = readMatrix(gameDir.resolve("features/full"));
        JsonArray tokens = null;
        try {
            tokens = readTokens(gameDir.resolve("features/full"));
        } catch (IOException e) {
            fail(e.getMessage());
        }
        int column = columnOf(tokens, ".initial.0");
        Set<Long> fullColumns = columnsInRow(full, 0);
        assertTrue("the full row must include the initial state's tokens",
                fullColumns.contains((long) column + 1));
    }

    @Test
    public void fullAndSegmentedRowCountsMatchMeta() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        JsonObject fullMeta = readMeta(gameDir.resolve("features/full"));
        JsonObject segMeta = readMeta(gameDir.resolve("features/seg4"));
        assertEquals(readRows(gameDir.resolve("features/full")).size(), fullMeta.get("rows").getAsInt());
        assertEquals(readRows(gameDir.resolve("features/seg4")).size(), segMeta.get("rows").getAsInt());
        assertEquals(4 * fullMeta.get("rows").getAsInt(), segMeta.get("rows").getAsInt());
        assertEquals(readTokens(gameDir.resolve("features/full")).size(),
                fullMeta.get("columns").getAsInt());
    }

    @Test
    public void initialStateIsInSegmentZeroAndTerminalInLast() throws IOException {
        List<JsonObject> states = new ArrayList<>();
        states.add(namedState("initial"));
        states.add(namedState("a"));
        states.add(namedState("b"));
        states.add(namedState("c"));
        states.add(namedState("terminal"));
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), states);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(5));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        Matrix segmented = readMatrix(gameDir.resolve("features/seg4"));
        List<JsonObject> rows = readRows(gameDir.resolve("features/seg4"));
        JsonArray tokens = readTokens(gameDir.resolve("features/seg4"));
        int initialColumn = columnOf(tokens, ".initial.0");
        int terminalColumn = columnOf(tokens, ".terminal.0");

        Set<Long> segment0 = columnsInRow(segmented,
                rowForSegment(rows, "c-Connect4-s1-g0001", 0).get("rowId").getAsInt());
        Set<Long> segment1 = columnsInRow(segmented,
                rowForSegment(rows, "c-Connect4-s1-g0001", 1).get("rowId").getAsInt());
        Set<Long> segment2 = columnsInRow(segmented,
                rowForSegment(rows, "c-Connect4-s1-g0001", 2).get("rowId").getAsInt());
        Set<Long> segment3 = columnsInRow(segmented,
                rowForSegment(rows, "c-Connect4-s1-g0001", 3).get("rowId").getAsInt());

        assertTrue(segment0.contains((long) initialColumn + 1));
        assertFalse(segment1.contains((long) terminalColumn + 1));
        assertFalse(segment2.contains((long) terminalColumn + 1));
        assertTrue(segment3.contains((long) terminalColumn + 1));
    }

    @Test
    public void segmentedRowsKeepTheTrajectorySplit() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (JsonObject row : readRows(gameDir.resolve("features/seg4")))
            if ("c-Connect4-s2-g0001".equals(row.get("trajectoryId").getAsString()))
                assertEquals("validation", row.get("split").getAsString());
    }

    // ------------------------------------------------------------------ 4.3 tests

    @Test
    public void matrixHeaderIsCoordinateIntegerGeneral() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        assertEquals("%%MatrixMarket matrix coordinate integer general",
                readMatrix(gameDir.resolve("features/full")).header());
        assertEquals("%%MatrixMarket matrix coordinate integer general",
                readMatrix(gameDir.resolve("features/seg4")).header());
    }

    @Test
    public void indicesAreOneBased() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            Matrix matrix = readMatrix(gameDir.resolve("features/" + mode));
            for (long[] value : matrix.values) {
                assertTrue("row index must be at least 1", value[0] >= 1);
                assertTrue("column index must be at least 1", value[1] >= 1);
                assertTrue("row index must fit the dimensions", value[0] <= matrix.rows);
                assertTrue("column index must fit the dimensions", value[1] <= matrix.columns);
                assertTrue("counts must be positive", value[2] > 0);
            }
        }
    }

    @Test
    public void tokensJsonIsSortedAndMatchesColumnOrder() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            Path dir = gameDir.resolve("features/" + mode);
            JsonArray tokens = readTokens(dir);
            List<String> names = new ArrayList<>();
            tokens.forEach(token -> names.add(token.getAsString()));
            List<String> sorted = new ArrayList<>(names);
            sorted.sort(String::compareTo);
            assertEquals(sorted, names);

            Matrix matrix = readMatrix(dir);
            Set<Long> usedColumns = new HashSet<>();
            for (long[] value : matrix.values) {
                usedColumns.add(value[1]);
                assertTrue(value[1] <= names.size());
                assertFalse(names.get((int) value[1] - 1).isEmpty());
            }
            assertEquals(names.size(), usedColumns.size());
        }
    }

    @Test
    public void rowsJsonlHasRowIdTrajectorySplitSegmentAndLabel() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        List<JsonObject> fullRows = readRows(gameDir.resolve("features/full"));
        for (int i = 0; i < fullRows.size(); i++) {
            JsonObject row = fullRows.get(i);
            assertEquals(i, row.get("rowId").getAsInt());
            assertEquals(-1, row.get("segment").getAsInt());
            assertTrue(row.has("trajectoryId"));
            assertTrue(row.has("split"));
            assertTrue(row.has("label"));
        }

        List<JsonObject> segRows = readRows(gameDir.resolve("features/seg4"));
        Map<String, Set<Integer>> segments = new LinkedHashMap<>();
        for (int i = 0; i < segRows.size(); i++) {
            JsonObject row = segRows.get(i);
            assertEquals(i, row.get("rowId").getAsInt());
            segments.computeIfAbsent(row.get("trajectoryId").getAsString(), key -> new LinkedHashSet<>())
                    .add(row.get("segment").getAsInt());
        }
        assertEquals(2, segments.size());
        for (Set<Integer> trajectorySegments : segments.values())
            assertEquals(Set.of(0, 1, 2, 3), trajectorySegments);
    }

    @Test
    public void matrixEntryCountMatchesNonZeroTokenCounts() throws IOException {
        Path train = writeTrajectory("c-Connect4-s1-g0001", 1L, "train",
                List.of("WIN_GAME", "LOSE_GAME"), 5);
        Path validation = writeTrajectory("c-Connect4-s2-g0001", 2L, "validation",
                List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            Path dir = gameDir.resolve("features/" + mode);
            Matrix matrix = readMatrix(dir);
            JsonArray tokens = readTokens(dir);
            Set<String> columns = new HashSet<>();
            tokens.forEach(token -> columns.add(token.getAsString()));

            long expected = 0;
            for (JsonObject row : readRows(dir)) {
                String trajectoryId = row.get("trajectoryId").getAsString();
                Path file = trajectoryId.equals("c-Connect4-s1-g0001") ? train : validation;
                expected += expectedNonZero(file, row.get("segment").getAsInt(), columns);
            }
            assertEquals(expected, matrix.entries);
            assertEquals(expected, matrix.values.size());
        }
    }

    @Test
    public void matrixCountsMatchTokenizerForFullAndSegmentRows() throws IOException {
        Path first = writeTrajectory("c-Connect4-s1-g0001", 1L, "train",
                List.of("WIN_GAME", "LOSE_GAME"), repeatedBoardStates(5));
        Path second = writeTrajectory("c-Connect4-s2-g0001", 2L, "validation",
                List.of("LOSE_GAME", "WIN_GAME"), repeatedBoardStates(8));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        Map<String, Path> trajectories = new LinkedHashMap<>();
        trajectories.put("c-Connect4-s1-g0001", first);
        trajectories.put("c-Connect4-s2-g0001", second);

        boolean expectedCountAboveOne = false;
        boolean actualCountAboveOne = false;
        for (String mode : List.of("full", "seg4")) {
            Path dir = gameDir.resolve("features/" + mode);
            Matrix matrix = readMatrix(dir);
            JsonArray tokens = readTokens(dir);
            List<JsonObject> rows = readRows(dir);
            int[] segments = "full".equals(mode) ? new int[]{-1} : new int[]{0, 1, 2, 3};
            for (Map.Entry<String, Path> trajectory : trajectories.entrySet()) {
                for (int segment : segments) {
                    int rowId = rowForSegment(rows, trajectory.getKey(), segment).get("rowId").getAsInt();
                    Map<Integer, Long> actual = columnCounts(matrix, rowId);
                    Map<Integer, Long> expected = expectedColumnCounts(
                            expectedTokenCounts(trajectory.getValue(), segment), tokens);
                    assertEquals("counts differ for " + trajectory.getKey() + " " + mode
                            + " segment " + segment, expected, actual);
                    for (long count : expected.values())
                        if (count > 1)
                            expectedCountAboveOne = true;
                    for (long count : actual.values())
                        if (count > 1)
                            actualCountAboveOne = true;
                }
            }
        }
        assertTrue("fixture must contain a token counted more than once", expectedCountAboveOne);
        assertTrue("matrix must contain a count above one, or an all-ones writer would pass",
                actualCountAboveOne);
    }

    /**
     * Board states whose first state already repeats a token ({@code .board.red} occurs twice) and whose repeated
     * values accumulate across states, so both the full row and every cumulative segment row contain counts above one.
     */
    private static List<JsonObject> repeatedBoardStates(int n) {
        List<JsonObject> states = new ArrayList<>();
        for (int step = 0; step < n; step++) {
            JsonObject state = new JsonObject();
            JsonArray board = new JsonArray();
            board.add("red");
            board.add(step % 2 == 0 ? "red" : "blue");
            state.add("board", board);
            state.addProperty("moves", 1 + step % 3);
            states.add(state);
        }
        return states;
    }

    /** Row {@code rowId} of a matrix as 1-based column to count; missing columns are absent. */
    private static Map<Integer, Long> columnCounts(Matrix matrix, int rowId) {
        Map<Integer, Long> counts = new TreeMap<>();
        for (long[] value : matrix.values)
            if (value[0] == rowId + 1)
                counts.put((int) value[1], value[2]);
        return counts;
    }

    /** Token counts mapped to 1-based columns through {@code tokens.json}; zero counts stay absent. */
    private static Map<Integer, Long> expectedColumnCounts(Map<String, Integer> counts, JsonArray tokens) {
        Map<Integer, Long> expected = new TreeMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            Integer count = counts.get(tokens.get(i).getAsString());
            if (count != null && count > 0)
                expected.put(i + 1, count.longValue());
        }
        return expected;
    }

    /** Tokenizer counts for the full trajectory ({@code segment < 0}) or its first {@code (segment + 1) / 4} states. */
    private static Map<String, Integer> expectedTokenCounts(Path trajectoryFile, int segment) {
        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(trajectoryFile);
        TokenizeOptions options = TokenizeOptionsJson.fromJson(
                trajectory.header().tokenizer().getAsJsonObject("options"));
        int n = trajectory.states().size();
        int end = segment < 0 ? n : (int) (((long) (segment + 1) * n) / 4);
        List<JsonElement> states = new ArrayList<>();
        for (int i = 0; i < end; i++)
            states.add(trajectory.states().get(i).state());
        return Tokenizer.tokenizeTrajectory(states, options);
    }

    private static int expectedNonZero(Path trajectoryFile, int segment, Set<String> columns) {
        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(trajectoryFile);
        TokenizeOptions options = TokenizeOptionsJson.fromJson(
                trajectory.header().tokenizer().getAsJsonObject("options"));
        int n = trajectory.states().size();
        int end = segment < 0 ? n : (int) (((long) (segment + 1) * n) / 4);
        List<JsonElement> states = new ArrayList<>();
        for (int i = 0; i < end; i++)
            states.add(trajectory.states().get(i).state());
        return (int) Tokenizer.tokenizeTrajectory(states, options).keySet().stream()
                .filter(columns::contains).count();
    }

    // ------------------------------------------------------------------ 4.4 tests

    @Test
    public void metaRecordsModeDimensionsCountsAndExclusions() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(6));
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", List.of("DRAW_GAME", "DRAW_GAME"), 5);
        writeTrajectory("c-Connect4-s4-g0001", 4L, "train", List.of("WIN_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s5-g0001", 5L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s6-g0001", 6L, "test", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        JsonObject fullMeta = readMeta(gameDir.resolve("features/full"));
        JsonObject segMeta = readMeta(gameDir.resolve("features/seg4"));
        MetaAssertions.assertMetaFields(fullMeta, GAME, 2, "full");
        MetaAssertions.assertMetaFields(segMeta, GAME, 2, "seg4");

        assertEquals(3, fullMeta.get("rows").getAsInt());
        assertEquals(12, segMeta.get("rows").getAsInt());
        assertEquals(readTokens(gameDir.resolve("features/full")).size(),
                fullMeta.get("columns").getAsInt());
        assertEquals(readMatrix(gameDir.resolve("features/full")).rows, fullMeta.get("rows").getAsInt());
        assertEquals(readMatrix(gameDir.resolve("features/seg4")).rows, segMeta.get("rows").getAsInt());

        JsonObject fullSplits = fullMeta.getAsJsonObject("splitCounts");
        assertEquals(2, fullSplits.get("train").getAsInt());
        assertEquals(1, fullSplits.get("validation").getAsInt());
        JsonObject segSplits = segMeta.getAsJsonObject("splitCounts");
        assertEquals(8, segSplits.get("train").getAsInt());
        assertEquals(4, segSplits.get("validation").getAsInt());

        JsonObject fullClasses = fullMeta.getAsJsonObject("classCounts");
        assertEquals(1, fullClasses.get("0").getAsInt());
        assertEquals(2, fullClasses.get("1").getAsInt());
        JsonObject segClasses = segMeta.getAsJsonObject("classCounts");
        assertEquals(4, segClasses.get("0").getAsInt());
        assertEquals(8, segClasses.get("1").getAsInt());

        for (JsonObject meta : List.of(fullMeta, segMeta)) {
            JsonObject excluded = meta.getAsJsonObject("excluded");
            assertEquals(1, excluded.get("draws").getAsInt());
            assertEquals(1, excluded.get("multipleWinners").getAsInt());
            assertEquals(1, excluded.get("test").getAsInt());
            assertEquals(0, meta.get("prunedNotInPrototype").getAsInt());
        }
    }

    @Test
    public void metaHashesMatchTheWrittenFiles() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(6));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            Path dir = gameDir.resolve("features/" + mode);
            JsonObject meta = readMeta(dir);
            assertEquals(Set.of("format", "game", "nPlayers", "mode", "sampling", "tokenizer", "rows", "columns",
                            "splitCounts", "classCounts", "excluded", "prunedNotInPrototype", "outputs"),
                    meta.keySet());
            JsonObject outputs = meta.getAsJsonObject("outputs");
            assertEquals(Set.of("matrixSha256", "tokensSha256", "rowsSha256"), outputs.keySet());
            assertEquals(PipelineJson.sha256(dir.resolve("matrix.mtx")),
                    outputs.get("matrixSha256").getAsString());
            assertEquals(PipelineJson.sha256(dir.resolve("tokens.json")),
                    outputs.get("tokensSha256").getAsString());
            assertEquals(PipelineJson.sha256(dir.resolve("rows.jsonl")),
                    outputs.get("rowsSha256").getAsString());
        }
    }

    @Test
    public void tokenizerOptionsAreTheHeaderOptions() throws IOException {
        TokenizeOptions options = new TokenizeOptions("p", TokenizeOptions.ArrayTokens.INDEXED,
                false, true, true, true, Set.of(), false);
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                uniqueStates(5), options);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(6), options);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        for (String mode : List.of("full", "seg4")) {
            JsonObject tokenizer = readMeta(gameDir.resolve("features/" + mode)).getAsJsonObject("tokenizer");
            assertEquals(Set.of("version", "options"), tokenizer.keySet());
            assertEquals("1", tokenizer.get("version").getAsString());
            assertEquals(TokenizeOptionsJson.toJson(options), tokenizer.getAsJsonObject("options"));
        }
    }

    @Test
    public void matrixBuilderIsDeterministicForSameInput() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "validation", List.of("LOSE_GAME", "WIN_GAME"),
                uniqueStates(6));
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        Path second = temporaryFolder.newFolder("second").toPath();
        copyDirectory(gameDir, second);

        JSONBagFeatureMatrixBuilder.build(gameDir);
        JSONBagFeatureMatrixBuilder.build(second);

        for (String mode : List.of("full", "seg4"))
            for (String file : List.of("matrix.mtx", "tokens.json", "rows.jsonl", "matrix-meta.json"))
                assertArrayEquals("different " + mode + "/" + file,
                        Files.readAllBytes(gameDir.resolve("features/" + mode).resolve(file)),
                        Files.readAllBytes(second.resolve("features/" + mode).resolve(file)));
    }

    // ------------------------------------------------------------------ helpers

    private static void copyDirectory(Path source, Path target) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                Path destination = target.resolve(source.relativize(path));
                if (Files.isDirectory(path))
                    Files.createDirectories(destination);
                else
                    Files.copy(path, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static final class MetaAssertions {
        private static void assertMetaFields(JsonObject meta, String game, int nPlayers, String mode) {
            assertEquals(JSONBagFeatureMatrixBuilder.META_FORMAT, meta.get("format").getAsString());
            assertEquals(game, meta.get("game").getAsString());
            assertEquals(nPlayers, meta.get("nPlayers").getAsInt());
            assertEquals(mode, meta.get("mode").getAsString());
            assertTrue(meta.getAsJsonObject("tokenizer").has("version"));
            assertTrue(meta.getAsJsonObject("tokenizer").has("options"));
        }
    }

    @Test
    public void reusesTheBagsOfACompletedBuild() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        writePrototypesCoveringAllTrajectories(2);

        JSONBagFeatureMatrixBuilder.build(gameDir);

        assertFalse("a completed build leaves bags the next builder reuses",
                JSONBagTrajectoryBags.ensure(gameDir, new TrajectorySampling.Options(null, null, null, null)));
    }

    private static JsonObject namedState(String name) {
        JsonObject state = new JsonObject();
        state.addProperty(name, 0);
        return state;
    }

    private static int columnOf(JsonArray tokens, String token) {
        for (int i = 0; i < tokens.size(); i++)
            if (token.equals(tokens.get(i).getAsString()))
                return i;
        throw new AssertionError("token not found in tokens.json: " + token);
    }

    private static List<JsonObject> concat(List<JsonObject> first, List<JsonObject> second) {
        List<JsonObject> result = new ArrayList<>(first);
        result.addAll(second);
        return result;
    }
}
