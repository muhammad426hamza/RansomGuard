#!/usr/bin/env python3
"""Run bounded, benign in-memory profiles through the real RansomGuard JSON worker."""

from __future__ import annotations

import argparse
import base64
import gzip
import json
import math
import random
import subprocess
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


PNG_1X1 = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/YMcAAAAASUVORK5CYII="
)


def entropy(data: bytes) -> float:
    if not data:
        return 0.0
    counts = Counter(data)
    size = len(data)
    return -sum((count / size) * math.log2(count / size) for count in counts.values())


def file_event(event_type: str, path: str, sample: bytes | None = None,
               baseline_entropy: float | None = None) -> dict[str, Any]:
    payload: dict[str, Any] = {"filePath": path, "source": "benign-calibration-fixture"}
    if sample is not None:
        payload["sampleBase64"] = base64.b64encode(sample).decode("ascii")
    if baseline_entropy is not None:
        payload["baselineEntropy"] = baseline_entropy
    return {"eventType": event_type, "payloadJson": json.dumps(payload, separators=(",", ":"))}


def activity_event(event_type: str, index: int) -> dict[str, Any]:
    payload = {"filePath": f"synthetic/rapid-{index:03d}.txt", "source": "benign-calibration-fixture"}
    return {"eventType": event_type, "payloadJson": json.dumps(payload, separators=(",", ":"))}


def profiles() -> list[dict[str, Any]]:
    text_before = b"A small ordinary report with a few words.\n"
    text_after = b"A small ordinary report with a few more words and one routine edit.\n"
    repeated_before = b"A" * 4096
    repeated_after = b"B" * 4096
    random_bytes = random.Random(426).randbytes(4096)
    compressible_text = (b"RansomGuard benign archive fixture; reports and notes only.\n" * 64)
    compressed_bytes = gzip.compress(compressible_text, mtime=0)
    image_entropy = entropy(PNG_1X1)

    return [
        {
            "name": "normal_text_modification",
            "description": "One ordinary text edit from a benign short prior version.",
            "events": [file_event("FILE_MODIFIED", "safe/text/report.txt", text_after, entropy(text_before))],
        },
        {
            "name": "repetitive_file_modification",
            "description": "One benign rewrite from one repeated byte value to another.",
            "events": [file_event("FILE_MODIFIED", "safe/repetitive/cache.bin", repeated_after,
                                  entropy(repeated_before))],
        },
        {
            "name": "deterministic_random_byte_file_created",
            "description": "One generated 4 KiB random-byte file creation with no prior baseline.",
            "events": [file_event("FILE_CREATED", "safe/random/generated.bin", random_bytes)],
        },
        {
            "name": "random_byte_file_rewritten",
            "description": "One generated 4 KiB random-byte rewrite with a low-entropy prior baseline.",
            "events": [file_event("FILE_MODIFIED", "safe/random/rewrite.bin", random_bytes, 1.0)],
        },
        {
            "name": "compressed_file_created",
            "description": "One deterministic gzip file creation from benign text; no prior baseline.",
            "events": [file_event("FILE_CREATED", "safe/archive/report.txt.gz", compressed_bytes)],
        },
        {
            "name": "compressed_file_rewritten",
            "description": "A benign gzip representation replaces its uncompressed text baseline.",
            "events": [file_event("FILE_MODIFIED", "safe/archive/report.txt.gz", compressed_bytes,
                                  entropy(compressible_text))],
        },
        {
            "name": "image_file_created",
            "description": "One embedded valid 1x1 PNG fixture creation with no prior baseline.",
            "events": [file_event("FILE_CREATED", "safe/image/one-pixel.png", PNG_1X1)],
        },
        {
            "name": "unchanged_image_rewrite",
            "description": "One harmless rewrite of the same 1x1 PNG bytes; baseline entropy is measured from that fixture.",
            "events": [file_event("FILE_MODIFIED", "safe/image/one-pixel.png", PNG_1X1, image_entropy)],
        },
        {
            "name": "twenty_ordinary_modifications",
            "description": "Twenty simulated FILE_MODIFIED event records with no sampled bytes and no file-system writes.",
            "events": [activity_event("FILE_MODIFIED", index) for index in range(20)],
        },
        {
            "name": "one_hundred_ordinary_modifications",
            "description": "One hundred simulated FILE_MODIFIED event records in a bounded batch; no file-system writes.",
            "events": [activity_event("FILE_MODIFIED", index) for index in range(100)],
        },
    ]


