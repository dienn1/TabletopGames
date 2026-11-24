package players.jsonBagPlayers;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import core.AbstractGameState;
import games.GameType;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * Unit tests for {@link Tokenizer}: the JSON-Bag representation of a game trajectory.
 * <p>
 * The tokeniser is configured with {@link TokenizeOptions}; the tests use the array mode explicitly where the
 * distinction matters.
 */
public class JSONBagTokenizerTest {

    private static Map<String, Integer> tokenize(String json) {
        return Tokenizer.tokenize(json, TokenizeOptions.DEFAULT);
    }

    private static Map<String, Integer> tokenize(String json, TokenizeOptions.ArrayTokens arrays,
                                                 boolean numSuffixFrequency, boolean filterPlayer,
                                                 Set<String> filterSet, boolean whitelist) {
        return Tokenizer.tokenize(json, new TokenizeOptions("", arrays, numSuffixFrequency, filterPlayer,
                false, false, filterSet, whitelist));
    }

    private static Map<String, Integer> tokenize(String json, TokenizeOptions.ArrayTokens arrays,
                                                 boolean numSuffixFrequency) {
        return tokenize(json, arrays, numSuffixFrequency, false, Set.of(), false);
    }

    @Test
    public void flatObjectProducesKeyValueTokenAndNumericFrequency() {
        Map<String, Integer> bag = tokenize("{\"a\":1}");
        assertEquals(1, bag.get(".a.1").intValue());
        // the numeric value also contributes its base prefix, counted with the value as frequency
        assertEquals(1, bag.get(".a").intValue());
    }

    @Test
    public void numericFrequencyUsesTheNumericValueAsCount() {
        Map<String, Integer> bag = tokenize("{\"a\":3}");
        assertEquals(3, bag.get(".a").intValue());
        assertEquals(1, bag.get(".a.3").intValue());
    }

    @Test
    public void numericFrequencyAccumulatesAcrossArrayItems() {
        Map<String, Integer> bag = tokenize("{\"xs\":[1,2]}");
        assertEquals(3, bag.get(".xs").intValue());
        assertEquals(1, bag.get(".xs.1").intValue());
        assertEquals(1, bag.get(".xs.2").intValue());
    }

    @Test
    public void numericFrequencyIsNotAppliedToNonIntegers() {
        Map<String, Integer> bag = tokenize("{\"a\":1.5}");
        assertTrue("value token expected", bag.containsKey(".a.1.5"));
        assertFalse("non-integer values must not contribute a base-prefix frequency", bag.containsKey(".a"));
    }

    @Test
    public void numericFrequencyIsNotAppliedToZeroOrNegativeValues() {
        assertFalse(tokenize("{\"a\":0}").containsKey(".a"));
        assertFalse(tokenize("{\"a\":-2}").containsKey(".a"));
        assertTrue(tokenize("{\"a\":-2}").containsKey(".a.-2"));
    }

    @Test
    public void numericFrequencyCanBeDisabled() {
        Map<String, Integer> bag = tokenize("{\"a\":3}", TokenizeOptions.ArrayTokens.BOTH, false);
        assertEquals(1, bag.get(".a.3").intValue());
        assertFalse(bag.containsKey(".a"));
    }

    @Test
    public void bothModeAddsIndexedAndUnindexedArrayTokens() {
        Map<String, Integer> bag = tokenize("{\"xs\":[7,8]}", TokenizeOptions.ArrayTokens.BOTH, false);
        assertTrue(bag.containsKey(".xs[0].7"));
        assertTrue(bag.containsKey(".xs[1].8"));
        assertTrue(bag.containsKey(".xs.7"));
        assertTrue(bag.containsKey(".xs.8"));
    }

    @Test
    public void unindexedModeIgnoresArrayPositions() {
        Map<String, Integer> bag = tokenize("{\"xs\":[7,8]}", TokenizeOptions.ArrayTokens.UNINDEXED, false);
        assertFalse(bag.keySet().stream().anyMatch(k -> k.contains("[")));
        assertEquals(1, bag.get(".xs.7").intValue());
        assertEquals(1, bag.get(".xs.8").intValue());
    }

    @Test
    public void indexedModeEmitsOnlyIndexedArrayTokens() {
        Map<String, Integer> bag = tokenize("{\"xs\":[7,8]}", TokenizeOptions.ArrayTokens.INDEXED, false);
        assertTrue(bag.containsKey(".xs[0].7"));
        assertTrue(bag.containsKey(".xs[1].8"));
        assertFalse(bag.containsKey(".xs.7"));
    }

