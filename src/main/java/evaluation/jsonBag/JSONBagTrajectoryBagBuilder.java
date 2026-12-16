package evaluation.jsonBag;

import players.jsonBagPlayers.TokenBag;
import players.jsonBagPlayers.TokenDictionary;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.Tokenizer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Streams one game directory's trajectories and writes one JSON-bag per usable trajectory under
 * {@code <gameDir>/bags} (or {@code <gameDir>/bags/<mode>} for a sampled build).
 * <p>
 * Each trajectory is read once, validated as {@link JSONBagTrajectoryCorpus} always validated it, tokenised
 * into cumulative counts over its sampled states, and dropped before the next file is read, so the memory
 * peak is one trajectory. A bag holds the counts over every selected state ({@code full}) and, when the
 * trajectory has at least four states, the cumulative counts at the first three quarter ends
 * ({@code segments}); the fourth segment row of the feature matrix is the full bag. Test trajectories,
 * draws and validation trajectories with several winners get no bag but stay in the manifest with their
 * split and winners, which is where the builders read exclusion counts.
 * <p>
 * {@link #main} reuses bags that already match the corpus and options (through
 * {@link JSONBagTrajectoryBags#ensure}); {@link #build} always rewrites them.
 */
public final class JSONBagTrajectoryBagBuilder {

    private JSONBagTrajectoryBagBuilder() {
    }

    public static void main(String[] args) {
        if (args.length < 1)
            throw new IllegalArgumentException("usage: JSONBagTrajectoryBagBuilder <gameDir> "
                    + "[--sampling full|interval|random] [--seed <text>] [--bags <dir>]");
        TrajectorySampling.Options options = TrajectorySampling.Options.parse(args, 1);
        if (options.out() != null || options.prototypes() != null)
            throw new IllegalArgumentException("JSONBagTrajectoryBagBuilder writes under <gameDir>/bags"
                    + " or --bags; --out and --prototypes are not accepted");
        JSONBagTrajectoryBags.ensure(Path.of(args[0]), options);
    }

    public static void build(Path gameDir) {
        build(gameDir, new TrajectorySampling.Options(null, null, null, null));
    }

    public static void build(Path gameDir, TrajectorySampling.Options options) {
        JSONBagTrajectoryCorpus.Opened opened = JSONBagTrajectoryCorpus.open(gameDir);
        Path bagsDir = JSONBagTrajectoryBags.dirFor(gameDir, options);
        try {
            Files.createDirectories(bagsDir);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create bags directory " + bagsDir, e);
        }
        String sampling = JSONBagTrajectoryBags.samplingName(options.mode());
        String seed = JSONBagTrajectoryBags.seedName(options.seedText());
        List<JSONBagTrajectoryBags.Entry> entries = new ArrayList<>();

        JSONBagTrajectoryCorpus.Meta meta = opened.forEach((m, entry) -> {
            TrajectoryJsonlReader.Trajectory trajectory = entry.trajectory();
            List<Integer> winners = JSONBagTrajectoryBags.winners(trajectory.footer().results());
            // Computed after the full read: a converter must not replace trajectories while a builder runs.
            PipelineJson.GzipTrailer trailer = PipelineJson.isGzip(trajectory.path())
                    ? PipelineJson.readGzipTrailer(trajectory.path()) : null;
            JSONBagTrajectoryBags.GzipIdentity identity = trailer == null ? null
                    : new JSONBagTrajectoryBags.GzipIdentity(trailer, PipelineJson.sha256(trajectory.path()));
            JSONBagTrajectoryBags.Entry record = new JSONBagTrajectoryBags.Entry(
                    entry.trajectoryId(), entry.split(), winners, trajectory.states().size(), identity);
            entries.add(record);
            if (!record.baggable())
                return;
            BagData data = bag(trajectory, m, options.mode(), entry.trajectoryId(), options.seedText());
            JSONBagTrajectoryBags.writeBag(bagsDir.resolve(entry.trajectoryId() + ".json"), record,
                    sampling, seed, m.tokenizer(), data.segments(), data.full());
        });

        JSONBagTrajectoryBags.writeManifest(bagsDir.resolve(JSONBagTrajectoryBags.MANIFEST_NAME),
                meta.game(), meta.nPlayers(), meta.tokenizer(), sampling, seed, entries);
    }

    private record BagData(List<Map<String, Integer>> segments, Map<String, Integer> full) {
    }

    /**
     * Tokenises the sampled states of one trajectory into cumulative counts. The dictionary carries the
     * token filter from {@code meta.options()} and each state is walked with the filter-free per-state
     * options, the same way {@link Tokenizer#tokenizeTrajectory} builds a bag.
     */
    static BagData bag(TrajectoryJsonlReader.Trajectory trajectory, JSONBagTrajectoryCorpus.Meta meta,
                       TrajectorySampling.Mode mode, String trajectoryId, String seedText) {
        List<TrajectoryJsonlReader.State> states = trajectory.states();
        int n = states.size();
        boolean[] selected = TrajectorySampling.mask(states, meta.nPlayers(), mode, trajectoryId, seedText);
        TokenDictionary dictionary = new TokenDictionary();
        dictionary.setFilter(meta.options().filterSet(), meta.options().whitelist());
        TokenBag bag = new TokenBag(dictionary);
        TokenizeOptions perState = Tokenizer.perStateOptions(meta.options());

        List<Map<String, Integer>> segments = n < 4 ? null : new ArrayList<>();
        int[] ends = new int[3];
        for (int k = 0; k < 3; k++)
            ends[k] = (int) (((long) (k + 1) * n) / 4);
        int nextSegment = 0;
        for (int i = 0; i < n; i++) {
            if (selected[i])
                Tokenizer.tokenizeInto(states.get(i).state(), bag, perState);
            if (segments != null && nextSegment < 3 && i + 1 == ends[nextSegment]) {
                segments.add(new TreeMap<>(bag));
                nextSegment++;
            }
        }
        return new BagData(segments, new TreeMap<>(bag));
    }
}
