package evaluation.jsonBag;

import com.google.gson.JsonObject;

import java.nio.file.Path;

/**
 * Everything the trajectory listener needs that is not derivable from a single game state: campaign identity,
 * provenance and the destination file.
 */
public record TrajectoryContext(String campaign, String game, long seed, int ordinal, int nPlayers,
                                String descriptor, String descriptorSha256, JsonObject tokenizer,
                                String commit, String jarSha256, Path trajectoryFile) {

    public String trajectoryId() {
        return "%s-%s-s%d-g%04d".formatted(campaign, game, seed, ordinal);
    }
}
