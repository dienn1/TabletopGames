"""Tests for the JSON-Bag top-k MDI feature selectors."""

import hashlib
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SCRIPTS))

from jsonbag_feature_selection import select_features


META_FORMAT = "jsonbag-feature-matrix/1"


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def token_counts(label, segment, tokens):
    """Deterministic synthetic bag: a hot token per class plus a weak decoy."""
    if segment == -1:
        hot = 0 if label == 1 else 2
        warm = 1 if label == 1 else 3
    else:
        hot = segment % 4 if label == 1 else (segment + 2) % 4
        warm = (segment + 1) % 4 if label == 1 else (segment + 3) % 4
    counts = {tokens[hot]: 50}
    counts[tokens[warm]] = 1
    return counts


def write_matrix_fixture(root, mode="full", labels=(0, 1, 0, 1, 0, 1), splits=None,
                         tokens=("a", "b", "c", "d"), n_players=2):
    """Write a self-contained matrix directory using only the four contract files."""
    root = Path(root)
    root.mkdir(parents=True, exist_ok=True)
    if splits is None:
        splits = ("train",) * 4 + ("validation",) * 2

    rows = []
    entries = []
    row_id = 0
    for trajectory, (label, split) in enumerate(zip(labels, splits)):
        segments = (-1,) if mode == "full" else (0, 1, 2, 3)
        for segment in segments:
            counts = token_counts(label, segment, tokens)
            for column, token in enumerate(tokens):
                count = counts.get(token, 0)
                if count:
                    entries.append((row_id + 1, column + 1, count))
            rows.append({
                "rowId": row_id,
                "trajectoryId": "trajectory-%d" % trajectory,
                "split": split,
                "segment": segment,
                "label": label,
            })
            row_id += 1

    matrix_lines = ["%%MatrixMarket matrix coordinate integer general",
                    "%d %d %d" % (len(rows), len(tokens), len(entries))]
    matrix_lines.extend("%d %d %d" % entry for entry in entries)
    (root / "matrix.mtx").write_text("\n".join(matrix_lines) + "\n", encoding="utf-8")
    (root / "tokens.json").write_text(json.dumps(list(tokens)), encoding="utf-8")
    (root / "rows.jsonl").write_text(
        "".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")

    split_counts = {"train": 0, "validation": 0}
    class_counts = {str(seat): 0 for seat in range(n_players)}
    for row in rows:
        if row["split"] in split_counts:
            split_counts[row["split"]] += 1
        if str(row["label"]) in class_counts:
            class_counts[str(row["label"])] += 1

    meta = {
        "format": META_FORMAT,
        "game": "Synthetic",
        "nPlayers": n_players,
        "mode": mode,
        "tokenizer": {},
        "rows": len(rows),
        "columns": len(tokens),
        "splitCounts": split_counts,
        "classCounts": class_counts,
        "excluded": {"draws": 0, "multipleWinners": 0, "test": 0},
        "prunedNotInPrototype": 0,
        "outputs": {
            "matrixSha256": sha256(root / "matrix.mtx"),
            "tokensSha256": sha256(root / "tokens.json"),
            "rowsSha256": sha256(root / "rows.jsonl"),
        },
    }
    (root / "matrix-meta.json").write_text(json.dumps(meta, indent=2), encoding="utf-8")
    return root


class TopKTest(unittest.TestCase):

    def test_top_k_orders_by_importance_then_token_name(self):
        selected = select_features.top_k(
            [0.5, 0.9, 0.9, 0.1],
            ["delta", "charlie", "alpha", "bravo"],
            3,
        )
        self.assertEqual(["alpha", "charlie", "delta"], selected)

    def test_top_k_returns_all_when_k_exceeds_columns(self):
        tokens = ["a", "b", "c", "d"]
        selected = select_features.top_k([0.1, 0.4, 0.3, 0.2], tokens, 10)
        self.assertEqual(tokens, sorted(selected))
        self.assertEqual(4, len(selected))

    def test_union_is_sorted_and_deduplicated(self):
        selected = select_features.union_tokens([["b", "a"], ["c", "a"]])
        self.assertEqual(["a", "b", "c"], selected)

    def test_segment_union_keeps_tokens_selected_by_any_segment(self):
        per_segment = [["a", "c"], ["b", "d"], ["a"], ["d", "e"]]
        selected = select_features.union_tokens(per_segment)
        self.assertEqual(["a", "b", "c", "d", "e"], selected)
        for values in per_segment:
            for token in values:
                self.assertIn(token, selected)

    def test_selector_reads_only_the_matrix_contract(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            source = write_matrix_fixture(tmp / "full")
            contract_dir = tmp / "contract"
            contract_dir.mkdir()
            for name in ("matrix.mtx", "tokens.json", "rows.jsonl", "matrix-meta.json"):
                shutil.copy2(source / name, contract_dir / name)

            self.assertEqual(
                {"matrix.mtx", "tokens.json", "rows.jsonl", "matrix-meta.json"},
                {path.name for path in contract_dir.iterdir()},
            )

            selected = select_features.select_full(
                contract_dir, tmp / "features.json", tmp / "report.json", k=2)
            self.assertEqual(sorted(selected), selected)
            self.assertEqual(2, len(selected))
            self.assertTrue((tmp / "features.json").is_file())
            self.assertTrue((tmp / "report.json").is_file())


if __name__ == "__main__":
    unittest.main()
