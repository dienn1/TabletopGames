package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Per-trajectory JSON-bags: the token counts of one trajectory's sampled states, written once by
 * {@link JSONBagTrajectoryBagBuilder} under {@code <gameDir>/bags} (or {@code <gameDir>/bags/<mode>} for
 * a sampled build) and read by the prototype and feature-matrix builders.
 * <p>
 * A bag file carries the cumulative counts at the first three quarter ends ({@code segments}, omitted when
 * the trajectory has fewer than four states) and the counts over every selected state ({@code full}); the
 * fourth segment row of the feature matrix is the full bag. {@code bags-manifest.json} lists every
 * trajectory of the game with its split, winners and state count so both builders keep their inclusion
 * rules without touching a trajectory.
 */
final class JSONBagTrajectoryBags {

    static final String BAG_FORMAT = "jsonbag-trajectory-bag/1";
    static final String MANIFEST_FORMAT = "jsonbag-trajectory-bags/1";
    static final String MANIFEST_NAME = "bags-manifest.json";

    /**
     * One trajectory of the manifest. {@code baggable} is true for the trajectories a builder consumes:
     * train trajectories with at least one winning seat (prototype sources) and validation trajectories with
     * exactly one winner (feature-matrix rows). {@code gzipIdentity} is the recorded identity of a
     * gzip-compressed trajectory (its trailer plus the sha256 of the compressed file), {@code null} for
     * plain trajectories and for manifests written before the field existed.
     */
    record Entry(String trajectoryId, SplitAssigner.Split split, List<Integer> winners, int stateCount,
                 GzipIdentity gzipIdentity) {

        boolean baggable() {
            return baggable(split, winners);
        }

        static boolean baggable(SplitAssigner.Split split, List<Integer> winners) {
            if (split == SplitAssigner.Split.TRAIN)
                return !winners.isEmpty();
            return split == SplitAssigner.Split.VALIDATION && winners.size() == 1;
        }
    }

    /**
     * Identity of a gzip trajectory recorded when the bags were built: the 8-byte trailer ({@code crc32},
     * {@code isize}) plus the lowercase hex sha256 of the compressed file bytes. Reuse compares both
     * without inflating the file; the sha256 covers the compressed stream itself, so a truncated or
     * corrupt gzip body with an unchanged trailer cannot pass.
     */
    record GzipIdentity(PipelineJson.GzipTrailer trailer, String sha256) {
        static final java.util.regex.Pattern SHA256 = java.util.regex.Pattern.compile("[0-9a-f]{64}");

        GzipIdentity {
            if (trailer == null || sha256 == null || !SHA256.matcher(sha256).matches())
                throw new IllegalArgumentException("Gzip identity needs a trailer and 64 lowercase hex sha256");
        }
    }

    record Manifest(String game, int nPlayers, JsonObject tokenizer, String sampling, String seed,
                    List<Entry> entries) {
    }

    /** A bag file: {@code segments} is null when the trajectory has fewer than four states. */
    record Bag(List<Map<String, Integer>> segments, Map<String, Integer> full) {
    }

    private final Manifest manifest;
    private final Path dir;
    private final Map<String, Entry> byId;

    private JSONBagTrajectoryBags(Manifest manifest, Path dir) {
        this.manifest = manifest;
        this.dir = dir;
        Map<String, Entry> index = new java.util.HashMap<>();
        for (Entry entry : manifest.entries())
            index.put(entry.trajectoryId(), entry);
        this.byId = Map.copyOf(index);
    }

    static Path dirFor(Path gameDir, TrajectorySampling.Options options) {
        if (options.bags() != null)
            return options.bags();
        if (options.mode() == null)
            return gameDir.resolve("bags");
        return gameDir.resolve("bags").resolve(options.mode().name().toLowerCase(Locale.ROOT));
    }

    static String samplingName(TrajectorySampling.Mode mode) {
        return mode == null ? "legacy" : mode.name().toLowerCase(Locale.ROOT);
    }

    static String seedName(String seedText) {
        return seedText == null ? "" : seedText;
    }

    static String splitName(SplitAssigner.Split split) {
        return split.name().toLowerCase(Locale.ROOT);
    }

    static JSONBagTrajectoryBags read(Path dir) {
        return new JSONBagTrajectoryBags(readManifest(dir.resolve(MANIFEST_NAME)), dir);
    }

    Manifest manifest() {
        return manifest;
    }

