package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;
import evaluation.jsonBag.SplitAssigner.Split;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

public class SplitAssignerTest {

    private static final String CAMPAIGN = "c";
    private static final String GAME = "Connect4";

    private List<Long> seeds(int from, int count) {
        List<Long> seeds = new ArrayList<>();
        for (int i = 0; i < count; i++)
            seeds.add((long) (from + i));
        return seeds;
    }

    private long count(Map<Long, Split> assignment, Split split) {
        return assignment.values().stream().filter(s -> s == split).count();
    }

    private String trajectoryId(long seed, int ordinal) {
        return CAMPAIGN + "-" + GAME + "-s" + seed + "-g" + String.format("%04d", ordinal);
    }

    @Test
    public void tenSeedsGiveSixTrainTwoValidationTwoTest() {
        List<Long> seeds = seeds(1, 10);
        List<Long> original = new ArrayList<>(seeds);
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds);

        assertEquals(6, count(assignment, Split.TRAIN));
        assertEquals(2, count(assignment, Split.VALIDATION));
        assertEquals(2, count(assignment, Split.TEST));
        assertEquals(10, assignment.size());
        assertEquals(original, seeds);
    }

    @Test
    public void fiveSeedsGiveThreeTrainOneValidationOneTest() {
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds(1, 5));

        assertEquals(3, count(assignment, Split.TRAIN));
        assertEquals(1, count(assignment, Split.VALIDATION));
        assertEquals(1, count(assignment, Split.TEST));
    }

    @Test
    public void rankingIsStableForSameCampaignAndSeeds() {
        List<Long> seeds = seeds(1, 10);
        assertEquals(SplitAssigner.assign(CAMPAIGN, seeds), SplitAssigner.assign(CAMPAIGN, seeds));
        assertNotEquals(SplitAssigner.assign(CAMPAIGN, seeds),
                SplitAssigner.assign("different-campaign", seeds));
    }

    @Test
    public void rejectsFewerThanFiveSeeds() {
        try {
            SplitAssigner.assign(CAMPAIGN, seeds(1, 4));
            fail("Four seeds should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("seed"));
        }
    }

    @Test
    public void writesSplitsJsonWithEveryTrajectoryId() {
        List<Long> seeds = seeds(1, 10);
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds);

        JsonObject json = SplitAssigner.splitsJson(CAMPAIGN, GAME, seeds, 1, assignment,
                this::trajectoryId);

        assertEquals("jsonbag-splits/1", json.get("format").getAsString());
        assertEquals(CAMPAIGN, json.get("campaign").getAsString());
        assertEquals(GAME, json.get("game").getAsString());

        JsonObject trajectories = json.getAsJsonObject("trajectories");
        assertEquals(10, trajectories.size());
        for (long seed : seeds) {
            String id = trajectoryId(seed, 1);
            assertTrue("Missing " + id, trajectories.has(id));
            assertEquals(assignment.get(seed).name().toLowerCase(Locale.ROOT),
                    trajectories.get(id).getAsString());
        }

        List<Long> expectedReserved = assignment.entrySet().stream()
                .filter(e -> e.getValue() == Split.TEST)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        JsonArray reserved = json.getAsJsonArray("reservedTestSeeds");
        assertEquals(expectedReserved.size(), reserved.size());
        for (int i = 0; i < reserved.size(); i++)
            assertEquals(expectedReserved.get(i).longValue(), reserved.get(i).getAsLong());
        assertTrue("reservedTestSeeds must be ascending", isAscending(reserved));
    }

    @Test
    public void writesEveryOrdinalWhenGamesPerSeedIsThree() {
        List<Long> seeds = seeds(1, 10);
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds);

        JsonObject json = SplitAssigner.splitsJson(CAMPAIGN, GAME, seeds, 3, assignment,
                this::trajectoryId);

        JsonObject trajectories = json.getAsJsonObject("trajectories");
        assertEquals(30, trajectories.size());
        for (long seed : seeds) {
            for (int ordinal = 1; ordinal <= 3; ordinal++) {
                String id = trajectoryId(seed, ordinal);
                assertEquals(assignment.get(seed).name().toLowerCase(Locale.ROOT),
                        trajectories.get(id).getAsString());
            }
        }
    }

    @Test
    public void splitsJsonKeepsSeedsInInputOrderForReservedTestSeeds() {
        List<Long> seeds = new ArrayList<>(List.of(110L, 101L, 109L, 102L, 108L));
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds);

        JsonObject json = SplitAssigner.splitsJson(CAMPAIGN, GAME, seeds, 1, assignment,
                this::trajectoryId);
        JsonArray reserved = json.getAsJsonArray("reservedTestSeeds");

        List<Long> expected = new ArrayList<>();
        for (long seed : seeds)
            if (assignment.get(seed) == Split.TEST)
                expected.add(seed);
        expected.sort(Long::compareTo);
        assertEquals(expected.size(), reserved.size());
        for (int i = 0; i < expected.size(); i++)
            assertEquals(expected.get(i).longValue(), reserved.get(i).getAsLong());
    }

    @Test
    public void rejectsAnAssignmentWhoseKeysDifferFromTheSeeds() {
        List<Long> seeds = seeds(1, 10);
        Map<Long, Split> assignment = SplitAssigner.assign(CAMPAIGN, seeds);

        List<Long> extraSeed = seeds(1, 11);
        try {
            SplitAssigner.splitsJson(CAMPAIGN, GAME, extraSeed, 1, assignment, this::trajectoryId);
            fail("A seed without a split assignment should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().toLowerCase().contains("seed"));
        }

        Map<Long, Split> extraKey = new java.util.LinkedHashMap<>(assignment);
        extraKey.put(999L, Split.TRAIN);
        try {
            SplitAssigner.splitsJson(CAMPAIGN, GAME, seeds, 1, extraKey, this::trajectoryId);
            fail("A split assignment for an unknown seed should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().toLowerCase().contains("seed"));
        }
    }

    private boolean isAscending(JsonArray values) {
        for (int i = 1; i < values.size(); i++)
            if (values.get(i).getAsLong() <= values.get(i - 1).getAsLong())
                return false;
        return true;
    }
}
