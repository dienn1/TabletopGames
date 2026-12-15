package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import players.jsonBagPlayers.TokenizeOptions;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict reader for {@code jsonbag-trajectory/1} JSONL files, plain ({@code .jsonl}) or gzip-compressed
 * ({@code .jsonl.gz}).
 * <p>
 * A valid file is a header, the initial {@code ABOUT_TO_START} state, one or more {@code TURN_OVER} states,
 * a single terminal {@code GAME_OVER} state and a footer. Anything else is rejected; incomplete trajectories
 * are never silently repaired.
 */
public final class TrajectoryJsonlReader {

    public static final String FORMAT = "jsonbag-trajectory/1";
    private static final String HEADER = "header";
    private static final String STATE = "state";
    private static final String FOOTER = "footer";
    private static final Set<String> EVENTS = Set.of("ABOUT_TO_START", "TURN_OVER", "GAME_OVER");
    private static final Pattern COMMIT_PATTERN = Pattern.compile("[0-9a-f]{40}");

    private TrajectoryJsonlReader() {
    }

    public record Header(JsonObject raw, String trajectoryId, String campaign, String game, long seed,
                         int ordinal, int nPlayers, JsonObject tokenizer, String descriptor,
                         String descriptorSha256, String commit, String jarSha256) {
    }

    public record State(int step, String event, int tick, int round, int turn, int player, JsonElement state) {
    }

    public record Footer(int stateCount, int roundCount, List<String> results, List<Double> scores) {
    }

    public record Trajectory(Path path, Header header, List<State> states, Footer footer) {
    }

    public static Trajectory read(Path path) {
        String fileName = trajectoryFileName(path);

        List<JsonObject> records = PipelineJson.readJsonLines(path);
        if (records.isEmpty())
            throw new IllegalArgumentException("Trajectory has no records; missing footer: " + fileName);

        if (!HEADER.equals(recordType(records.get(0))))
            throw new IllegalArgumentException("Trajectory first record must be the header: " + fileName);
        if (!FOOTER.equals(recordType(records.get(records.size() - 1))))
            throw new IllegalArgumentException("Trajectory is missing its footer: " + fileName);

        for (int i = 1; i < records.size() - 1; i++) {
            String type = recordType(records.get(i));
            if (HEADER.equals(type))
                throw new IllegalArgumentException("Trajectory must contain exactly one header");
            if (FOOTER.equals(type))
                throw new IllegalArgumentException("Trajectory must contain exactly one footer, as its last record");
            if (!STATE.equals(type))
                throw new IllegalArgumentException("Unexpected trajectory record type '" + type + "' at line " + (i + 1));
        }

        Header header = parseHeader(records.get(0));
        requireStem(fileName, header);

        List<State> states = new ArrayList<>();
        for (int i = 1; i < records.size() - 1; i++)
            states.add(parseState(records.get(i), i + 1));

        validateSequence(states);
        Footer footer = parseFooter(records.get(records.size() - 1));

        if (footer.stateCount() != states.size())
            throw new IllegalArgumentException("Trajectory footer stateCount " + footer.stateCount()
                    + " does not match " + states.size() + " state records");
        if (footer.results().size() != header.nPlayers())
            throw new IllegalArgumentException("Trajectory footer results length " + footer.results().size()
                    + " does not match nPlayers " + header.nPlayers());
        if (footer.scores().size() != header.nPlayers())
            throw new IllegalArgumentException("Trajectory footer scores length " + footer.scores().size()
                    + " does not match nPlayers " + header.nPlayers());

        return new Trajectory(path, header, List.copyOf(states), footer);
    }

    /**
     * Reads only the header record of a trajectory file, with the same filename and header validation
     * as {@link #read(Path)}. Used by the bag reuse check, which must not parse the whole trajectory.
     */
    public static Header readHeader(Path path) {
        String fileName = trajectoryFileName(path);
        try (BufferedReader reader = openReader(path)) {
            String line;
            do {
                line = reader.readLine();
            } while (line != null && line.isBlank());
            if (line == null)
                throw new IllegalArgumentException("Trajectory has no records; missing footer: " + fileName);
            JsonObject record = parseLine(line, path, "header line");
            if (!HEADER.equals(recordType(record)))
                throw new IllegalArgumentException("Trajectory first record must be the header: " + fileName);
            Header header = parseHeader(record);
            requireStem(fileName, header);
            return header;
        } catch (IOException e) {
            throw new IllegalStateException("Could not read header of " + path, e);
        }
    }

