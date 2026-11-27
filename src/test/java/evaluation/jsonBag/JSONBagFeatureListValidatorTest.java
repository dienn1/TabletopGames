package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JSONBagFeatureListValidatorTest {

    private static final String MATRIX_BODY = "%%MatrixMarket matrix coordinate integer general\n2 3 3\n1 1 1\n";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private Path gameDir;
    private Path matrixPath;
    private Path tokensPath;
    private Path featuresFile;
    private Path reportFile;

    @Before
    public void setup() throws IOException {
        gameDir = temporaryFolder.newFolder("game").toPath();
        Path prototypes = gameDir.resolve("prototypes");
        Files.createDirectories(prototypes);
        Files.writeString(prototypes.resolve("full_prototype0.json"), "{\"a\":2,\"b\":1}",
                StandardCharsets.UTF_8);
        Files.writeString(prototypes.resolve("full_prototype1.json"), "{\"b\":3,\"c\":1}",
                StandardCharsets.UTF_8);

        Path matrixDir = gameDir.resolve("features/full");
        Files.createDirectories(matrixDir);
        matrixPath = matrixDir.resolve("matrix.mtx");
        tokensPath = matrixDir.resolve("tokens.json");
        Files.writeString(matrixPath, MATRIX_BODY, StandardCharsets.UTF_8);
        Files.writeString(tokensPath, "[\"a\",\"b\",\"c\"]", StandardCharsets.UTF_8);
        writeMatrixMeta("full");

        featuresFile = gameDir.resolve("features/features-top500.json");
        reportFile = gameDir.resolve("features/selection-report-top500.json");
    }

    // ------------------------------------------------------------------ fixtures

    private void writeFeatures(String... tokens) {
        JsonArray array = new JsonArray();
        for (String token : tokens)
            array.add(token);
        try {
            Files.writeString(featuresFile, array.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void writeMatrixMeta(String mode) {
        JsonObject meta = new JsonObject();
        meta.addProperty("format", JSONBagFeatureMatrixBuilder.META_FORMAT);
        meta.addProperty("mode", mode);
        try {
            Files.writeString(matrixPath.getParent().resolve("matrix-meta.json"), meta.toString(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void writeReport(String matrixSha, String tokensSha, int nPlayers) {
        writeReport(matrixSha, tokensSha, nPlayers, "full");
    }

    private void writeReport(String matrixSha, String tokensSha, int nPlayers, String mode) {
        JsonObject report = new JsonObject();
        report.addProperty("inputDir", gameDir.resolve("features/full").toString());
        report.addProperty("matrixPath", "full/matrix.mtx");
        report.addProperty("tokensPath", "full/tokens.json");
        report.addProperty("mode", mode);
        report.addProperty("nPlayers", nPlayers);
        report.addProperty("k", 500);
        report.addProperty("selectedCount", 2);
        report.addProperty("shortfall", 0);
        report.addProperty("matrixSha256", matrixSha);
        report.addProperty("tokensSha256", tokensSha);
        try {
            Files.writeString(reportFile, report.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void writeValidReport() {
        writeReport(PipelineJson.sha256(matrixPath), PipelineJson.sha256(tokensPath), 2);
    }

    private void assertRejected(String... expectedFragments) {
        try {
            JSONBagFeatureListValidator.validate(gameDir, featuresFile, reportFile);
            fail("expected validation to fail");
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            assertTrue("message was: " + message, message != null);
            for (String fragment : expectedFragments)
                assertTrue("message '" + message + "' should contain '" + fragment + "'",
                        message.contains(fragment));
        }
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void acceptsEveryTokenPresentInAnyPrototype() {
        writeValidReport();
        writeFeatures("a", "c");

        JSONBagFeatureListValidator.validate(gameDir, featuresFile, reportFile);
    }

    @Test
    public void rejectsUnknownTokenAndNamesIt() {
        writeValidReport();
        writeFeatures("a", "zzz");

        assertRejected("zzz", "absent");
    }

    @Test
    public void rejectsReportWithStaleMatrixHash() {
        writeReport("0".repeat(64), PipelineJson.sha256(tokensPath), 2);
        writeFeatures("a", "c");

        assertRejected("matrix", "stale");
    }

    @Test
    public void rejectsReportWithStaleTokensHash() {
        writeReport(PipelineJson.sha256(matrixPath), "f".repeat(64), 2);
        writeFeatures("a", "c");

        assertRejected("tokens", "stale");
    }

    @Test
    public void rejectsEmptyFeatureList() {
        writeValidReport();
        writeFeatures();

        assertRejected("empty");
    }

    @Test
    public void rejectsDuplicateFeatureToken() {
        writeValidReport();
        writeFeatures("a", "a");

        assertRejected("duplicate", "a");
    }

    @Test
    public void failsOnMissingReportFieldBeforeReadingPrototypes() throws IOException {
        writeReport(PipelineJson.sha256(matrixPath), PipelineJson.sha256(tokensPath), 2);
        writeFeatures("a");
        Files.delete(gameDir.resolve("prototypes/full_prototype1.json"));

        JsonObject report = JSONBagTrajectoryCorpus.readObject(reportFile);
        report.remove("tokensPath");
        PipelineJson.writeAtomic(reportFile, report);

        assertRejected("tokensPath");
    }

    @Test
    public void rejectsReportModeThatDoesNotMatchMatrixMeta() {
        writeMatrixMeta("seg4");
        writeReport(PipelineJson.sha256(matrixPath), PipelineJson.sha256(tokensPath), 2, "full");
        writeFeatures("a");

        assertRejected("mode", "full", "seg4");
    }

    @Test
    public void rejectsUnknownReportMode() {
        writeReport(PipelineJson.sha256(matrixPath), PipelineJson.sha256(tokensPath), 2, "holdout");
        writeFeatures("a");

        assertRejected("mode", "holdout", "full", "seg4");
    }
}
