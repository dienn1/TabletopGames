package evaluation.jsonBag;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Small file and provenance helpers shared by the JSON-Bag pipeline.
 */
public final class PipelineJson {

    public static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    /**
     * Same shape as {@link #COMPACT}, but keeps explicit JSON nulls. Only the trajectory header uses this:
     * its frozen contract carries {@code code.jarSha256} as null when no jar exists, while state records must
     * stay free of null padding.
     */
    public static final Gson COMPACT_NULLS = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    public static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private PipelineJson() {
    }

    /**
     * SHA-256 of the raw file bytes, as lowercase hex.
     */
    public static String sha256(Path path) {
        try (InputStream in = Files.newInputStream(path);
             DigestInputStream digest = new DigestInputStream(in, messageDigest())) {
            byte[] buffer = new byte[8192];
            while (digest.read(buffer) != -1) {
                // DigestInputStream updates the digest as bytes are consumed.
            }
            return HexFormat.of().formatHex(digest.getMessageDigest().digest());
        } catch (IOException e) {
            throw new IllegalStateException("Could not compute SHA-256 of " + path, e);
        }
    }

    /**
     * SHA-256 of the UTF-8 bytes of {@code value}, as lowercase hex.
     */
    public static String sha256Hex(String value) {
        MessageDigest digest = messageDigest();
        return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * Full commit hash of the repository containing the current working directory.
     */
    public static String gitCommit() {
        try {
            Process process = new ProcessBuilder("git", "rev-parse", "HEAD").start();
            byte[] stdout = process.getInputStream().readAllBytes();
            byte[] stderr = process.getErrorStream().readAllBytes();
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("git rev-parse HEAD failed with exit " + exit + ": "
                        + new String(stderr, StandardCharsets.UTF_8).trim());
            }
            return new String(stdout, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new IllegalStateException("Could not run git rev-parse HEAD", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running git rev-parse HEAD", e);
        }
    }

    /**
     * SHA-256 of a jar file, or null when the path is not a regular file.
     */
    public static String jarSha256(Path jar) {
        if (jar == null || !Files.isRegularFile(jar))
            return null;
        return sha256(jar);
    }

    /**
     * Reads a UTF-8 JSONL file, one object per non-blank line. A file whose name ends in {@code .gz}
     * is read through {@link GZIPInputStream}; plain files are read unchanged. Both paths decode with
     * a strict UTF-8 decoder (malformed bytes raise an error, never U+FFFD substitutions).
     */
    public static List<JsonObject> readJsonLines(Path path) {
        try (BufferedReader reader = openJsonLinesReader(path)) {
            List<JsonObject> result = new ArrayList<>();
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank())
                    continue;
                result.add(parseLine(path, line, lineNumber));
            }
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("Could not read JSONL file " + path, e);
        }
    }

    /**
     * Opens a buffered UTF-8 line reader for a JSONL file, gzip-inflating it when the name ends in
     * {@code .gz}. Both plain and gzip paths decode strictly (malformed bytes raise an IOException such as
     * {@link java.nio.charset.MalformedInputException}, never U+FFFD substitutions). If the gzip header is
     * invalid the already-opened file stream is closed before the error is rethrown.
     */
    static BufferedReader openJsonLinesReader(Path path) throws IOException {
        if (path.getFileName().toString().endsWith(".gz")) {
            BufferedInputStream raw = new BufferedInputStream(Files.newInputStream(path));
            GZIPInputStream gzip;
            try {
                gzip = new GZIPInputStream(raw);
            } catch (IOException e) {
                raw.close();
                throw e;
            }
            return new BufferedReader(new InputStreamReader(gzip, StandardCharsets.UTF_8.newDecoder()));
        }
        return Files.newBufferedReader(path, StandardCharsets.UTF_8);
    }

    private static JsonObject parseLine(Path path, String line, int lineNumber) {
        try {
            return JsonParser.parseString(line).getAsJsonObject();
        } catch (JsonSyntaxException e) {
            throw new IllegalArgumentException("Invalid JSON on physical line " + lineNumber
                    + " of " + path, e);
        }
    }

    /**
     * Writes JSON as UTF-8 through a sibling {@code .tmp} file and an atomic move.
     */
    public static void writeAtomic(Path path, JsonElement value) {
        Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            if (path.getParent() != null)
                Files.createDirectories(path.getParent());
            Files.writeString(tmp, COMPACT.toJson(value), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The original failure is the useful one.
            }
            throw new IllegalStateException("Could not atomically write " + path, e);
        }
    }

    /**
     * Current time as a UTC ISO-8601 timestamp with second precision, e.g. {@code 2026-11-27T00:00:00Z}.
     */
    public static String utcNow() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static MessageDigest messageDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
