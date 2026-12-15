package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import core.AbstractPlayer;
import core.Game;
import players.PlayerFactory;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Collects a whole campaign: one JSONL trajectory per game, plus {@code splits.json} and {@code manifest.json}
 * in the game directory.
 * <p>
 * The output directory is {@code <outputRoot>/<campaign>/<game>/}; trajectories live in {@code trajectories/}.
 * A campaign refuses to run into an existing game directory so a second run cannot mix with the first.
 */
public final class JSONBagTrajectoryRunner {

    private static final String MANIFEST_FORMAT = "jsonbag-collection/1";
    private static final Path JAR_PATH = Path.of("target", "TAG.jar");

    private JSONBagTrajectoryRunner() {
    }

    public static void main(String[] args) {
        if (args.length != 1)
            throw new IllegalArgumentException("usage: JSONBagTrajectoryRunner <campaign.json>");
        run(Path.of(args[0]));
    }

    static void run(Path configPath) {
        CampaignConfig config = CampaignConfig.load(configPath);
        run(config, null, null);
    }

    static void run(CampaignConfig config, Map<Long, SplitAssigner.Split> splitOverride,
                    BiFunction<Long, Integer, TrajectoryContext> contextFactory) {
        run(config, splitOverride, contextFactory, null);
    }

    /**
     * Seam for tests: {@code gameRunner} replaces the default {@code reset/run/report} sequence. A null
     * {@code gameRunner} keeps the production behaviour.
     */
    static void run(CampaignConfig config, Map<Long, SplitAssigner.Split> splitOverride,
                    BiFunction<Long, Integer, TrajectoryContext> contextFactory, GameRunner gameRunner) {
        Map<Long, SplitAssigner.Split> splits = splitOverride == null
                ? SplitAssigner.assign(config.campaign(), config.seeds())
                : splitOverride;
        requireCompleteSplitAssignment(config, splits);

        String gameName = config.game().name();
        Path gameDir = config.outputRoot().resolve(config.campaign()).resolve(gameName);
        if (Files.exists(gameDir))
            throw new IllegalStateException("Game output directory already exists: " + gameDir);

        Path trajectories = gameDir.resolve("trajectories");
        try {
            Files.createDirectories(trajectories);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create output directory " + trajectories, e);
        }

        JsonObject splitsJson = SplitAssigner.splitsJson(config.campaign(), gameName, config.seeds(),
                config.gamesPerSeed(), splits,
                (seed, ordinal) -> trajectoryId(config, seed, ordinal));
        PipelineJson.writeAtomic(gameDir.resolve("splits.json"), splitsJson);

        String commit = PipelineJson.gitCommit();
        String jarSha256 = PipelineJson.jarSha256(JAR_PATH);
        String descriptorSha256 = PipelineJson.sha256(Path.of(config.selectedVDescriptor()));

        JsonObject manifest = newManifest(config, gameName, descriptorSha256, commit, jarSha256);
        writeManifest(gameDir, manifest);

        BiFunction<Long, Integer, TrajectoryContext> factory = contextFactory != null
                ? contextFactory
                : defaultContextFactory(config, gameName, trajectories, descriptorSha256, commit, jarSha256);

        AbstractPlayer base = PlayerFactory.createPlayer(config.selectedVDescriptor());

        for (long seed : config.seeds()) {
            SplitAssigner.Split split = splits.get(seed);
            for (int ordinal = 1; ordinal <= config.gamesPerSeed(); ordinal++) {
                TrajectoryContext context = factory.apply(seed, ordinal);
                if (context == null)
                    throw new IllegalStateException("No TrajectoryContext for seed " + seed
                            + ", ordinal " + ordinal);
                if (!descriptorSha256.equals(context.descriptorSha256()))
                    throw new IllegalStateException("Value-function descriptor hash mismatch for "
                            + context.trajectoryId() + ": context " + context.descriptorSha256()
                            + " but " + config.selectedVDescriptor() + " has " + descriptorSha256);

                JsonObject entry = manifestEntry(context, split);
                try {
                    runGame(config, context, base, gameRunner);
                    Path finalFile = context.trajectoryFile();
                    Path part = finalFile.resolveSibling(finalFile.getFileName() + ".part");
                    if (!Files.isRegularFile(finalFile) || Files.exists(part))
                        throw new IllegalStateException("Trajectory did not complete: " + context.trajectoryId());
                    entry.addProperty("status", "success");
                } catch (RuntimeException | Error e) {
                    entry.addProperty("status", "failed");
                    entry.addProperty("error", e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : ": " + e.getMessage()));
                    manifest.getAsJsonArray("trajectories").add(entry);
                    writeManifest(gameDir, manifest);
                    throw e;
                }
                manifest.getAsJsonArray("trajectories").add(entry);
                writeManifest(gameDir, manifest);
            }
        }
        writeManifest(gameDir, manifest);
    }

    private static void requireCompleteSplitAssignment(CampaignConfig config,
                                                      Map<Long, SplitAssigner.Split> splits) {
        Set<Long> seeds = new LinkedHashSet<>(config.seeds());
        List<Long> missing = new ArrayList<>();
        for (Long seed : seeds)
            if (!splits.containsKey(seed))
                missing.add(seed);
        if (!missing.isEmpty())
            throw new IllegalStateException("Split assignment is missing seeds " + missing);
        if (!splits.keySet().equals(seeds))
            throw new IllegalStateException("Split assignment keys " + splits.keySet()
                    + " do not match campaign seeds " + seeds);
    }

    private static BiFunction<Long, Integer, TrajectoryContext> defaultContextFactory(
            CampaignConfig config, String gameName, Path trajectories, String descriptorSha256,
            String commit, String jarSha256) {
        return (seed, ordinal) -> {
            String id = trajectoryId(config, seed, ordinal);
            return new TrajectoryContext(config.campaign(), gameName, seed, ordinal, config.nPlayers(),
                    config.selectedVDescriptor(), descriptorSha256, tokenizerJson(), commit, jarSha256,
                    trajectories.resolve(id + ".jsonl.gz"));
        };
    }

    private static String trajectoryId(CampaignConfig config, long seed, int ordinal) {
        return "%s-%s-s%d-g%04d".formatted(config.campaign(), config.game().name(), seed, ordinal);
    }

    private static JsonObject tokenizerJson() {
        JsonObject tokenizer = new JsonObject();
        tokenizer.addProperty("version", "1");
        tokenizer.add("options", TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT));
        return tokenizer;
    }

    private static void runGame(CampaignConfig config, TrajectoryContext context, AbstractPlayer base,
                                GameRunner gameRunner) {
        Game game = config.game().createGameInstance(config.nPlayers(), context.seed());
        List<AbstractPlayer> seats = new ArrayList<>();
        for (int seat = 0; seat < config.nPlayers(); seat++)
            seats.add(base.copy());

        JSONBagTrajectoryListener listener = new JSONBagTrajectoryListener(context);
        game.addListener(listener);
        GameRunner runner = gameRunner != null
                ? gameRunner
                : (g, l) -> {
                    g.reset(seats, context.seed());
                    g.run();
                    l.report();
                };
        try {
            runner.run(game, listener);
        } catch (RuntimeException | Error e) {
            try {
                listener.report();
            } catch (RuntimeException ignored) {
                // The game failure is the useful one.
            }
            throw e;
        }
    }

    /**
     * Runs one game against the listener. Production code uses the default that resets the seats, plays the
     * game and reports; tests substitute a runner to stop before {@code GAME_OVER}.
     */
    @FunctionalInterface
    interface GameRunner {
        void run(Game game, JSONBagTrajectoryListener listener);
    }

    private static JsonObject newManifest(CampaignConfig config, String gameName, String descriptorSha256,
                                          String commit, String jarSha256) {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("format", MANIFEST_FORMAT);
        manifest.addProperty("campaign", config.campaign());
        manifest.addProperty("game", gameName);
        manifest.addProperty("nPlayers", config.nPlayers());
        manifest.addProperty("gamesPerSeed", config.gamesPerSeed());

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", config.selectedVDescriptor());
        valueFunction.addProperty("sha256", descriptorSha256);
        manifest.add("valueFunction", valueFunction);

        JsonObject code = new JsonObject();
        code.addProperty("commit", commit);
        if (jarSha256 != null)
            code.addProperty("jarSha256", jarSha256);
        manifest.add("code", code);

        manifest.addProperty("startedAt", PipelineJson.utcNow());
        manifest.add("trajectories", new JsonArray());
        return manifest;
    }

    private static JsonObject manifestEntry(TrajectoryContext context, SplitAssigner.Split split) {
        JsonObject entry = new JsonObject();
        entry.addProperty("trajectoryId", context.trajectoryId());
        entry.addProperty("seed", context.seed());
        entry.addProperty("ordinal", context.ordinal());
        entry.addProperty("split", split.name().toLowerCase(Locale.ROOT));
        entry.addProperty("file", "trajectories/" + context.trajectoryFile().getFileName());
        return entry;
    }

    private static void writeManifest(Path gameDir, JsonObject manifest) {
        manifest.addProperty("updatedAt", PipelineJson.utcNow());
        PipelineJson.writeAtomic(gameDir.resolve("manifest.json"), manifest);
    }
}
