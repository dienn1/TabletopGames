package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class JSONBagPrototypeBuilderSamplingTest {

    private static final String CAMPAIGN = "c";
    private static final String GAME = "CantStop";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path gameDir;
    private final Map<String, String> splits = new LinkedHashMap<>();
    private final Map<String, Long> seeds = new LinkedHashMap<>();

    @Before
    public void setup() throws IOException {
        gameDir = temporaryFolder.newFolder("game").toPath();
        Files.createDirectories(gameDir.resolve("trajectories"));
        writeTrajectory("c-CantStop-s1-g0001", 1L, "train", List.of("WIN_GAME", "LOSE_GAME", "LOSE_GAME", "LOSE_GAME"), 8);
        writeTrajectory("c-CantStop-s2-g0001", 2L, "train", List.of("LOSE_GAME", "WIN_GAME", "LOSE_GAME", "LOSE_GAME"), 8);
        writeTrajectory("c-CantStop-s3-g0001", 3L, "train", List.of("LOSE_GAME", "LOSE_GAME", "WIN_GAME", "LOSE_GAME"), 8);
        writeTrajectory("c-CantStop-s4-g0001", 4L, "train", List.of("LOSE_GAME", "LOSE_GAME", "LOSE_GAME", "WIN_GAME"), 8);
        writeTrajectory("c-CantStop-s5-g0001", 5L, "test", List.of("WIN_GAME", "LOSE_GAME", "LOSE_GAME", "LOSE_GAME"), 8);
        writeSplits();
    }

    private void writeTrajectory(String id, long seed, String split, List<String> results, int rounds) {
        int nPlayers = results.size();
        List<JsonObject> records = new ArrayList<>();
        records.add(header(id, seed, nPlayers));
        int step = 0;
        records.add(stateRecord(step++, "ABOUT_TO_START", 0, 0, -1));
        for (int round = 0; round < rounds; round++)
            for (int turn = 0; turn < nPlayers; turn++) {
                JsonObject state = new JsonObject();
                state.addProperty("step", step);
                state.addProperty("turnMarker", round + ":" + turn);
                records.add(stateRecord(step++, "TURN_OVER", round, turn, turn, state));
            }
        records.add(stateRecord(step, "GAME_OVER", rounds, 0, -1));

        JsonObject footer = new JsonObject();
        footer.addProperty("record", "footer");
        footer.addProperty("stateCount", step + 1);
        footer.addProperty("ROUND_COUNT", rounds);
        JsonArray array = new JsonArray();
        results.forEach(array::add);
        footer.add("results", array);
        JsonArray scores = new JsonArray();
        for (int i = 0; i < nPlayers; i++)
            scores.add(i == 0 ? 1 : 0);
        footer.add("scores", scores);
        footer.addProperty("completedAt", "2026-01-01T00:00:00Z");
        records.add(footer);

        StringBuilder content = new StringBuilder();
        for (JsonObject record : records)
            content.append(PipelineJson.COMPACT.toJson(record)).append('\n');
        try {
            Files.writeString(gameDir.resolve("trajectories").resolve(id + ".jsonl"), content,
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        splits.put(id, split);
        seeds.put(id, seed);
    }

    private JsonObject stateRecord(int step, String event, int round, int turn, int player) {
        JsonObject state = new JsonObject();
        state.addProperty("step", step);
        state.addProperty("marker", step);
        return stateRecord(step, event, round, turn, player, state);
    }

    private JsonObject stateRecord(int step, String event, int round, int turn, int player, JsonObject state) {
        JsonObject record = new JsonObject();
        record.addProperty("record", "state");
        record.addProperty("step", step);
        record.addProperty("event", event);
        record.addProperty("tick", step);
        record.addProperty("round", round);
        record.addProperty("turn", turn);
        record.addProperty("player", player);
        record.add("state", state);
        return record;
    }

    private JsonObject header(String id, long seed, int nPlayers) {
        JsonObject header = new JsonObject();
        header.addProperty("record", "header");
        header.addProperty("format", TrajectoryJsonlReader.FORMAT);
        header.addProperty("trajectoryId", id);
        header.addProperty("campaign", CAMPAIGN);
        header.addProperty("game", GAME);
        header.addProperty("gameID", 4);
        header.addProperty("seed", seed);
        header.addProperty("ordinal", 1);
        header.addProperty("nPlayers", nPlayers);

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", "json/players/random.json");
        valueFunction.addProperty("sha256", "abc");
        header.add("valueFunction", valueFunction);

        JsonArray agents = new JsonArray();
        for (int seat = 0; seat < nPlayers; seat++) {
            JsonObject agent = new JsonObject();
            agent.addProperty("seat", seat);
            agent.addProperty("descriptor", "json/players/random.json");
            agent.addProperty("sha256", "abc");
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
        code.addProperty("commit", "0123456789abcdef0123456789abcdef01234567");
        code.addProperty("jarSha256", "def");
        header.add("code", code);
        header.addProperty("createdAt", "2026-01-01T00:00:00Z");
        return header;
    }

    private void writeSplits() {
        JsonObject json = new JsonObject();
        json.addProperty("format", "jsonbag-splits/1");
        json.addProperty("campaign", CAMPAIGN);
        json.addProperty("game", GAME);
        JsonArray reserved = new JsonArray();
        splits.forEach((id, split) -> {
            if ("test".equals(split))
                reserved.add(seeds.get(id));
        });
        json.add("reservedTestSeeds", reserved);
        JsonObject trajectories = new JsonObject();
        splits.forEach(trajectories::addProperty);
        json.add("trajectories", trajectories);
        PipelineJson.writeAtomic(gameDir.resolve("splits.json"), json);
    }

    private static Map<String, Integer> readCounts(Path path) throws IOException {
        JsonObject object = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Map<String, Integer> counts = new TreeMap<>();
        object.entrySet().forEach(entry -> counts.put(entry.getKey(), entry.getValue().getAsInt()));
        return counts;
    }

    @Test
    public void intervalPrototypeUsesASubsetOfTheFullTokens() throws IOException {
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.FULL, null, null, null));
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.INTERVAL, null, null, null));

        Map<String, Integer> full = readCounts(gameDir.resolve("prototypes/full/full_prototype0.json"));
        Map<String, Integer> interval = readCounts(gameDir.resolve("prototypes/interval/full_prototype0.json"));

        assertTrue("full prototypes must be written next to the sampled ones",
                Files.isRegularFile(gameDir.resolve("prototypes/full/full_prototype0.json")));
        assertTrue("interval prototypes must be built", !interval.isEmpty());
        assertTrue("interval must keep fewer tokens than full", interval.size() < full.size());
        for (Map.Entry<String, Integer> token : interval.entrySet()) {
            assertTrue("interval token missing from full: " + token.getKey(), full.containsKey(token.getKey()));
            assertTrue("interval count must not exceed the full count", token.getValue() <= full.get(token.getKey()));
        }
    }

    @Test
    public void intervalDropsTheInitialAndMidRoundStates() throws IOException {
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.INTERVAL, null, null, null));
        Map<String, Integer> interval = readCounts(gameDir.resolve("prototypes/interval/full_prototype0.json"));

        assertTrue(interval.containsKey(".step.4"));
        assertFalse("the initial state must not be sampled", interval.containsKey(".step.0"));
        assertFalse("mid-round states must not be sampled", interval.containsKey(".step.2"));
        assertTrue("the round-end state must be sampled", interval.containsKey(".step.4"));
        assertTrue("the terminal state must be sampled", interval.containsKey(".step.33"));
    }

    @Test
    public void randomSamplingIsReproducibleAcrossBuilds() throws IOException {
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.RANDOM, null, null, null));
        byte[] first = Files.readAllBytes(gameDir.resolve("prototypes/random/full_prototype0.json"));
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.RANDOM, null, null, null));
        byte[] second = Files.readAllBytes(gameDir.resolve("prototypes/random/full_prototype0.json"));
        assertTrue("random sampling must be seeded from the trajectory id",
                java.util.Arrays.equals(first, second));
    }

    @Test
    public void legacyBuildKeepsTheOriginalLayout() {
        JSONBagPrototypeBuilder.build(gameDir);

        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/full_prototype0.json")));
        assertFalse(Files.isDirectory(gameDir.resolve("prototypes/full")));

        JsonObject manifest = JsonParser.parseString(readManifest()).getAsJsonObject();
        assertEquals("legacy", manifest.get("sampling").getAsString());
    }

    @Test
    public void manifestRecordsTheSamplingMode() throws IOException {
        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.INTERVAL, null, null, null));
        Path manifestPath = gameDir.resolve("prototypes/interval/prototype-manifest.json");
        JsonObject manifest = JsonParser.parseString(Files.readString(manifestPath, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals("interval", manifest.get("sampling").getAsString());
    }

    @Test
    public void sampledBuildDoesNotTouchTheCorpusManifest() throws IOException {
        Path corpusManifest = gameDir.resolve("prototype-manifest.json");
        Files.writeString(corpusManifest, "{\"sentinel\":true}\n", StandardCharsets.UTF_8);

        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(TrajectorySampling.Mode.RANDOM, null, null, null));

        assertEquals("the pipeline corpus is read-only for this experiment", "{\"sentinel\":true}\n",
                Files.readString(corpusManifest, StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(gameDir.resolve("prototypes/random/prototype-manifest.json")));
    }

    @Test
    public void outRedirectKeepsBagsUnderTheBagsOption() throws IOException {
        Path out = temporaryFolder.newFolder("out").toPath();
        Path bags = temporaryFolder.newFolder("custom-bags").toPath();

        JSONBagPrototypeBuilder.build(gameDir, new TrajectorySampling.Options(
                TrajectorySampling.Mode.INTERVAL, out, null, null, bags));

        assertTrue(Files.isRegularFile(bags.resolve("bags-manifest.json")));
        assertTrue(Files.isRegularFile(out.resolve("full_prototype0.json")));
        assertFalse("an out-redirected build must not write into the corpus",
                Files.exists(gameDir.resolve("bags")));
    }

    private String readManifest() {
        try {
            return Files.readString(gameDir.resolve("prototype-manifest.json"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
