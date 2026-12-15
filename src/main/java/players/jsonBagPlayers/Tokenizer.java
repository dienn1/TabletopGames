package players.jsonBagPlayers;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import core.AbstractGameState;
import core.AbstractGameStateContainer;
import evaluation.containers.GameStateContainerFactory;

import java.io.FileReader;
import java.io.IOException;
import java.lang.reflect.Type;
import java.util.*;

/**
 * Turns an object, a JSON string or a game state into a JSON-Bag: a bag of tokens, where a token is the path to an
 * atomic value plus that value (for example {@code .playerHands[0].cards[3].cardType.COPPER}).
 * <p>
 * The tokeniser writes into a {@link TokenBag}: token names are built in a reusable char buffer, the running hash is
 * carried along with the buffer, and tokens are interned to small integer ids - so a repeated token costs no
 * allocation, no string building and no second pass to hash it. The {@code Map<String,Integer>} returned by the
 * public entry points is a view over the same dense counts.
 * <p>
 * Tokenisation is configured with {@link TokenizeOptions}. The normal in-game path uses
 * {@link TokenizeOptions.ArrayTokens#BOTH}; {@link TokenizeOptions.ArrayTokens#OUTER_UNINDEXED} is the legacy
 * {@code ordered=false, mode=both} form that ignores only the outermost array order. A trajectory is a sequence of
 * states, not one JSON document: use {@link #tokenizeTrajectory(Iterable, TokenizeOptions)} so each state is walked
 * independently.
 * <p>
 * With {@code numSuffixFrequency} a positive integer value also adds its bare key as a token, counted with the
 * value as its frequency.
 */
public class Tokenizer {
    private static final Gson gson = new Gson();

    /** Per-thread walker: the char buffer, its running hash and the recursion state are reused across calls. */
    private static final ThreadLocal<Walk> WALK = ThreadLocal.withInitial(Walk::new);

    /**
     * Tokenizes an arbitrary object using the default options.
     */
    public static Map<String, Integer> tokenize(Object obj) {
        return tokenize(obj, TokenizeOptions.DEFAULT);
    }

    /**
     * Tokenizes an arbitrary object with explicit options.
     */
    public static Map<String, Integer> tokenize(Object obj, TokenizeOptions options) {
        return tokenize(gson.toJsonTree(obj), options);
    }

    /**
     * Tokenizes a JSON string with explicit options.
     */
    public static Map<String, Integer> tokenize(String json, TokenizeOptions options) {
        JsonElement root;
        try {
            root = JsonParser.parseString(json);
        } catch (JsonSyntaxException e) {
            // treat as primitive string if not valid JSON
            root = new JsonPrimitive(json);
        }
        return tokenize(root, options);
    }

    /**
     * Tokenizes a game state using the default in-game options.
     */
    public static Map<String, Integer> tokenize(AbstractGameState gs) {
        return tokenize(gs, TokenizeOptions.DEFAULT);
    }

    /**
     * Tokenizes a game state with explicit options.
     */
    public static Map<String, Integer> tokenize(AbstractGameState gs, TokenizeOptions options) {
        AbstractGameStateContainer container = GameStateContainerFactory.createContainer(gs);
        return tokenize(container, options);
    }

    /**
     * Tokenizes a JSON element with explicit options.
     */
    public static Map<String, Integer> tokenize(JsonElement collection, TokenizeOptions options) {
        TokenDictionary dict = new TokenDictionary();
        dict.setFilter(options.filterSet(), options.whitelist());
        TokenBag bag = new TokenBag(dict);
        tokenizeInto(collection, bag, perStateOptions(options));
        return bag;
    }

    /**
     * The per-state options for a bag whose dictionary already carries the token filter
     * ({@code options.filterSet()}, {@code options.whitelist()}): the filter is cleared so
     * {@link #tokenizeInto(JsonElement, TokenBag, TokenizeOptions)} accepts the options.
     */
    public static TokenizeOptions perStateOptions(TokenizeOptions options) {
        return new TokenizeOptions(options.prefix(), options.arrayTokens(), options.numSuffixFrequency(),
                options.filterPlayer(), options.binning(), options.pairXY(), Set.of(), false);
    }

    // ------------------------------------------------------------------ fast entry points

    /**
     * Adds the tokens of a game state to {@code bag}, using the default in-game options.
     */
    public static void tokenizeInto(AbstractGameState gs, TokenBag bag) {
        tokenizeInto(gs, bag, TokenizeOptions.DEFAULT);
    }