    Bag bag(String trajectoryId) {
        Entry entry = byId.get(trajectoryId);
        if (entry == null)
            throw new IllegalArgumentException("No bag manifest entry for trajectory '" + trajectoryId + "'");
        return readBag(dir.resolve(trajectoryId + ".json"), entry, manifest);
    }

    Map<String, Integer> fullBag(String trajectoryId) {
        return bag(trajectoryId).full();
    }

    /**
     * Builds the bags when the manifest is absent or names different inputs, when any trajectory header or
     * footer disagrees with the manifest, or when a listed bag file is missing, unreadable or carries a
     * different header. Returns true when a build ran and false when the existing bags were reused.
     */
    static boolean ensure(Path gameDir, TrajectorySampling.Options options) {
        Path dir = dirFor(gameDir, options);
        Path manifestPath = dir.resolve(MANIFEST_NAME);
        if (Files.isRegularFile(manifestPath)) {
            try {
                Manifest manifest = readManifest(manifestPath);
                if (matchesCorpus(gameDir, manifest, options) && bagsMatch(dir, manifest))
                    return false;
            } catch (IllegalArgumentException | IllegalStateException e) {
                // A manifest, bag or corpus that cannot be read here is rebuilt below, where a broken
                // corpus fails with the corpus error instead of being silently reused.
            }
        }
        JSONBagTrajectoryBagBuilder.build(gameDir, options);
        return true;
    }

    /**
     * Checks the manifest against the corpus without parsing state records: every trajectory's header line
     * (game, tokenizer, player count, reserved-seed rules) must agree with the manifest entry, and the split
     * assignment must be the same list. A gzip trajectory whose manifest entry carries the recorded identity
     * is validated by reading its 8-byte trailer and the sha256 of the compressed file (no inflate; the
     * sha256 covers the compressed bytes, so corruption or truncation is rejected); a gzip trajectory
     * without a recorded identity falls back to the footer line, and plain trajectories always use the
     * footer line (state count, winners). The full state-sequence validation still runs whenever the bags
     * are built.
     */
    private static boolean matchesCorpus(Path gameDir, Manifest manifest, TrajectorySampling.Options options) {
        if (!samplingName(options.mode()).equals(manifest.sampling()))
            return false;
        if (!seedName(options.seedText()).equals(manifest.seed()))
            return false;
        JSONBagTrajectoryCorpus.Opened opened = JSONBagTrajectoryCorpus.open(gameDir);
        if (!opened.game().equals(manifest.game()))
            return false;
        List<JSONBagTrajectoryCorpus.SplitEntry> splits = opened.splitEntries();
        if (splits.size() != manifest.entries().size())
            return false;
        Set<Long> reserved = opened.reservedTestSeeds();
        Set<Long> testSeedsSeen = new LinkedHashSet<>();
        String expectedTokenizer = PipelineJson.COMPACT.toJson(manifest.tokenizer());
        for (int i = 0; i < splits.size(); i++) {
            JSONBagTrajectoryCorpus.SplitEntry split = splits.get(i);
            Entry entry = manifest.entries().get(i);
            if (!split.trajectoryId().equals(entry.trajectoryId()))
                return false;
            if (split.split() != entry.split())
                return false;
            TrajectoryJsonlReader.Header header = TrajectoryJsonlReader.readHeader(split.file());
            if (!opened.game().equals(header.game()))
                return false;
            if (!PipelineJson.COMPACT.toJson(header.tokenizer()).equals(expectedTokenizer))
                return false;
            if (header.nPlayers() != manifest.nPlayers())
                return false;
            if (reserved.contains(header.seed()) && split.split() != SplitAssigner.Split.TEST)
                return false;
            if (split.split() == SplitAssigner.Split.TEST) {
                if (!reserved.contains(header.seed()))
                    return false;
                testSeedsSeen.add(header.seed());
            }
            Path file = split.file();
            GzipIdentity storedIdentity = entry.gzipIdentity();
            if (PipelineJson.isGzip(file)) {
                if (storedIdentity != null) {
                    if (!storedIdentity.trailer().equals(PipelineJson.readGzipTrailer(file)))
                        return false;
                    if (!storedIdentity.sha256().equals(PipelineJson.sha256(file)))
                        return false;
                    // The trailer and compressed-file sha256 match the values recorded when the bags were
                    // built, so the file is byte-identical to the one the manifest entry came from.
                    continue;
                }
                // A gzip trajectory whose manifest predates the identity fields (for example a corpus
                // compressed after its bags were built) falls through to the footer check.
            } else if (storedIdentity != null) {
                // The manifest recorded a gzip trajectory but the corpus entry is plain: rebuild so the
                // manifest describes the current encoding.
                return false;
            }
            TrajectoryJsonlReader.Footer footer = TrajectoryJsonlReader.readFooter(file);
            if (footer.results().size() != manifest.nPlayers())
                return false;
            if (footer.scores().size() != manifest.nPlayers())
                return false;
            if (footer.stateCount() != entry.stateCount())
                return false;
            if (!winners(footer.results()).equals(entry.winners()))
                return false;
        }
        return testSeedsSeen.containsAll(reserved);
    }