    @Test
    public void outerUnindexedModeDropsOnlyTheOutermostArrayIndex() {
        Map<String, Integer> bag = tokenize("{\"xs\":[[1,2]]}", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false);
        Map<String, Integer> expected = new TreeMap<>();
        expected.put(".xs[0].1", 1);
        expected.put(".xs[1].2", 1);
        expected.put(".xs.1", 1);
        expected.put(".xs.2", 1);
        assertEquals(expected, new TreeMap<>(bag));
    }

    @Test
    public void trajectoryTokenisationMatchesPerStateBags() {
        List<JsonElement> states = List.of(
                JsonParser.parseString("{\"a\":[1,2]}"),
                JsonParser.parseString("{\"a\":[3],\"b\":{\"c\":4}}"));
        TokenizeOptions options = new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true, false,
                false, false, Set.of(), false);

        Map<String, Integer> expected = new HashMap<>();
        for (JsonElement state : states) Tokenizer.merge(expected, Tokenizer.tokenize(state, options));

        Map<String, Integer> actual = Tokenizer.tokenizeTrajectory(states, options);
        assertEquals(new TreeMap<>(expected), new TreeMap<>(actual));
        assertFalse("the outer trajectory sequence must not add index tokens",
                actual.keySet().stream().anyMatch(k -> k.startsWith("[")));

