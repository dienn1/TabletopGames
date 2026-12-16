package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.Tokenizer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JSONBagPrototypeBuilderTest {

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

    // ------------------------------------------------------------------ fixtures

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
     * trajectory. Fixtures that do not exercise the test split get a minimal one; it is excluded before any
     * prototype is built.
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

    private static Map<String, Integer> readCounts(Path path) throws IOException {
        JsonObject object = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Map<String, Integer> counts = new TreeMap<>();
        object.entrySet().forEach(entry -> counts.put(entry.getKey(), entry.getValue().getAsInt()));
        return counts;
    }

    private static JsonObject readJson(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static JsonObject seatEntry(JsonObject manifest, int seat) {
        for (var element : manifest.getAsJsonArray("seats")) {
            JsonObject entry = element.getAsJsonObject();
            if (entry.get("seat").getAsInt() == seat)
                return entry;
        }
        throw new AssertionError("manifest has no seat " + seat);
    }

    private Map<String, Integer> tokenize(Path trajectoryFile) {
        TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(trajectoryFile);
        return Tokenizer.tokenizeTrajectory(
                trajectory.states().stream().map(TrajectoryJsonlReader.State::state).toList(),
                TokenizeOptions.DEFAULT);
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void usesOnlyTrainingTrajectories() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        List<JsonObject> validationStates = new ArrayList<>();
        for (int step = 0; step < 5; step++) {
            JsonObject state = new JsonObject();
            state.addProperty("x", 1000 + step);
            validationStates.add(state);
        }
        Path validation = writeTrajectory("c-Connect4-s2-g0001", 2L, "validation",
                List.of("WIN_GAME", "LOSE_GAME"), validationStates, TokenizeOptions.DEFAULT);
        List<JsonObject> seatOneStates = new ArrayList<>();
        for (int step = 0; step < 5; step++) {
            JsonObject state = new JsonObject();
            state.addProperty("x", 3000 + step);
            seatOneStates.add(state);
        }
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                seatOneStates, TokenizeOptions.DEFAULT);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        JsonObject manifest = readJson(gameDir.resolve("prototype-manifest.json"));
        JsonArray sources = seatEntry(manifest, 0).getAsJsonArray("sourceTrajectoryIds");
        assertEquals(1, sources.size());
        assertEquals("c-Connect4-s1-g0001", sources.get(0).getAsString());
        assertFalse("validation trajectory must not supply prototype tokens",
                readCounts(gameDir.resolve("prototypes/full_prototype0.json"))
                        .keySet().containsAll(tokenize(validation).keySet()));
    }

    @Test
    public void includesEveryStateOfWinningTrajectory() throws IOException {
        JsonObject filler = new JsonObject();
        filler.addProperty("x", 2000);
        Path trajectoryFile = writeTrajectory("c-Connect4-s1-g0001", 1L, "train",
                List.of("WIN_GAME", "LOSE_GAME"), 6);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                List.of(filler, filler, filler, filler, filler), TokenizeOptions.DEFAULT);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        Map<String, Integer> expected = tokenize(trajectoryFile);
        assertEquals(expected, readCounts(gameDir.resolve("prototypes/full_prototype0.json")));
        assertTrue("the initial state must contribute tokens", expected.containsKey(".x.0"));
        assertTrue("the terminal state must contribute tokens", expected.containsKey(".x.5"));
    }

    @Test
    public void buildsOnePrototypePerSeat() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype0.json")));
        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype1.json")));
    }

    @Test
    public void excludesLosingSeatFromSeatPrototype() throws IOException {
        List<JsonObject> states = new ArrayList<>();
        for (int step = 0; step < 5; step++) {
            JsonObject state = new JsonObject();
            state.addProperty("x", 1000 + step);
            states.add(state);
        }
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"),
                states, TokenizeOptions.DEFAULT);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        assertFalse(readCounts(gameDir.resolve("prototypes/full_prototype0.json"))
                .containsKey(".x.1000"));
        assertTrue(readCounts(gameDir.resolve("prototypes/full_prototype1.json"))
                .containsKey(".x.1000"));
    }

    @Test
    public void failsWhenSeatHasNoWinningTrainingTrajectory() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();

        try {
            JSONBagPrototypeBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("seat 1"));
            assertTrue(e.getMessage(), e.getMessage().contains("0 winning"));
        }
    }

    @Test
    public void allowsMultiWinnerTrajectoryForEachWinningSeat() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "WIN_GAME"), 5);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype0.json")));
        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype1.json")));
        JsonObject manifest = readJson(gameDir.resolve("prototype-manifest.json"));
        assertEquals(1, seatEntry(manifest, 0).get("winningTrajectories").getAsInt());
        assertEquals(1, seatEntry(manifest, 1).get("winningTrajectories").getAsInt());
    }

    @Test
    public void rejectsMixedTokenizerOptions() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        TokenizeOptions differing = new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH,
                false, false, false, false, java.util.Set.of(), false);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                List.of(dummyState(0), dummyState(1), dummyState(2), dummyState(3), dummyState(4)),
                differing);
        writeSplits();

        try {
            JSONBagPrototypeBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("tokenizer"));
        }
    }

    @Test
    public void rejectsTrajectoryWithoutFooter() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"),
                List.of(dummyState(0), dummyState(1), dummyState(2), dummyState(3), dummyState(4)),
                TokenizeOptions.DEFAULT, false);
        writeSplits();

        try {
            JSONBagPrototypeBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("footer"));
        }
    }

    @Test
    public void rejectsASplitEntryWithNoFile() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        splitAssignments.put("c-Connect4-s2-g0001", "train");
        writeSplits();

        try {
            JSONBagPrototypeBuilder.build(gameDir);
            fail("expected the build to fail");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("c-Connect4-s2-g0001"));
        }
    }

    @Test
    public void prototypeManifestRecordsPerSeatWinningCountsAndTokenTotals() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("WIN_GAME", "LOSE_GAME"), 6);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "train", List.of("LOSE_GAME", "WIN_GAME"), 7);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        JsonObject manifest = readJson(gameDir.resolve("prototype-manifest.json"));
        assertEquals("jsonbag-prototypes/1", manifest.get("format").getAsString());
        assertEquals(GAME, manifest.get("game").getAsString());
        assertEquals(2, manifest.get("nPlayers").getAsInt());

        Map<String, Integer> prototype0 = readCounts(gameDir.resolve("prototypes/full_prototype0.json"));
        Map<String, Integer> prototype1 = readCounts(gameDir.resolve("prototypes/full_prototype1.json"));

        JsonObject seat0 = seatEntry(manifest, 0);
        assertEquals(2, seat0.get("winningTrajectories").getAsInt());
        assertEquals(prototype0.values().stream().mapToLong(Integer::longValue).sum(),
                seat0.get("tokenTotal").getAsLong());
        assertEquals(prototype0.size(), seat0.get("distinctTokens").getAsInt());
        assertEquals(2, seat0.getAsJsonArray("sourceTrajectoryIds").size());

        JsonObject seat1 = seatEntry(manifest, 1);
        assertEquals(1, seat1.get("winningTrajectories").getAsInt());
        assertEquals(prototype1.values().stream().mapToLong(Integer::longValue).sum(),
                seat1.get("tokenTotal").getAsLong());
        assertEquals(1, seat1.getAsJsonArray("sourceTrajectoryIds").size());
        assertEquals("c-Connect4-s3-g0001",
                seat1.getAsJsonArray("sourceTrajectoryIds").get(0).getAsString());
    }

    @Test
    public void reusesTheBagsOfACompletedBuild() {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);

        assertFalse("a completed build leaves bags the next builder reuses",
                JSONBagTrajectoryBags.ensure(gameDir, new TrajectorySampling.Options(null, null, null, null)));
    }

    @Test
    public void gzipCorpusProducesIdenticalPrototypesAndMatrices() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "validation", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();

        JSONBagPrototypeBuilder.build(gameDir);
        JSONBagFeatureMatrixBuilder.build(gameDir);
        Map<String, byte[]> plain = snapshotOutputs();
        assertFalse("the plain build must write prototypes and features", plain.isEmpty());
        JsonObject plainBagsManifest = readJson(gameDir.resolve("bags/bags-manifest.json"));

        Path trajectories = gameDir.resolve("trajectories");
        try (java.util.stream.Stream<Path> files = Files.list(trajectories)) {
            for (Path file : files.sorted().collect(java.util.stream.Collectors.toList())) {
                if (!file.getFileName().toString().endsWith(".jsonl"))
                    continue;
                byte[] content = Files.readAllBytes(file);
                Path gzip = file.resolveSibling(file.getFileName() + ".gz");
                try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gzip))) {
                    out.write(content);
                }
                Files.delete(file);
            }
        }
        deleteTree(gameDir.resolve("bags"));
        deleteTree(gameDir.resolve("prototypes"));
        deleteTree(gameDir.resolve("features"));
        deleteTree(gameDir.resolve("prototype-manifest.json"));

        JSONBagPrototypeBuilder.build(gameDir);
        JSONBagFeatureMatrixBuilder.build(gameDir);
        Map<String, byte[]> gzip = snapshotOutputs();

        assertEquals(plain.keySet(), gzip.keySet());
        for (String key : plain.keySet())
            assertArrayEquals("output " + key + " must be identical for gzip trajectories",
                    plain.get(key), gzip.get(key));

        JsonObject gzipBagsManifest = readJson(gameDir.resolve("bags/bags-manifest.json"));
        JsonArray gzipEntries = gzipBagsManifest.getAsJsonArray("trajectories");
        for (int i = 0; i < gzipEntries.size(); i++) {
            JsonObject entry = gzipEntries.get(i).getAsJsonObject();
            assertTrue("the gzip bags manifest records the trailer identity", entry.has("gzipCrc32"));
            assertTrue("the gzip bags manifest records the compressed-file sha256", entry.has("gzipSha256"));
            entry.remove("gzipCrc32");
            entry.remove("gzipIsize");
            entry.remove("gzipSha256");
        }
        assertEquals("apart from the gzip trailer identity the bags manifests match",
                plainBagsManifest, gzipBagsManifest);
    }

    private Map<String, byte[]> snapshotOutputs() throws IOException {
        Map<String, byte[]> result = new TreeMap<>();
        for (String name : List.of("prototype-manifest.json", "prototypes", "features", "bags")) {
            Path root = gameDir.resolve(name);
            if (Files.isRegularFile(root)) {
                result.put(name, Files.readAllBytes(root));
            } else if (Files.isDirectory(root)) {
                try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                    for (Path path : paths.filter(Files::isRegularFile).sorted().collect(java.util.stream.Collectors.toList())) {
                        String relative = gameDir.relativize(path).toString().replace('\\', '/');
                        if (relative.equals("bags/bags-manifest.json"))
                            continue;
                        result.put(relative, Files.readAllBytes(path));
                    }
                }
            }
        }
        return result;
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root))
            return;
        if (Files.isDirectory(root)) {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()))
                    Files.delete(path);
            }
        } else {
            Files.delete(root);
        }
    }

    private static JsonObject dummyState(int step) {
        JsonObject state = new JsonObject();
        state.addProperty("x", step);
        return state;
    }
}
