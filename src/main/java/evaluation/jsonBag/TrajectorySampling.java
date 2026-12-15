package evaluation.jsonBag;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Chooses which states of a trajectory contribute to a JSON-Bag, following the tokenization-frequency
 * strategies of the JSON-Bag VF paper (arXiv 2608.30056 §V):
 * <ul>
 *     <li>{@code full} - every state;</li>
 *     <li>{@code interval} - one state per round: every {@code nPlayers}-th {@code TURN_OVER} state, counted by
 *     ordinal. The state's own {@code turn} field is the game's micro-turn counter, not the player index, so it
 *     cannot identify a round boundary;</li>
 *     <li>{@code random} - each state with probability {@code p = 1 / nPlayers}.</li>
 * </ul>
 * The terminal {@code GAME_OVER} state is always included for the two sparser modes, because a winning
 * prototype built without the final state would not see the outcome the classifier is meant to learn.
 * The initial {@code ABOUT_TO_START} state is included by {@code full} and {@code random} and excluded by
 * {@code interval}: it is not a state "after {@code f} turns".
 * <p>
 * Random sampling is deterministic per trajectory: the RNG is seeded from the trajectory id, so rebuilding
 * the same corpus reproduces the same samples.
 */
public final class TrajectorySampling {

    public enum Mode {
        FULL, INTERVAL, RANDOM
    }

    private TrajectorySampling() {
    }

    /**
     * Parses the sampling mode; an empty value means {@link Mode#FULL}.
     */
    public static Mode parseMode(String value) {
        if (value == null || value.isBlank())
            return Mode.FULL;
        try {
            return Mode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown sampling mode '" + value
                    + "'; expected full, interval or random", e);
        }
    }

    /**
     * Seeds the per-trajectory RNG from the trajectory id, so the sample does not depend on iteration order.
     */
    public static long seedFor(String trajectoryId) {
        if (trajectoryId == null || trajectoryId.isEmpty())
            throw new IllegalArgumentException("trajectoryId is required to seed random sampling");
        String hash = PipelineJson.sha256Hex(trajectoryId);
        return Long.parseUnsignedLong(hash.substring(0, 16), 16);
    }

    /**
     * Marks the states that contribute to the bag. The returned array has one entry per state.
     */
    public static boolean[] select(List<TrajectoryJsonlReader.State> states, int nPlayers, Mode mode, long seed) {
        if (states == null)
            throw new IllegalArgumentException("states must not be null");
        if (nPlayers < 1)
            throw new IllegalArgumentException("nPlayers must be at least 1, got " + nPlayers);
        boolean[] selected = new boolean[states.size()];
        switch (mode) {
            case FULL -> {
                for (int i = 0; i < selected.length; i++)
                    selected[i] = true;
            }
            case INTERVAL -> {
                // Count TURN_OVER states by ordinal: the corpus records AbstractGameState.getTurnCounter(),
                // which several games use as a micro-turn or phase counter rather than the player index, so
                // the state's own turn field cannot identify a round boundary. Every nPlayers-th TURN_OVER is
                // one round of player actions.
                int ordinal = 0;
                for (int i = 0; i < selected.length; i++) {
                    if ("TURN_OVER".equals(states.get(i).event())) {
                        ordinal++;
                        selected[i] = ordinal % nPlayers == 0;
                    }
                }
                requireTerminal(states, selected);
            }
            case RANDOM -> {
                if (states.size() > 0 && states.get(0).event() == null)
                    throw new IllegalArgumentException("state 0 has no event");
                Random rng = new Random(seed);
                double probability = 1.0 / nPlayers;
                for (int i = 0; i < selected.length; i++)
                    selected[i] = rng.nextDouble() < probability;
                requireTerminal(states, selected);
            }
        }
        return selected;
    }

    /**
     * Convenience wrapper: the subset of states that contribute to a bag, preserving order.
     */
    public static List<TrajectoryJsonlReader.State> filter(List<TrajectoryJsonlReader.State> states, int nPlayers,
                                                            Mode mode, String trajectoryId, String seedText) {
        if (mode == null || mode == Mode.FULL)
            return states;
        boolean[] selected = mask(states, nPlayers, mode, trajectoryId, seedText);
        List<TrajectoryJsonlReader.State> result = new java.util.ArrayList<>();
        for (int i = 0; i < states.size(); i++)
            if (selected[i])
                result.add(states.get(i));
        return result;
    }

    /**
     * Index-aligned selection for callers that need the original state positions, such as cumulative segments.
     * A {@code null} or {@link Mode#FULL} mode selects everything.
     */
    public static boolean[] mask(List<TrajectoryJsonlReader.State> states, int nPlayers, Mode mode,
                                 String trajectoryId, String seedText) {
        if (mode == null || mode == Mode.FULL) {
            boolean[] all = new boolean[states.size()];
            java.util.Arrays.fill(all, true);
            return all;
        }
        String key = seedText == null ? trajectoryId : trajectoryId + ":" + seedText;
        return select(states, nPlayers, mode, seedFor(key));
    }

    private static void requireTerminal(List<TrajectoryJsonlReader.State> states, boolean[] selected) {
        for (int i = 0; i < states.size(); i++) {
            if ("GAME_OVER".equals(states.get(i).event()))
                selected[i] = true;
        }
    }

    /**
     * Options shared by the prototype and feature-matrix builders. A {@code null} mode means the builder
     * keeps its historical layout and behaviour.
     */
    public record Options(Mode mode, Path out, Path prototypes, String seedText, Path bags) {

        /** Options without an explicit bags directory; the bags live under {@code <gameDir>/bags[/<mode>]}. */
        public Options(Mode mode, Path out, Path prototypes, String seedText) {
            this(mode, out, prototypes, seedText, null);
        }

        public static Options parse(String[] args, int from) {
            Mode mode = null;
            Path out = null;
            Path prototypes = null;
            String seedText = null;
            Path bags = null;
            for (int i = from; i < args.length; i++) {
                String arg = args[i];
                if (!arg.startsWith("--"))
                    throw new IllegalArgumentException("Unexpected argument '" + arg + "'");
                if (i + 1 >= args.length)
                    throw new IllegalArgumentException("Missing value for " + arg);
                String value = args[++i];
                switch (arg) {
                    case "--sampling" -> mode = parseMode(value);
                    case "--out" -> out = Path.of(value);
                    case "--prototypes" -> prototypes = Path.of(value);
                    case "--seed" -> seedText = value;
                    case "--bags" -> bags = Path.of(value);
                    default -> throw new IllegalArgumentException("Unknown option '" + arg + "'");
                }
            }
            if (mode == null && (out != null || prototypes != null || seedText != null))
                throw new IllegalArgumentException("--out, --prototypes and --seed require --sampling");
            return new Options(mode, out, prototypes, seedText, bags);
        }
    }
}
