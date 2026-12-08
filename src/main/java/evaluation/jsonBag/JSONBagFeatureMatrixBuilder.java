package evaluation.jsonBag;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import players.jsonBagPlayers.TokenBag;
import players.jsonBagPlayers.TokenDictionary;
import players.jsonBagPlayers.TokenizeOptions;
import players.jsonBagPlayers.Tokenizer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds the sparse feature matrices the Python selector consumes: one row per trajectory ({@code full}) and
 * four cumulative rows per trajectory ({@code seg4}).
 * <p>
 * Only train and validation trajectories with exactly one {@code WIN_GAME} seat become rows; draws, trajectories
 * with more than one winner and the reserved test split are counted and excluded. The matrix vocabulary is the
 * union of the trajectories' tokens restricted to the seat prototypes, so a token that no prototype contains is
 * reported as pruned instead of silently becoming a column.
 * <p>
 * Both matrices share one tokenisation pass: the {@code seg4} rows are the same cumulative bag at the four
 * segment ends, and the {@code full} row is that bag after the last state. Segments are never re-tokenised.
 */
public final class JSONBagFeatureMatrixBuilder {

    static final String META_FORMAT = "jsonbag-feature-matrix/1";
    static final String MATRIX_HEADER = "%%MatrixMarket matrix coordinate integer general";
    private static final String WIN_GAME = "WIN_GAME";

    private JSONBagFeatureMatrixBuilder() {
    }

    /**
     * Counts produced while building, used by tests and by the metadata writer.
     */
    record BuildReport(int rowsFull, int rowsSeg4, int columns, int prunedNotInPrototype,
                       int excludedDraws, int excludedMultipleWinners, int testExcluded) {
    }

    public static void main(String[] args) {
        if (args.length < 1)
            throw new IllegalArgumentException("usage: JSONBagFeatureMatrixBuilder <gameDir> "
                    + "[--sampling full|interval|random] [--prototypes <dir>] [--out <dir>] [--seed <text>]");
        TrajectorySampling.Options options = TrajectorySampling.Options.parse(args, 1);
        build(Path.of(args[0]), options);
    }

    public static void build(Path gameDir) {
        build(gameDir, new TrajectorySampling.Options(null, null, null, null));
    }

    public static void build(Path gameDir, TrajectorySampling.Options options) {
        buildAndReport(gameDir, options);
    }

    static BuildReport buildAndReport(Path gameDir) {
        return buildAndReport(gameDir, new TrajectorySampling.Options(null, null, null, null));
    }

