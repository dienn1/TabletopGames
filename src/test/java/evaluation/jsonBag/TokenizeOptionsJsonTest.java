package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.TokenizeOptions.ArrayTokens;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class TokenizeOptionsJsonTest {

    private static final List<String> FIELDS = List.of(
            "prefix", "arrayTokens", "numSuffixFrequency", "filterPlayer",
            "binning", "pairXY", "filterSet", "whitelist");

    @Test
    public void roundTripsDefaultOptions() {
        JsonObject json = TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT);

        assertEquals("", json.get("prefix").getAsString());
        assertEquals("BOTH", json.get("arrayTokens").getAsString());
        assertTrue(json.get("numSuffixFrequency").getAsBoolean());
        assertFalse(json.get("filterPlayer").getAsBoolean());
        assertFalse(json.get("binning").getAsBoolean());
        assertFalse(json.get("pairXY").getAsBoolean());
        assertEquals(0, json.getAsJsonArray("filterSet").size());
        assertFalse(json.get("whitelist").getAsBoolean());

        assertEquals(TokenizeOptions.DEFAULT, TokenizeOptionsJson.fromJson(json));
    }

    @Test
    public void roundTripsNonDefaultOptions() {
        TokenizeOptions options = new TokenizeOptions("p_", ArrayTokens.OUTER_UNINDEXED,
                false, true, true, true, Set.of("alpha", "beta"), true);
        assertEquals(options, TokenizeOptionsJson.fromJson(TokenizeOptionsJson.toJson(options)));
    }

    @Test
    public void arrayTokensAcceptsEveryDeclaredMode() {
        assertEquals(4, ArrayTokens.values().length);
        for (ArrayTokens mode : ArrayTokens.values()) {
            JsonObject json = TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT);
            json.addProperty("arrayTokens", mode.name());
            assertEquals(mode, TokenizeOptionsJson.fromJson(json).arrayTokens());
        }
    }

    @Test
    public void everyFieldIsRequired() {
        for (String field : FIELDS) {
            JsonObject json = TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT);
            json.remove(field);
            try {
                TokenizeOptionsJson.fromJson(json);
                fail("Removing required field '" + field + "' should be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(field));
            }
        }
    }

    @Test
    public void booleanFieldPresentAsStringIsRejected() {
        JsonObject json = TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT);
        json.addProperty("binning", "false");
        try {
            TokenizeOptionsJson.fromJson(json);
            fail("A string boolean should be rejected, not coerced");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("binning"));
        }
    }

    @Test
    public void nonEmptyFilterSetIsEmittedSortedAndReadAsASet() {
        Set<String> unsorted = new LinkedHashSet<>(List.of("zulu", "alpha", "mike"));
        TokenizeOptions options = new TokenizeOptions("", ArrayTokens.BOTH, true, false,
                false, false, unsorted, false);

        JsonArray emitted = TokenizeOptionsJson.toJson(options).getAsJsonArray("filterSet");
        List<String> values = new ArrayList<>();
        emitted.forEach(e -> values.add(e.getAsString()));
        assertEquals(List.of("alpha", "mike", "zulu"), values);

        TokenizeOptions read = TokenizeOptionsJson.fromJson(TokenizeOptionsJson.toJson(options));
        assertEquals(Set.of("alpha", "mike", "zulu"), read.filterSet());
    }

    @Test
    public void legacyOrderedAndModeKeysAreRejected() {
        for (String legacy : List.of("ordered", "mode")) {
            JsonObject json = TokenizeOptionsJson.toJson(TokenizeOptions.DEFAULT);
            json.addProperty(legacy, legacy.equals("ordered") ? "false" : "both");
            try {
                TokenizeOptionsJson.fromJson(json);
                fail("Legacy key '" + legacy + "' should be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains(legacy));
            }
        }
    }
}
