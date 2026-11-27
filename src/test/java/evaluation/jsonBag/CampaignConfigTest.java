package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import games.GameType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

public class CampaignConfigTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private JsonObject validConfig() {
        JsonObject json = new JsonObject();
        json.addProperty("campaign", "pilot");
        json.addProperty("game", "Connect4");
        json.addProperty("nPlayers", 2);
        JsonArray seeds = new JsonArray();
        for (int seed = 101; seed <= 110; seed++)
            seeds.add(seed);
        json.add("seeds", seeds);
        json.addProperty("gamesPerSeed", 1);
        json.addProperty("selectedVDescriptor", "json/players/random.json");
        json.addProperty("outputRoot", "JSONBagMCTSExperiments/experiments/jsonbag-pipeline");
        return json;
    }

    private Path write(JsonObject json) throws IOException {
        Path path = temporaryFolder.getRoot().toPath().resolve("campaign.json");
        Files.writeString(path, PipelineJson.COMPACT.toJson(json), StandardCharsets.UTF_8);
        return path;
    }

    private IllegalArgumentException expectRejected(JsonObject json) throws IOException {
        try {
            CampaignConfig.load(write(json));
        } catch (IllegalArgumentException expected) {
            return expected;
        }
        fail("Expected campaign config to be rejected");
        return null;
    }

    @Test
    public void loadsValidConfig() throws IOException {
        CampaignConfig config = CampaignConfig.load(write(validConfig()));

        assertEquals("pilot", config.campaign());
        assertEquals(GameType.Connect4, config.game());
        assertEquals(2, config.nPlayers());
        assertEquals(List.of(101L, 102L, 103L, 104L, 105L, 106L, 107L, 108L, 109L, 110L),
                config.seeds());
        assertEquals(1, config.gamesPerSeed());
        assertEquals("json/players/random.json", config.selectedVDescriptor());
        assertEquals(Path.of("JSONBagMCTSExperiments/experiments/jsonbag-pipeline"), config.outputRoot());
    }

    @Test
    public void defaultsGamesPerSeedToOne() throws IOException {
        JsonObject json = validConfig();
        json.remove("gamesPerSeed");

        CampaignConfig config = CampaignConfig.load(write(json));

        assertEquals(1, config.gamesPerSeed());
    }

    @Test
    public void keepsRelativeOutputRootRelative() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("outputRoot", "relative/run-root");

        CampaignConfig config = CampaignConfig.load(write(json));

        assertFalse(config.outputRoot().isAbsolute());
        assertEquals(Path.of("relative/run-root"), config.outputRoot());
    }

    @Test
    public void rejectsMissingDescriptorFile() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("selectedVDescriptor", "json/players/does-not-exist.json");

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("descriptor"));
    }

    @Test
    public void rejectsMissingDescriptorField() throws IOException {
        JsonObject json = validConfig();
        json.remove("selectedVDescriptor");

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("selectedVDescriptor"));
    }

    @Test
    public void rejectsBadCampaignName() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("campaign", "pilot campaign!");

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("campaign"));
    }

    @Test
    public void rejectsDuplicateSeeds() throws IOException {
        JsonObject json = validConfig();
        JsonArray seeds = new JsonArray();
        seeds.add(101);
        seeds.add(101);
        json.add("seeds", seeds);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("seed"));
    }

    @Test
    public void rejectsEmptySeeds() throws IOException {
        JsonObject json = validConfig();
        json.add("seeds", new JsonArray());

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("seed"));
    }

    @Test
    public void rejectsZeroGamesPerSeed() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("gamesPerSeed", 0);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("gamesPerSeed"));
    }

    @Test
    public void rejectsPlayersOutsideGameRange() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("nPlayers", 3);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("nPlayers"));
    }

    @Test
    public void rejectsFractionalNPlayers() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("nPlayers", 2.5);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("nPlayers"));
        assertTrue(error.getMessage(), error.getMessage().contains("2.5"));
    }

    @Test
    public void rejectsFractionalSeed() throws IOException {
        JsonObject json = validConfig();
        JsonArray seeds = new JsonArray();
        seeds.add(101);
        seeds.add(101.5);
        json.add("seeds", seeds);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("seed"));
        assertTrue(error.getMessage(), error.getMessage().contains("101.5"));
    }

    @Test
    public void rejectsFractionalGamesPerSeed() throws IOException {
        JsonObject json = validConfig();
        json.addProperty("gamesPerSeed", 1.5);

        IllegalArgumentException error = expectRejected(json);

        assertTrue(error.getMessage(), error.getMessage().contains("gamesPerSeed"));
        assertTrue(error.getMessage(), error.getMessage().contains("1.5"));
    }

    @Test
    public void rejectsDotAndDotDotCampaigns() throws IOException {
        JsonObject dot = validConfig();
        dot.addProperty("campaign", ".");
        IllegalArgumentException first = expectRejected(dot);
        assertTrue(first.getMessage(), first.getMessage().contains("campaign"));

        JsonObject dotDot = validConfig();
        dotDot.addProperty("campaign", "..");
        IllegalArgumentException second = expectRejected(dotDot);
        assertTrue(second.getMessage(), second.getMessage().contains("campaign"));
    }
}
