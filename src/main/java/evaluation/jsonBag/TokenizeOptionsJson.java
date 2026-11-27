package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.TokenizeOptions.ArrayTokens;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Exact JSON form of {@link TokenizeOptions} for the JSON-Bag trajectory header.
 * <p>
 * Every field is written and required on read. The legacy {@code ordered} and {@code mode} keys are rejected
 * rather than approximated with array-token settings.
 */
public final class TokenizeOptionsJson {

    private static final List<String> FIELDS = List.of(
            "prefix", "arrayTokens", "numSuffixFrequency", "filterPlayer",
            "binning", "pairXY", "filterSet", "whitelist");
    private static final Set<String> FIELDS_SET = Set.copyOf(FIELDS);
    private static final Set<String> LEGACY_KEYS = Set.of("ordered", "mode");

    private TokenizeOptionsJson() {
    }

    public static JsonObject toJson(TokenizeOptions options) {
        JsonObject json = new JsonObject();
        json.addProperty("prefix", options.prefix());
        json.addProperty("arrayTokens", options.arrayTokens().name());
        json.addProperty("numSuffixFrequency", options.numSuffixFrequency());
        json.addProperty("filterPlayer", options.filterPlayer());
        json.addProperty("binning", options.binning());
        json.addProperty("pairXY", options.pairXY());

        JsonArray filterSet = new JsonArray();
        options.filterSet().stream().sorted().forEach(filterSet::add);
        json.add("filterSet", filterSet);

        json.addProperty("whitelist", options.whitelist());
        return json;
    }

    public static TokenizeOptions fromJson(JsonObject json) {
        for (String key : json.keySet()) {
            if (LEGACY_KEYS.contains(key))
                throw new IllegalArgumentException("Legacy TokenizeOptions key '" + key
                        + "' is not supported; use arrayTokens instead");
            if (!FIELDS_SET.contains(key))
                throw new IllegalArgumentException("Unknown TokenizeOptions field '" + key + "'");
        }

        String prefix = requiredString(json, "prefix");
        String arrayTokenName = requiredString(json, "arrayTokens");
        ArrayTokens arrayTokens;
        try {
            arrayTokens = ArrayTokens.valueOf(arrayTokenName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid TokenizeOptions arrayTokens '" + arrayTokenName + "'", e);
        }

        boolean numSuffixFrequency = requiredBoolean(json, "numSuffixFrequency");
        boolean filterPlayer = requiredBoolean(json, "filterPlayer");
        boolean binning = requiredBoolean(json, "binning");
        boolean pairXY = requiredBoolean(json, "pairXY");
        boolean whitelist = requiredBoolean(json, "whitelist");
        Set<String> filterSet = requiredStringSet(json, "filterSet");

        return new TokenizeOptions(prefix, arrayTokens, numSuffixFrequency, filterPlayer,
                binning, pairXY, filterSet, whitelist);
    }

    private static JsonElement required(JsonObject json, String field) {
        JsonElement value = json.get(field);
        if (value == null || value.isJsonNull())
            throw new IllegalArgumentException("Missing required TokenizeOptions field '" + field + "'");
        return value;
    }

    private static String requiredString(JsonObject json, String field) {
        JsonElement value = required(json, field);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("TokenizeOptions field '" + field + "' must be a string");
        return value.getAsString();
    }

    private static boolean requiredBoolean(JsonObject json, String field) {
        JsonElement value = required(json, field);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("TokenizeOptions field '" + field + "' must be a boolean");
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        return primitive.getAsBoolean();
    }

    private static Set<String> requiredStringSet(JsonObject json, String field) {
        JsonElement value = required(json, field);
        if (!value.isJsonArray())
            throw new IllegalArgumentException("TokenizeOptions field '" + field + "' must be an array");
        Set<String> result = new LinkedHashSet<>();
        for (JsonElement element : value.getAsJsonArray()) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("TokenizeOptions field '" + field + "' must contain strings");
            result.add(element.getAsString());
        }
        return result;
    }
}
