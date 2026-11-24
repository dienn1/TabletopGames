package players.jsonBagPlayers;

import java.util.Objects;
import java.util.Set;

/**
 * Options for one {@link Tokenizer} pass.
 * <p>
 * The array mode replaces the old, overlapping {@code ordered} and {@code mode} parameters. It is the only
 * choice that controls array tokenisation; the remaining fields mirror the tokeniser's numeric-frequency,
 * player-filtering, binning, pairing and token-filter options.
 *
 * @param prefix             text prepended to every generated token
 * @param arrayTokens        how array positions are emitted
 * @param numSuffixFrequency whether positive integers also contribute their bare key as a frequency
 * @param filterPlayer       whether to skip objects whose {@code player} field is greater than zero
 * @param binning            whether to bucket numeric {@code x}/{@code y} values into multiples of two
 * @param pairXY             whether to combine {@code x}/{@code y} into one token
 * @param filterSet          whitelist or blacklist token set; null or empty means no filtering
 * @param whitelist          true for whitelist filtering, false for blacklist filtering
 */
public record TokenizeOptions(
        String prefix,
        ArrayTokens arrayTokens,
        boolean numSuffixFrequency,
        boolean filterPlayer,
        boolean binning,
        boolean pairXY,
        Set<String> filterSet,
        boolean whitelist) {

    /**
     * How array positions are represented in token paths.
     */
    public enum ArrayTokens {
        /** Emit indexed ({@code [i]}) and unindexed tokens at every array level. */
        BOTH,
        /** Emit only indexed ({@code [i]}) tokens at every array level. */
        INDEXED,
        /** Emit only unindexed tokens at every array level. */
        UNINDEXED,
        /**
         * Omit indices at the outermost array level(s), then behave as {@link #BOTH} below.
         * This is the legacy {@code ordered=false, mode=both} behaviour, useful when the
         * outer list itself carries no meaningful ordering.
         */
        OUTER_UNINDEXED
    }

    /**
     * The normal in-game configuration: both indexed and unindexed tokens, numeric frequency on, no filter.
     */
    public static final TokenizeOptions DEFAULT =
            new TokenizeOptions("", ArrayTokens.BOTH, true, false, false, false, Set.of(), false);

    public TokenizeOptions {
        prefix = Objects.requireNonNull(prefix, "prefix");
        arrayTokens = Objects.requireNonNull(arrayTokens, "arrayTokens");
        filterSet = filterSet == null ? Set.of() : Set.copyOf(filterSet);
    }
}
