package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import evaluation.metrics.Event;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.*;

public class JSONBagTrajectoryRunnerTest {

    private static final String CAMPAIGN = "test-campaign";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final List<Long> SEEDS = List.of(11L, 12L, 13L, 14L, 15L);

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path descriptor() {
        return Path.of("json/players/random.json").toAbsolutePath().normalize();
    }

    private Path writeConfig(String game, Path outputRoot) throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("campaign", CAMPAIGN);
        json.addProperty("game", game);
        json.addProperty("nPlayers", 2);
        JsonArray seeds = new JsonArray();
        SEEDS.forEach(seeds::add);
        json.add("seeds", seeds);
        json.addProperty("selectedVDescriptor", descriptor().toString());
        json.addProperty("outputRoot", outputRoot.toString());

        Path file = temporaryFolder.newFile("campaign-" + game + ".json").toPath();
        Files.writeString(file, PipelineJson.PRETTY.toJson(json), StandardCharsets.UTF_8);
        return file;
    }

    private Path outputRoot() throws IOException {
        return temporaryFolder.newFolder("out").toPath();
    }

    private static Path gameDir(Path outputRoot, String game) {
        return outputRoot.resolve(CAMPAIGN).resolve(game);
    }

    private static String trajectoryId(String game, long seed, int ordinal) {
        return "%s-%s-s%d-g%04d".formatted(CAMPAIGN, game, seed, ordinal);
    }

    private static List<Path> trajectoryFiles(Path gameDir) throws IOException {
        Path trajectories = gameDir.resolve("trajectories");
        if (!Files.isDirectory(trajectories))
            return List.of();
        try (Stream<Path> stream = Files.list(trajectories)) {
            return stream.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
        }
    }

    private static JsonObject jsonFile(Path path) {
        return PipelineJson.readJsonLines(path).get(0);
    }

    private static JsonObject tokenizerJson() {
        JsonObject tokenizer = new JsonObject();
        tokenizer.addProperty("version", "1");
        tokenizer.add("options", TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT));
        return tokenizer;
    }

    @Test
    public void writesOutputUnderCampaignAndGameDirectories() throws IOException {
        Path root = outputRoot();
        JSONBagTrajectoryRunner.run(writeConfig("Connect4", root));

        Path gameDir = gameDir(root, "Connect4");
        assertTrue(Files.isDirectory(gameDir));
        assertTrue(Files.isRegularFile(gameDir.resolve("splits.json")));
        assertTrue(Files.isRegularFile(gameDir.resolve("manifest.json")));
        assertTrue(Files.isDirectory(gameDir.resolve("trajectories")));
    }

    @Test
    public void writesSplitsBeforeFirstTrajectoryWithEveryId() throws IOException {
        Path root = outputRoot();
        JSONBagTrajectoryRunner.run(writeConfig("Connect4", root));

        JsonObject splits = jsonFile(gameDir(root, "Connect4").resolve("splits.json"));
        assertEquals("jsonbag-splits/1", splits.get("format").getAsString());
        assertEquals(CAMPAIGN, splits.get("campaign").getAsString());
        assertEquals("Connect4", splits.get("game").getAsString());

        JsonObject trajectories = splits.getAsJsonObject("trajectories");
        assertEquals(SEEDS.size(), trajectories.size());
        for (long seed : SEEDS) {
            String id = trajectoryId("Connect4", seed, 1);
            assertTrue("missing split for " + id, trajectories.has(id));
            String split = trajectories.get(id).getAsString();
            assertTrue(split, List.of("train", "validation", "test").contains(split));
        }
        assertTrue(splits.has("reservedTestSeeds"));
    }

    @Test
    public void manifestRecordsDescriptorAndFinalStatuses() throws IOException {
        Path root = outputRoot();
        JSONBagTrajectoryRunner.run(writeConfig("Connect4", root));

        JsonObject manifest = jsonFile(gameDir(root, "Connect4").resolve("manifest.json"));
        JsonObject valueFunction = manifest.getAsJsonObject("valueFunction");
        assertEquals(descriptor().toString(), valueFunction.get("descriptor").getAsString());
        assertEquals(PipelineJson.sha256(descriptor()), valueFunction.get("sha256").getAsString());
        assertEquals(CAMPAIGN, manifest.get("campaign").getAsString());
        assertEquals("Connect4", manifest.get("game").getAsString());
        assertEquals(2, manifest.get("nPlayers").getAsInt());

        JsonArray trajectories = manifest.getAsJsonArray("trajectories");
        assertEquals(SEEDS.size(), trajectories.size());
        for (int i = 0; i < trajectories.size(); i++) {
            JsonObject entry = trajectories.get(i).getAsJsonObject();
            assertEquals("success", entry.get("status").getAsString());
            assertTrue(entry.has("seed"));
            assertTrue(entry.has("ordinal"));
            assertTrue(entry.has("split"));
            assertTrue(entry.has("trajectoryId"));
        }
    }

    @Test
    public void secondRunAgainstSameOutputRootFails() throws IOException {
        Path root = outputRoot();
        Path config = writeConfig("Connect4", root);
        JSONBagTrajectoryRunner.run(config);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> JSONBagTrajectoryRunner.run(config));
        assertTrue(e.getMessage(), e.getMessage().contains("already exists"));
    }

    @Test
    public void gameWithoutContainerFailsBeforeCreatingTrajectory() throws IOException {
        Path root = outputRoot();
        Path config = writeConfig("TicTacToe", root);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> JSONBagTrajectoryRunner.run(config));
        assertTrue(e.getMessage(), e.getMessage().contains("AbstractGameStateContainer"));

        Path gameDir = gameDir(root, "TicTacToe");
        assertTrue("splits must be written before any game starts",
                Files.isRegularFile(gameDir.resolve("splits.json")));
        assertTrue("no trajectory may be created", trajectoryFiles(gameDir).isEmpty());

        JsonObject entry = jsonFile(gameDir.resolve("manifest.json"))
                .getAsJsonArray("trajectories").get(0).getAsJsonObject();
        assertEquals("failed", entry.get("status").getAsString());
    }

    @Test
    public void gameWithoutGameOverRecordsFailedAndRethrows() throws IOException {
        Path root = outputRoot();
        Path configPath = writeConfig("Connect4", root);
        CampaignConfig config = CampaignConfig.load(configPath);
        Path gameDir = gameDir(root, "Connect4");
        Path trajectories = gameDir.resolve("trajectories");

        // A trajectory file that is a directory: the listener refuses it at ABOUT_TO_START, so Game.run
        // aborts before it can emit GAME_OVER. The runner must record the failure and rethrow.
        BiFunction<Long, Integer, TrajectoryContext> brokenFactory = (seed, ordinal) -> new TrajectoryContext(
                CAMPAIGN, "Connect4", seed, ordinal, 2, descriptor().toString(),
                PipelineJson.sha256(descriptor()), tokenizerJson(), COMMIT, null,
                trajectories.resolve("not-a-file"));

        assertThrows(IllegalArgumentException.class, () -> JSONBagTrajectoryRunner.run(config,
                SplitAssigner.assign(CAMPAIGN, SEEDS), brokenFactory));

        JsonObject entry = jsonFile(gameDir.resolve("manifest.json"))
                .getAsJsonArray("trajectories").get(0).getAsJsonObject();
        assertEquals("failed", entry.get("status").getAsString());
        assertTrue(trajectoryFiles(gameDir).isEmpty());
    }

    @Test
    public void startedTrajectoryWithoutGameOverFailsAndLeavesPart() throws IOException {
        Path root = outputRoot();
        CampaignConfig config = CampaignConfig.load(writeConfig("Connect4", root));
        Path gameDir = gameDir(root, "Connect4");
        Path trajectories = gameDir.resolve("trajectories");

        // Emit only the opening event: the listener opens the .part, then the game returns without GAME_OVER.
        // The post-run "final file exists and no .part remains" guard is what must reject this trajectory.
        JSONBagTrajectoryRunner.GameRunner startOnly = (game, listener) -> listener.onEvent(
                Event.createEvent(Event.GameEvent.ABOUT_TO_START, game.getGameState()));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> JSONBagTrajectoryRunner.run(config, SplitAssigner.assign(CAMPAIGN, SEEDS), null,
                        startOnly));
        assertTrue(e.getMessage(), e.getMessage().contains("did not complete"));

        String id = trajectoryId("Connect4", SEEDS.get(0), 1);
        Path finalFile = trajectories.resolve(id + ".jsonl.gz");
        Path part = finalFile.resolveSibling(finalFile.getFileName() + ".part");
        assertFalse("a trajectory that never reached GAME_OVER must not look complete",
                Files.exists(finalFile));
        assertTrue("the started trajectory must stay diagnosable as a .part", Files.exists(part));
        assertEquals("header and initial state must have been written to the .part",
                2, FlushedTrajectoryPart.records(part).size());

        JsonObject entry = jsonFile(gameDir.resolve("manifest.json"))
                .getAsJsonArray("trajectories").get(0).getAsJsonObject();
        assertEquals("failed", entry.get("status").getAsString());
        assertTrue(entry.has("error"));
    }

    @Test
    public void missingSplitAssignmentFailsBeforeOpeningTrajectory() throws IOException {
        Path root = outputRoot();
        CampaignConfig config = CampaignConfig.load(writeConfig("Connect4", root));
        Map<Long, SplitAssigner.Split> splits = new LinkedHashMap<>(SplitAssigner.assign(CAMPAIGN, SEEDS));
        splits.remove(SEEDS.get(0));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> JSONBagTrajectoryRunner.run(config, splits, null));
        assertTrue(e.getMessage(), e.getMessage().contains("missing"));
        assertFalse(Files.exists(gameDir(root, "Connect4")));
    }

    @Test
    public void descriptorHashMismatchFailsBeforeOpeningTrajectory() throws IOException {
        Path root = outputRoot();
        CampaignConfig config = CampaignConfig.load(writeConfig("Connect4", root));
        Path trajectories = gameDir(root, "Connect4").resolve("trajectories");

        BiFunction<Long, Integer, TrajectoryContext> wrongHash = (seed, ordinal) -> new TrajectoryContext(
                CAMPAIGN, "Connect4", seed, ordinal, 2, descriptor().toString(), "deadbeef",
                tokenizerJson(), COMMIT, null,
                trajectories.resolve(trajectoryId("Connect4", seed, ordinal) + ".jsonl.gz"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> JSONBagTrajectoryRunner.run(config, SplitAssigner.assign(CAMPAIGN, SEEDS), wrongHash));
        assertTrue(e.getMessage(), e.getMessage().contains("mismatch"));
        assertTrue(trajectoryFiles(gameDir(root, "Connect4")).isEmpty());
    }

    @Test
    public void writesFiveCompleteTrajectories() throws IOException {
        Path root = outputRoot();
        JSONBagTrajectoryRunner.run(writeConfig("Connect4", root));
        Path gameDir = gameDir(root, "Connect4");

        List<Path> files = trajectoryFiles(gameDir);
        assertEquals(SEEDS.size(), files.size());
        for (Path file : files) {
            assertTrue(file.getFileName().toString().endsWith(".jsonl.gz"));
            assertFalse(file.getFileName().toString().endsWith(".part"));
            List<JsonObject> records = PipelineJson.readJsonLines(file);
            JsonObject footer = records.get(records.size() - 1);
            assertEquals("footer", footer.get("record").getAsString());
            TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(file);
            assertEquals(records.size() - 2, trajectory.states().size());
        }
    }
}
