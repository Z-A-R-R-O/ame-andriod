#!/usr/bin/env python3
"""M2 SONIC REBUILD — Controlled ASR/Intent scoring helper (Unicode-safe, zero private audio logged)."""
from __future__ import annotations

import json
import re
import sys
import unicodedata
from pathlib import Path
from typing import Dict, List, Sequence, Tuple


def normalize_text(text: str) -> str:
    """Unicode NFC + lowercase + strip punctuation while preserving Tamil and Latin scripts."""
    n = unicodedata.normalize("NFC", text).lower()
    cleaned = []
    for ch in n:
        cat = unicodedata.category(ch)
        if cat.startswith(("L", "M", "N")) or ch.isspace():
            cleaned.append(ch)
        else:
            cleaned.append(" ")
    return re.sub(r"\s+", " ", "".join(cleaned)).strip()


def levenshtein(a: Sequence, b: Sequence) -> int:
    if not a:
        return len(b)
    if not b:
        return len(a)
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, start=1):
        curr = [i] + [0] * len(b)
        for j, cb in enumerate(b, start=1):
            cost = 0 if ca == cb else 1
            curr[j] = min(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
        prev = curr
    return prev[-1]


def compute_wer(ref: str, hyp: str) -> float:
    r = normalize_text(ref).split()
    h = normalize_text(hyp).split()
    if not r:
        return 0.0 if not h else 1.0
    return levenshtein(r, h) / len(r)


def compute_cer(ref: str, hyp: str) -> float:
    r = normalize_text(ref).replace(" ", "")
    h = normalize_text(hyp).replace(" ", "")
    if not r:
        return 0.0 if not h else 1.0
    return levenshtein(list(r), list(h)) / len(r)


def score_results(prompts: List[Dict], results: List[Dict]) -> Dict:
    by_id = {p["id"]: p for p in prompts}
    totals = {"count": 0, "exact_intent": 0, "hallucinations": 0, "clipped": 0, "premature_end": 0}
    by_lang: Dict[str, Dict] = {}
    wer_sum = 0.0
    cer_sum = 0.0

    for row in results:
        pid = row["id"]
        if pid not in by_id:
            continue
        p = by_id[pid]
        lang = p["lang"]
        bucket = by_lang.setdefault(lang, {"count": 0, "wer_sum": 0.0, "cer_sum": 0.0, "intent_ok": 0})
        wer = compute_wer(p["expected"], row.get("transcript", ""))
        cer = compute_cer(p["expected"], row.get("transcript", ""))
        intent_ok = row.get("observed_intent") == p["expected_intent"]
        tags = set(row.get("tags", []))

        totals["count"] += 1
        totals["exact_intent"] += int(intent_ok)
        totals["hallucinations"] += int("HALLUCINATION" in tags)
        totals["clipped"] += int("CLIP_LEAD" in tags or "CLIP_TAIL" in tags)
        totals["premature_end"] += int("PREMATURE_END" in tags)
        wer_sum += wer
        cer_sum += cer

        bucket["count"] += 1
        bucket["wer_sum"] += wer
        bucket["cer_sum"] += cer
        bucket["intent_ok"] += int(intent_ok)

    n = totals["count"] or 1
    return {
        "n": totals["count"],
        "mean_wer": round(wer_sum / n, 4),
        "mean_cer": round(cer_sum / n, 4),
        "intent_accuracy": round(totals["exact_intent"] / n, 4),
        "hallucination_count": totals["hallucinations"],
        "clipped_count": totals["clipped"],
        "premature_end_count": totals["premature_end"],
        "by_lang": {
            lang: {
                "n": b["count"],
                "mean_wer": round(b["wer_sum"] / b["count"], 4),
                "mean_cer": round(b["cer_sum"] / b["count"], 4),
                "intent_accuracy": round(b["intent_ok"] / b["count"], 4),
            }
            for lang, b in sorted(by_lang.items())
        },
    }


def main(argv: List[str]) -> int:
    if len(argv) < 3:
        print("Usage: sonic_score.py <prompts.json> <results.jsonl>", file=sys.stderr)
        return 2
    prompts = json.loads(Path(argv[1]).read_text(encoding="utf-8"))
    results = [json.loads(line) for line in Path(argv[2]).read_text(encoding="utf-8").splitlines() if line.strip()]
    summary = score_results(prompts, results)
    print(json.dumps(summary, indent=2, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