    /**
     * Parses every bag the manifest says should exist and checks its header against the manifest entry,
     * so a damaged, truncated or stale bag file triggers a rebuild instead of surfacing later as a parse
     * error inside a builder.
     */
    private static boolean bagsMatch(Path dir, Manifest manifest) {
        JSONBagTrajectoryBags bags = new JSONBagTrajectoryBags(manifest, dir);
        for (Entry entry : manifest.entries()) {
            if (!entry.baggable())
                continue;
            try {
                bags.bag(entry.trajectoryId());
            } catch (IllegalArgumentException | IllegalStateException e) {
                return false;
            }
        }
        return true;
    }

    /** Seats whose footer result is {@code WIN_GAME}, in seat order. */
    static List<Integer> winners(List<String> results) {
        List<Integer> winners = new ArrayList<>();
        for (int seat = 0; seat < results.size(); seat++)
            if ("WIN_GAME".equals(results.get(seat)))
                winners.add(seat);
        return List.copyOf(winners);
    }

    // ------------------------------------------------------------------ reading

    private static Manifest readManifest(Path path) {
        JsonObject json = JSONBagTrajectoryCorpus.readObject(path);
        String format = requireString(json, "format");
        if (!MANIFEST_FORMAT.equals(format))
            throw new IllegalArgumentException("Unsupported bags manifest format '" + format + "' in " + path
                    + ", expected " + MANIFEST_FORMAT);
        String game = requireString(json, "game");
        int nPlayers = requireInt(json, "nPlayers");
        JsonObject tokenizer = requireObject(json, "tokenizer");
        String sampling = requireString(json, "sampling");
        String seed = requireString(json, "seed");
        JsonArray trajectories = requireArray(json, "trajectories");
        List<Entry> entries = new ArrayList<>();
        for (int index = 0; index < trajectories.size(); index++) {
            JsonElement element = trajectories.get(index);
            if (element == null || !element.isJsonObject())
                throw new IllegalArgumentException("Bags manifest trajectory " + index + " in " + path
                        + " must be an object");
            JsonObject object = element.getAsJsonObject();
            String trajectoryId = requireString(object, "trajectoryId");
            SplitAssigner.Split split = parseSplitName(requireString(object, "split"), trajectoryId);
            List<Integer> winners = new ArrayList<>();
            for (JsonElement winner : requireArray(object, "winners"))
                winners.add(requireInt(winner, "winners", path));
            entries.add(new Entry(trajectoryId, split, List.copyOf(winners),
                    requireInt(object, "stateCount"), readGzipIdentity(object, trajectoryId, path)));
        }
        return new Manifest(game, nPlayers, tokenizer, sampling, seed, List.copyOf(entries));
    }