    /**
     * Adds the tokens of a game state to {@code bag} with explicit options.
     */
    public static void tokenizeInto(AbstractGameState gs, TokenBag bag, TokenizeOptions options) {
        AbstractGameStateContainer container = GameStateContainerFactory.createContainer(gs);
        tokenizeInto(container, bag, options);
    }

    /**
     * Adds the tokens of an object to {@code bag} with explicit options.
     */
    public static void tokenizeInto(Object obj, TokenBag bag, TokenizeOptions options) {
        tokenizeInto(gson.toJsonTree(obj), bag, options);
    }

    /**
     * Adds the tokens of a JSON element to {@code bag} with explicit options.
     * The bag's dictionary owns the token filter; a non-empty {@code options.filterSet()} is rejected rather than
     * silently ignored.
     */
    public static void tokenizeInto(JsonElement el, TokenBag bag, TokenizeOptions options) {
        TokenizeOptions opts = Objects.requireNonNull(options, "options");
        if (!opts.filterSet().isEmpty()) {
            throw new IllegalArgumentException("tokenizeInto uses the bag's dictionary filter; pass an empty filterSet");
        }
        if (el == null || el instanceof JsonNull) return;
        Walk walk = WALK.get();
        walk.start(bag, opts);
        walk.len = 0;
        walk.hash = 0xcbf29ce484222325L;
        walk.hashAt[0] = walk.hash;
        walk.append(opts.prefix());
        walk.tokenize(el, walk.len, opts.arrayTokens() == TokenizeOptions.ArrayTokens.OUTER_UNINDEXED);
    }

    /**
     * Tokenizes a sequence of states as a trajectory. The outer sequence has no token representation; each
     * state is tokenized independently with the supplied options. This is the entry point for a JSONL reader:
     * pass one line's state at a time, with {@link TokenizeOptions.ArrayTokens#BOTH}.
     * <p>
     * The filter on {@code options} is applied once to the trajectory's dictionary; per-state calls use the
     * dictionary filter and therefore pass an empty filter set.
     */
    public static Map<String, Integer> tokenizeTrajectory(Iterable<JsonElement> states, TokenizeOptions options) {
        TokenDictionary dict = new TokenDictionary();
        dict.setFilter(options.filterSet(), options.whitelist());
        TokenBag bag = new TokenBag(dict);
        TokenizeOptions perState = perStateOptions(options);
        for (JsonElement state : states) {
            tokenizeInto(state, bag, perState);
        }
        return bag;
    }

    /**
     * Adds a sequence of states to {@code bag}. The outer sequence has no token representation; each state
     * is tokenized independently. The bag's dictionary owns the token filter; a non-empty
     * {@code options.filterSet()} is rejected rather than silently ignored.
     */
    public static void tokenizeTrajectoryInto(Iterable<JsonElement> states, TokenBag bag, TokenizeOptions options) {
        for (JsonElement state : states) {
            tokenizeInto(state, bag, options);
        }
    }

    // ------------------------------------------------------------------ walker

    /**
     * Recursive walk over a Gson tree that writes straight into one {@link TokenBag}. The current path lives in
     * {@code buf[0..len)} with its running hash in {@code hashAt[0..len]}; recursion saves and restores the length
     * instead of building intermediate maps or strings.
     */
    private static final class Walk {
        char[] buf = new char[512];
        long[] hashAt = new long[513];
        int len;
        long hash;
        TokenBag bag;
        TokenDictionary dict;
        boolean numSuffixFrequency;
        boolean filterPlayer;
        boolean binning;
        boolean pairXY;
        TokenizeOptions.ArrayTokens arrayTokens;
        boolean prune;

        void start(TokenBag bag, TokenizeOptions options) {
            this.bag = bag;
            this.dict = bag.dictionary();
            this.numSuffixFrequency = options.numSuffixFrequency();
            this.filterPlayer = options.filterPlayer();
            this.binning = options.binning();
            this.pairXY = options.pairXY();
            this.arrayTokens = options.arrayTokens();
            this.prune = dict.pruning();
        }

        /** True when some whitelisted token can still be produced from the path {@code buf[0..len)}. */
        private boolean live(int len) {
            return !prune || len == 0 || dict.live(hashAt[len]);
        }

        /**
         * True when the completed token may still be in the whitelist. The bitmap holds every whitelisted token's
         * hash, so when it says no, interning the token would only insert it and return DROPPED - the probe, the
         * String and the insert all buy nothing. A false positive costs exactly what the call cost before.
         */
        private boolean liveToken(long hash) {
            return !prune || dict.live(hash);
        }