    /**
     * Reads only the footer record (the last non-blank line) of a trajectory file, with the same
     * validation as {@link #read(Path)}. Used by the bag reuse check. For a gzip file the stream is
     * inflated once from start to end because gzip cannot be read backwards.
     */
    public static Footer readFooter(Path path) {
        String fileName = trajectoryFileName(path);
        String line = gzipFile(path) ? lastNonBlankLineGzip(path) : lastNonBlankLine(path);
        if (line == null)
            throw new IllegalArgumentException("Trajectory has no records; missing footer: " + fileName);
        JsonObject record = parseLine(line, path, "footer line");
        if (!FOOTER.equals(recordType(record)))
            throw new IllegalArgumentException("Trajectory is missing its footer: " + fileName);
        return parseFooter(record);
    }

    private static boolean gzipFile(Path path) {
        return path.getFileName().toString().endsWith(".jsonl.gz");
    }

    private static BufferedReader openReader(Path path) throws IOException {
        return PipelineJson.openJsonLinesReader(path);
    }

    private static String trajectoryFileName(Path path) {
        String fileName = path.getFileName().toString();
        if (fileName.endsWith(".part"))
            throw new IllegalArgumentException("Refusing to read a partial trajectory (.part): " + fileName);
        if (!fileName.endsWith(".jsonl.gz") && !fileName.endsWith(".jsonl"))
            throw new IllegalArgumentException("Trajectory filename must end with .jsonl (or .jsonl.gz): " + fileName);
        return fileName;
    }

    private static void requireStem(String fileName, Header header) {
        String suffix = fileName.endsWith(".jsonl.gz") ? ".jsonl.gz" : ".jsonl";
        String expectedStem = fileName.substring(0, fileName.length() - suffix.length());
        if (!expectedStem.equals(header.trajectoryId()))
            throw new IllegalArgumentException("Trajectory trajectoryId '" + header.trajectoryId()
                    + "' does not match filename '" + fileName + "'");
    }