        TokenBag bag = new TokenBag(new TokenDictionary());
        Tokenizer.tokenizeTrajectoryInto(states, bag, options);
        assertEquals(new TreeMap<>(expected), new TreeMap<>(bag));
    }

    @Test
    public void trajectoryFilterIsAppliedAndIntoUsesTheBagFilter() {
        List<JsonElement> states = List.of(
                JsonParser.parseString("{\"a\":[1,2]}"),
                JsonParser.parseString("{\"a\":[3],\"b\":{\"c\":4}}"));
        Set<String> whitelist = Set.of(".a.1", ".b.c.4");
        TokenizeOptions filteredOptions = new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true,
                false, false, false, whitelist, true);

        Map<String, Integer> trajectory = Tokenizer.tokenizeTrajectory(states, filteredOptions);
        assertEquals(whitelist, trajectory.keySet());
        assertEquals(Integer.valueOf(1), trajectory.get(".a.1"));
        assertEquals(Integer.valueOf(1), trajectory.get(".b.c.4"));

        TokenDictionary dictionary = new TokenDictionary();
        dictionary.setFilter(whitelist, true);
        TokenBag bag = new TokenBag(dictionary);
        TokenizeOptions noFilter = new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true,
                false, false, false, Set.of(), false);
        Tokenizer.tokenizeTrajectoryInto(states, bag, noFilter);
        assertEquals(whitelist, bag.keySet());

        assertThrows(IllegalArgumentException.class,
                () -> Tokenizer.tokenizeTrajectoryInto(states, bag, filteredOptions));
    }

    @Test
    public void nestedObjectsCarryTheParentKeyAsPrefix() {
        Map<String, Integer> bag = tokenize("{\"a\":{\"b\":2}}", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false);
        assertEquals(1, bag.get(".a.b.2").intValue());
    }

    @Test
    public void nullAndMissingValuesAreTokenizedAsNull() {
        Map<String, Integer> bag = tokenize("{\"a\":null}", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false);
        assertEquals(1, bag.get(".a.null").intValue());
    }

    @Test
    public void filterPlayerSkipsObjectsOwnedByOtherPlayers() {
        String json = "{\"player\":1,\"v\":5}";
        assertTrue(tokenize(json, TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, true, null, false).isEmpty());
        assertFalse(tokenize(json, TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, false, null, false).isEmpty());

        // player 0 is the tokenizing player, so its objects are kept
        String playerZero = "{\"player\":0,\"v\":5}";
        assertFalse(tokenize(playerZero, TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, true, null, false).isEmpty());
    }

    @Test
    public void whitelistFilterKeepsOnlyListedTokens() {
        Map<String, Integer> bag = tokenize("{\"a\":1,\"b\":2}", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, false,
                new HashSet<>(Collections.singletonList(".a.1")), true);
        assertEquals(Collections.singleton(".a.1"), bag.keySet());
    }

    @Test
    public void whitelistPruningKeepsTokensUnderNestedArrays() {
        // A prefix table built only from '.' boundaries prunes the inner array away, because the tokeniser extends
        // the path at every "[" index as well. This is the case that caught it: CantStop's playerMarkerPositions is
        // an int[][] and its whitelist holds 241 tokens below it.
        String json = "{\"grid\":[[1,2],[3,4]],\"xs\":[{\"a\":5}]}";
        Set<String> whitelist = new HashSet<>(Collections.singletonList(".grid[0][1].2"));

        Map<String, Integer> bag = tokenize(json, TokenizeOptions.ArrayTokens.BOTH, true, false, whitelist, true);

        assertEquals(Collections.singleton(".grid[0][1].2"), bag.keySet());
        assertEquals(Integer.valueOf(1), bag.get(".grid[0][1].2"));
    }

    @Test
    public void whitelistFilteringEqualsTheUnfilteredBagRestrictedToTheWhitelist() {
        // The invariant every pruning rule has to keep: whatever the walk skips, the bag is the unfiltered bag with
        // the whitelist applied. Checked on a real container - CantStop's int[][] is the nested-array case - for the
        // whole token set (nothing is prunable in principle) and for a subset that forces pruning.
        AbstractGameState gs = GameType.CantStop.createGameInstance(4, 1234L).getGameState();
        Map<String, Integer> all = new HashMap<>(Tokenizer.tokenize(gs));
        assertTrue("a fresh CantStop state must expose its nested marker array",
                all.keySet().stream().anyMatch(k -> k.startsWith(".playerMarkerPositions[")));

        Map<String, Integer> everything = new HashMap<>(Tokenizer.tokenize(gs,
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true, false, false, false,
                        new HashSet<>(all.keySet()), true)));
        assertEquals(all, everything);

        Set<String> subset = new HashSet<>();
        for (String token : all.keySet()) {
            if (token.startsWith(".playerMarkerPositions")) subset.add(token);
        }
        assertFalse("the subset must be smaller than the whole bag for pruning to be exercised",
                subset.size() == all.size());
        Map<String, Integer> expected = new HashMap<>(all);
        expected.keySet().retainAll(subset);
        assertEquals(expected, new HashMap<>(Tokenizer.tokenize(gs,
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true, false, false, false, subset, true))));
    }

    @Test
    public void nestedArraysRepeatTokensAlongEveryRecursionPath() {
        // Pins the multiplicities, not just the token set: BOTH emits indexed and unindexed copies at every array level, so
        // every array level re-walks its subtree and the paths reconverge. `.a[0].1` is reached twice, which the bag
        // counts, and the counts feed the Jensen-Shannon normalisation. Any rewrite of the traversal (a streaming
        // writer, say) has to reproduce this multiset exactly.
        Map<String, Integer> expected = new TreeMap<>();
        expected.put(".a.1", 1);
        expected.put(".a.2", 1);
        expected.put(".a", 3);
        expected.put(".a[0].1", 2);
        expected.put(".a[0].2", 1);
        expected.put(".a[0]", 4);
        expected.put(".a[0][0].1", 1);
        expected.put(".a[0][0]", 1);
        expected.put(".a[0][1].2", 1);
        expected.put(".a[0][1]", 2);
        expected.put(".a[1].2", 1);
        expected.put(".a[1]", 2);

        Map<String, Integer> bag = Tokenizer.tokenize("{\"a\":[[1,2]]}",
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.BOTH, true, false, false, false, Set.of(), false));

        assertEquals(expected, new TreeMap<>(bag));
    }

    @Test
    public void blacklistFilterRemovesListedTokens() {
        Set<String> blacklist = new HashSet<>(Arrays.asList(".a.1", ".a"));
        Map<String, Integer> bag = tokenize("{\"a\":1,\"b\":2}", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, true, false, blacklist, false);
        assertFalse(bag.containsKey(".a.1"));
        assertFalse(bag.containsKey(".a"));
        assertTrue(bag.containsKey(".b.2"));
    }

    @Test
    public void invalidJsonIsTokenizedAsAPrimitiveString() {
        Map<String, Integer> bag = tokenize("not json at all");
        assertEquals(1, bag.get(".not json at all").intValue());
    }

    @Test
    public void mergeSumsFrequenciesOfSharedKeys() {
        Map<String, Integer> dest = new HashMap<>();
        dest.put("a", 2);
        dest.put("b", 1);
        Map<String, Integer> src = new HashMap<>();
        src.put("a", 3);
        src.put("c", 4);

        Tokenizer.merge(dest, src);

        assertEquals(5, dest.get("a").intValue());
        assertEquals(1, dest.get("b").intValue());
        assertEquals(4, dest.get("c").intValue());
    }

    @Test
    public void filterRetainsWhitelistAndRemovesBlacklistEntries() {
        Map<String, Integer> bag = new HashMap<>();
        bag.put("a", 1);
        bag.put("b", 2);

        Map<String, Integer> whitelisted = new HashMap<>(bag);
        Tokenizer.filter(whitelisted, new HashSet<>(Collections.singletonList("a")), true);
        assertEquals(Collections.singleton("a"), whitelisted.keySet());

        Map<String, Integer> blacklisted = new HashMap<>(bag);
        Tokenizer.filter(blacklisted, new HashSet<>(Collections.singletonList("a")), false);
        assertEquals(Collections.singleton("b"), blacklisted.keySet());
    }

    @Test
    public void filterIsANoOpForAnEmptyFilterSet() {
        Map<String, Integer> bag = new HashMap<>();
        bag.put("a", 1);
        Tokenizer.filter(bag, Collections.emptySet(), true);
        assertEquals(1, bag.size());
    }

    @Test
    public void gameStateIsTokenizedThroughItsContainer() {
        // exercises GameStateContainerFactory + Gson reflection over the container fields
        AbstractGameState gs = GameType.DotsAndBoxes.createGameInstance(2, 1234L).getGameState();
        Map<String, Integer> bag = Tokenizer.tokenize(gs);

        assertFalse("a game state must produce tokens", bag.isEmpty());
        assertTrue("container fields must be serialised", bag.keySet().stream().anyMatch(k -> k.contains("gameType")));
    }

    @Test
    public void tokenisingIsSensitiveToTheStateAndNotJustTheGameType() {
        // two DotsAndBoxes instances start from the same empty board, so compare one before and after a move
        core.Game game = GameType.DotsAndBoxes.createGameInstance(2, 1234L);
        AbstractGameState state = game.getGameState();
        Map<String, Integer> before = Tokenizer.tokenize(state);

        List<core.actions.AbstractAction> actions = game.getForwardModel().computeAvailableActions(state);
        game.getForwardModel().next(state, actions.get(0).copy());

        assertNotEquals("a played move must change the token bag", before, Tokenizer.tokenize(state));
    }

    @Test
    public void mergingABagWithItselfDoublesEveryCount() {
        AbstractGameState gs = GameType.DotsAndBoxes.createGameInstance(2, 1234L).getGameState();
        Map<String, Integer> bag = Tokenizer.tokenize(gs);
        Map<String, Integer> merged = new HashMap<>(bag);
        Tokenizer.merge(merged, bag);

        assertEquals(bag.size(), merged.size());
        bag.forEach((token, count) -> assertEquals(2 * count, merged.get(token).intValue()));
    }

    @Test
    public void binningRoundsCoordinatesDownToMultiplesOfTwo() {
        Map<String, Integer> bag = Tokenizer.tokenize("{\"x\":5,\"y\":3}",
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, false, true, false,
                        Set.of(), false));

        assertTrue("x should be binned to 4 but got " + bag, bag.containsKey(".x.4"));
        assertTrue("y should be binned to 2 but got " + bag, bag.containsKey(".y.2"));
        assertFalse(bag.containsKey(".x.5"));
        assertFalse(bag.containsKey(".y.3"));
    }

    @Test
    public void pairXYEmitsASingleCombinedTokenInsteadOfTheCoordinates() {
        Map<String, Integer> paired = Tokenizer.tokenize("{\"x\":5,\"y\":3}",
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, false, false, true,
                        Set.of(), false));
        Map<String, Integer> unpaired = Tokenizer.tokenize("{\"x\":5,\"y\":3}",
                new TokenizeOptions("", TokenizeOptions.ArrayTokens.OUTER_UNINDEXED, false, false, false, false,
                        Set.of(), false));

        assertTrue("combined token expected but got " + paired, paired.containsKey(".x.5.y.3"));
        assertFalse(paired.containsKey(".x.5"));
        assertFalse(paired.containsKey(".y.3"));
        assertTrue(unpaired.containsKey(".x.5"));
        assertTrue(unpaired.containsKey(".y.3"));
    }
}