        /** Moves the cursor to {@code len} and restores the running hash at that position. */
        private void seek(int prefixLen) {
            len = prefixLen;
            hash = hashAt[prefixLen];
        }

        void tokenize(JsonElement el, int prefixLen, boolean outer) {
            seek(prefixLen);
            if (el == null || el.isJsonNull()) {
                emitValue(prefixLen);
                return;
            }
            if (el.isJsonArray()) {
                tokenizeArray(el.getAsJsonArray(), prefixLen, outer);
            } else if (el.isJsonObject()) {
                tokenizeObject(el.getAsJsonObject(), prefixLen, outer);
            } else {
                emitPrimitiveValue(prefixLen, el.getAsJsonPrimitive());
            }
        }

        private void tokenizeArray(JsonArray arr, int prefixLen, boolean outer) {
            int n = arr.size();
            boolean outerUnindexed = arrayTokens == TokenizeOptions.ArrayTokens.OUTER_UNINDEXED && outer;
            boolean emitOrdered = !outerUnindexed && arrayTokens != TokenizeOptions.ArrayTokens.UNINDEXED;
            boolean emitUnordered = arrayTokens != TokenizeOptions.ArrayTokens.INDEXED;
            // The unordered emission depends only on the array's own path, so it is tested once for the whole array
            // instead of once per element.
            boolean unorderedLive = emitUnordered && live(prefixLen);
            for (int i = 0; i < n; i++) {
                JsonElement item = arr.get(i);
                if (isAtomic(item)) {
                    if (emitOrdered) {
                        seek(prefixLen);
                        append('[');
                        appendInt(i);
                        append(']');
                        if (live(len)) {
                            int frequency = item == null || item.isJsonNull()
                                    ? emittedNull(len)
                                    : emitPrimitiveValueAndFrequency(len, item.getAsJsonPrimitive());
                            if (numSuffixFrequency && frequency > 0) bag.add(dict.idOf(buf, len, hashAt[len]), frequency);
                        }
                    }
                    if (unorderedLive) {
                        seek(prefixLen);
                        int frequency = item == null || item.isJsonNull()
                                ? emittedNull(prefixLen)
                                : emitPrimitiveValueAndFrequency(prefixLen, item.getAsJsonPrimitive());
                        if (numSuffixFrequency && frequency > 0) bag.add(dict.idOf(buf, prefixLen, hashAt[prefixLen]), frequency);
                    }
                } else {
                    if (emitOrdered) {
                        seek(prefixLen);
                        append('[');
                        appendInt(i);
                        append(']');
                        if (live(len)) tokenize(item, len, false);
                    }
                    if (unorderedLive) {
                        tokenize(item, prefixLen, false);
                    }
                }
            }
            seek(prefixLen);
        }

        private void tokenizeObject(JsonObject obj, int prefixLen, boolean outer) {
            if (filterPlayer && obj.has("player")) {
                JsonElement p = obj.get("player");
                if (p.isJsonPrimitive() && p.getAsInt() > 0) {
                    seek(prefixLen);
                    return;
                }
            }
            int pairX = -99, pairY = -99;
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                String key = e.getKey();
                JsonElement value = e.getValue();
                seek(prefixLen);
                append('.');
                append(key);
                int keyLen = len;
                if (isAtomic(value)) {
                    JsonElement v = value;
                    if (binning && ("x".equals(key) || "y".equals(key))) {
                        double dv = v.getAsDouble();
                        v = new JsonPrimitive(((int) Math.floor(dv / 2)) * 2);
                    }
                    if ("x".equals(key)) {
                        pairX = v.getAsInt();
                        if (pairXY) continue;
                    }
                    if ("y".equals(key)) {
                        pairY = v.getAsInt();
                        if (pairXY) continue;
                    }
                    if (!live(keyLen)) continue;          // no whitelisted token can extend this path
                    if (v == null || v.isJsonNull()) {
                        emittedNull(keyLen);
                    } else {
                        int frequency = emitPrimitiveValueAndFrequency(keyLen, v.getAsJsonPrimitive());
                        if (numSuffixFrequency && frequency > 0) bag.add(dict.idOf(buf, keyLen, hashAt[keyLen]), frequency);
                    }
                } else {
                    if (live(keyLen)) tokenize(value, keyLen, outer);
                }
            }
            if (pairXY && pairX >= 0) {
                seek(prefixLen);
                append(".x.");
                appendInt(pairX);
                append(".y.");
                appendInt(pairY);
                if (liveToken(hash)) bag.add(dict.idOf(buf, len, hash), 1);
            }
            seek(prefixLen);
        }

