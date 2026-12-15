package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * The trajectories of one game directory, paired with their split assignment and validated against the
 * trajectory contract.
 * <p>
 * Every file named in {@code splits.json} is read through {@link TrajectoryJsonlReader}, so a missing file, a
 * missing footer or a mixed tokenizer configuration fails before any downstream phase writes output.
 * <p>
 * {@link #open(Path)} validates the split assignment without touching trajectories; {@link Opened#forEach}
 * streams the trajectories one at a time and applies the same checks as {@link #load(Path)}, which collects the
 * whole corpus in memory for callers that can afford a fixture-sized corpus.
 */
final class JSONBagTrajectoryCorpus {

    private static final String SPLITS_FORMAT = "jsonbag-splits/1";

    record Entry(String trajectoryId, SplitAssigner.Split split, TrajectoryJsonlReader.Trajectory trajectory) {
    }

    /** The metadata every trajectory header must agree on; established by the first trajectory read. */
    record Meta(String game, int nPlayers, JsonObject tokenizer, TokenizeOptions options) {
    }

    /** One split assignment and the trajectory file it names. */
    record SplitEntry(String trajectoryId, SplitAssigner.Split split, Path file) {
    }

    private final String game;
    private final int nPlayers;
    private final JsonObject tokenizer;
    private final TokenizeOptions options;
    private final List<Entry> entries;

    private JSONBagTrajectoryCorpus(String game, int nPlayers, JsonObject tokenizer, TokenizeOptions options,
                                    List<Entry> entries) {
        this.game = game;
        this.nPlayers = nPlayers;
        this.tokenizer = tokenizer;
        this.options = options;
        this.entries = List.copyOf(entries);
    }

    static JSONBagTrajectoryCorpus load(Path gameDir) {
        Opened opened = open(gameDir);
        List<Entry> entries = new ArrayList<>();
        Meta meta = opened.forEach((m, entry) -> entries.add(entry));
        return new JSONBagTrajectoryCorpus(meta.game(), meta.nPlayers(), meta.tokenizer(), meta.options(), entries);
    }

    /**
     * Parses and validates {@code splits.json} and checks that every named trajectory file exists. No
     * trajectory is read until {@link Opened#forEach} streams it.
     */
    static Opened open(Path gameDir) {
        Path splitsPath = gameDir.resolve("splits.json");
        if (!Files.isRegularFile(splitsPath))
            throw new IllegalArgumentException("Missing splits.json: " + splitsPath);

        JsonObject splits = readObject(splitsPath);
        String format = requireString(splits, "format");
        if (!SPLITS_FORMAT.equals(format))
            throw new IllegalArgumentException("Unsupported splits format '" + format + "', expected "
                    + SPLITS_FORMAT);
        String game = requireNonEmptyString(splits, "game");
        Set<Long> reservedTestSeeds = readReservedTestSeeds(splits);
        JsonElement trajectoriesElement = splits.get("trajectories");
        if (trajectoriesElement == null || !trajectoriesElement.isJsonObject()
                || trajectoriesElement.getAsJsonObject().size() == 0)
            throw new IllegalArgumentException("splits.json must contain a non-empty trajectories object");

        Path trajectoriesDir = gameDir.resolve("trajectories");
        List<Map.Entry<String, JsonElement>> splitEntries =
                new ArrayList<>(trajectoriesElement.getAsJsonObject().entrySet());
        splitEntries.sort(Comparator.comparing(Map.Entry::getKey));

        List<SplitEntry> resolved = new ArrayList<>();
        for (Map.Entry<String, JsonElement> splitEntry : splitEntries) {
            String trajectoryId = splitEntry.getKey();
            String splitName = splitEntry.getValue().isJsonPrimitive()
                    && splitEntry.getValue().getAsJsonPrimitive().isString()
                    ? splitEntry.getValue().getAsString()
                    : null;
            if (splitName == null)
                throw new IllegalArgumentException("Split for trajectory '" + trajectoryId + "' must be a string");
            SplitAssigner.Split split = parseSplit(trajectoryId, splitName);

            Path compressed = trajectoriesDir.resolve(trajectoryId + ".jsonl.gz");
            Path plain = trajectoriesDir.resolve(trajectoryId + ".jsonl");
            boolean hasCompressed = Files.isRegularFile(compressed);
            boolean hasPlain = Files.isRegularFile(plain);
            if (hasCompressed && hasPlain)
                throw new IllegalArgumentException("Split entry '" + trajectoryId
                        + "' has both trajectory files: " + compressed + " and " + plain);
            if (!hasCompressed && !hasPlain)
                throw new IllegalArgumentException("Split entry '" + trajectoryId
                        + "' has no trajectory file: " + compressed + " or " + plain);
            Path file = hasCompressed ? compressed : plain;
            resolved.add(new SplitEntry(trajectoryId, split, file));
        }
        return new Opened(game, reservedTestSeeds, List.copyOf(resolved));
    }

    /**
     * One game directory's split assignment with the trajectories still on disk.
     */
    static final class Opened {

        private final String game;
        private final Set<Long> reservedTestSeeds;
        private final List<SplitEntry> splitEntries;

        private Opened(String game, Set<Long> reservedTestSeeds, List<SplitEntry> splitEntries) {
            this.game = game;
            this.reservedTestSeeds = reservedTestSeeds;
            this.splitEntries = splitEntries;
        }

        String game() {
            return game;
        }

        List<SplitEntry> splitEntries() {
            return splitEntries;
        }

        Set<Long> reservedTestSeeds() {
            return reservedTestSeeds;
        }

        /**
         * Reads each trajectory once, in trajectory-id order, and hands it to {@code consumer} together
         * with the metadata the first header established. The checks are the ones {@link #load(Path)}
         * has always applied: game, tokenizer block, player count, and the reserved-test-seed rules.
         */
        Meta forEach(BiConsumer<Meta, Entry> consumer) {
            Set<Long> testSeedsSeen = new LinkedHashSet<>();
            String tokenizerKey = null;
            JsonObject tokenizer = null;
            TokenizeOptions options = null;
            int nPlayers = -1;
            Meta meta = null;

            for (SplitEntry splitEntry : splitEntries) {
                String trajectoryId = splitEntry.trajectoryId();
                TrajectoryJsonlReader.Trajectory trajectory = TrajectoryJsonlReader.read(splitEntry.file());
                TrajectoryJsonlReader.Header header = trajectory.header();
                if (!game.equals(header.game()))
                    throw new IllegalArgumentException("Trajectory '" + trajectoryId + "' is for game '"
                            + header.game() + "', but splits.json is for '" + game + "'");

                String headerTokenizerKey = PipelineJson.COMPACT.toJson(header.tokenizer());
                if (tokenizerKey == null) {
                    tokenizerKey = headerTokenizerKey;
                    tokenizer = header.tokenizer();
                    options = TokenizeOptionsJson.fromJson(header.tokenizer().getAsJsonObject("options"));
                    nPlayers = header.nPlayers();
                    meta = new Meta(game, nPlayers, tokenizer, options);
                } else if (!tokenizerKey.equals(headerTokenizerKey)) {
                    throw new IllegalArgumentException("Trajectory '" + trajectoryId
                            + "' uses different tokenizer options from the first trajectory");
                }

                if (header.nPlayers() != nPlayers)
                    throw new IllegalArgumentException("Trajectory '" + trajectoryId + "' has nPlayers "
                            + header.nPlayers() + ", expected " + nPlayers);

                if (reservedTestSeeds.contains(header.seed()) && splitEntry.split() != SplitAssigner.Split.TEST)
                    throw new IllegalArgumentException("Trajectory '" + trajectoryId + "' uses reserved test seed "
                            + header.seed() + " but its split is '"
                            + splitEntry.split().name().toLowerCase(Locale.ROOT) + "'");
                if (splitEntry.split() == SplitAssigner.Split.TEST) {
                    if (!reservedTestSeeds.contains(header.seed()))
                        throw new IllegalArgumentException("Trajectory '" + trajectoryId
                                + "' has the test split but its seed " + header.seed()
                                + " is not listed in reservedTestSeeds");
                    testSeedsSeen.add(header.seed());
                }

                consumer.accept(meta, new Entry(trajectoryId, splitEntry.split(), trajectory));
            }

            for (Long reservedSeed : reservedTestSeeds)
                if (!testSeedsSeen.contains(reservedSeed))
                    throw new IllegalArgumentException("Reserved test seed " + reservedSeed
                            + " has no trajectory with the test split");
            if (meta == null)
                throw new IllegalArgumentException("splits.json names no trajectories");
            return meta;
        }
    }

    String game() {
        return game;
    }

    int nPlayers() {
        return nPlayers;
    }

    JsonObject tokenizer() {
        return tokenizer;
    }

    TokenizeOptions options() {
        return options;
    }

    List<Entry> entries() {
        return entries;
    }

    private static SplitAssigner.Split parseSplit(String trajectoryId, String splitName) {
        switch (splitName) {
            case "train":
                return SplitAssigner.Split.TRAIN;
            case "validation":
                return SplitAssigner.Split.VALIDATION;
            case "test":
                return SplitAssigner.Split.TEST;
            default:
                throw new IllegalArgumentException("Unknown split '" + splitName
                        + "' for trajectory '" + trajectoryId
                        + "'; split tokens must be 'train', 'validation' or 'test' in lowercase");
        }
    }

    private static Set<Long> readReservedTestSeeds(JsonObject splits) {
        JsonElement element = splits.get("reservedTestSeeds");
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Missing splits field 'reservedTestSeeds'");
        if (!element.isJsonArray())
            throw new IllegalArgumentException("splits field 'reservedTestSeeds' must be an array of integers");

        JsonArray array = element.getAsJsonArray();
        Set<Long> seeds = new LinkedHashSet<>();
        for (int index = 0; index < array.size(); index++) {
            JsonElement entry = array.get(index);
            if (entry == null || !entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("reservedTestSeeds entry " + index
                        + " is not an integer");
            long seed;
            try {
                seed = new BigDecimal(entry.getAsString()).longValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                throw new IllegalArgumentException("reservedTestSeeds entry " + index
                        + " is not an integer, got " + entry.getAsString(), e);
            }
            if (!seeds.add(seed))
                throw new IllegalArgumentException("reservedTestSeeds contains duplicate seed " + seed);
        }
        if (seeds.isEmpty())
            throw new IllegalArgumentException("splits field 'reservedTestSeeds' must not be empty;"
                    + " a SplitAssigner assignment always reserves at least one test seed");
        return seeds;
    }

    static JsonObject readObject(Path path) {
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject())
                throw new IllegalArgumentException("Expected a JSON object: " + path);
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid JSON in " + path, e);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + path, e);
        }
    }

    private static String requireString(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Missing or non-string splits field '" + field + "'");
        return element.getAsString();
    }

    private static String requireNonEmptyString(JsonObject object, String field) {
        String value = requireString(object, field);
        if (value.isBlank())
            throw new IllegalArgumentException("splits field '" + field + "' must not be blank");
        return value;
    }
}
