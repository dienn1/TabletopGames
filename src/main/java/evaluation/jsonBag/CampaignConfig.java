package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import games.GameType;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Campaign-level configuration for the JSON-Bag trajectory collector.
 */
public final class CampaignConfig {

    private static final Pattern CAMPAIGN_PATTERN = Pattern.compile("[A-Za-z0-9._-]+");

    private final String campaign;
    private final GameType game;
    private final int nPlayers;
    private final List<Long> seeds;
    private final int gamesPerSeed;
    private final String selectedVDescriptor;
    private final Path outputRoot;

    private CampaignConfig(String campaign, GameType game, int nPlayers, List<Long> seeds,
                           int gamesPerSeed, String selectedVDescriptor, Path outputRoot) {
        this.campaign = campaign;
        this.game = game;
        this.nPlayers = nPlayers;
        this.seeds = List.copyOf(seeds);
        this.gamesPerSeed = gamesPerSeed;
        this.selectedVDescriptor = selectedVDescriptor;
        this.outputRoot = outputRoot;
    }

    public static CampaignConfig load(Path path) {
        JsonObject json = readObject(path);

        String campaign = requireString(json, "campaign");
        if (!CAMPAIGN_PATTERN.matcher(campaign).matches())
            throw new IllegalArgumentException("campaign must match " + CAMPAIGN_PATTERN.pattern()
                    + ", got '" + campaign + "'");
        if (".".equals(campaign) || "..".equals(campaign))
            throw new IllegalArgumentException("campaign must not be '.' or '..', got '" + campaign + "'");

        String gameName = requireString(json, "game");
        GameType game;
        try {
            game = GameType.valueOf(gameName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown game '" + gameName + "'", e);
        }

        int nPlayers = requireInt(json, "nPlayers");
        if (nPlayers < game.getMinPlayers() || nPlayers > game.getMaxPlayers())
            throw new IllegalArgumentException("nPlayers " + nPlayers + " is outside the range ["
                    + game.getMinPlayers() + "," + game.getMaxPlayers() + "] for " + game);

        JsonArray seedArray = requireArray(json, "seeds");
        if (seedArray.isEmpty())
            throw new IllegalArgumentException("seeds must not be empty");
        List<Long> seeds = new ArrayList<>();
        Set<Long> uniqueSeeds = new HashSet<>();
        for (JsonElement element : seedArray) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("seeds must contain numbers");
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            long seed;
            try {
                seed = decimal(primitive).longValueExact();
            } catch (ArithmeticException | NumberFormatException e) {
                throw new IllegalArgumentException("seed must be an integer, got " + primitive.getAsString(), e);
            }
            if (!uniqueSeeds.add(seed))
                throw new IllegalArgumentException("seeds must be unique, duplicate seed " + seed);
            seeds.add(seed);
        }

        int gamesPerSeed = 1;
        if (json.has("gamesPerSeed")) {
            gamesPerSeed = requireInt(json, "gamesPerSeed");
            if (gamesPerSeed < 1)
                throw new IllegalArgumentException("gamesPerSeed must be at least 1, got " + gamesPerSeed);
        }

        String selectedVDescriptor = requireNonEmptyString(json, "selectedVDescriptor");
        Path descriptorPath;
        try {
            descriptorPath = Path.of(selectedVDescriptor);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("selectedVDescriptor is not a valid path: "
                    + selectedVDescriptor, e);
        }
        if (!Files.isRegularFile(descriptorPath))
            throw new IllegalArgumentException("Campaign descriptor does not exist: " + selectedVDescriptor);

        String outputRootValue = requireNonEmptyString(json, "outputRoot");
        Path outputRoot;
        try {
            outputRoot = Path.of(outputRootValue);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("outputRoot is not a valid path: " + outputRootValue, e);
        }

        return new CampaignConfig(campaign, game, nPlayers, seeds, gamesPerSeed,
                selectedVDescriptor, outputRoot);
    }

    public String campaign() {
        return campaign;
    }

    public GameType game() {
        return game;
    }

    public int nPlayers() {
        return nPlayers;
    }

    public List<Long> seeds() {
        return seeds;
    }

    public int gamesPerSeed() {
        return gamesPerSeed;
    }

    public String selectedVDescriptor() {
        return selectedVDescriptor;
    }

    public Path outputRoot() {
        return outputRoot;
    }

    private static JsonObject readObject(Path path) {
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject())
                throw new IllegalArgumentException("Campaign config must be a JSON object: " + path);
            return parsed.getAsJsonObject();
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid campaign config JSON: " + path, e);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read campaign config " + path, e);
        }
    }

    private static JsonElement required(JsonObject json, String field) {
        JsonElement element = json.get(field);
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Missing required campaign field '" + field + "'");
        return element;
    }

    private static String requireString(JsonObject json, String field) {
        JsonElement element = required(json, field);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Campaign field '" + field + "' must be a string");
        return element.getAsString();
    }

    private static String requireNonEmptyString(JsonObject json, String field) {
        String value = requireString(json, field);
        if (value.isBlank())
            throw new IllegalArgumentException("Campaign field '" + field + "' must not be blank");
        return value;
    }

    private static int requireInt(JsonObject json, String field) {
        JsonElement element = required(json, field);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Campaign field '" + field + "' must be a number");
        JsonPrimitive primitive = element.getAsJsonPrimitive();
        try {
            return decimal(primitive).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Campaign field '" + field + "' must be an integer, got "
                    + primitive.getAsString(), e);
        }
    }

    private static BigDecimal decimal(JsonPrimitive primitive) {
        return new BigDecimal(primitive.getAsString());
    }

    private static JsonArray requireArray(JsonObject json, String field) {
        JsonElement element = required(json, field);
        if (!element.isJsonArray())
            throw new IllegalArgumentException("Campaign field '" + field + "' must be an array");
        return element.getAsJsonArray();
    }
}