        /** Adds {@code buf[0..prefixLen) + ".null"}. */
        private void emitValue(int prefixLen) {
            seek(prefixLen);
            append('.');
            append("null");
            if (liveToken(hash)) bag.add(dict.idOf(buf, len, hash), 1);
            seek(prefixLen);
        }

        /** Adds {@code buf[0..prefixLen) + "." + value} for a string, number or boolean primitive. */
        private void emitPrimitiveValue(int prefixLen, JsonPrimitive value) {
            seek(prefixLen);
            append('.');
            if (value.isString()) {
                append(value.getAsString());
            } else if (value.isNumber()) {
                Number number = value.getAsNumber();
                if (number instanceof Integer || number instanceof Long || number instanceof Short || number instanceof Byte) {
                    appendLong(number.longValue());
                } else {
                    append(number.toString());     // Double/Float/BigDecimal: keep their own textual form
                }
            } else if (value.isBoolean()) {
                append(value.getAsBoolean() ? "true" : "false");
            } else {
                append(value.toString());
            }
            if (liveToken(hash)) bag.add(dict.idOf(buf, len, hash), 1);
            seek(prefixLen);
        }

        /**
         * Adds {@code buf[0..prefixLen) + "." + value} and returns the numeric-frequency count the value contributes,
         * or 0 when it contributes none. The count comes from the {@link Number} the value already holds, where it used
         * to be derived in a second pass over the same {@link JsonElement}. Turning the whole numeric-frequency feature
         * off measured 17-37% of `evaluateState` on the three games that emit many integers against about 1% on the
         * other three, so classifying every atomic value twice was worth removing.
         */
        private int emitPrimitiveValueAndFrequency(int prefixLen, JsonPrimitive value) {
            seek(prefixLen);
            append('.');
            int frequency = 0;
            if (value.isString()) {
                append(value.getAsString());
            } else if (value.isNumber()) {
                Number number = value.getAsNumber();
                if (number instanceof Integer || number instanceof Long || number instanceof Short || number instanceof Byte) {
                    long v = number.longValue();
                    appendLong(v);
                    if (v > 0) frequency = number.intValue();      // the count truncates, exactly as JsonPrimitive.getAsInt()
                } else {
                    append(number.toString());     // Double/Float/BigDecimal: keep their own textual form
                    double d = number.doubleValue();
                    if (d > 0 && d == Math.rint(d)) frequency = number.intValue();
                }
                if (frequency <= 0) frequency = 0;
            } else if (value.isBoolean()) {
                append(value.getAsBoolean() ? "true" : "false");
            } else {
                append(value.toString());
            }
            if (liveToken(hash)) bag.add(dict.idOf(buf, len, hash), 1);
            seek(prefixLen);
            return frequency;
        }

        /** Emits the {@code .null} token for a null value; never contributes a numeric frequency. */
        private int emittedNull(int prefixLen) {
            emitValue(prefixLen);
            return 0;
        }

        void append(char c) {
            if (len == buf.length) grow(len + 1);
            buf[len] = c;
            hash = (hash ^ c) * 0x100000001b3L;
            hashAt[len + 1] = hash;
            len++;
        }

        void append(String s) {
            int n = s.length();
            if (len + n > buf.length) grow(len + n);
            s.getChars(0, n, buf, len);
            long h = hash;
            for (int i = 0; i < n; i++) h = (h ^ buf[len + i]) * 0x100000001b3L;
            hash = h;
            hashAt[len + n] = h;
            len += n;
        }

        void appendInt(int v) {
            appendDigits(v);
        }

        void appendLong(long v) {
            appendDigits(v);
        }

        /** Writes a whole number digit by digit; works in long so that MIN_VALUE cannot overflow on negation. */
        private void appendDigits(long v) {
            if (len + 20 > buf.length) grow(len + 20);
            if (v == Long.MIN_VALUE) {          // the one value where -v overflows
                append("-9223372036854775808");
                return;
            }
            if (v < 0) {
                append('-');
                v = -v;
            }
            if (v < 10) {
                append((char) ('0' + v));
                return;
            }
            int start = len;
            long h = hash;
            int digits = 0;
            while (v > 0) {
                buf[len + digits] = (char) ('0' + (int) (v % 10));
                digits++;
                v /= 10;
            }
            for (int i = 0; i < digits / 2; i++) {
                char tmp = buf[start + i];
                buf[start + i] = buf[start + digits - 1 - i];
                buf[start + digits - 1 - i] = tmp;
            }
            for (int i = 0; i < digits; i++) h = (h ^ buf[start + i]) * 0x100000001b3L;
            hash = h;
            hashAt[start + digits] = h;
            len += digits;
        }

