package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds one full-trajectory prototype per seat from the training trajectories a seat won.
 * <p>
 * A seat's prototype is the raw token frequency sum over every state of every training trajectory whose footer
 * marks that seat as {@code WIN_GAME}. Losing seats, draws and validation/test trajectories contribute nothing.
 * Prototypes are written under {@code prototypes/full_prototype<i>.json}; {@code prototype-manifest.json}
 * records the source trajectories and the per-seat totals the pilot needs to judge sample size.
 */
public final class JSONBagPrototypeBuilder {

    private static final String MANIFEST_FORMAT = "jsonbag-prototypes/1";

    private JSONBagPrototypeBuilder() {
    }

    public static void main(String[] args) {
        if (args.length < 1)
            throw new IllegalArgumentException("usage: JSONBagPrototypeBuilder <gameDir> "
                    + "[--sampling full|interval|random] [--out <dir>] [--seed <text>] [--bags <dir>]");
        TrajectorySampling.Options options = TrajectorySampling.Options.parse(args, 1);
        build(Path.of(args[0]), options);
    }

    public static void build(Path gameDir) {
        build(gameDir, new TrajectorySampling.Options(null, null, null, null));
    }

    public static void build(Path gameDir, TrajectorySampling.Options options) {
        JSONBagTrajectoryBags.ensure(gameDir, options);
        JSONBagTrajectoryBags bags = JSONBagTrajectoryBags.read(JSONBagTrajectoryBags.dirFor(gameDir, options));
        JSONBagTrajectoryBags.Manifest corpusManifest = bags.manifest();
        Path prototypesDir = prototypeTarget(gameDir, options);
        TrajectorySampling.Mode mode = options.mode();

        List<TreeMap<String, Integer>> prototypes = new ArrayList<>();
        List<List<String>> sourceLists = new ArrayList<>();
        for (int seat = 0; seat < corpusManifest.nPlayers(); seat++) {
            prototypes.add(new TreeMap<>());
            sourceLists.add(new ArrayList<>());
        }
        // One bag read per winning trajectory, merged into every seat that won it, so a bag is parsed
        // once rather than once per seat.
        for (JSONBagTrajectoryBags.Entry entry : corpusManifest.entries()) {
            if (entry.split() != SplitAssigner.Split.TRAIN || entry.winners().isEmpty())
                continue;
            Map<String, Integer> bag = bags.fullBag(entry.trajectoryId());
            for (int seat : entry.winners()) {
                sourceLists.get(seat).add(entry.trajectoryId());
                TreeMap<String, Integer> prototype = prototypes.get(seat);
                for (Map.Entry<String, Integer> token : bag.entrySet())
                    prototype.merge(token.getKey(), token.getValue(), Integer::sum);
            }
        }
        List<SeatManifest> seats = new ArrayList<>();
        for (int seat = 0; seat < corpusManifest.nPlayers(); seat++) {
            TreeMap<String, Integer> prototype = prototypes.get(seat);
            List<String> sourceIds = sourceLists.get(seat);
            if (sourceIds.isEmpty())
                throw new IllegalArgumentException("seat " + seat + " has 0 winning training trajectories; "
                        + "a prototype cannot be built for it");
            if (prototype.isEmpty())
                throw new IllegalArgumentException("seat " + seat + " has winning training trajectories but "
                        + "their token set is empty");
            seats.add(new SeatManifest(seat, prototype, sourceIds));
        }

        for (SeatManifest seat : seats)
            writePrototype(prototypesDir.resolve("full_prototype" + seat.seat + ".json"), seat.prototype);

        JsonObject manifest = new JsonObject();
        manifest.addProperty("format", MANIFEST_FORMAT);
        manifest.addProperty("game", corpusManifest.game());
        manifest.addProperty("nPlayers", corpusManifest.nPlayers());
        manifest.addProperty("sampling", mode == null ? "legacy" : mode.name().toLowerCase(java.util.Locale.ROOT));
        manifest.addProperty("randomSeedSource", "sha256(trajectoryId)[0..16]");
        manifest.add("tokenizer", corpusManifest.tokenizer());

        JsonArray seatArray = new JsonArray();
        for (SeatManifest seat : seats) {
            JsonObject entry = new JsonObject();
            entry.addProperty("seat", seat.seat);
            entry.addProperty("winningTrajectories", seat.sourceIds.size());
            entry.addProperty("distinctTokens", seat.prototype.size());
            entry.addProperty("tokenTotal", seat.prototype.values().stream()
                    .mapToLong(Integer::longValue).sum());
            JsonArray sources = new JsonArray();
            seat.sourceIds.forEach(sources::add);
            entry.add("sourceTrajectoryIds", sources);
            seatArray.add(entry);
        }
        manifest.add("seats", seatArray);
        Path manifestPath = options.mode() == null && options.out() == null
                ? gameDir.resolve("prototype-manifest.json")
                : prototypesDir.resolve("prototype-manifest.json");
        PipelineJson.writeAtomic(manifestPath, manifest);
    }

    private static Path prototypeTarget(Path gameDir, TrajectorySampling.Options options) {
        if (options.out() != null)
            return options.out();
        if (options.mode() == null)
            return gameDir.resolve("prototypes");
        return gameDir.resolve("prototypes").resolve(options.mode().name().toLowerCase(java.util.Locale.ROOT));
    }

    private static void writePrototype(Path path, TreeMap<String, Integer> prototype) {
        JsonObject json = new JsonObject();
        prototype.forEach(json::addProperty);
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            if (path.getParent() != null)
                Files.createDirectories(path.getParent());
            Files.writeString(tmp, PipelineJson.PRETTY.toJson(json), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The original failure is the useful one.
            }
            throw new IllegalStateException("Could not write prototype " + path, e);
        }
    }

    private record SeatManifest(int seat, TreeMap<String, Integer> prototype, List<String> sourceIds) {
    }
}
