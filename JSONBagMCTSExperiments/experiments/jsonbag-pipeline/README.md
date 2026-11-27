# JSON-Bag pipeline: Connect4 pilot

End-to-end smoke for the partial JSON-Bag pipeline: collect trajectories, build one prototype per
seat, build the `full` and `seg4` feature matrices, select top-500 tokens in both modes, then validate
each list against the prototypes and the hashes in its selection report.

The campaign config is `JSONBagMCTSExperiments/configs/jsonbag-pipeline/pilot-connect4.json`:
campaign `pilot`, game `Connect4`, 2 players, seeds 101–110, one game per seed,
`json/players/random.json` as the selected-V descriptor. `random.json` is a **smoke-only** descriptor:
the real campaign must point at the selected-V descriptor for the game.

Everything generated lands under `JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4/`
and is gitignored. The committed bundle contains only the campaign config, this README,
`JSONBagMCTSExperiments/README.md` and the feature-selection script with its requirements and tests;
they are listed under "Expected staged files" below.

## Commands (run from the TAG repository root)

```bash
MVN="/c/Program Files/JetBrains/IntelliJ IDEA 2023.3.2/plugins/maven/lib/maven3/bin/mvn.cmd"
"$MVN" -o package -DskipTests

# 1. Collect one trajectory per seed.
java -cp target/TAG.jar evaluation.jsonBag.JSONBagTrajectoryRunner \
  JSONBagMCTSExperiments/configs/jsonbag-pipeline/pilot-connect4.json
find JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4/trajectories \
  -name '*.jsonl' | wc -l     # expected 10
find JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4 -name '*.part'   # expected empty

GAME=JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4

# 2. One prototype per seat from the training trajectories that seat won.
java -cp target/TAG.jar evaluation.jsonBag.JSONBagPrototypeBuilder "$GAME"

# 3. Feature matrices: one row per trajectory (full) and four cumulative rows per trajectory (seg4).
java -cp target/TAG.jar evaluation.jsonBag.JSONBagFeatureMatrixBuilder "$GAME"

# 4. Top-500 MDI selection in both modes.
. .venv-jsonbag/Scripts/activate
python JSONBagMCTSExperiments/scripts/jsonbag_feature_selection/select_features.py \
  --input "$GAME/features/full" \
  --output "$GAME/features/features-top500.json" \
  --report "$GAME/features/selection-report-top500.json" \
  --mode full --k 500
python JSONBagMCTSExperiments/scripts/jsonbag_feature_selection/select_features.py \
  --input "$GAME/features/seg4" \
  --output "$GAME/features/features-top500-seg4.json" \
  --report "$GAME/features/selection-report-top500-seg4.json" \
  --mode seg4 --k 500

# 5. Validate each list against the prototypes and its report hashes; both must exit 0.
java -cp target/TAG.jar evaluation.jsonBag.JSONBagFeatureListValidator \
  "$GAME" "$GAME/features/features-top500.json" "$GAME/features/selection-report-top500.json"
java -cp target/TAG.jar evaluation.jsonBag.JSONBagFeatureListValidator \
  "$GAME" "$GAME/features/features-top500-seg4.json" "$GAME/features/selection-report-top500-seg4.json"
```

## Frozen-scope checks

```bash
grep -RIn -E 'permutation_importance|Boruta|stability_selection|correlation' \
  JSONBagMCTSExperiments/scripts/jsonbag_feature_selection || true   # expected: no matches
git status --short JSONBagMCTSExperiments/                           # expected: empty (generated run roots are gitignored)
```

## Expected staged files

```
JSONBagMCTSExperiments/
  README.md                                                                    committed
  configs/jsonbag-pipeline/pilot-connect4.json                                 committed
  experiments/jsonbag-pipeline/README.md                                       committed (this file)
  scripts/jsonbag_feature_selection/select_features.py                         committed
  scripts/jsonbag_feature_selection/requirements-feature-selection.txt         committed
  scripts/jsonbag_feature_selection/tests/test_select_features.py              committed
```

## Generated (gitignored) run root

After a successful run:

```
JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4/
  manifest.json
  splits.json
  trajectories/pilot-Connect4-s101-g0001.jsonl ... s110-g0001.jsonl   (10 files)
  prototypes/full_prototype0.json, full_prototype1.json
  prototype-manifest.json
  features/full/{matrix.mtx,tokens.json,rows.jsonl,matrix-meta.json}
  features/seg4/{matrix.mtx,tokens.json,rows.jsonl,matrix-meta.json}
  features/features-top500.json
  features/features-top500-seg4.json
  features/selection-report-top500.json
  features/selection-report-top500-seg4.json
```

## Rerunning

`JSONBagTrajectoryRunner` refuses to write into an existing game directory. Remove only the generated
pilot root before rerunning; never delete `JSONBagMCTSExperiments/` source files:

```bash
rm -rf JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot
```

Both seats need at least one winning **training** trajectory or the prototype builder fails by design.
The split assignment is fixed by seed, so adding seeds changes the train/validation/test partition;
extend `seeds` in the campaign config and record the deviation rather than weakening the failure.
