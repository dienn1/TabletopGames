package evaluation.jsonBag;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import core.AbstractGameState;
import core.AbstractGameStateContainer;
import core.Game;
import evaluation.containers.GameStateContainerFactory;
import evaluation.listeners.IGameListener;
import evaluation.metrics.Event;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPOutputStream;

/**
 * Writes one {@code jsonbag-trajectory/1} JSONL file per game: a metadata header, the initial
 * {@code ABOUT_TO_START} state, one {@code TURN_OVER} state per completed turn, a terminal {@code GAME_OVER}
 * state and a footer.
 * <p>
 * Records are gzip-compressed ({@code .jsonl.gz}) and written to a sibling {@code .jsonl.gz.part} file;
 * the part is only moved to the final name when the footer has been written. An interrupted game therefore
 * leaves a diagnosable partial file and never a file that looks complete.
 */
public class JSONBagTrajectoryListener implements IGameListener {

    private final TrajectoryContext context;

    private Game game;
    private BufferedWriter writer;
    private Path part;
    private int stateCount;
    private int nextStep;

    private JsonObject pendingTurnOver;
    private String pendingKey;
    private String lastTurnKey;
    private int pendingStep;

    public JSONBagTrajectoryListener(TrajectoryContext context) {
        this.context = context;
    }

    @Override
    public void setGame(Game game) {
        this.game = game;
    }

    @Override
    public Game getGame() {
        return game;
    }

    @Override
    public void onEvent(Event event) {
        if (event == null || event.state == null || event.type == null)
            return;
        if (event.type == Event.GameEvent.ABOUT_TO_START) {
            writeInitial(event.state);
            return;
        }
        if (event.type == Event.GameEvent.TURN_OVER) {
            // A forward model may end a turn during setup - Uno plays a Skip, Reverse or
            // Draw first card there. Game.run() emits ABOUT_TO_START after setup, so that
            // marker arrives first. The state ABOUT_TO_START records already includes the
            // effect, so the marker carries nothing the trajectory needs; drop it instead
            // of rejecting a legal game.
            if (writer == null)
                return;
            onTurnOver(event.state, event.playerID);
            return;
        }
        if (event.type == Event.GameEvent.GAME_OVER) {
            writeTerminal(event.state);
            return;
        }
        flushPending();
    }

    @Override
    public void report() {
        closeWriter();
    }

