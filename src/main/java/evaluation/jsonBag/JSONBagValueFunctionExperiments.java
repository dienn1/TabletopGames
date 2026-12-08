package evaluation.jsonBag;

import core.AbstractPlayer;
import core.Game;
import evaluation.MultiGameRunner;
import evaluation.summarisers.TAGNumericStatSummary;
import games.GameType;
import org.jetbrains.annotations.NotNull;
import players.jsonBagPlayers.JSONBagOSLAPlayer;
import players.jsonBagPlayers.Tokenizer;
import players.simple.OSLAPlayer;
import players.simple.SimultaneousOSLAPlayer;
import utilities.Utils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Runs the JSON-Bag OSLA experiment of arXiv 2608.30056: one {@link JSONBagOSLAPlayer} against
 * {@code nPlayers - 1} baseline OSLA agents, once per player position, for every prototype folder and
 * feature-folder pair.
 * <p>
 * The default invocation scans {@code experimentRootPath}, skips prototype folders whose name contains
 * {@code singleFS}, and treats every folder as a feature source if it holds {@code features-top<k>.json} -
 * the layout of the original paper run. The explicit options make a single configuration runnable:
 * <pre>
 * prototypeDir=... prototypeLabel=full featureDir=... featureLabel=full-single \
 * seat=0 seed=20291201 out=/path/to/task.csv
 * </pre>
 * {@code baseline=true} seats a plain {@link OSLAPlayer} (or {@link SimultaneousOSLAPlayer} for 7 Wonders)
 * instead of the JSON-Bag player, which measures the OSLA baseline on the same seeds.
 * <p>
 * Each configuration loads its prototypes fresh, as the original runner did (it reloaded them inside the
 * feature loop); the per-configuration copy here keeps the filter local and is not a behaviour change.
 */
public class JSONBagValueFunctionExperiments {