    private static JsonObject parseLine(String line, Path path, String where) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(line);
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid JSON in " + where + " of " + path, e);
        }
        if (!parsed.isJsonObject())
            throw new IllegalArgumentException("Trajectory " + where + " must be a JSON object: " + path);
        return parsed.getAsJsonObject();
    }

    /**
     * Last non-blank line of a plain trajectory file, read backwards from the end so a multi-megabyte
     * trajectory costs one small read. The line's bytes are decoded with a strict UTF-8 decoder (malformed
     * bytes are rejected, never replaced). A line that does not fit in the growing window widens the window
     * instead of being cut.
     */
    private static String lastNonBlankLine(Path path) {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            long length = file.length();
            if (length == 0)
                return null;
            long size = Math.min(length, 8192);
            while (true) {
                long start = length - size;
                byte[] buffer = new byte[(int) size];
                file.seek(start);
                file.readFully(buffer);
                int end = buffer.length;
                while (end > 0 && isAsciiWhitespace(buffer[end - 1]))
                    end--;
                if (end > 0) {
                    int newline = end - 1;
                    while (newline >= 0 && buffer[newline] != '\n')
                        newline--;
                    if (newline >= 0 || start == 0) {
                        int lineStart = newline + 1;
                        return decodeUtf8(buffer, lineStart, end - lineStart, path);
                    }
                }
                if (start == 0)
                    return null;
                size = Math.min(length, size * 2);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read footer of " + path, e);
        }
    }

    private static boolean isAsciiWhitespace(byte value) {
        return value == ' ' || value == '\t' || value == '\n' || value == '\r';
    }

    private static String decodeUtf8(byte[] buffer, int offset, int length, Path path) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(buffer, offset, length)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalStateException("Could not read footer of " + path, e);
        }
    }

    /**
     * Last non-blank line of a gzip-compressed trajectory: the stream is inflated once from start to end.
     */
    private static String lastNonBlankLineGzip(Path path) {
        String last = null;
        try (BufferedReader reader = openReader(path)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank())
                    last = line;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not read footer of " + path, e);
        }
        return last;
    }

    private static void validateSequence(List<State> states) {
        if (states.isEmpty())
            throw new IllegalArgumentException("Trajectory has no state records");

        State first = states.get(0);
        if (first.step() != 0 || !"ABOUT_TO_START".equals(first.event()) || first.player() != -1)
            throw new IllegalArgumentException("Trajectory first state must be step 0, ABOUT_TO_START, player -1");

        boolean sawGameOver = false;
        int gameOverCount = 0;
        int turnOverCount = 0;
        Set<String> turnOverKeys = new HashSet<>();

        for (int i = 0; i < states.size(); i++) {
            State state = states.get(i);
            String event = state.event();
            if (!EVENTS.contains(event))
                throw new IllegalArgumentException("Unknown trajectory state event '" + event + "'");

            if (state.step() != i)
                throw new IllegalArgumentException("Trajectory steps must be exactly 0,1,2,...; expected step "
                        + i + " but got " + state.step() + " (event " + event + ")");

            if (i > 0 && "ABOUT_TO_START".equals(event))
                throw new IllegalArgumentException("ABOUT_TO_START is only valid as the first state");

            if ("GAME_OVER".equals(event)) {
                if (sawGameOver)
                    throw new IllegalArgumentException("Trajectory contains multiple GAME_OVER states");
                if (i != states.size() - 1)
                    throw new IllegalArgumentException("GAME_OVER must be the last state before the footer");
                if (state.player() != -1)
                    throw new IllegalArgumentException("GAME_OVER player must be -1, got " + state.player());
                sawGameOver = true;
                gameOverCount++;
                continue;
            }
            if (sawGameOver)
                throw new IllegalArgumentException("Trajectory contains a state after GAME_OVER");

            if ("TURN_OVER".equals(event)) {
                turnOverCount++;
                String key = state.round() + ":" + state.turn();
                if (!turnOverKeys.add(key))
                    throw new IllegalArgumentException("Duplicate TURN_OVER for round/turn " + key);
            }
        }

        if (gameOverCount != 1)
            throw new IllegalArgumentException("Trajectory must contain exactly one GAME_OVER state");
        if (turnOverCount == 0)
            throw new IllegalArgumentException("Trajectory must contain at least one TURN_OVER state");
    }

    private static Header parseHeader(JsonObject header) {
        rejectSplit(header, "header");
        String format = requireString(header, "format");
        if (!FORMAT.equals(format))
            throw new IllegalArgumentException("Unsupported trajectory format '" + format + "', expected " + FORMAT);

        String trajectoryId = requireNonEmptyString(header, "trajectoryId");
        String campaign = requireNonEmptyString(header, "campaign");
        String game = requireNonEmptyString(header, "game");
        requireInt(header, "gameID");
        long seed = requireLong(header, "seed");
        int ordinal = requireInt(header, "ordinal");
        int nPlayers = requireInt(header, "nPlayers");
        if (nPlayers < 1)
            throw new IllegalArgumentException("Header nPlayers must be at least 1");

        JsonObject valueFunction = requireObject(header, "valueFunction");
        String descriptor = requireNonEmptyString(valueFunction, "descriptor");
        String descriptorSha256 = requireNonEmptyString(valueFunction, "sha256");

        JsonArray agents = requireArray(header, "agents");
        if (agents.size() != nPlayers)
            throw new IllegalArgumentException("Header agents length " + agents.size()
                    + " does not match nPlayers " + nPlayers);
        Set<Integer> seats = new HashSet<>();
        for (JsonElement element : agents) {
            if (!element.isJsonObject())
                throw new IllegalArgumentException("Header agents entries must be objects");
            JsonObject agent = element.getAsJsonObject();
            int seat = requireInt(agent, "seat");
            if (seat < 0 || seat >= nPlayers)
                throw new IllegalArgumentException("Header agent seat " + seat + " is outside 0.." + (nPlayers - 1));
            if (!seats.add(seat))
                throw new IllegalArgumentException("Header agent seat " + seat + " is duplicated");
            String agentDescriptor = requireNonEmptyString(agent, "descriptor");
            String agentSha = requireNonEmptyString(agent, "sha256");
            if (!agentDescriptor.equals(descriptor) || !agentSha.equals(descriptorSha256))
                throw new IllegalArgumentException("Header agent seat " + seat
                        + " descriptor/sha256 does not match valueFunction");
        }
        if (seats.size() != nPlayers)
            throw new IllegalArgumentException("Header agents must cover every seat 0.." + (nPlayers - 1));

        String snapshotEvent = requireString(header, "snapshotEvent");
        if (!"TURN_OVER".equals(snapshotEvent))
            throw new IllegalArgumentException("Header snapshotEvent must be TURN_OVER");
        String terminalEvent = requireString(header, "terminalEvent");
        if (!"GAME_OVER".equals(terminalEvent))
            throw new IllegalArgumentException("Header terminalEvent must be GAME_OVER");

        JsonElement includeInitial = header.get("includeInitialState");
        if (includeInitial == null || !includeInitial.isJsonPrimitive()
                || !includeInitial.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("Header includeInitialState must be a boolean");
        if (!includeInitial.getAsBoolean())
            throw new IllegalArgumentException("Header includeInitialState must be true");

        JsonObject tokenizer = requireObject(header, "tokenizer");
        String version = requireString(tokenizer, "version");
        if (!"1".equals(version))
            throw new IllegalArgumentException("Unsupported tokenizer version '" + version + "'");
        JsonObject options = requireObject(tokenizer, "options");
        TokenizeOptions tokenizeOptions = TokenizeOptionsJson.fromJson(options);
        if (!tokenizeOptions.filterSet().isEmpty())
            throw new IllegalArgumentException("Trajectory header tokenizer filterSet must be empty");

        JsonObject code = requireObject(header, "code");
        String commit = requireString(code, "commit");
        if (!COMMIT_PATTERN.matcher(commit).matches())
            throw new IllegalArgumentException("Trajectory code.commit must be 40 lowercase hex characters, got '"
                    + commit + "'");
        String jarSha256 = optionalString(code, "jarSha256");

        String createdAt = requireString(header, "createdAt");
        try {
            Instant.parse(createdAt);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Trajectory header createdAt must be an ISO-8601 instant, got '"
                    + createdAt + "'", e);
        }

        return new Header(header, trajectoryId, campaign, game, seed, ordinal, nPlayers, tokenizer,
                descriptor, descriptorSha256, commit, jarSha256);
    }

    private static State parseState(JsonObject record, int line) {
        rejectSplit(record, "state record at line " + line);
        int step = requireInt(record, "step");
        String event = requireString(record, "event");
        int tick = requireInt(record, "tick");
        int round = requireInt(record, "round");
        int turn = requireInt(record, "turn");
        int player = requireInt(record, "player");
        JsonObject state = requireObject(record, "state");
        return new State(step, event, tick, round, turn, player, state);
    }

    private static Footer parseFooter(JsonObject footer) {
        rejectSplit(footer, "footer");
        int stateCount = requireInt(footer, "stateCount");
        int roundCount = requireInt(footer, "ROUND_COUNT");

        JsonArray resultArray = requireArray(footer, "results");
        List<String> results = new ArrayList<>();
        for (JsonElement element : resultArray) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Footer results must contain strings");
            results.add(element.getAsString());
        }

        JsonArray scoreArray = requireArray(footer, "scores");
        List<Double> scores = new ArrayList<>();
        for (JsonElement element : scoreArray) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("Footer scores must contain numbers");
            scores.add(element.getAsDouble());
        }

        requireString(footer, "completedAt");
        return new Footer(stateCount, roundCount, List.copyOf(results), List.copyOf(scores));
    }

    private static void rejectSplit(JsonObject record, String where) {
        if (record.has("split"))
            throw new IllegalArgumentException("Trajectory " + where + " must not contain a split field");
    }

    private static String recordType(JsonObject record) {
        JsonElement element = record.get("record");
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Trajectory record is missing a string 'record' field");
        return element.getAsString();
    }

    private static JsonElement required(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Missing required trajectory field '" + field + "'");
        return element;
    }

    private static String requireString(JsonObject object, String field) {
        JsonElement element = required(object, field);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be a string");
        return element.getAsString();
    }

    private static String requireNonEmptyString(JsonObject object, String field) {
        String value = requireString(object, field);
        if (value.isEmpty())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must not be empty");
        return value;
    }

    private static String optionalString(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull())
            return null;
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be a string or null");
        return element.getAsString();
    }

    private static int requireInt(JsonObject object, String field) {
        JsonPrimitive primitive = requireNumber(object, field);
        try {
            return decimal(primitive).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be an integer, got "
                    + primitive.getAsString(), e);
        }
    }

    private static long requireLong(JsonObject object, String field) {
        JsonPrimitive primitive = requireNumber(object, field);
        try {
            return decimal(primitive).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be an integer, got "
                    + primitive.getAsString(), e);
        }
    }

    private static JsonPrimitive requireNumber(JsonObject object, String field) {
        JsonElement element = required(object, field);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be a number");
        return element.getAsJsonPrimitive();
    }

    private static BigDecimal decimal(JsonPrimitive primitive) {
        return new BigDecimal(primitive.getAsString());
    }

    private static JsonObject requireObject(JsonObject object, String field) {
        JsonElement element = required(object, field);
        if (!element.isJsonObject())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be an object");
        return element.getAsJsonObject();
    }

    private static JsonArray requireArray(JsonObject object, String field) {
        JsonElement element = required(object, field);
        if (!element.isJsonArray())
            throw new IllegalArgumentException("Trajectory field '" + field + "' must be an array");
        return element.getAsJsonArray();
    }
}