        private void grow(int min) {
            int newLen = Math.max(min, buf.length * 2);
            buf = Arrays.copyOf(buf, newLen);
            hashAt = Arrays.copyOf(hashAt, newLen + 1);
        }
    }

    private static boolean isAtomic(JsonElement el) {
        return el == null || el.isJsonNull() || el.isJsonPrimitive();
    }

    // ------------------------------------------------------------------ map utilities

    private static boolean isValidToken(String token, Set<String> filterSet, boolean whitelist) {
        if (token == null) return false;
        if (filterSet == null || filterSet.isEmpty()) return true;
        if (!whitelist) {   // Blacklist filtering
            // TODO MAKE THIS BLACKLIST FILTER WITH REGEX INSTEAD (as to also include substrings filtering)
            return !filterSet.contains(token);
        }
        else {  // Whitelist filtering
            return filterSet.contains(token);
        }
    }

    public static void addToken(Map<String, Integer> map, String token) {
        if (token == null) return;
        Integer v = map.get(token);
        map.put(token, v == null ? 1 : v + 1);
    }

    // With filterList
    public static void addToken(Map<String, Integer> map, String token, Set<String> filterSet, boolean whitelist) {
        if (!isValidToken(token, filterSet, whitelist)) return;
        Integer v = map.get(token);
        map.put(token, v == null ? 1 : v + 1);
    }

    public static void merge(Map<String, Integer> dest, Map<String, Integer> src) {
        if (dest instanceof TokenBag destBag && src instanceof TokenBag srcBag && destBag.dictionary() == srcBag.dictionary()) {
            destBag.addAll(srcBag);
            return;
        }
        for (Map.Entry<String, Integer> e : src.entrySet()) {
            dest.merge(e.getKey(), e.getValue(), Integer::sum);
        }
    }

    public static void filter(Map<String, Integer> freq, Set<String> filterSet, boolean whitelist) {
        if (filterSet == null || filterSet.isEmpty()) return;
        if (whitelist) {
            freq.keySet().retainAll(filterSet);
        } else {
            filterSet.forEach(freq.keySet()::remove);
        }
    }

    /**
     * Loads n_prototypes of type Map<String, Integer> from JSON files.
     * Files are expected to be named "prototype{i}.json" where i ranges from 0 to n_prototypes-1.
     *
     * @param path         - the directory path containing the prototype JSON files
     * @param n_prototypes - the number of prototypes to load
     * @return a list of Map<String, Integer> loaded from the JSON files
     */
    public static List<Map<String, Integer>> loadPrototypes(String path, int n_prototypes, boolean full) {
        List<Map<String, Integer>> prototypes = new ArrayList<>();
        Gson gson = new Gson();
        Type mapType = new TypeToken<Map<String, Integer>>() {}.getType();
        String fullString = full ? "full_" : "";
        for (int i = 0; i < n_prototypes; i++) {
            String filePath = path + "/" + fullString + "prototype" + i + ".json";
            try (FileReader reader = new FileReader(filePath)) {
                Map<String, Integer> prototype = gson.fromJson(reader, mapType);
                if (prototype != null) {
                    prototypes.add(prototype);
                } else {
                    System.err.println("Warning: prototype" + i + ".json was empty or invalid");
                    prototypes.add(new HashMap<>());
                }
            } catch (IOException e) {
                System.err.println("Error loading prototype" + i + ".json: " + e.getMessage());
                prototypes.add(new HashMap<>());
            }
        }
        return prototypes;
    }

    /**
     * Loads a list of strings from a JSON file.
     * The JSON file should contain an array of strings, e.g., ["item1", "item2", "item3"]
     *
     * @param filePath - the path to the JSON file
     * @return a list of strings loaded from the JSON file, or an empty list if loading fails
     */
    public static List<String> loadStringList(String filePath) {
        Type listType = new TypeToken<List<String>>() {}.getType();
        try (FileReader reader = new FileReader(filePath)) {
            List<String> result = gson.fromJson(reader, listType);
            return result != null ? result : new ArrayList<>();
        } catch (IOException e) {
            System.err.println("Error loading string list from " + filePath + ": " + e.getMessage());
            return new ArrayList<>();
        }
    }
}