    private void writeInitial(AbstractGameState state) {
        if (context == null)
            throw new IllegalStateException("JSONBagTrajectoryListener has no TrajectoryContext");
        if (writer != null)
            throw new IllegalStateException("ABOUT_TO_START received twice for " + context.trajectoryId());
        if (!GameStateContainerFactory.hasContainer(state))
            throw new IllegalStateException("JSONBagTrajectoryListener cannot record " + state.getGameType()
                    + ": no AbstractGameStateContainer is registered for it in GameStateContainerFactory");
        if (!context.trajectoryFile().getFileName().toString().endsWith(".jsonl.gz"))
            throw new IllegalArgumentException("Trajectory file must end with .jsonl.gz: " + context.trajectoryFile());

        Path finalFile = context.trajectoryFile();
        if (Files.exists(finalFile))
            throw new IllegalStateException("Trajectory file already exists: " + finalFile);
        part = finalFile.resolveSibling(finalFile.getFileName() + ".part");
        if (Files.exists(part))
            throw new IllegalStateException("Trajectory part file already exists: " + part);
        try {
            Path parent = finalFile.toAbsolutePath().getParent();
            if (parent != null)
                Files.createDirectories(parent);
            OutputStream raw = Files.newOutputStream(part,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                writer = new BufferedWriter(new OutputStreamWriter(
                        new GZIPOutputStream(raw, 65536, true), StandardCharsets.UTF_8), 65536);
            } catch (IOException e) {
                raw.close();
                throw e;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not open trajectory part file " + part, e);
        }

        writeRecord(header(state), PipelineJson.COMPACT_NULLS);
        writeRecord(stateRecord(state, 0, "ABOUT_TO_START", -1));
        stateCount = 1;
        nextStep = 1;
    }

    private void onTurnOver(AbstractGameState state, int player) {
        if (writer == null)
            throw new IllegalStateException("TURN_OVER before ABOUT_TO_START for " + context.trajectoryId());
        String key = state.getRoundCounter() + ":" + state.getTurnCounter();
        if (key.equals(pendingKey) || key.equals(lastTurnKey))
            throw new IllegalStateException("duplicate TURN_OVER at " + key + " for " + context.trajectoryId());
        if (pendingTurnOver != null)
            flushPending();
        pendingStep = nextStep++;
        pendingTurnOver = stateRecord(state, pendingStep, "TURN_OVER", player);
        pendingKey = key;
    }

    private void flushPending() {
        if (pendingTurnOver == null)
            return;
        writeRecord(pendingTurnOver);
        stateCount++;
        lastTurnKey = pendingKey;
        pendingTurnOver = null;
        pendingKey = null;
    }

    private void writeTerminal(AbstractGameState state) {
        if (writer == null)
            throw new IllegalStateException("GAME_OVER before ABOUT_TO_START for " + context.trajectoryId());
        String terminalKey = state.getRoundCounter() + ":" + state.getTurnCounter();
        if (stateCount == 1 && pendingTurnOver == null) {
            closeWriter();
            deletePart();
            throw new IllegalStateException("GAME_OVER before any TURN_OVER: " + context.trajectoryId());
        }
        JsonObject terminal;
        if (pendingTurnOver != null && terminalKey.equals(pendingKey)) {
            terminal = stateRecord(state, pendingStep, "GAME_OVER", -1);
            pendingTurnOver = null;
            pendingKey = null;
        } else {
            if (pendingTurnOver != null)
                flushPending();
            terminal = stateRecord(state, nextStep++, "GAME_OVER", -1);
        }
        writeRecord(terminal);
        stateCount++;
        writeFooter(state);
        closeWriter();
        movePartToFinal();
    }

    private void deletePart() {
        try {
            Files.deleteIfExists(part);
        } catch (IOException e) {
            throw new IllegalStateException("Could not delete incomplete trajectory " + part, e);
        }
    }

    private void writeFooter(AbstractGameState state) {
        JsonObject footer = new JsonObject();
        footer.addProperty("record", "footer");
        footer.addProperty("stateCount", stateCount);
        footer.addProperty("ROUND_COUNT", state.getRoundCounter());

        JsonArray results = new JsonArray();
        JsonArray scores = new JsonArray();
        for (int i = 0; i < state.getNPlayers(); i++) {
            results.add(state.getPlayerResults()[i].name());
            scores.add(state.getGameScore(i));
        }
        footer.add("results", results);
        footer.add("scores", scores);
        footer.addProperty("completedAt", PipelineJson.utcNow());
        writeRecord(footer);
    }

    private void movePartToFinal() {
        try {
            Files.move(part, context.trajectoryFile());
        } catch (IOException e) {
            throw new IllegalStateException("Could not move " + part + " to " + context.trajectoryFile(), e);
        }
    }

    private JsonObject header(AbstractGameState state) {
        JsonObject header = new JsonObject();
        header.addProperty("record", "header");
        header.addProperty("format", TrajectoryJsonlReader.FORMAT);
        header.addProperty("trajectoryId", context.trajectoryId());
        header.addProperty("campaign", context.campaign());
        header.addProperty("game", context.game());
        header.addProperty("gameID", state.getGameID());
        header.addProperty("seed", context.seed());
        header.addProperty("ordinal", context.ordinal());
        header.addProperty("nPlayers", context.nPlayers());

        JsonObject valueFunction = new JsonObject();
        valueFunction.addProperty("descriptor", context.descriptor());
        valueFunction.addProperty("sha256", context.descriptorSha256());
        header.add("valueFunction", valueFunction);

        JsonArray agents = new JsonArray();
        for (int seat = 0; seat < context.nPlayers(); seat++) {
            JsonObject agent = new JsonObject();
            agent.addProperty("seat", seat);
            agent.addProperty("descriptor", context.descriptor());
            agent.addProperty("sha256", context.descriptorSha256());
            agents.add(agent);
        }
        header.add("agents", agents);

        header.addProperty("snapshotEvent", "TURN_OVER");
        header.addProperty("terminalEvent", "GAME_OVER");
        header.addProperty("includeInitialState", true);
        header.add("tokenizer", context.tokenizer());

        JsonObject code = new JsonObject();
        code.addProperty("commit", context.commit());
        JsonElement jarSha = context.jarSha256() == null ? JsonNull.INSTANCE : new JsonPrimitive(context.jarSha256());
        code.add("jarSha256", jarSha);
        header.add("code", code);

        header.addProperty("createdAt", PipelineJson.utcNow());
        return header;
    }

    private JsonObject stateRecord(AbstractGameState state, int step, String event, int player) {
        JsonObject record = new JsonObject();
        record.addProperty("record", "state");
        record.addProperty("tick", state.getGameTick());
        record.addProperty("round", state.getRoundCounter());
        record.addProperty("turn", state.getTurnCounter());
        record.addProperty("step", step);
        record.addProperty("event", event);
        record.addProperty("player", player);

        AbstractGameStateContainer container = GameStateContainerFactory.createContainer(state);
        record.add("state", PipelineJson.COMPACT.toJsonTree(container));
        return record;
    }

    private void writeRecord(JsonObject record) {
        writeRecord(record, PipelineJson.COMPACT);
    }

    private void writeRecord(JsonObject record, Gson gson) {
        if (writer == null)
            throw new IllegalStateException("Trajectory writer is not open for " + context.trajectoryId());
        try {
            writer.write(gson.toJson(record));
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            throw new IllegalStateException("Could not write trajectory record to " + part, e);
        }
    }

    private void closeWriter() {
        if (writer == null)
            return;
        try {
            writer.flush();
            writer.close();
        } catch (IOException e) {
            throw new IllegalStateException("Could not close trajectory part file " + part, e);
        } finally {
            writer = null;
        }
    }
}
