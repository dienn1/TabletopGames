package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks a frozen feature list against the seat prototypes it is meant to be used with.
 * <p>
 * The selection report records the matrix and token files its token names came from, so a list is only valid
 * when both hashes still match those files and every token appears in at least one
 * {@code prototypes/full_prototype<i>.json} file. A token outside the prototypes cannot score at
 * runtime, so the validator fails on the whole list and names every unknown token in one exception; it never
 * writes a filtered list.
 */
public final class JSONBagFeatureListValidator {

    private static final String PROTOTYPES_DIR = "prototypes";
    private static final String UNKNOWN_PREFIX = "Feature list contains tokens absent from every prototype: ";

    private JSONBagFeatureListValidator() {
    }

    public static void main(String[] args) {
        if (args.length != 3)
            throw new IllegalArgumentException(
                    "usage: JSONBagFeatureListValidator <game-dir> <features.json> <report.json>");
        validate(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
    }

    /**
     * @throws IllegalArgumentException when the feature list is malformed, the report is incomplete or stale, a
     *                                  prototype is missing, or the list names a token no prototype contains
     */
    public static void validate(Path gameDir, Path featuresFile, Path reportFile) {
        JsonObject report = JSONBagTrajectoryCorpus.readObject(reportFile);

        // The report's required fields are checked before any prototype is read, so an incomplete report fails
        // with the field name rather than with a prototype symptom.
        String mode = requireString(report, "mode", reportFile);
        if (!"full".equals(mode) && !"seg4".equals(mode))
            throw new IllegalArgumentException("Selection report field 'mode' must be 'full' or 'seg4', got '"
                    + mode + "': " + reportFile);
        int nPlayers = requirePlayerCount(report, reportFile);
        Path matrixPath = resolveReportPath(report, "matrixPath", reportFile);
        Path tokensPath = resolveReportPath(report, "tokensPath", reportFile);
        String matrixSha256 = requireString(report, "matrixSha256", reportFile);
        String tokensSha256 = requireString(report, "tokensSha256", reportFile);

        verifyMatrixMetaMode(matrixPath, mode);
        List<String> tokens = readFeatureList(featuresFile);

        verifyHash("matrixSha256", matrixPath, matrixSha256, reportFile);
        verifyHash("tokensSha256", tokensPath, tokensSha256, reportFile);

        Set<String> prototypeTokens = readPrototypeTokens(gameDir, nPlayers);

        List<String> unknown = new ArrayList<>();
        for (String token : tokens)
            if (!prototypeTokens.contains(token))
                unknown.add(token);
        if (!unknown.isEmpty())
            throw new IllegalArgumentException(UNKNOWN_PREFIX + unknown);
    }

    private static List<String> readFeatureList(Path featuresFile) {
        JsonArray array;
        try {
            JsonElement parsed = JsonParser.parseString(
                    Files.readString(featuresFile, StandardCharsets.UTF_8));
            if (!parsed.isJsonArray())
                throw new IllegalArgumentException("Feature list must be a JSON array: " + featuresFile);
            array = parsed.getAsJsonArray();
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid feature list JSON: " + featuresFile, e);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read feature list " + featuresFile, e);
        }

        if (array.isEmpty())
            throw new IllegalArgumentException("Feature list is empty: " + featuresFile);

        List<String> tokens = new ArrayList<>(array.size());
        Set<String> seen = new LinkedHashSet<>();
        for (int index = 0; index < array.size(); index++) {
            JsonElement element = array.get(index);
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Feature list entry " + index
                        + " is not a string in " + featuresFile);
            String token = element.getAsString();
            if (token.isBlank())
                throw new IllegalArgumentException("Feature list entry " + index
                        + " is blank in " + featuresFile);
            if (!seen.add(token))
                throw new IllegalArgumentException("Feature list contains duplicate token '" + token
                        + "' at entry " + index + " of " + featuresFile);
            tokens.add(token);
        }
        return tokens;
    }

    private static Set<String> readPrototypeTokens(Path gameDir, int nPlayers) {
        Set<String> tokens = new TreeSet<>();
        for (int seat = 0; seat < nPlayers; seat++) {
            Path prototype = gameDir.resolve(PROTOTYPES_DIR).resolve("full_prototype" + seat + ".json");
            if (!Files.isRegularFile(prototype))
                throw new IllegalArgumentException("Missing prototype " + prototype
                        + " for seat " + seat + " of " + nPlayers);
            JsonObject counts = JSONBagTrajectoryCorpus.readObject(prototype);
            tokens.addAll(counts.keySet());
        }
        if (tokens.isEmpty())
            throw new IllegalArgumentException("Prototypes for " + nPlayers
                    + " players under " + gameDir.resolve(PROTOTYPES_DIR) + " contain no tokens");
        return tokens;
    }

    private static void verifyHash(String field, Path path, String expected, Path reportFile) {
        if (!Files.isRegularFile(path))
            throw new IllegalArgumentException("Selection report " + field + " points at missing file " + path);
        String actual = PipelineJson.sha256(path);
        if (!actual.equalsIgnoreCase(expected))
            throw new IllegalArgumentException("selection report " + field + " is stale for " + path
                    + ": report records " + expected + " but the file hashes to " + actual);
    }

    private static Path resolveReportPath(JsonObject report, String field, Path reportFile) {
        String value = requireString(report, field, reportFile);
        if (value.isBlank())
            throw new IllegalArgumentException("Selection report field '" + field + "' is blank: " + reportFile);
        Path path;
        try {
            path = Path.of(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Selection report field '" + field
                    + "' is not a valid path: " + value, e);
        }
        if (!path.isAbsolute()) {
            Path parent = reportFile.toAbsolutePath().getParent();
            if (parent == null)
                throw new IllegalArgumentException("Selection report " + reportFile + " has no parent directory"
                        + " to resolve '" + field + "' against");
            path = parent.resolve(path);
        }
        return path;
    }

    private static void verifyMatrixMetaMode(Path matrixPath, String mode) {
        Path matrixDir = matrixPath.getParent();
        if (matrixDir == null)
            throw new IllegalArgumentException("Selection report matrixPath " + matrixPath
                    + " has no parent directory to hold matrix-meta.json");
        Path metaPath = matrixDir.resolve("matrix-meta.json");
        if (!Files.isRegularFile(metaPath))
            throw new IllegalArgumentException("Missing matrix metadata next to the report's matrixPath: "
                    + metaPath);
        JsonObject meta = JSONBagTrajectoryCorpus.readObject(metaPath);
        JsonElement metaMode = meta.get("mode");
        if (metaMode == null || metaMode.isJsonNull() || !metaMode.isJsonPrimitive()
                || !metaMode.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("matrix-meta.json is missing a string 'mode': " + metaPath);
        if (!mode.equals(metaMode.getAsString()))
            throw new IllegalArgumentException("selection report mode '" + mode
                    + "' does not match matrix-meta.json mode '" + metaMode.getAsString() + "': " + metaPath);
    }

    private static int requirePlayerCount(JsonObject report, Path reportFile) {
        JsonElement element = report.get("nPlayers");
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Selection report is missing required field 'nPlayers': "
                    + reportFile);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Selection report field 'nPlayers' is not a number: " + reportFile);
        int nPlayers;
        try {
            nPlayers = new BigDecimal(element.getAsString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Selection report field 'nPlayers' is not an integer: "
                    + reportFile, e);
        }
        if (nPlayers < 1)
            throw new IllegalArgumentException("Selection report field 'nPlayers' must be at least 1, got "
                    + nPlayers + ": " + reportFile);
        return nPlayers;
    }

    private static String requireString(JsonObject report, String field, Path reportFile) {
        JsonElement element = report.get(field);
        if (element == null || element.isJsonNull())
            throw new IllegalArgumentException("Selection report is missing required field '" + field + "': "
                    + reportFile);
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Selection report field '" + field + "' is not a string: "
                    + reportFile);
        String value = element.getAsString();
        if (value.isBlank())
            throw new IllegalArgumentException("Selection report field '" + field + "' is blank: " + reportFile);
        return value;
    }
}
