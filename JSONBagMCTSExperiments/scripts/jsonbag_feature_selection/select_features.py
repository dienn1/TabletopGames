"""Top-k MDI feature selection for the JSON-Bag pipeline.

The Java feature-matrix builder owns tokenisation and writes a language-neutral
Matrix Market contract: ``matrix.mtx``, ``tokens.json``, ``rows.jsonl`` and
``matrix-meta.json``.  This module reads only those four files, fits a random
forest on the training rows and writes the selected token list plus a report.
It never parses trajectory JSON or calls the Java tokenizer.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence

import numpy as np
from scipy.io import mmread
from sklearn.ensemble import RandomForestClassifier
from sklearn.metrics import accuracy_score, f1_score, log_loss

DEFAULT_K = 500
MODE_FULL = "full"
MODE_SEG4 = "seg4"
META_FORMAT = "jsonbag-feature-matrix/1"

DEFAULT_OUTPUT_NAMES = {
    MODE_FULL: ("features-top500.json", "selection-report-top500.json"),
    MODE_SEG4: ("features-top500-seg4.json", "selection-report-top500-seg4.json"),
}

MATRIX_FILE = "matrix.mtx"
TOKENS_FILE = "tokens.json"
ROWS_FILE = "rows.jsonl"
META_FILE = "matrix-meta.json"
CONTRACT_FILES = (MATRIX_FILE, TOKENS_FILE, ROWS_FILE, META_FILE)

SEGMENTS = (0, 1, 2, 3)

FOREST_SETTINGS = {
    "n_estimators": 500,
    "max_features": "sqrt",
    "class_weight": "balanced",
    "random_state": 0,
    "n_jobs": 1,
}


@dataclass(frozen=True)
class MatrixData:
    """The four-file matrix contract, already validated against its metadata."""

    input_dir: Path
    matrix: object
    tokens: Sequence[str]
    rows: Sequence[dict]
    meta: dict
    token_index: dict


# --------------------------------------------------------------------- pure helpers

def top_k(importances, tokens, k):
    """Return the ``k`` tokens with the largest MDI importance.

    Ties are broken by token name so the selected list is deterministic.  The
    returned order is importance first, then name; callers that write a feature
    file sort the result before freezing it.
    """
    if len(importances) != len(tokens):
        raise ValueError("importances and tokens must have the same length")
    if k <= 0:
        raise ValueError("k must be positive, got %s" % k)
    order = sorted(range(len(tokens)), key=lambda index: (-float(importances[index]), tokens[index]))
    return [tokens[index] for index in order[:k]]


def union_tokens(lists):
    """Sorted, deduplicated union of several token lists."""
    return sorted({token for values in lists for token in values})


# --------------------------------------------------------------------- loading

def _sha256(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _read_json(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def _read_rows(path):
    rows = []
    with Path(path).open("r", encoding="utf-8") as handle:
        for line_number, line in enumerate(handle, start=1):
            if not line.strip():
                continue
            try:
                rows.append(json.loads(line))
            except json.JSONDecodeError as error:
                raise ValueError("rows.jsonl line %d is not JSON: %s" % (line_number, error)) from error
    return rows


def _load_matrix_data(input_dir, mode):
    input_dir = Path(input_dir)
    for name in CONTRACT_FILES:
        if not (input_dir / name).is_file():
            raise FileNotFoundError("Missing matrix contract file: %s" % (input_dir / name))

    meta = _read_json(input_dir / META_FILE)
    tokens = _read_json(input_dir / TOKENS_FILE)
    rows = _read_rows(input_dir / ROWS_FILE)

    if not isinstance(meta, dict):
        raise ValueError("matrix-meta.json must contain a JSON object")
    if meta.get("format", META_FORMAT) != META_FORMAT:
        raise ValueError("Unsupported matrix metadata format: %r" % (meta.get("format"),))
    if meta.get("mode") != mode:
        raise ValueError("matrix-meta.json mode is %r but the %s selector needs %r"
                         % (meta.get("mode"), mode, mode))

    try:
        meta_rows = int(meta["rows"])
        columns = int(meta["columns"])
        n_players = int(meta["nPlayers"])
    except (KeyError, TypeError, ValueError) as error:
        raise ValueError("matrix-meta.json must record integer rows, columns and nPlayers") from error

    if not isinstance(tokens, list) or not all(isinstance(token, str) for token in tokens):
        raise ValueError("tokens.json must be a JSON array of strings")
    if len(tokens) != columns:
        raise ValueError("tokens.json has %d tokens but matrix-meta.json records %d columns"
                         % (len(tokens), columns))
    if len(rows) != meta_rows:
        raise ValueError("rows.jsonl has %d rows but matrix-meta.json records %d rows"
                         % (len(rows), meta_rows))
    if len(set(tokens)) != len(tokens):
        raise ValueError("tokens.json contains duplicate token names")

    matrix = mmread(str(input_dir / MATRIX_FILE), spmatrix=True).tocsr()
    if matrix.shape != (meta_rows, columns):
        raise ValueError("matrix.mtx shape %s does not match matrix-meta.json rows=%d columns=%d"
                         % (matrix.shape, meta_rows, columns))

    for index, row in enumerate(rows):
        if not isinstance(row, dict):
            raise ValueError("rows.jsonl row %d must be a JSON object" % index)
        for key in ("rowId", "split", "label", "segment"):
            if key not in row:
                raise ValueError("rows.jsonl row %d is missing %r" % (index, key))
        if row["rowId"] != index:
            raise ValueError("rows.jsonl row %d has rowId %r; rows must be in row order"
                             % (index, row["rowId"]))
        split = row["split"]
        if split == "test":
            raise ValueError("rows.jsonl row %d has the reserved test split; the selector only "
                             "reads train and validation rows" % index)
        if split not in ("train", "validation"):
            raise ValueError("rows.jsonl row %d has unknown split %r" % (index, split))
        if not isinstance(row["label"], int) or isinstance(row["label"], bool):
            raise ValueError("rows.jsonl row %d label must be an integer" % index)
        if not 0 <= row["label"] < n_players:
            raise ValueError("rows.jsonl row %d label %d is outside 0..%d"
                             % (index, row["label"], n_players - 1))
        if not isinstance(row["segment"], int) or isinstance(row["segment"], bool):
            raise ValueError("rows.jsonl row %d segment must be an integer" % index)
        if mode == MODE_FULL:
            if row["segment"] != -1:
                raise ValueError("rows.jsonl row %d has segment %r; the full matrix must use -1"
                                 % (index, row["segment"]))
        else:
            if row["segment"] not in SEGMENTS:
                raise ValueError("rows.jsonl row %d has segment %r; segmented rows must be 0..3"
                                 % (index, row["segment"]))

    return MatrixData(
        input_dir=input_dir.resolve(),
        matrix=matrix,
        tokens=tokens,
        rows=rows,
        meta=meta,
        token_index={token: index for index, token in enumerate(tokens)},
    )


def _split_indices(rows):
    train = [index for index, row in enumerate(rows) if row["split"] == "train"]
    validation = [index for index, row in enumerate(rows) if row["split"] == "validation"]
    if not train:
        raise ValueError("Training split has no rows; nothing to fit")
    if not validation:
        raise ValueError("Validation split has no rows; the selector needs a diagnostic split")
    return train, validation


def _labels(rows):
    return np.asarray([row["label"] for row in rows], dtype=np.int64)


def _require_classes(labels, indices, description):
    classes = np.unique(labels[indices])
    if len(classes) < 2:
        raise ValueError("%s must contain at least two classes, found %s"
                         % (description, classes.tolist()))
    return classes


def _fit_forest(matrix, labels):
    forest = RandomForestClassifier(**FOREST_SETTINGS)
    forest.fit(matrix, labels)
    return forest


def _validation_metrics(forest, matrix, labels, train_classes):
    unseen = sorted(set(int(label) for label in np.unique(labels)) - set(int(label) for label in train_classes))
    if unseen:
        raise ValueError("Validation split contains classes absent from training: %s" % unseen)
    predictions = forest.predict(matrix)
    probabilities = forest.predict_proba(matrix)
    return {
        "accuracy": float(accuracy_score(labels, predictions)),
        "macroF1": float(f1_score(labels, predictions, average="macro",
                                  labels=list(train_classes), zero_division=0)),
        "logLoss": float(log_loss(labels, probabilities, labels=list(train_classes))),
        "rows": int(len(labels)),
    }


def _write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def _select_columns(data, selected):
    return data.matrix[:, [data.token_index[token] for token in selected]]


def _report_header(data, mode, k, selected, shortfall, train_count, validation_count):
    return {
        "inputDir": str(data.input_dir),
        "matrixPath": str((data.input_dir / MATRIX_FILE).resolve()),
        "tokensPath": str((data.input_dir / TOKENS_FILE).resolve()),
        "mode": mode,
        "nPlayers": int(data.meta["nPlayers"]),
        "k": int(k),
        "selectedCount": len(selected),
        "shortfall": int(shortfall),
        "matrixSha256": _sha256(data.input_dir / MATRIX_FILE),
        "tokensSha256": _sha256(data.input_dir / TOKENS_FILE),
        "trainCount": int(train_count),
        "validationCount": int(validation_count),
        "forest": dict(FOREST_SETTINGS),
    }


# --------------------------------------------------------------------- selectors

def select_full(input_dir: Path, output_path: Path, report_path: Path, k: int = DEFAULT_K) -> list[str]:
    """Fit one MDI forest on all training rows and freeze the top-k token list."""
    data = _load_matrix_data(input_dir, MODE_FULL)
    train_index, validation_index = _split_indices(data.rows)
    labels = _labels(data.rows)
    train_classes = _require_classes(labels, train_index, "Training split")

    forest = _fit_forest(data.matrix[train_index], labels[train_index])
    selected = sorted(top_k(forest.feature_importances_, data.tokens, k))
    shortfall = max(0, k - len(data.tokens))

    evaluation_forest = _fit_forest(_select_columns(data, selected)[train_index], labels[train_index])
    metrics = _validation_metrics(
        evaluation_forest, _select_columns(data, selected)[validation_index],
        labels[validation_index], train_classes)

    report = _report_header(data, MODE_FULL, k, selected, shortfall,
                            len(train_index), len(validation_index))
    report["validation"] = metrics

    _write_json(output_path, selected)
    _write_json(report_path, report)
    return selected


def select_seg4(input_dir: Path, output_path: Path, report_path: Path, k: int = DEFAULT_K) -> list[str]:
    """Fit one MDI forest per segment and freeze the uncapped union of their top-k lists."""
    data = _load_matrix_data(input_dir, MODE_SEG4)
    train_index, validation_index = _split_indices(data.rows)
    labels = _labels(data.rows)
    _require_classes(labels, train_index, "Training split")

    per_segment = []
    for segment in SEGMENTS:
        segment_index = [index for index in train_index
                         if data.rows[index]["segment"] == segment]
        if not segment_index:
            raise ValueError("Segment %d has no training rows; the segmented selector needs all "
                             "four segments in the training split" % segment)
        _require_classes(labels, segment_index, "Segment %d training rows" % segment)
        forest = _fit_forest(data.matrix[segment_index], labels[segment_index])
        per_segment.append(sorted(top_k(forest.feature_importances_, data.tokens, k)))

    selected = union_tokens(per_segment)
    shortfall = max(0, k - len(data.tokens))

    evaluation_forest = _fit_forest(_select_columns(data, selected)[train_index], labels[train_index])
    metrics = _validation_metrics(
        evaluation_forest, _select_columns(data, selected)[validation_index],
        labels[validation_index], np.unique(labels[train_index]))

    report = _report_header(data, MODE_SEG4, k, selected, shortfall,
                            len(train_index), len(validation_index))
    report["unionCount"] = len(selected)
    report["perSegmentCounts"] = [len(tokens) for tokens in per_segment]
    report["perSegmentTokens"] = [list(tokens) for tokens in per_segment]
    report["validation"] = metrics

    _write_json(output_path, selected)
    _write_json(report_path, report)
    return selected


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description="Top-k MDI feature selection for JSON-Bag matrices")
    parser.add_argument("--input", required=True, type=Path, help="matrix directory (full/ or seg4/)")
    parser.add_argument("--output", type=Path,
                        help="selected token JSON file (default: features-top500[-seg4].json)")
    parser.add_argument("--report", type=Path,
                        help="selection report JSON file (default: selection-report-top500[-seg4].json)")
    parser.add_argument("--mode", required=True, choices=(MODE_FULL, MODE_SEG4))
    parser.add_argument("--k", type=int, default=DEFAULT_K)
    args = parser.parse_args(argv)

    input_dir = Path(args.input)
    try:
        meta = _read_json(input_dir / META_FILE)
    except (OSError, json.JSONDecodeError) as error:
        print("error: could not read %s: %s" % (input_dir / META_FILE, error), file=sys.stderr)
        return 2
    if meta.get("mode") != args.mode:
        print("error: --mode %s does not match matrix-meta.json mode %r"
              % (args.mode, meta.get("mode")), file=sys.stderr)
        return 2

    default_output, default_report = DEFAULT_OUTPUT_NAMES[args.mode]
    features_dir = input_dir.resolve().parent
    output = args.output or features_dir / default_output
    report = args.report or features_dir / default_report

    try:
        if args.mode == MODE_FULL:
            selected = select_full(input_dir, output, report, k=args.k)
        else:
            selected = select_seg4(input_dir, output, report, k=args.k)
    except (OSError, ValueError, json.JSONDecodeError) as error:
        print("error: %s" % error, file=sys.stderr)
        return 2

    print("Selected %d of %s tokens for %s mode"
          % (len(selected), meta.get("columns"), args.mode))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