    static BuildReport buildAndReport(Path gameDir, TrajectorySampling.Options options) {
        JSONBagTrajectoryCorpus corpus = JSONBagTrajectoryCorpus.load(gameDir);
        TrajectorySampling.Mode mode = options.mode();

        List<Included> included = new ArrayList<>();
        int excludedDraws = 0;
        int excludedMultipleWinners = 0;
        int testExcluded = 0;
        for (JSONBagTrajectoryCorpus.Entry entry : corpus.entries()) {
            if (entry.split() == SplitAssigner.Split.TEST) {
                testExcluded++;
                continue;
            }
            int winner = -1;
            int winners = 0;
            List<String> results = entry.trajectory().footer().results();
            for (int seat = 0; seat < results.size(); seat++) {
                if (WIN_GAME.equals(results.get(seat))) {
                    winner = seat;
                    winners++;
                }
            }
            if (winners == 0) {
                excludedDraws++;
                continue;
            }
            if (winners > 1) {
                excludedMultipleWinners++;
                continue;
            }
            included.add(new Included(entry, winner));
        }

        List<boolean[]> masks = new ArrayList<>(included.size());
        for (Included row : included)
            masks.add(TrajectorySampling.mask(row.entry.trajectory().states(), corpus.nPlayers(), mode,
                    row.entry.trajectoryId(), options.seedText()));

        TreeMap<String, Integer> vocabulary = new TreeMap<>();
        for (int rowIndex = 0; rowIndex < included.size(); rowIndex++) {
            Included row = included.get(rowIndex);
            boolean[] selected = masks.get(rowIndex);
            List<JsonElement> bagStates = new ArrayList<>();
            List<TrajectoryJsonlReader.State> states = row.entry.trajectory().states();
            for (int i = 0; i < states.size(); i++)
                if (selected[i])
                    bagStates.add(states.get(i).state());
            Map<String, Integer> bag = Tokenizer.tokenizeTrajectory(bagStates, corpus.options());
            for (Map.Entry<String, Integer> token : bag.entrySet())
                vocabulary.merge(token.getKey(), token.getValue(), Integer::sum);
        }

        TreeMap<String, Integer> prototypeUnion = new TreeMap<>();
        Path prototypesDir = options.prototypes() != null ? options.prototypes() : gameDir.resolve("prototypes");
        for (int seat = 0; seat < corpus.nPlayers(); seat++) {
            Path prototype = prototypesDir.resolve("full_prototype" + seat + ".json");
            if (!Files.isRegularFile(prototype))
                throw new IllegalArgumentException("Missing prototype " + prototype);
            JsonObject counts = JSONBagTrajectoryCorpus.readObject(prototype);
            for (Map.Entry<String, JsonElement> token : counts.entrySet())
                prototypeUnion.put(token.getKey(), requireCount(prototype, token.getKey(), token.getValue()));
        }

        TreeMap<String, Integer> columns = new TreeMap<>();
        for (String token : vocabulary.keySet())
            if (prototypeUnion.containsKey(token))
                columns.put(token, columns.size());
        int prunedNotInPrototype = vocabulary.size() - columns.size();
        if (columns.isEmpty())
            throw new IllegalArgumentException("Matrix vocabulary is empty after restricting to the prototype "
                    + "union; no feature column would remain");

        for (Included row : included) {
            int n = row.entry.trajectory().states().size();
            if (n < 4)
                throw new IllegalArgumentException("Trajectory '" + row.entry.trajectoryId() + "' has " + n
                        + " state records; segmented mode needs at least four");
        }

        Path featuresDir = options.out() != null ? options.out() : gameDir.resolve("features");
        Path fullDir = featuresDir.resolve("full");
        Path segDir = featuresDir.resolve("seg4");
        try {
            Files.createDirectories(fullDir);
            Files.createDirectories(segDir);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create feature matrix directories", e);
        }

        int[] fullSplitCounts = new int[2];
        int[] segSplitCounts = new int[2];
        int[] fullClassCounts = new int[corpus.nPlayers()];
        int[] segClassCounts = new int[corpus.nPlayers()];

        MatrixWriter fullMatrix = new MatrixWriter(fullDir.resolve("matrix.mtx"), columns.size());
        MatrixWriter segMatrix = new MatrixWriter(segDir.resolve("matrix.mtx"), columns.size());
        RowWriter fullRows = new RowWriter(fullDir.resolve("rows.jsonl"));
        RowWriter segRows = new RowWriter(segDir.resolve("rows.jsonl"));
        try {
            int fullRowId = 0;
            int segRowId = 0;
            for (int rowIndex = 0; rowIndex < included.size(); rowIndex++) {
                Included row = included.get(rowIndex);
                boolean[] selected = masks.get(rowIndex);
                int n = row.entry.trajectory().states().size();
                int[] ends = new int[4];
                for (int k = 0; k < 4; k++)
                    ends[k] = (int) (((long) (k + 1) * n) / 4);

                TokenBag bag = new TokenBag(new TokenDictionary());
                int nextSegment = 0;
                for (int i = 0; i < n; i++) {
                    if (selected[i])
                        Tokenizer.tokenizeInto(row.entry.trajectory().states().get(i).state(), bag,
                                corpus.options());
                    if (i + 1 == ends[nextSegment]) {
                        segMatrix.row(segRowId, bag, columns);
                        segRows.write(rowJson(segRowId, row, nextSegment));
                        int splitIndex = splitIndex(row.entry.split());
                        segSplitCounts[splitIndex]++;
                        segClassCounts[row.label]++;
                        segRowId++;
                        nextSegment++;
                    }
                }

                fullMatrix.row(fullRowId, bag, columns);
                fullRows.write(rowJson(fullRowId, row, -1));
                fullSplitCounts[splitIndex(row.entry.split())]++;
                fullClassCounts[row.label]++;
                fullRowId++;
            }

            fullMatrix.finish();
            segMatrix.finish();
            fullRows.finish();
            segRows.finish();
        } finally {
            fullMatrix.close();
            segMatrix.close();
            fullRows.close();
            segRows.close();
        }

        JsonArray tokenArray = new JsonArray();
        columns.keySet().forEach(tokenArray::add);
        PipelineJson.writeAtomic(fullDir.resolve("tokens.json"), tokenArray);
        PipelineJson.writeAtomic(segDir.resolve("tokens.json"), tokenArray);

        writeMeta(fullDir, corpus, "full", fullMatrix.rows(), columns.size(),
                fullSplitCounts, fullClassCounts, excludedDraws, excludedMultipleWinners, testExcluded,
                prunedNotInPrototype, mode);
        writeMeta(segDir, corpus, "seg4", segMatrix.rows(), columns.size(),
                segSplitCounts, segClassCounts, excludedDraws, excludedMultipleWinners, testExcluded,
                prunedNotInPrototype, mode);

        return new BuildReport(fullMatrix.rows(), segMatrix.rows(), columns.size(), prunedNotInPrototype,
                excludedDraws, excludedMultipleWinners, testExcluded);
    }

