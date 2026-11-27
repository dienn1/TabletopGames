"""Tests for the JSON-Bag top-k MDI feature selectors."""

import contextlib
import hashlib
import io
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SCRIPTS))

from jsonbag_feature_selection import select_features


META_FORMAT = "jsonbag-feature-matrix/1"


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def token_counts(label, segment, tokens, trajectory=0):
    """Deterministic synthetic bag with one strong per-segment signal.

    In segmented mode the positive rows carry that segment's own token, while the two
    negative rows carry different partial tokens.  The asymmetry stops the four segment
    forests from collapsing onto the same tied feature pair.
    """
    if segment == -1:
        hot = 0 if label == 1 else 2
        warm = 1 if label == 1 else 3
        counts = {tokens[hot]: 50}
        counts[tokens[warm]] = 1
        return counts
    if label == 1:
        return {tokens[segment % 4]: 20}
    return {tokens[(segment + 1 + (trajectory // 2)) % 4]: 5}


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
            counts = token_counts(label, segment, tokens, trajectory)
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


class FullSelectionTest(unittest.TestCase):

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = Path(self._tmp.name)
        self.input_dir = write_matrix_fixture(self.tmp / "features" / "full")
        self.output = self.tmp / "features" / "features-top500.json"
        self.report = self.tmp / "features" / "selection-report-top500.json"

    def select_full(self, input_dir=None, output=None, report=None, **kwargs):
        return select_features.select_full(
            input_dir or self.input_dir,
            output or self.output,
            report or self.report,
            **kwargs)

    def read_report(self):
        return json.loads(self.report.read_text(encoding="utf-8"))

    def test_fullSelectionWritesTwoSortedTokensToExactPaths(self):
        selected = self.select_full(k=2)
        self.assertEqual(2, len(selected))
        self.assertEqual(sorted(selected), selected)
        self.assertTrue(self.output.is_file())
        self.assertTrue(self.report.is_file())
        self.assertEqual(selected, json.loads(self.output.read_text(encoding="utf-8")))

    def test_fullFeatureListIsSorted(self):
        selected = self.select_full(k=3)
        self.assertEqual(sorted(selected), selected)
        self.assertEqual(len(set(selected)), len(selected))
        self.assertEqual(selected, json.loads(self.output.read_text(encoding="utf-8")))

    def test_reportContainsValidationMetrics(self):
        self.select_full(k=2)
        report = self.read_report()
        self.assertIn("validation", report)
        metrics = report["validation"]
        for key in ("accuracy", "macroF1", "logLoss"):
            self.assertIn(key, metrics)
            self.assertIsInstance(metrics[key], float)
        self.assertGreaterEqual(metrics["accuracy"], 0.0)
        self.assertLessEqual(metrics["accuracy"], 1.0)
        self.assertGreaterEqual(metrics["macroF1"], 0.0)
        self.assertLessEqual(metrics["macroF1"], 1.0)
        self.assertGreaterEqual(metrics["logLoss"], 0.0)
        self.assertEqual(2, metrics["rows"])

    def test_reportRecordsSelectionContract(self):
        selected = self.select_full(k=2)
        report = self.read_report()
        self.assertEqual(str(self.input_dir.resolve()), report["inputDir"])
        self.assertEqual(str((self.input_dir / "matrix.mtx").resolve()), report["matrixPath"])
        self.assertEqual(str((self.input_dir / "tokens.json").resolve()), report["tokensPath"])
        self.assertEqual("full", report["mode"])
        self.assertEqual(2, report["k"])
        self.assertEqual(len(selected), report["selectedCount"])
        self.assertEqual(0, report["shortfall"])
        self.assertEqual(2, report["nPlayers"])
        self.assertEqual(sha256(self.input_dir / "matrix.mtx"), report["matrixSha256"])
        self.assertEqual(sha256(self.input_dir / "tokens.json"), report["tokensSha256"])
        self.assertEqual(4, report["trainCount"])
        self.assertEqual(2, report["validationCount"])

    def test_rejectsEmptyValidationSplit(self):
        root = write_matrix_fixture(
            self.tmp / "no-validation", splits=("train",) * 6)
        with self.assertRaisesRegex(ValueError, "Validation split"):
            self.select_full(input_dir=root)

    def test_rejectsTruncatedTokensAndRows(self):
        with self.subTest("tokens one short"):
            root = write_matrix_fixture(self.tmp / "short-tokens")
            tokens = json.loads((root / "tokens.json").read_text(encoding="utf-8"))
            (root / "tokens.json").write_text(
                json.dumps(tokens[:-1]), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "tokens.json has 3 tokens"):
                self.select_full(input_dir=root)

        with self.subTest("rows one short"):
            root = write_matrix_fixture(self.tmp / "short-rows")
            lines = (root / "rows.jsonl").read_text(encoding="utf-8").splitlines()
            (root / "rows.jsonl").write_text(
                "\n".join(lines[:-1]) + "\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "rows.jsonl has 5 rows"):
                self.select_full(input_dir=root)

    def test_defaultKIs500(self):
        self.assertEqual(500, select_features.DEFAULT_K)
        selected = self.select_full()
        self.assertEqual(4, len(selected))
        report = self.read_report()
        self.assertEqual(500, report["k"])
        self.assertEqual(4, report["selectedCount"])
        self.assertEqual(496, report["shortfall"])

    def test_singleClassTrainingSetIsRejected(self):
        selectors = (
            ("full", select_features.select_full),
            ("seg4", select_features.select_seg4),
        )
        for mode, selector in selectors:
            with self.subTest(mode=mode):
                root = write_matrix_fixture(
                    self.tmp / ("single-class-" + mode), mode=mode,
                    labels=(0, 0, 0, 0, 0, 1))
                with self.assertRaisesRegex(ValueError, "at least two classes"):
                    selector(root, self.tmp / ("single-" + mode + ".json"),
                             self.tmp / ("single-" + mode + "-report.json"))

    def test_shortfallIsReportedWhenFewerThanKCandidatesExist(self):
        selected = self.select_full(k=10)
        self.assertEqual(4, len(selected))
        report = self.read_report()
        self.assertEqual(10, report["k"])
        self.assertEqual(4, report["selectedCount"])
        self.assertEqual(6, report["shortfall"])

    def test_cliFullDefaultsToPlanFileNames(self):
        with contextlib.redirect_stdout(io.StringIO()):
            status = select_features.main([
                "--input", str(self.input_dir),
                "--mode", "full",
                "--k", "2",
            ])
        self.assertEqual(0, status)
        features = self.input_dir.parent
        self.assertTrue((features / "features-top500.json").is_file())
        self.assertTrue((features / "selection-report-top500.json").is_file())

    def test_rejectsReservedTestSplit(self):
        root = write_matrix_fixture(
            self.tmp / "test-split",
            splits=("train", "train", "train", "train", "validation", "test"))
        with self.assertRaisesRegex(ValueError, "reserved test split"):
            self.select_full(input_dir=root)

    def test_rejectsMissingMatrixMetaFormat(self):
        root = write_matrix_fixture(self.tmp / "missing-format")
        meta_path = root / "matrix-meta.json"
        meta = json.loads(meta_path.read_text(encoding="utf-8"))
        del meta["format"]
        meta_path.write_text(json.dumps(meta), encoding="utf-8")

        with self.assertRaisesRegex(ValueError, "Unsupported matrix metadata format"):
            self.select_full(input_dir=root)


class SegmentedSelectionTest(unittest.TestCase):

    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.tmp = Path(self._tmp.name)
        self.input_dir = write_matrix_fixture(self.tmp / "features" / "seg4", mode="seg4")
        self.output = self.tmp / "features" / "features-top500-seg4.json"
        self.report = self.tmp / "features" / "selection-report-top500-seg4.json"

    def select_seg4(self, input_dir=None, output=None, report=None, **kwargs):
        return select_features.select_seg4(
            input_dir or self.input_dir,
            output or self.output,
            report or self.report,
            **kwargs)

    def read_report(self):
        return json.loads(self.report.read_text(encoding="utf-8"))

    def test_segmentedSelectionRunsFourSeparateModelsAndUnionsThem(self):
        with mock.patch.object(
                select_features, "_fit_forest",
                wraps=select_features._fit_forest) as fit:
            selected = self.select_seg4(k=2)

        # Four segment models plus one pooled model for the validation report.
        self.assertEqual(5, fit.call_count)
        shapes = [call.args[0].shape for call in fit.call_args_list]
        self.assertEqual([(4, 4)] * 4, shapes[:4])
        self.assertEqual((16, len(selected)), shapes[4])

        per_segment = self.read_report()["perSegmentTokens"]
        self.assertEqual(4, len(per_segment))
        expected = sorted({token for tokens in per_segment for token in tokens})
        self.assertEqual(expected, selected)
        self.assertEqual(sorted(selected), selected)
        self.assertGreater(len(selected), 2)

    def test_segmentedReportContainsPerSegmentCountsAndUnionCount(self):
        selected = self.select_seg4(k=2)
        report = self.read_report()
        self.assertEqual("seg4", report["mode"])
        self.assertEqual(2, report["k"])
        self.assertEqual(2, report["nPlayers"])
        self.assertEqual([2, 2, 2, 2], report["perSegmentCounts"])
        self.assertEqual(len(selected), report["unionCount"])
        self.assertEqual(len(selected), report["selectedCount"])
        self.assertEqual(0, report["shortfall"])
        self.assertEqual(16, report["trainCount"])
        self.assertEqual(8, report["validationCount"])
        self.assertEqual(4, len(report["perSegmentTokens"]))
        for tokens in report["perSegmentTokens"]:
            self.assertEqual(2, len(tokens))
            self.assertEqual(sorted(tokens), tokens)
        self.assertEqual(
            sorted({token for tokens in report["perSegmentTokens"] for token in tokens}),
            selected)
        self.assertEqual(str(self.input_dir.resolve()), report["inputDir"])
        self.assertEqual(str((self.input_dir / "matrix.mtx").resolve()), report["matrixPath"])
        self.assertEqual(sha256(self.input_dir / "matrix.mtx"), report["matrixSha256"])
        self.assertIn("validation", report)
        self.assertIn("accuracy", report["validation"])

    def test_cliWritesExpectedFiles(self):
        output = self.tmp / "cli" / "features-top500-seg4.json"
        report = self.tmp / "cli" / "selection-report-top500-seg4.json"
        with contextlib.redirect_stdout(io.StringIO()):
            status = select_features.main([
                "--input", str(self.input_dir),
                "--output", str(output),
                "--report", str(report),
                "--mode", "seg4",
                "--k", "2",
            ])
        self.assertEqual(0, status)
        self.assertTrue(output.is_file())
        self.assertTrue(report.is_file())
        selected = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(sorted(selected), selected)
        self.assertGreater(len(selected), 2)
        self.assertEqual("seg4", json.loads(report.read_text(encoding="utf-8"))["mode"])

    def test_cliDefaultsToPlanFileNames(self):
        with contextlib.redirect_stdout(io.StringIO()):
            status = select_features.main([
                "--input", str(self.input_dir),
                "--mode", "seg4",
                "--k", "2",
            ])
        self.assertEqual(0, status)
        features = self.input_dir.parent
        self.assertTrue((features / "features-top500-seg4.json").is_file())
        self.assertTrue((features / "selection-report-top500-seg4.json").is_file())

    def test_cliRejectsModeMismatch(self):
        full_dir = write_matrix_fixture(self.tmp / "mismatch" / "full")
        stderr = io.StringIO()
        with contextlib.redirect_stderr(stderr):
            status = select_features.main([
                "--input", str(full_dir),
                "--output", str(self.tmp / "mismatch.json"),
                "--report", str(self.tmp / "mismatch-report.json"),
                "--mode", "seg4",
            ])
        self.assertNotEqual(0, status)
        self.assertIn("does not match", stderr.getvalue())

    def test_rejectsFullSegmentMarker(self):
        root = write_matrix_fixture(self.tmp / "full-marker", mode="seg4")
        rows = [json.loads(line) for line in
                (root / "rows.jsonl").read_text(encoding="utf-8").splitlines()]
        for row in rows:
            row["segment"] = -1
        (root / "rows.jsonl").write_text(
            "".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "segmented rows must be 0..3"):
            self.select_seg4(input_dir=root)

    def test_rejectsOutOfRangeSegment(self):
        for bad_segment in (4, -2):
            with self.subTest(segment=bad_segment):
                root = write_matrix_fixture(
                    self.tmp / ("bad-segment-" + str(bad_segment)), mode="seg4")
                rows = [json.loads(line) for line in
                        (root / "rows.jsonl").read_text(encoding="utf-8").splitlines()]
                rows[0]["segment"] = bad_segment
                (root / "rows.jsonl").write_text(
                    "".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "segmented rows must be 0..3"):
                    self.select_seg4(input_dir=root)


if __name__ == "__main__":
    unittest.main()