    private static Bag readBag(Path path, Entry entry, Manifest manifest) {
        JsonObject json = JSONBagTrajectoryCorpus.readObject(path);
        String format = requireString(json, "format");
        if (!BAG_FORMAT.equals(format))
            throw new IllegalArgumentException("Unsupported bag format '" + format + "' in " + path
                    + ", expected " + BAG_FORMAT);
        if (!entry.trajectoryId().equals(requireString(json, "trajectoryId")))
            throw new IllegalArgumentException("Bag " + path + " carries trajectoryId '"
                    + requireString(json, "trajectoryId") + "' but the manifest expects '"
                    + entry.trajectoryId() + "'");
        if (!splitName(entry.split()).equals(requireString(json, "split")))
            throw new IllegalArgumentException("Bag " + path + " carries a different split from the manifest");
        List<Integer> bagWinners = new ArrayList<>();
        for (JsonElement winner : requireArray(json, "winners"))
            bagWinners.add(requireInt(winner, "winners", path));
        if (!bagWinners.equals(entry.winners()))
            throw new IllegalArgumentException("Bag " + path + " carries different winners from the manifest");
        if (requireInt(json, "stateCount") != entry.stateCount())
            throw new IllegalArgumentException("Bag " + path + " carries a different stateCount from the manifest");
        if (!manifest.sampling().equals(requireString(json, "sampling")))
            throw new IllegalArgumentException("Bag " + path + " carries a different sampling mode from the manifest");
        if (!manifest.seed().equals(requireString(json, "seed")))
            throw new IllegalArgumentException("Bag " + path + " carries a different seed from the manifest");
        if (!PipelineJson.COMPACT.toJson(requireObject(json, "tokenizer"))
                .equals(PipelineJson.COMPACT.toJson(manifest.tokenizer())))
            throw new IllegalArgumentException("Bag " + path + " carries a different tokenizer from the manifest");
        List<Map<String, Integer>> segments = null;
        JsonElement segmentsElement = json.get("segments");
        if (segmentsElement != null && !segmentsElement.isJsonNull()) {
            if (!segmentsElement.isJsonArray())
                throw new IllegalArgumentException("Bag segments in " + path + " must be an array or absent");
            JsonArray array = segmentsElement.getAsJsonArray();
            if (array.size() != 3)
                throw new IllegalArgumentException("Bag " + path + " must carry three segments or none, got "
                        + array.size());
            segments = new ArrayList<>();
            for (JsonElement segment : array)
                segments.add(readCounts(segment, path));
        }
        if (entry.stateCount() >= 4 && segments == null)
            throw new IllegalArgumentException("Bag " + path + " has no segments but " + entry.stateCount()
                    + " states need three");
        if (entry.stateCount() < 4 && segments != null)
            throw new IllegalArgumentException("Bag " + path + " carries segments but " + entry.stateCount()
                    + " states have none");
        Map<String, Integer> full = readCounts(requireObject(json, "full"), path);
        return new Bag(segments, full);
    }

    private static Map<String, Integer> readCounts(JsonElement element, Path path) {
        if (element == null || !element.isJsonObject())
            throw new IllegalArgumentException("Bag token counts in " + path + " must be an object");
        TreeMap<String, Integer> counts = new TreeMap<>();
        for (Map.Entry<String, JsonElement> token : element.getAsJsonObject().entrySet()) {
            JsonElement value = token.getValue();
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("Bag token '" + token.getKey() + "' in " + path
                        + " must have an integer count");
            try {
                counts.put(token.getKey(), new BigDecimal(value.getAsString()).intValueExact());
            } catch (ArithmeticException | NumberFormatException e) {
                throw new IllegalArgumentException("Bag token '" + token.getKey() + "' in " + path
                        + " must have an integer count, got " + value.getAsString(), e);
            }
        }
        return counts;
    }

    private static GzipIdentity readGzipIdentity(JsonObject object, String trajectoryId, Path path) {
        JsonElement crc = object.get("gzipCrc32");
        JsonElement isize = object.get("gzipIsize");
        JsonElement sha = object.get("gzipSha256");
        boolean hasCrc = crc != null && !crc.isJsonNull();
        boolean hasIsize = isize != null && !isize.isJsonNull();
        boolean hasSha = sha != null && !sha.isJsonNull();
        if (!hasCrc && !hasIsize && !hasSha)
            return null;
        if (!hasCrc || !hasIsize || !hasSha)
            throw new IllegalArgumentException("Bags manifest entry for trajectory '" + trajectoryId + "' in " + path
                    + " must carry gzipCrc32, gzipIsize and gzipSha256 together");
        if (!sha.isJsonPrimitive() || !sha.getAsJsonPrimitive().isString()
                || !GzipIdentity.SHA256.matcher(sha.getAsString()).matches())
            throw new IllegalArgumentException("Bags manifest field 'gzipSha256' for trajectory '"
                    + trajectoryId + "' in " + path + " must be 64 lowercase hex characters");
        return new GzipIdentity(
                new PipelineJson.GzipTrailer(
                        requireUnsignedInt(crc, "gzipCrc32", trajectoryId, path),
                        requireUnsignedInt(isize, "gzipIsize", trajectoryId, path)),
                sha.getAsString());
    }