def run_profile(worker: Path, profile: dict[str, Any]) -> dict[str, Any]:
    request = {
        "schemaVersion": 1,
        "messageType": "ANALYSIS_REQUEST",
        "events": profile["events"],
    }
    completed = subprocess.run(
        [str(worker), "--cpu-workers", "1"],
        input=json.dumps(request, separators=(",", ":")) + "\n",
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=30,
        check=False,
    )
    if completed.returncode != 0:
        raise RuntimeError(
            f"Native worker failed for {profile['name']} (exit {completed.returncode}): "
            f"{completed.stderr.strip()}"
        )
    try:
        response = json.loads(completed.stdout)
        output = response["output"]
        risk = output["risk"]
        activity = output["activity"]
        execution = output["execution"]
    except (json.JSONDecodeError, KeyError, TypeError) as error:
        raise RuntimeError(f"Native worker returned an unexpected response for {profile['name']}") from error

    return {
        "name": profile["name"],
        "description": profile["description"],
        "eventCount": len(profile["events"]),
        "sampleCount": activity["sampleCount"],
        "activity": {
            "created": activity["created"],
            "modified": activity["modified"],
            "deleted": activity["deleted"],
            "renamed": activity["renamed"],
            "meanEntropyBitsPerByte": activity["meanEntropyBitsPerByte"],
            "maxEntropyBitsPerByte": activity["maxEntropyBitsPerByte"],
            "meanEntropyDeltaBitsPerByte": activity["meanEntropyDeltaBitsPerByte"],
            "highEntropyChangeCount": activity["highEntropyChangeCount"],
        },
        "risk": {
            "score": risk["score"],
            "severity": risk["severity"],
            "reasons": risk["reasons"],
            "modelCalibration": risk["modelCalibration"],
        },
        "executionBackend": execution["backend"],
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--worker", required=True, type=Path, help="Path to the built rg_json_worker executable")
    parser.add_argument("--output", type=Path, help="Optional JSON file for the sample-free measured results")
    arguments = parser.parse_args()
    worker = arguments.worker.resolve()
    if not worker.is_file():
        parser.error(f"native worker does not exist: {worker}")

    results = [run_profile(worker, profile) for profile in profiles()]
    document = {
        "schemaVersion": 1,
        "generatedAtUtc": datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z"),
        "worker": worker.name,
        "executionMode": "CPU serial reference; no GPU is required for risk-score evaluation",
        "methodology": (
            "Benign byte fixtures are generated in memory and sent to the real native JSON worker. "
            "Synthetic rapid-activity profiles are event records only; the script creates or modifies no files. "
            "The artifact contains scores and derived features, not the input sample bytes."
        ),
        "groundTruth": "Known benign test fixtures only; no malicious samples, accuracy labels, or accuracy claims.",
        "profiles": results,
    }
    serialized = json.dumps(document, indent=2, sort_keys=False) + "\n"
    if arguments.output:
        arguments.output.parent.mkdir(parents=True, exist_ok=True)
        arguments.output.write_text(serialized, encoding="utf-8")
        print(f"Wrote sample-free risk evaluation results to {arguments.output}")
    else:
        print(serialized, end="")
    for result in results:
        print(f"{result['name']}: {result['risk']['score']:.2f} {result['risk']['severity']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
