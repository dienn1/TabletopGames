package evaluation.jsonBag;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Test helper: reads the records flushed so far from an open gzip trajectory part. The part has the fixed
 * 10-byte gzip header and sync-flushed raw deflate blocks, but no trailer yet, so a {@link
 * java.util.zip.GZIPInputStream} cannot deliver the last flushed records; raw deflate inflation can.
 */
final class FlushedTrajectoryPart {

    private FlushedTrajectoryPart() {
    }

    static List<JsonObject> records(Path path) {
        byte[] file;
        try {
            file = Files.readAllBytes(path);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read trajectory part " + path, e);
        }
        // GZIPOutputStream writes a fixed 10-byte header (no name or extra field) before any deflate data.
        if (file.length <= 10)
            return List.of();
        Inflater inflater = new Inflater(true);
        inflater.setInput(file, 10, file.length - 10);
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary())
                        break;
                } else {
                    text.write(buffer, 0, n);
                }
            }
        } catch (DataFormatException e) {
            throw new IllegalStateException("Could not inflate trajectory part " + path, e);
        } finally {
            inflater.end();
        }
        List<JsonObject> result = new ArrayList<>();
        for (String line : new String(text.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
            if (!line.isBlank())
                result.add(JsonParser.parseString(line).getAsJsonObject());
        }
        return result;
    }
}
