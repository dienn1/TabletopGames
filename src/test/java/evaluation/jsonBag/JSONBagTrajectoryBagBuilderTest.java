package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JSONBagTrajectoryBagBuilderTest {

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
        int nPlayers = results.size();
        List<JsonObject> records = new ArrayList<>();
        records.add(header(id, seed, nPlayers));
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
            corpusOptions = TokenizeOptions.DEFAULT;
        }
        return file;
    }

    private JsonObject header(String id, long seed, int nPlayers) {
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
        tokenizer.add("options", TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT));
        header.add("tokenizer", tokenizer);

        JsonObject code = new JsonObject();
        code.addProperty("commit", COMMIT);
        code.addProperty("jarSha256", "def");
        header.add("code", code);
        header.addProperty("createdAt", "2026-01-01T00:00:00Z");
        return header;
    }

    /** A SplitAssigner assignment always reserves at least one test seed, so a valid corpus has a test trajectory. */
    private void ensureReservedTestTrajectory() {
        if (splitAssignments.containsValue("test"))
            return;
        int nPlayers = corpusPlayers < 2 ? 2 : corpusPlayers;
        List<String> losers = new ArrayList<>();
        for (int seat = 0; seat < nPlayers; seat++)
            losers.add("LOSE_GAME");
        writeTrajectory(RESERVED_TEST_ID, RESERVED_TEST_SEED, "test", losers, 5);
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

    private static JsonObject readJson(Path path) {
        try {
            return JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject entry(JsonObject manifest, String trajectoryId) {
        for (var element : manifest.getAsJsonArray("trajectories")) {
            JsonObject entry = element.getAsJsonObject();
            if (trajectoryId.equals(entry.get("trajectoryId").getAsString()))
                return entry;
        }
        throw new AssertionError("manifest has no trajectory " + trajectoryId);
    }

    private static Map<String, Integer> tokenize(List<TrajectoryJsonlReader.State> states) {
        return new TreeMap<>(Tokenizer.tokenizeTrajectory(
                states.stream().map(TrajectoryJsonlReader.State::state).toList(), corpusDefaults()));
    }

    private static TokenizeOptions corpusDefaults() {
        return TokenizeOptions.DEFAULT;
    }

    private static TrajectorySampling.Options legacy() {
        return new TrajectorySampling.Options(null, null, null, null);
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void bagAndSegmentsMatchTokenisationOfSampledStates() throws IOException {
        Path file = writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 6);
        writeSplits();

        JSONBagTrajectoryBagBuilder.build(gameDir);

        List<TrajectoryJsonlReader.State> states = TrajectoryJsonlReader.read(file).states();
        JSONBagTrajectoryBags.Bag bag = JSONBagTrajectoryBags.read(gameDir.resolve("bags"))
                .bag("c-Connect4-s1-g0001");
        assertEquals("legacy sampling selects every state", tokenize(states), bag.full());
        // n = 6: the quarter ends are 1, 3 and 4
        assertEquals(3, bag.segments().size());
        assertEquals(tokenize(states.subList(0, 1)), bag.segments().get(0));
        assertEquals(tokenize(states.subList(0, 3)), bag.segments().get(1));
        assertEquals(tokenize(states.subList(0, 4)), bag.segments().get(2));

        JsonObject raw = readJson(gameDir.resolve("bags/c-Connect4-s1-g0001.json"));
        assertEquals("jsonbag-trajectory-bag/1", raw.get("format").getAsString());
        assertEquals("c-Connect4-s1-g0001", raw.get("trajectoryId").getAsString());
        assertEquals("train", raw.get("split").getAsString());
        assertEquals(6, raw.get("stateCount").getAsInt());
        assertEquals("legacy", raw.get("sampling").getAsString());
        assertEquals("", raw.get("seed").getAsString());
        assertTrue(raw.has("tokenizer"));
        assertEquals(1, raw.getAsJsonArray("winners").size());
        assertEquals(0, raw.getAsJsonArray("winners").get(0).getAsInt());
    }

    @Test
    public void manifestListsEveryTrajectoryButOnlyUsableOnesGetABag() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s3-g0001", 3L, "validation", List.of("WIN_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s4-g0001", 4L, "validation", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeTrajectory("c-Connect4-s999-g0001", 999L, "test", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeSplits();

        JSONBagTrajectoryBagBuilder.build(gameDir);

        JsonObject manifest = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertEquals("jsonbag-trajectory-bags/1", manifest.get("format").getAsString());
        assertEquals(GAME, manifest.get("game").getAsString());
        assertEquals(2, manifest.get("nPlayers").getAsInt());
        assertEquals("legacy", manifest.get("sampling").getAsString());
        assertEquals("", manifest.get("seed").getAsString());
        assertTrue(manifest.has("tokenizer"));
        assertEquals(5, manifest.getAsJsonArray("trajectories").size());

        assertTrue(Files.isRegularFile(gameDir.resolve("bags/c-Connect4-s1-g0001.json")));
        assertTrue(Files.isRegularFile(gameDir.resolve("bags/c-Connect4-s4-g0001.json")));
        assertFalse(Files.exists(gameDir.resolve("bags/c-Connect4-s2-g0001.json")));
        assertFalse(Files.exists(gameDir.resolve("bags/c-Connect4-s3-g0001.json")));
        assertFalse(Files.exists(gameDir.resolve("bags/c-Connect4-s999-g0001.json")));

        JsonObject draw = entry(manifest, "c-Connect4-s2-g0001");
        assertEquals("train", draw.get("split").getAsString());
        assertEquals(0, draw.getAsJsonArray("winners").size());
        assertEquals(5, draw.get("stateCount").getAsInt());
        assertEquals(0, entry(manifest, "c-Connect4-s1-g0001").getAsJsonArray("winners").get(0).getAsInt());
        assertEquals(2, entry(manifest, "c-Connect4-s3-g0001").getAsJsonArray("winners").size());
        assertEquals("validation", entry(manifest, "c-Connect4-s4-g0001").get("split").getAsString());
        assertEquals("test", entry(manifest, "c-Connect4-s999-g0001").get("split").getAsString());
    }

    @Test
    public void shortTrajectoryHasAFullBagOnlyAndMatrixStillRejectsIt() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 3);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();

        JSONBagTrajectoryBagBuilder.build(gameDir);

        JsonObject bag = readJson(gameDir.resolve("bags/c-Connect4-s1-g0001.json"));
        assertFalse("fewer than four states leaves no segments member", bag.has("segments"));
        assertTrue(bag.getAsJsonObject("full").size() > 0);

        // The prototype needs only the full bag, so a short winning trajectory still builds.
        JSONBagPrototypeBuilder.build(gameDir);
        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype0.json")));

        try {
            JSONBagFeatureMatrixBuilder.build(gameDir);
            fail("expected the matrix builder to reject a row with fewer than four states");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("at least four"));
        }
    }

    @Test
    public void ensureReusesMatchingBagsAndRebuildsWhenAMissingFileOrSamplingChange() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();

        assertTrue("the first ensure builds the bags", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        assertFalse("a second ensure with the same inputs reuses them", JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Files.delete(gameDir.resolve("bags/c-Connect4-s1-g0001.json"));
        assertTrue("a missing bag file invalidates the manifest", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        assertTrue(Files.isRegularFile(gameDir.resolve("bags/c-Connect4-s1-g0001.json")));

        TrajectorySampling.Options interval = new TrajectorySampling.Options(
                TrajectorySampling.Mode.INTERVAL, null, null, null);
        assertTrue("a sampled build writes its own bags",
                JSONBagTrajectoryBags.ensure(gameDir, interval));
        assertTrue(Files.isRegularFile(gameDir.resolve("bags/interval/bags-manifest.json")));
        JSONBagTrajectoryBags intervalBags = JSONBagTrajectoryBags.read(gameDir.resolve("bags/interval"));
        assertEquals("interval", intervalBags.manifest().sampling());
        assertEquals("legacy", JSONBagTrajectoryBags.read(gameDir.resolve("bags")).manifest().sampling());
        List<TrajectoryJsonlReader.State> states = TrajectoryJsonlReader.read(
                gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl")).states();
        // 5 states, 2 players: every second TURN_OVER (ordinal 2, step 2) plus the terminal state (step 4)
        assertEquals(tokenize(List.of(states.get(2), states.get(4))),
                intervalBags.bag("c-Connect4-s1-g0001").full());
    }

    @Test
    public void ensureRebuildsWhenABagFileIsDamaged() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Files.writeString(gameDir.resolve("bags/c-Connect4-s1-g0001.json"), "{\"format\":\"wrong/9\"}",
                StandardCharsets.UTF_8);

        assertTrue("a damaged bag file triggers a rebuild", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        assertEquals(tokenize(TrajectoryJsonlReader.read(
                        gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl")).states()),
                JSONBagTrajectoryBags.read(gameDir.resolve("bags")).bag("c-Connect4-s1-g0001").full());
    }

    @Test
    public void ensureRebuildsWhenATrajectoryFooterOrStateCountChanges() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        // The same trajectory is rewritten with a different winner; the manifest must not be reused.
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        assertTrue("a changed footer triggers a rebuild", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject afterWinnerChange = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertEquals(1, entry(afterWinnerChange, "c-Connect4-s1-g0001").getAsJsonArray("winners")
                .get(0).getAsInt());

        // A different state count is detected as well.
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("LOSE_GAME", "WIN_GAME"), 6);
        assertTrue("a changed state count triggers a rebuild", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject afterStateCountChange = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertEquals(6, entry(afterStateCountChange, "c-Connect4-s1-g0001").get("stateCount").getAsInt());
    }

    @Test
    public void ensureRebuildsWhenABagLosesItsSegments() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path bagPath = gameDir.resolve("bags/c-Connect4-s1-g0001.json");
        JsonObject bag = readJson(bagPath);
        bag.remove("segments");
        PipelineJson.writeAtomic(bagPath, bag);

        assertTrue("a bag with its segments dropped triggers a rebuild",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        assertEquals(3, JSONBagTrajectoryBags.read(gameDir.resolve("bags"))
                .bag("c-Connect4-s1-g0001").segments().size());
    }

    @Test
    public void ensureFailsLoudlyWhenAFooterLengthNoLongerMatchesPlayers() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path trajectory = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl");
        List<JsonObject> records = PipelineJson.readJsonLines(trajectory);
        records.get(records.size() - 1).getAsJsonObject().getAsJsonArray("results").add("LOSE_GAME");
        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        Files.writeString(trajectory, content.toString(), StandardCharsets.UTF_8);

        try {
            JSONBagTrajectoryBags.ensure(gameDir, legacy());
            fail("expected footer length mismatch to surface instead of reused bags");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("results"));
        }
    }

    @Test
    public void parsesTheBagsOptionWithAndWithoutSampling() {
        TrajectorySampling.Options withMode = TrajectorySampling.Options.parse(
                new String[]{"game", "--sampling", "interval", "--bags", "some/dir"}, 1);
        assertEquals(TrajectorySampling.Mode.INTERVAL, withMode.mode());
        assertEquals(Path.of("some/dir"), withMode.bags());

        TrajectorySampling.Options legacyBags = TrajectorySampling.Options.parse(
                new String[]{"game", "--bags", "some/dir"}, 1);
        assertNull(legacyBags.mode());
        assertEquals(Path.of("some/dir"), legacyBags.bags());

        try {
            TrajectorySampling.Options.parse(new String[]{"game", "--out", "some/dir"}, 1);
            fail("--out without --sampling must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("--sampling"));
        }
    }

    private void gzipTrajectory(String id) throws IOException {
        Path plain = gameDir.resolve("trajectories").resolve(id + ".jsonl");
        Path gzip = gameDir.resolve("trajectories").resolve(id + ".jsonl.gz");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(gzip))) {
            out.write(Files.readAllBytes(plain));
        }
        Files.delete(plain);
    }

    private static void writeGzipRecords(Path path, List<JsonObject> records) throws IOException {
        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(path))) {
            out.write(content.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void writePlainRecords(Path path, List<JsonObject> records) throws IOException {
        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        Files.writeString(path, content.toString(), StandardCharsets.UTF_8);
    }

    private void gzipWholeCorpus() throws IOException {
        gzipTrajectory("c-Connect4-s1-g0001");
        gzipTrajectory("c-Connect4-s2-g0001");
        gzipTrajectory(RESERVED_TEST_ID);
    }

    @Test
    public void recordsGzipTrailersAndDetectsCorruptedGzipPayloads() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        gzipWholeCorpus();

        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        JsonObject manifest = readJson(gameDir.resolve("bags/bags-manifest.json"));
        for (String id : List.of("c-Connect4-s1-g0001", "c-Connect4-s2-g0001", RESERVED_TEST_ID)) {
            Path file = gameDir.resolve("trajectories").resolve(id + ".jsonl.gz");
            PipelineJson.GzipTrailer trailer = PipelineJson.readGzipTrailer(file);
            JsonObject manifestEntry = entry(manifest, id);
            assertEquals(trailer.crc32(), manifestEntry.get("gzipCrc32").getAsLong());
            assertEquals(trailer.isize(), manifestEntry.get("gzipIsize").getAsLong());
            assertEquals(PipelineJson.sha256(file), manifestEntry.get("gzipSha256").getAsString());
        }
        assertFalse("a second ensure reuses the bags via the recorded trailer",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        // Mutate a middle state; header, footer, stateCount and winners stay identical, so only the
        // trailer CRC changes.
        Path trajectory = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl.gz");
        List<JsonObject> records = PipelineJson.readJsonLines(trajectory);
        records.get(2).getAsJsonObject().getAsJsonObject("state").addProperty("mutated", 1);
        writeGzipRecords(trajectory, records);

        assertTrue("a changed gzip payload triggers a rebuild", JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        PipelineJson.GzipTrailer after = PipelineJson.readGzipTrailer(trajectory);
        JsonObject updated = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertEquals(after.crc32(), entry(updated, "c-Connect4-s1-g0001").get("gzipCrc32").getAsLong());
    }

    @Test
    public void corruptGzipBodyWithMatchingTrailerFailsLoudly() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        gzipWholeCorpus();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path trajectory = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl.gz");
        byte[] bytes = Files.readAllBytes(trajectory);
        byte[] trailerBefore = java.util.Arrays.copyOfRange(bytes, bytes.length - 8, bytes.length);
        // Flip a byte inside the deflate body; the gzip header and the 8-byte trailer stay intact.
        bytes[12] ^= 0x55;
        Files.write(trajectory, bytes);

        try {
            JSONBagTrajectoryBags.ensure(gameDir, legacy());
            fail("a corrupt gzip body with an unchanged trailer must not reuse the bags silently");
        } catch (IllegalStateException | IllegalArgumentException expected) {
            // The compressed-file sha256 rejects the file and the rebuild fails on the corrupt stream.
        }
        byte[] trailerAfter = java.util.Arrays.copyOfRange(
                Files.readAllBytes(trajectory), bytes.length - 8, bytes.length);
        assertArrayEquals(trailerBefore, trailerAfter);
    }

    @Test
    public void gzipCorpusWithPlainEraManifestIsReusedViaTheFooterScan() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject plainManifest = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertFalse("a plain trajectory must not carry a gzip trailer",
                entry(plainManifest, "c-Connect4-s1-g0001").has("gzipCrc32"));

        gzipWholeCorpus();

        assertFalse("converted trajectories without stored trailers reuse the bags via the footer scan",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path gzipTrajectory = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl.gz");
        List<JsonObject> records = PipelineJson.readJsonLines(gzipTrajectory);
        JsonArray results = records.get(records.size() - 1).getAsJsonObject().getAsJsonArray("results");
        results.set(0, new JsonPrimitive("LOSE_GAME"));
        results.set(1, new JsonPrimitive("WIN_GAME"));
        writeGzipRecords(gzipTrajectory, records);

        assertTrue("a changed footer in a gzip trajectory triggers a rebuild via the fallback scan",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject rebuilt = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertTrue("the rebuilt manifest records the gzip trailer",
                entry(rebuilt, "c-Connect4-s1-g0001").has("gzipCrc32"));
    }

    @Test
    public void rebuildsWhenAGzipManifestEntryMeetsAPlainTrajectory() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        gzipWholeCorpus();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path gzip = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl.gz");
        Path plain = gameDir.resolve("trajectories/c-Connect4-s1-g0001.jsonl");
        writePlainRecords(plain, PipelineJson.readJsonLines(gzip));
        Files.delete(gzip);

        assertTrue("a gzip-era manifest entry meeting a plain trajectory triggers a rebuild",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject manifest = readJson(gameDir.resolve("bags/bags-manifest.json"));
        assertFalse("the rebuilt entry describes the plain trajectory",
                entry(manifest, "c-Connect4-s1-g0001").has("gzipCrc32"));
    }

    @Test
    public void rebuildsWhenAManifestEntryCarriesOnlyOneGzipTrailerField() throws IOException {
        writeTrajectory("c-Connect4-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME"), 5);
        writeTrajectory("c-Connect4-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME"), 5);
        writeSplits();
        gzipWholeCorpus();
        assertTrue(JSONBagTrajectoryBags.ensure(gameDir, legacy()));

        Path manifestPath = gameDir.resolve("bags/bags-manifest.json");
        JsonObject manifest = readJson(manifestPath);
        entry(manifest, "c-Connect4-s1-g0001").remove("gzipIsize");
        PipelineJson.writeAtomic(manifestPath, manifest);

        assertTrue("a half-written trailer identity triggers a rebuild",
                JSONBagTrajectoryBags.ensure(gameDir, legacy()));
        JsonObject rebuilt = readJson(manifestPath);
        assertTrue(entry(rebuilt, "c-Connect4-s1-g0001").has("gzipIsize"));
    }
}