    private static int requireCount(Path prototype, String token, JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Prototype token '" + token + "' in " + prototype
                    + " must have an integer count");
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        try {
            return new BigDecimal(primitive.getAsString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("Prototype token '" + token + "' in " + prototype
                    + " must have an integer count, got " + primitive.getAsString(), e);
        }
    }

    private static int splitIndex(SplitAssigner.Split split) {
        if (split == SplitAssigner.Split.TRAIN)
            return 0;
        if (split == SplitAssigner.Split.VALIDATION)
            return 1;
        throw new IllegalArgumentException("Test trajectories cannot become matrix rows");
    }

    private static JsonObject rowJson(int rowId, Included row, int segment) {
        JsonObject json = new JsonObject();
        json.addProperty("rowId", rowId);
        json.addProperty("trajectoryId", row.entry.trajectoryId());
        json.addProperty("split", row.entry.split().name().toLowerCase(Locale.ROOT));
        json.addProperty("segment", segment);
        json.addProperty("label", row.label);
        return json;
    }

    private static void writeMeta(Path matrixDir, JSONBagTrajectoryCorpus corpus, String mode, int rows,
                                  int columns, int[] splitCounts, int[] classCounts, int excludedDraws,
                                  int excludedMultipleWinners, int testExcluded, int prunedNotInPrototype,
                                  TrajectorySampling.Mode sampling) {
        JsonObject meta = new JsonObject();
        meta.addProperty("format", META_FORMAT);
        meta.addProperty("game", corpus.game());
        meta.addProperty("nPlayers", corpus.nPlayers());
        meta.addProperty("mode", mode);
        meta.addProperty("sampling",
                sampling == null ? "legacy" : sampling.name().toLowerCase(java.util.Locale.ROOT));
        meta.add("tokenizer", corpus.tokenizer());
        meta.addProperty("rows", rows);
        meta.addProperty("columns", columns);

        JsonObject splits = new JsonObject();
        splits.addProperty("train", splitCounts[0]);
        splits.addProperty("validation", splitCounts[1]);
        meta.add("splitCounts", splits);

        JsonObject classes = new JsonObject();
        for (int seat = 0; seat < classCounts.length; seat++)
            classes.addProperty(Integer.toString(seat), classCounts[seat]);
        meta.add("classCounts", classes);

        JsonObject excluded = new JsonObject();
        excluded.addProperty("draws", excludedDraws);
        excluded.addProperty("multipleWinners", excludedMultipleWinners);
        excluded.addProperty("test", testExcluded);
        meta.add("excluded", excluded);

        meta.addProperty("prunedNotInPrototype", prunedNotInPrototype);

        JsonObject outputs = new JsonObject();
        outputs.addProperty("matrixSha256", PipelineJson.sha256(matrixDir.resolve("matrix.mtx")));
        outputs.addProperty("tokensSha256", PipelineJson.sha256(matrixDir.resolve("tokens.json")));
        outputs.addProperty("rowsSha256", PipelineJson.sha256(matrixDir.resolve("rows.jsonl")));
        meta.add("outputs", outputs);

        PipelineJson.writeAtomic(matrixDir.resolve("matrix-meta.json"), meta);
    }

