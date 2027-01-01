#!/usr/bin/env python3
"""M2 SONIC P3 — Owner-guided 30-utterance corpus helper (saves outside Git)."""
from __future__ import annotations

import json
import sys
import wave
from pathlib import Path

DEFAULT_PROMPTS = Path(__file__).with_name("prompts_30.json")
DEFAULT_OUT = Path(r"E:\A.M.E\.m2-sonic-corpus")


def validate_wav(path: Path) -> tuple[bool, str]:
    try:
        with wave.open(str(path), "rb") as wf:
            ch = wf.getnchannels()
            sw = wf.getsampwidth()
            fr = wf.getframerate()
            frames = wf.getnframes()
        dur = frames / float(fr) if fr else 0.0
        ok = (ch == 1 and sw == 2 and fr == 16000 and dur >= 0.4)
        return ok, f"ch={ch} width={sw*8}bit rate={fr}Hz dur={dur:.2f}s"
    except Exception as exc:
        return False, f"unreadable: {exc}"


def status_report(prompts_path: Path, out_dir: Path) -> int:
    prompts = json.loads(prompts_path.read_text(encoding="utf-8"))
    out_dir.mkdir(parents=True, exist_ok=True)
    done = 0
    invalid = 0
    print(f"Corpus dir: {out_dir}")
    for p in prompts:
        wav = out_dir / f"{p['id']}.wav"
        if not wav.exists():
            print(f"[MISSING] {p['id']} ({p['lang']}/{p['category']}): {p['expected']}")
            continue
        ok, info = validate_wav(wav)
        if ok:
            done += 1
            print(f"[OK]      {p['id']} ({info})")
        else:
            invalid += 1
            print(f"[INVALID] {p['id']} ({info}) — re-record 16kHz mono 16-bit PCM")
    print(f"\nProgress: {done}/{len(prompts)} valid, {invalid} invalid, {len(prompts)-done-invalid} missing")
    return 0 if done == len(prompts) and invalid == 0 else 1


def main(argv: list[str]) -> int:
    prompts_path = Path(argv[1]) if len(argv) > 1 else DEFAULT_PROMPTS
    out_dir = Path(argv[2]) if len(argv) > 2 else DEFAULT_OUT
    return status_report(prompts_path, out_dir)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