    public static void main(String[] args) {
        String gameName = Utils.getArg(args, "game", GameType.Dominion.name());
        int n = Utils.getArg(args, "n", 100);
        int nPlayers = Utils.getArg(args, "nPlayers", 4);
        int topKFeatures = Utils.getArg(args, "topK", 500);
        boolean includeNone = Utils.getArg(args, "includeNone", false);
        String defaultExperimentRootPath = "Experiments/valueFuncTest2/" + gameName;
        String experimentRootPath = Utils.getArg(args, "experimentRootPath", defaultExperimentRootPath);
        String prototypeDirArg = Utils.getArg(args, "prototypeDir", "");
        String featureDirArg = Utils.getArg(args, "featureDir", "");
        String prototypeLabelArg = Utils.getArg(args, "prototypeLabel", "");
        String featureLabelArg = Utils.getArg(args, "featureLabel", "");
        int seatArg = Utils.getArg(args, "seat", -1);
        long seedBase = Utils.getArg(args, "seed", 0L);
        String outArg = Utils.getArg(args, "out", "");
        boolean baseline = Utils.getArg(args, "baseline", false);

        GameType gameTypeTest;
        try {
            gameTypeTest = GameType.valueOf(gameName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid GameType: " + gameName, e);
        }

        if (n <= 0) {
            throw new IllegalArgumentException("n must be > 0, but was " + n);
        }
        if (nPlayers < 2) {
            throw new IllegalArgumentException("nPlayers must be at least 2");
        }
        if (seatArg < -1) {
            throw new IllegalArgumentException("seat must be -1 (all seats) or a seat index, but was " + seatArg);
        }
        if (seatArg >= nPlayers) {
            throw new IllegalArgumentException("seat must be < nPlayers (" + nPlayers + "), but was " + seatArg);
        }
        if (seedBase < 0) {
            throw new IllegalArgumentException("seed base must be positive (or absent for random seeds), but was "
                    + seedBase);
        }

        System.out.println("Program parameters: gameName=" + gameName
            + ", n=" + n
            + ", nPlayers=" + nPlayers
            + ", topKFeatures=" + topKFeatures
            + ", includeNone=" + includeNone
            + ", experimentRootPath=" + experimentRootPath
            + ", prototypeDir=" + prototypeDirArg
            + ", featureDir=" + featureDirArg
            + ", seat=" + seatArg
            + ", seed=" + seedBase
            + ", out=" + outArg
            + ", baseline=" + baseline);

        int nPrototypes = nPlayers;
        String csvOutputPath = outArg.isBlank()
                ? getOutputCSVPath(experimentRootPath)
                : prepareOutput(Path.of(outArg));

        initialiseCsv(csvOutputPath);

        List<Folder> prototypeFolders = prototypeFolders(experimentRootPath, prototypeDirArg, prototypeLabelArg);
        if (prototypeFolders.isEmpty()) {
            throw new IllegalStateException("No prototype folders found in " + experimentRootPath);
        }
        List<Folder> featureFolders = featureFolders(experimentRootPath, featureDirArg, featureLabelArg);
        if (featureFolders.isEmpty() && !includeNone) {
            throw new IllegalStateException("No feature folders resolved and includeNone=false: "
                    + "nothing would run");
        }

        int[] seats = seatArg >= 0 ? new int[]{seatArg} : seats(nPlayers);
        long[] fixedSeeds = seeds(n, seedBase);

        long globalStart = System.currentTimeMillis();
        int experimentCount = 0;

        for (Folder prototypesFolder : prototypeFolders) {
            List<Map<String, Integer>> loadedPrototypes =
                    Tokenizer.loadPrototypes(prototypesFolder.path().toString(), nPrototypes, true);

            List<Folder> candidates = new ArrayList<>(featureFolders);
            if (includeNone) {
                candidates.add(new Folder("NONE", null));
            }

            for (Folder topFeaturesFolder : candidates) {
                List<Map<String, Integer>> fullPrototypes = copyPrototypes(loadedPrototypes);

                List<String> topFeaturesFilterList;
                if (topFeaturesFolder.path() == null) {
                    topFeaturesFilterList = Collections.emptyList();
                } else {
                    topFeaturesFilterList = loadTopFeatures(topFeaturesFolder.path().toString(), topKFeatures);
                    if (topFeaturesFilterList.isEmpty()) {
                        System.out.println("SKIPPING: no top-features found | folder=" + topFeaturesFolder.label());
                        continue;
                    }
                    Set<String> topFeaturesFilterSet = new HashSet<>(topFeaturesFilterList);
                    for (Map<String, Integer> prototype : fullPrototypes) {
                        Tokenizer.filter(prototype, topFeaturesFilterSet, true);
                    }
                }

                for (int jsonBagOSLAPlayerIndex : seats) {
                    ArrayList<AbstractPlayer> players = new ArrayList<>();
                    if (gameTypeTest != GameType.Wonders7) {
                        for (int i = 0; i < nPlayers - 1; i++) {
                            players.add(new OSLAPlayer());
                        }
                    } else {
                        for (int i = 0; i < nPlayers - 1; i++) {
                            players.add(new SimultaneousOSLAPlayer());
                        }
                    }

                    if (baseline) {
                        AbstractPlayer focus;
                        if (gameTypeTest == GameType.Wonders7) {
                            focus = new SimultaneousOSLAPlayer();
                        } else {
                            focus = new OSLAPlayer();
                        }
                        players.add(jsonBagOSLAPlayerIndex, focus);
                    } else {
                        JSONBagOSLAPlayer jsonBagOSLAPlayer = new JSONBagOSLAPlayer(fullPrototypes, topFeaturesFilterList);
                        if (gameTypeTest == GameType.Wonders7) {
                            jsonBagOSLAPlayer.setSimultaneousMode(true);
                        }
                        players.add(jsonBagOSLAPlayerIndex, jsonBagOSLAPlayer);
                    }

                    experimentCount++;
                    System.out.println("EXPERIMENT " + experimentCount
                            + " | prototypeFolder=" + prototypesFolder.label()
                            + " | topFeaturesFolder=" + topFeaturesFolder.label()
                            + " | fullPrototypes=true"
                            + " | jsonBagOSLAPlayerIndex=" + jsonBagOSLAPlayerIndex
                            + " | baseline=" + baseline);

                    long experimentStart = System.currentTimeMillis();
                    long[] seeds = fixedSeeds != null ? fixedSeeds : randomSeeds(n);
                    JSONBagOSLAPlayer.resetDegenerateDecisions();
                    TAGNumericStatSummary[] stats = MultiGameRunner.runMany(Collections.singletonList(gameTypeTest), players, n, seeds, null, false, null, 0);
                    long degenerate = baseline ? 0 : JSONBagOSLAPlayer.degenerateDecisions();
                    if (degenerate > 0)
                        System.out.println("DEGENERATE DECISIONS: " + degenerate + " of " + (degenerate + n)
                                + "+ (filtered bag had no information; those choices were arbitrary)");
                    double experimentDurationSeconds = (System.currentTimeMillis() - experimentStart) / 1000.0;
                    appendCsvRows(csvOutputPath, gameTypeTest, prototypesFolder.label(), topFeaturesFolder.label(),
                            topKFeatures, jsonBagOSLAPlayerIndex, stats, experimentDurationSeconds, baseline, seedBase);
                }
            }
        }

        long totalDuration = System.currentTimeMillis() - globalStart;
        if (experimentCount == 0) {
            throw new IllegalStateException("No experiment ran: every prototype/feature pair was skipped or "
                    + "filtered out. Refusing to leave an empty CSV.");
        }
        System.out.println("FINISHED " + experimentCount + " EXPERIMENTS IN " + totalDuration / 1000 + " SECONDS");
        System.out.println("Average experiment duration: " + (totalDuration / 1000) / Math.max(experimentCount, 1) + " SECONDS");
        System.out.println("CSV WRITTEN TO " + csvOutputPath);
    }

    private record Folder(String label, Path path) {
    }

    private static List<Folder> prototypeFolders(String root, String explicitDir, String explicitLabel) {
        if (!explicitDir.isBlank())
            return List.of(new Folder(explicitLabel.isBlank() ? lastSegment(explicitDir) : explicitLabel,
                    Path.of(explicitDir)));
        List<Folder> folders = new ArrayList<>();
        for (String name : getExperimentFolders(root)) {
            if (name.contains("singleFS"))
                continue;
            folders.add(new Folder(name, Path.of(root, name)));
        }
        return folders;
    }

    private static List<Folder> featureFolders(String root, String explicitDir, String explicitLabel) {
        if ("NONE".equalsIgnoreCase(explicitDir))
            return List.of();
        if (!explicitDir.isBlank())
            return List.of(new Folder(explicitLabel.isBlank() ? lastSegment(explicitDir) : explicitLabel,
                    Path.of(explicitDir)));
        List<Folder> folders = new ArrayList<>();
        for (String name : getExperimentFolders(root))
            folders.add(new Folder(name, Path.of(root, name)));
        return folders;
    }

    private static String lastSegment(String path) {
        Path fileName = Path.of(path).getFileName();
        return fileName == null ? path : fileName.toString();
    }

    private static List<Map<String, Integer>> copyPrototypes(List<Map<String, Integer>> prototypes) {
        List<Map<String, Integer>> copy = new ArrayList<>(prototypes.size());
        for (Map<String, Integer> prototype : prototypes)
            copy.add(new java.util.TreeMap<>(prototype));
        return copy;
    }

    private static int[] seats(int nPlayers) {
        int[] seats = new int[nPlayers];
        for (int i = 0; i < nPlayers; i++)
            seats[i] = i;
        return seats;
    }

    /**
     * A positive base gives reproducible seeds: {@code base + i} for game {@code i}. A zero base returns
     * {@code null}, and the caller draws a fresh random array per experiment, as the original runner did.
     */
    static long[] seeds(int n, long seedBase) {
        if (seedBase == 0L)
            return null;
        long[] seeds = new long[n];
        for (int i = 0; i < n; i++)
            seeds[i] = seedBase + i;
        return seeds;
    }

    static long[] randomSeeds(int n) {
        long[] seeds = new long[n];
        Random rnd = new Random();
        for (int i = 0; i < n; i++)
            seeds[i] = rnd.nextInt();
        return seeds;
    }

    private static String prepareOutput(Path out) {
        try {
            if (out.getParent() != null)
                Files.createDirectories(out.getParent());
        } catch (IOException e) {
            throw new IllegalStateException("Could not create output directory for " + out, e);
        }
        return out.toString();
    }

    @NotNull
    private static String getOutputCSVPath(String experimentRootPath) {
        String csvName = "jsonbag_pair_statistics.csv";
        String resultsDir = experimentRootPath + "/results";

        File resultsDirFile = new File(resultsDir);
        if (!resultsDirFile.exists()) {
            if (!resultsDirFile.mkdirs()) {
                throw new RuntimeException("Failed to create results directory: " + resultsDir);
            }
        }

        String baseName = csvName;
        String extension = "";
        int dotIndex = csvName.lastIndexOf('.');
        if (dotIndex >= 0) {
            baseName = csvName.substring(0, dotIndex);
            extension = csvName.substring(dotIndex);
        }

        File csvFile = new File(resultsDir, csvName);
        int index = 1;
        while (csvFile.exists()) {
            String candidateName = baseName + "_" + index + extension;
            csvFile = new File(resultsDir, candidateName);
            index++;
        }
        return csvFile.getPath();
    }

    private static List<String> getExperimentFolders(String experimentRootPath) {
        File root = new File(experimentRootPath);
        File[] folders = root.listFiles(File::isDirectory);
        if (folders == null) return Collections.emptyList();

        List<String> names = new ArrayList<>();
        for (File folder : folders) {
            if (!"results".equals(folder.getName())) {
                names.add(folder.getName());
            }
        }
        Collections.sort(names);
        return names;
    }

    private static List<String> loadTopFeatures(String topFeaturesFolderPath, int topKFeatures) {
        String topFeaturesFilename = "features-top" + topKFeatures + ".json";
        String topFeaturesPath = topFeaturesFolderPath + "/" + topFeaturesFilename;

        File topFeaturesFile = new File(topFeaturesPath);
        if (!topFeaturesFile.exists()) {
            return Collections.emptyList();
        }
        return Tokenizer.loadStringList(topFeaturesPath);
    }

    private static void initialiseCsv(String csvOutputPath) {
        String header = "game,prototypeFolder,topFeaturesFolder,topKFeatures,jsonBagOSLAPlayerIndex,n,mean,sd,min,max,experimentDurationSeconds,baseline,seedBase\n";
        try {
            Files.writeString(Path.of(csvOutputPath), header);
        } catch (IOException e) {
            throw new RuntimeException("Failed to initialise CSV at " + csvOutputPath, e);
        }
    }

    private static void appendCsvRows(String csvOutputPath,
                                      GameType gameType,
                                      String prototypesFolderName,
                                      String topFeaturesFolderName,
                                          int topKFeatures,
                          int jsonBagOSLAPlayerIndex,
                          TAGNumericStatSummary[] stats,
                          double experimentDurationSeconds,
                          boolean baseline,
                          long seedBase) {
        StringBuilder sb = new StringBuilder();
        TAGNumericStatSummary s = stats[jsonBagOSLAPlayerIndex];
        sb.append(gameType.name()).append(',')
                .append(prototypesFolderName).append(',')
                .append(topFeaturesFolderName).append(',')
                            .append(topKFeatures).append(',')
            .append(jsonBagOSLAPlayerIndex).append(',')
                .append(s.n()).append(',')
                .append(s.mean()).append(',')
                .append(s.sd()).append(',')
                .append(s.min()).append(',')
                .append(s.max()).append(',')
                .append(experimentDurationSeconds).append(',')
                .append(baseline).append(',')
                .append(seedBase)
                .append('\n');

        try {
            Files.writeString(Path.of(csvOutputPath), sb.toString(), java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new RuntimeException("Failed to append CSV rows to " + csvOutputPath, e);
        }
    }
}
