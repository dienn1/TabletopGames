package evaluation.jsonBag;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.*;

public class PipelineJsonTest {

    private static final String ABC_NEWLINE_SHA256 =
            "edeaaff3f1774ad2888673770c6d64097e391bc362d7d6fb34982ddf0efd18cb";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path file(String name, String content) throws IOException {
        Path path = temporaryFolder.getRoot().toPath().resolve(name);
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }

    @Test
    public void sha256OfFileUsesRawUtf8Bytes() throws IOException {
        Path path = file("abc.txt", "abc\n");
        assertEquals(ABC_NEWLINE_SHA256, PipelineJson.sha256(path));
    }

    @Test
    public void sha256HexOfStringMatchesUtf8Bytes() {
        assertEquals(ABC_NEWLINE_SHA256, PipelineJson.sha256Hex("abc\n"));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                PipelineJson.sha256Hex("abc"));
    }

    @Test
    public void readJsonLinesReturnsOneObjectPerLine() throws IOException {
        Path path = file("lines.jsonl", "{\"a\":1}\n{\"a\":2}\n{\"b\":{\"c\":3}}\n");
        List<JsonObject> lines = PipelineJson.readJsonLines(path);
        assertEquals(3, lines.size());
        assertEquals(1, lines.get(0).get("a").getAsInt());
        assertEquals(2, lines.get(1).get("a").getAsInt());
        assertEquals(3, lines.get(2).getAsJsonObject("b").get("c").getAsInt());
    }

    @Test
    public void readJsonLinesRejectsMalformedJson() throws IOException {
        Path path = file("bad.jsonl", "{\"a\":1}\n\n{\"a\":\n");

        try {
            PipelineJson.readJsonLines(path);
            fail("Malformed JSONL should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(path.toString()));
            assertTrue(expected.getMessage(), expected.getMessage().contains("line 3"));
        }
    }

    @Test
    public void utcNowIsAnIsoInstantEndingInZ() {
        String now = PipelineJson.utcNow();
        assertTrue("Not an ISO-8601 instant: " + now, now.endsWith("Z"));
        assertNotNull(Instant.parse(now));
    }

    @Test
    public void prettyPrinterEmitsIndentedJsonAndCompactStaysOnOneLine() {
        JsonObject value = JsonParser.parseString("{\"a\":1,\"b\":{\"c\":2}}").getAsJsonObject();

        String pretty = PipelineJson.PRETTY.toJson(value);
        assertTrue(pretty, pretty.contains("\n"));
        assertTrue(pretty, pretty.contains("  \"a\""));
        assertEquals(value, JsonParser.parseString(pretty).getAsJsonObject());

        String compact = PipelineJson.COMPACT.toJson(value);
        assertFalse(compact, compact.contains("\n"));
        assertEquals(value, JsonParser.parseString(compact).getAsJsonObject());
    }

    @Test
    public void writeAtomicCreatesFileAndLeavesNoTmp() throws IOException {
        Path target = temporaryFolder.getRoot().toPath().resolve("out.json");
        JsonObject value = JsonParser.parseString("{\"x\":1}").getAsJsonObject();
        PipelineJson.writeAtomic(target, value);
        assertTrue(Files.isRegularFile(target));
        assertEquals(value, JsonParser.parseString(Files.readString(target, StandardCharsets.UTF_8)).getAsJsonObject());
        assertFalse(Files.exists(target.resolveSibling("out.json.tmp")));
    }

    @Test
    public void writeAtomicReplacesExistingFile() throws IOException {
        Path target = file("out.json", "{\"old\":true}\n");
        JsonObject value = JsonParser.parseString("{\"x\":2}").getAsJsonObject();
        PipelineJson.writeAtomic(target, value);
        assertEquals(value, JsonParser.parseString(Files.readString(target, StandardCharsets.UTF_8)).getAsJsonObject());
        assertFalse(Files.exists(target.resolveSibling("out.json.tmp")));
    }

    @Test
    public void gitCommitReturnsFullLowercaseHashInsideRepository() {
        String commit = PipelineJson.gitCommit();
        assertTrue("Not a 40-character lowercase hex hash: " + commit,
                commit.matches("[0-9a-f]{40}"));
    }

    @Test
    public void jarSha256HashesFilesAndReturnsNullOtherwise() throws IOException {
        Path jar = file("tag.jar", "abc\n");
        assertEquals(ABC_NEWLINE_SHA256, PipelineJson.jarSha256(jar));
        assertNull(PipelineJson.jarSha256(temporaryFolder.getRoot().toPath()));
        assertNull(PipelineJson.jarSha256(temporaryFolder.getRoot().toPath().resolve("missing.jar")));
    }

    @Test
    public void readsGzipTrailerCrcAndIsize() throws IOException {
        byte[] payload = "hello gzip trailer\n".getBytes(StandardCharsets.UTF_8);
        Path path = temporaryFolder.getRoot().toPath().resolve("sample.jsonl.gz");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(path))) {
            out.write(payload);
        }
        CRC32 crc = new CRC32();
        crc.update(payload);

        PipelineJson.GzipTrailer trailer = PipelineJson.readGzipTrailer(path);

        assertEquals(crc.getValue(), trailer.crc32());
        assertEquals((long) payload.length, trailer.isize());
        assertTrue(PipelineJson.isGzip(path));
        assertFalse(PipelineJson.isGzip(Path.of("x.jsonl")));
        assertFalse(PipelineJson.isGzip(Path.of("x.jsonl.gz.part")));
    }

    @Test
    public void gzipTrailerRejectsFilesShorterThanHeaderAndTrailer() throws IOException {
        Path path = file("short.jsonl.gz", "short");

        try {
            PipelineJson.readGzipTrailer(path);
            fail("a file shorter than header plus trailer must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("too short"));
        }
    }
}