    private static long requireUnsignedInt(JsonElement element, String field, String trajectoryId, Path path) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Bags manifest field '" + field + "' for trajectory '"
                    + trajectoryId + "' in " + path + " must be an unsigned 32-bit integer");
        try {
            long value = new BigDecimal(element.getAsString()).longValueExact();
            if (value < 0 || value > 0xFFFFFFFFL)
                throw new ArithmeticException("out of range");
            return value;
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Bags manifest field '" + field + "' for trajectory '"
                    + trajectoryId + "' in " + path + " must be an unsigned 32-bit integer, got "
                    + element.getAsString(), e);
        }
    }

    private static SplitAssigner.Split parseSplitName(String splitName, String trajectoryId) {
        switch (splitName) {
            case "train":
                return SplitAssigner.Split.TRAIN;
            case "validation":
                return SplitAssigner.Split.VALIDATION;
            case "test":
                return SplitAssigner.Split.TEST;
            default:
                throw new IllegalArgumentException("Unknown split '" + splitName + "' for trajectory '"
                        + trajectoryId + "' in the bags manifest; expected 'train', 'validation' or 'test'");
        }
    }

    // ------------------------------------------------------------------ writing

    static void writeBag(Path path, Entry entry, String sampling, String seed, JsonObject tokenizer,
                         List<Map<String, Integer>> segments, Map<String, Integer> full) {
        JsonObject json = new JsonObject();
        json.addProperty("format", BAG_FORMAT);
        json.addProperty("trajectoryId", entry.trajectoryId());
        json.addProperty("split", splitName(entry.split()));
        json.add("winners", intArray(entry.winners()));
        json.addProperty("stateCount", entry.stateCount());
        json.addProperty("sampling", sampling);
        json.addProperty("seed", seed);
        json.add("tokenizer", tokenizer);
        // Common JSON omits explicit nulls, so a trajectory with fewer than four states simply has no
        // segments member; readBag accepts an absent member and the matrix builder rejects such a row.
        if (segments != null) {
            JsonArray array = new JsonArray();
            for (Map<String, Integer> segment : segments)
                array.add(countsJson(segment));
            json.add("segments", array);
        }
        json.add("full", countsJson(full));
        PipelineJson.writeAtomic(path, json);
    }

    static void writeManifest(Path path, String game, int nPlayers, JsonObject tokenizer, String sampling,
                              String seed, List<Entry> entries) {
        JsonObject json = new JsonObject();
        json.addProperty("format", MANIFEST_FORMAT);
        json.addProperty("game", game);
        json.addProperty("nPlayers", nPlayers);
        json.addProperty("sampling", sampling);
        json.addProperty("seed", seed);
        json.add("tokenizer", tokenizer);
        JsonArray trajectories = new JsonArray();
        for (Entry entry : entries) {
            JsonObject object = new JsonObject();
            object.addProperty("trajectoryId", entry.trajectoryId());
            object.addProperty("split", splitName(entry.split()));
            object.add("winners", intArray(entry.winners()));
            object.addProperty("stateCount", entry.stateCount());
            if (entry.gzipIdentity() != null) {
                object.addProperty("gzipCrc32", entry.gzipIdentity().trailer().crc32());
                object.addProperty("gzipIsize", entry.gzipIdentity().trailer().isize());
                object.addProperty("gzipSha256", entry.gzipIdentity().sha256());
            }
            trajectories.add(object);
        }
        json.add("trajectories", trajectories);
        PipelineJson.writeAtomic(path, json);
    }

    private static JsonArray intArray(List<Integer> values) {
        JsonArray array = new JsonArray();
        for (Integer value : values)
            array.add(value);
        return array;
    }

    private static JsonObject countsJson(Map<String, Integer> counts) {
        JsonObject json = new JsonObject();
        for (Map.Entry<String, Integer> token : counts.entrySet())
            json.addProperty(token.getKey(), token.getValue());
        return json;
    }

    // ------------------------------------------------------------------ field helpers

    private static String requireString(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Missing or non-string field '" + field + "'");
        return element.getAsString();
    }

    private static int requireInt(JsonObject object, String field) {
        return requireInt(object.get(field), field, null);
    }

    private static int requireInt(JsonElement element, String field, Path source) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Field '" + field + "'" + (source == null ? "" : " in " + source)
                    + " must be an integer");
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        try {
            return new BigDecimal(primitive.getAsString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Field '" + field + "'" + (source == null ? "" : " in " + source)
                    + " must be an integer, got " + primitive.getAsString(), e);
        }
    }

    private static JsonObject requireObject(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || !element.isJsonObject())
            throw new IllegalArgumentException("Missing or non-object field '" + field + "'");
        return element.getAsJsonObject();
    }

    private static JsonArray requireArray(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || !element.isJsonArray())
            throw new IllegalArgumentException("Missing or non-array field '" + field + "'");
        return element.getAsJsonArray();
    }
}
