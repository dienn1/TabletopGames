# JSON-Bag MCTS experiments

All configuration, HPC scripts, local harnesses, run records and results for the
JSON-Bag MCTS campaign. The TAG project itself stays at the repository root:
`target/TAG.jar`, `Experiments/` (prototypes and tuned templates), `metrics/`
and the game code are **not** in this folder.

## Layout

```
JSONBagMCTSExperiments/
  configs/
    SearchSpaces/jsonbag-mcts/       six NTBEA search spaces
    ParameterSearch/jsonbag-mcts/    six ParameterSearch configs
    opponents/jsonbag-mcts/<Game>/   four opponent descriptors per game
    players/jsonbag-mcts.json        descriptor template
  hpc/
    jsonbag-mcts/
      env.sh, smoke.slurm, tune.slurm, validate.slurm, same-shape.slurm
      fix_recommended.py
      same-shape/players/<Game>/     same-shape control descriptors
      README.md
  scripts/
    jsonbag_mcts/                    probes and benchmark harnesses
  tuning/
    jsonbag-mcts/                    tuning, validation, same-shape results and logs
    exp/                             local ablations, OSLA/filter probes
  ledger/
    jsonbag-mcts-experiment-ledger-2026-11-13T1334Z.html
```

## Run from the repository root

`ParameterSearch`, `RunGames` and `PlayerFactory` resolve the paths in the
configs relative to the working directory. Always run from the TAG repo root,
not from this folder.

```bash
cd C:/Users/Dien/iGGi/TAG
java -jar target/TAG.jar RunGames \
  game=DotsAndBoxes nPlayers=2 \
  playerDirectory=JSONBagMCTSExperiments/tuning/jsonbag-mcts/validation/DotsAndBoxes/players \
  mode=exhaustive matchups=200 budget=64 seed=1 \
  destDir=JSONBagMCTSExperiments/tuning/jsonbag-mcts/scratch \
  listener=metrics/MetricsGameListener.json
```

## JSON-Bag pipeline (Connect4 pilot)

Four commands, run from the repository root after `mvn -o package -DskipTests`. The full runbook,
including the generated file names and rerun rules, is in
`experiments/jsonbag-pipeline/README.md`.

```bash
GAME=JSONBagMCTSExperiments/experiments/jsonbag-pipeline/pilot/Connect4
java -cp target/TAG.jar evaluation.jsonBag.JSONBagTrajectoryRunner JSONBagMCTSExperiments/configs/jsonbag-pipeline/pilot-connect4.json
java -cp target/TAG.jar evaluation.jsonBag.JSONBagPrototypeBuilder "$GAME"
java -cp target/TAG.jar evaluation.jsonBag.JSONBagFeatureMatrixBuilder "$GAME"
for MODE in full seg4; do SUFFIX=$([ "$MODE" = seg4 ] && echo "-seg4" || echo ""); \
  python JSONBagMCTSExperiments/scripts/jsonbag_feature_selection/select_features.py \
    --input "$GAME/features/$MODE" --output "$GAME/features/features-top500$SUFFIX.json" \
    --report "$GAME/features/selection-report-top500$SUFFIX.json" --mode "$MODE" --k 500; \
  java -cp target/TAG.jar evaluation.jsonBag.JSONBagFeatureListValidator "$GAME" \
    "$GAME/features/features-top500$SUFFIX.json" "$GAME/features/selection-report-top500$SUFFIX.json"; done
```

The selector runs inside `.venv-jsonbag` (`source .venv-jsonbag/Scripts/activate`); the validator exits
non-zero on a stale matrix/tokens hash or on any token no prototype contains.

## HPC

`deploy.sh` now ships `JSONBagMCTSExperiments/configs`, `hpc`, `scripts` and
the six `Recommended_Final.json` descriptors (not the bulk results). Submit the
moved scripts from the repo root:

```bash
hpc.sh push
hpc.sh submit JSONBagMCTSExperiments/hpc/jsonbag-mcts/smoke.slurm
hpc.sh submit JSONBagMCTSExperiments/hpc/jsonbag-mcts/tune.slurm
hpc.sh submit JSONBagMCTSExperiments/hpc/jsonbag-mcts/validate.slurm
hpc.sh submit JSONBagMCTSExperiments/hpc/jsonbag-mcts/same-shape.slurm
hpc.sh pull
```

Remote results land under
`$HPC_PATH/JSONBagMCTSExperiments/tuning/jsonbag-mcts/`. The old
`$HPC_PATH/tuning/jsonbag-mcts/` tree is the pre-migration copy; it is not used
by the new scripts.

## Skills

The experiment method lives in the `mcts-tuning` skill and its references; run `review-search-space` before changing a space and `review-experimental-setup` before launching. Fork code facts stay in `tag-framework-development`.

## Scripts

| Script | Use |
|---|---|
| `scripts/mcts_json_defaults.py` | `audit`/`strip`/`compare` player JSONs against Java class defaults |
| `scripts/ntbea_tally.py` | Pooled NTBEA recommendation tally from `NTBEA.log` |
| `scripts/tournament_rank.py` | Ranking, pairwise cluster bootstrap, alpha-rank from `GAME_OVER.csv` |
| `scripts/game_profile.py` | `ACTION_CHOSEN.csv` + `GAME_OVER.csv` → `profile.csv` |
| `scripts/seat_pilot.py` | Per-seed seat-bias chi-square and Fisher combination |
| `scripts/h2h_interim.py` | Haybittle–Peto interim look over shards |

Use `json/listeners/ProfileListener.json` for a profiling run; it writes both `GAME_OVER.csv` and `ACTION_CHOSEN.csv`.

## Notes

- The ledger is in `ledger/`; its internal path references were rewritten to
  this layout.
- `Experiments/` is read-only reference data and is **not** part of this bundle.
- The HPC scripts still expect Java 21 and `target/TAG.jar` at the repo root.
