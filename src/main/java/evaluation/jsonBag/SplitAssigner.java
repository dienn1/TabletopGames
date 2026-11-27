package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;

/**
 * Deterministic train/validation/test split assignment for a JSON-Bag campaign.
 * <p>
 * Seeds are ranked by {@code SHA-256(campaign + ":" + seed)}. The lowest 20% (at least one seed) are test,
 * the next 20% (at least one seed) are validation, and the remainder are training. Whole games are assigned,
 * never individual states.
 */
public final class SplitAssigner {

    public enum Split {
        TRAIN, VALIDATION, TEST
    }

    private static final String SPLITS_FORMAT = "jsonbag-splits/1";

    private SplitAssigner() {
    }

    public static Map<Long, Split> assign(String campaign, List<Long> seeds) {
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(seeds, "seeds");
        if (campaign.isEmpty())
            throw new IllegalArgumentException("Campaign must not be empty");
        if (seeds.size() < 5)
            throw new IllegalArgumentException("At least five seeds are required, got " + seeds.size());

        Set<Long> unique = new HashSet<>();
        for (Long seed : seeds) {
            if (seed == null)
                throw new IllegalArgumentException("Seeds must not be null");
            if (!unique.add(seed))
                throw new IllegalArgumentException("Seeds must be unique, duplicate seed " + seed);
        }

        int n = seeds.size();
        int nTest = Math.max(1, (int) Math.floor(n * 0.20));
        int nValidation = Math.max(1, (int) Math.floor(n * 0.20));
        if (n - nTest - nValidation < 1)
            throw new IllegalArgumentException("Too few seeds for a non-empty train split: " + n);

        List<Long> ranked = new ArrayList<>(seeds);
        ranked.sort(Comparator
                .comparing((Long seed) -> PipelineJson.sha256Hex(campaign + ":" + seed))
                .thenComparingLong(Long::longValue));

        Map<Long, Split> result = new LinkedHashMap<>();
        for (int i = 0; i < ranked.size(); i++) {
            Split split;
            if (i < nTest)
                split = Split.TEST;
            else if (i < nTest + nValidation)
                split = Split.VALIDATION;
            else
                split = Split.TRAIN;
            result.put(ranked.get(i), split);
        }
        return result;
    }

    public static JsonObject splitsJson(String campaign, String game, List<Long> seeds, int gamesPerSeed,
                                        Map<Long, Split> assignment,
                                        BiFunction<Long, Integer, String> trajectoryId) {
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(game, "game");
        Objects.requireNonNull(seeds, "seeds");
        Objects.requireNonNull(assignment, "assignment");
        Objects.requireNonNull(trajectoryId, "trajectoryId");
        if (campaign.isEmpty())
            throw new IllegalArgumentException("Campaign must not be empty");
        if (game.isEmpty())
            throw new IllegalArgumentException("Game must not be empty");
        if (seeds.isEmpty())
            throw new IllegalArgumentException("Seeds must not be empty");
        if (gamesPerSeed < 1)
            throw new IllegalArgumentException("gamesPerSeed must be at least 1, got " + gamesPerSeed);

        Set<Long> seedSet = new HashSet<>(seeds);
        if (seedSet.size() != seeds.size())
            throw new IllegalArgumentException("Seeds must be unique, got " + seeds.size()
                    + " entries for " + seedSet.size() + " distinct seeds");
        if (!seedSet.equals(assignment.keySet()))
            throw new IllegalArgumentException("Split assignment keys " + assignment.keySet()
                    + " do not exactly match the seeds " + seedSet);

        TreeMap<String, String> orderedTrajectories = new TreeMap<>();
        for (Long seed : seeds) {
            Split split = assignment.get(seed);
            if (split == null)
                throw new IllegalArgumentException("Seed " + seed + " has no split assignment");
            String token = split.name().toLowerCase(Locale.ROOT);
            for (int ordinal = 1; ordinal <= gamesPerSeed; ordinal++) {
                String id = trajectoryId.apply(seed, ordinal);
                if (id == null || id.isBlank())
                    throw new IllegalArgumentException("Trajectory id for seed " + seed + ", ordinal "
                            + ordinal + " is blank");
                if (orderedTrajectories.put(id, token) != null)
                    throw new IllegalArgumentException("Duplicate trajectory id " + id);
            }
        }

        List<Long> reservedTestSeeds = new ArrayList<>();
        for (Map.Entry<Long, Split> entry : assignment.entrySet())
            if (entry.getValue() == Split.TEST)
                reservedTestSeeds.add(entry.getKey());
        reservedTestSeeds.sort(Long::compareTo);

        JsonObject json = new JsonObject();
        json.addProperty("format", SPLITS_FORMAT);
        json.addProperty("campaign", campaign);
        json.addProperty("game", game);

        JsonArray reserved = new JsonArray();
        reservedTestSeeds.forEach(reserved::add);
        json.add("reservedTestSeeds", reserved);

        JsonObject trajectories = new JsonObject();
        orderedTrajectories.forEach(trajectories::addProperty);
        json.add("trajectories", trajectories);
        return json;
    }
}