    private static void moveIntoPlace(Path tmp, Path target) {
        try {
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not move " + tmp + " to " + target, e);
        }
    }

    private record Included(JSONBagTrajectoryCorpus.Entry entry, int label) {
    }

    // ------------------------------------------------------------------ writers

    /**
     * Streams a coordinate-format integer matrix: one {@code row column count} line per non-zero token. The body
     * is built in a sibling file and only combined with the header when {@link #finish()} runs, so the final
     * {@code matrix.mtx} is never visible in a partially written state.
     */
    private static final class MatrixWriter implements AutoCloseable {

        private final int columns;
        private final Path body;
        private final Path target;
        private BufferedWriter out;
        private int rows;
        private int entries;
        private boolean finished;

        MatrixWriter(Path target, int columns) {
            this.target = target;
            this.columns = columns;
            this.body = target.resolveSibling(target.getFileName() + ".body.tmp");
            try {
                Files.createDirectories(target.getParent());
                this.out = Files.newBufferedWriter(body, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
            } catch (IOException e) {
                throw new IllegalStateException("Could not open matrix body " + body, e);
            }
        }

        void row(int rowIndex, TokenBag bag, Map<String, Integer> columns) {
            List<Map.Entry<String, Integer>> tokens = new ArrayList<>(bag.entrySet());
            tokens.sort(Map.Entry.comparingByKey());
            try {
                for (Map.Entry<String, Integer> token : tokens) {
                    Integer column = columns.get(token.getKey());
                    if (column == null)
                        continue;
                    out.write(Integer.toString(rowIndex + 1));
                    out.write(' ');
                    out.write(Integer.toString(column + 1));
                    out.write(' ');
                    out.write(Integer.toString(token.getValue()));
                    out.write('\n');
                    entries++;
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not write matrix row " + rowIndex, e);
            }
            rows++;
        }

        int rows() {
            return rows;
        }

        int columns() {
            return columns;
        }

        int entries() {
            return entries;
        }

        void finish() {
            if (finished)
                return;
            finished = true;
            close();
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try {
                try (BufferedWriter header = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
                    header.write(MATRIX_HEADER);
                    header.write('\n');
                    header.write(rows + " " + columns + " " + entries);
                    header.write('\n');
                }
                try (InputStream in = Files.newInputStream(body);
                     OutputStream output = Files.newOutputStream(tmp, StandardOpenOption.APPEND)) {
                    in.transferTo(output);
                }
                moveIntoPlace(tmp, target);
                Files.deleteIfExists(body);
            } catch (IOException e) {
                throw new IllegalStateException("Could not finish matrix " + target, e);
            }
        }

        @Override
        public void close() {
            if (out == null)
                return;
            try {
                out.close();
            } catch (IOException e) {
                throw new IllegalStateException("Could not close matrix body " + body, e);
            } finally {
                out = null;
            }
        }
    }

    /**
     * Writes {@code rows.jsonl} through a sibling temp file, one compact JSON object per line.
     */
    private static final class RowWriter implements AutoCloseable {

        private final Path target;
        private final Path tmp;
        private BufferedWriter out;

        RowWriter(Path target) {
            this.target = target;
            this.tmp = target.resolveSibling(target.getFileName() + ".tmp");
            try {
                Files.createDirectories(target.getParent());
                this.out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
            } catch (IOException e) {
                throw new IllegalStateException("Could not open rows file " + tmp, e);
            }
        }

        void write(JsonObject row) {
            try {
                out.write(PipelineJson.COMPACT.toJson(row));
                out.write('\n');
            } catch (IOException e) {
                throw new IllegalStateException("Could not write row " + row, e);
            }
        }

        void finish() {
            close();
            moveIntoPlace(tmp, target);
        }

        @Override
        public void close() {
            if (out == null)
                return;
            try {
                out.close();
            } catch (IOException e) {
                throw new IllegalStateException("Could not close rows file " + tmp, e);
            } finally {
                out = null;
            }
        }
    }
}
