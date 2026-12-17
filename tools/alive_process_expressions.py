#!/usr/bin/env python3
"""
PROJECT ALIVE — Development-Time Expression Asset Processing Pipeline (Section 12).

Audits raw expression candidates (from GPU Kokoro af_heart and Chatterbox ame_synth),
verifies RMS energy / peak clipping / F0 pitch alignment against White baseline,
trims dead silence cleanly while preserving natural breathing and vocal tails,
normalizes perceived loudness to match Kokoro af_heart, applies smooth 12 ms edge fades,
rejects clips containing unintended spoken hallucinations (via ASR log metrics),
outputs compact 24 kHz mono 16-bit PCM WAV assets (and optional manifest.json).
"""
import hashlib
import json
import math
import os
import re
import struct
import sys
import wave
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import numpy as np

TARGET_SR = 24_000
TARGET_RMS = 0.085  # Matches GPU Kokoro af_heart typical conversational loudness (~ -21.4 dBFS)
PEAK_LIMIT = 0.85
EDGE_FADE_MS = 12.0
SILENCE_THRESHOLD = 0.008
LEAD_BREATH_PAD_MS = 35.0
TAIL_RELEASE_PAD_MS = 85.0

REJECT_WORDS_FOR_NONVERBAL = frozenset(
    {
        "indian", "sending", "katie", "e2d", "tash", "thursday", "tin",
        "thank", "hello", "goodbye", "actually", "today", "question",
        "owe", "owl", "hay", "you", "wait", "hamilton", "hamilled",
    }
)


def read_wav_mono_24k(path: Path) -> np.ndarray:
    with wave.open(str(path), "rb") as wf:
        ch = wf.getnchannels()
        sr = wf.getframerate()
        n = wf.getnframes()
        raw = wf.readframes(n)
    pcm = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
    if ch > 1:
        pcm = pcm.reshape(-1, ch).mean(axis=1)
    if sr != TARGET_SR and sr > 0 and len(pcm) > 0:
        new_len = max(1, int(round(len(pcm) * TARGET_SR / float(sr))))
        x_old = np.linspace(0.0, 1.0, len(pcm), endpoint=False)
        x_new = np.linspace(0.0, 1.0, new_len, endpoint=False)
        pcm = np.interp(x_new, x_old, pcm).astype(np.float32)
    return pcm


def write_wav_mono_24k(path: Path, pcm: np.ndarray) -> Tuple[int, str]:
    path.parent.mkdir(parents=True, exist_ok=True)
    clamped = np.clip(pcm, -1.0, 1.0)
    int16 = np.round(clamped * 32767.0).astype("<i2")
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(TARGET_SR)
        wf.writeframes(int16.tobytes())
    raw_bytes = path.read_bytes()
    sha = hashlib.sha256(raw_bytes).hexdigest()
    return len(raw_bytes), sha


def trim_and_normalize(pcm: np.ndarray, is_airflow: bool = False) -> Tuple[np.ndarray, float, float]:
    if len(pcm) == 0:
        return pcm, 0.0, 0.0
    # Smooth envelope over 10 ms windows so we don't chop soft breath/sigh onsets or tails
    win = max(1, int(TARGET_SR * 0.010))
    abs_p = np.abs(pcm)
    if len(abs_p) >= win:
        kernel = np.ones(win, dtype=np.float32) / float(win)
        env = np.convolve(abs_p, kernel, mode="same")
    else:
        env = abs_p
    thresh = (0.0018 if is_airflow else SILENCE_THRESHOLD * 0.65)
    active = np.where(env >= thresh)[0]
    if len(active) == 0:
        return np.zeros(0, dtype=np.float32), 0.0, 0.0
    lead_pad = int(TARGET_SR * (LEAD_BREATH_PAD_MS / 1000.0))
    tail_pad = int(TARGET_SR * (TAIL_RELEASE_PAD_MS / 1000.0))
    start = max(0, int(active[0]) - lead_pad)
    end = min(len(pcm), int(active[-1]) + tail_pad + 1)
    trimmed = pcm[start:end].copy()

    # Breath/sigh/gasp vocalizations are naturally quieter unvoiced airflow (~0.002-0.015 RMS)
    target_rms = 0.036 if is_airflow else TARGET_RMS

    rms = float(np.sqrt(np.mean(trimmed * trimmed))) if len(trimmed) > 0 else 0.0
    if rms > 1e-4:
        gain = min(4.0 if is_airflow else 3.2, target_rms / rms)
        trimmed = trimmed * gain
    peak = float(np.max(np.abs(trimmed))) if len(trimmed) > 0 else 0.0
    if peak > PEAK_LIMIT:
        trimmed = trimmed * (PEAK_LIMIT / peak)

    fade_n = min(len(trimmed) // 4, int(TARGET_SR * (EDGE_FADE_MS / 1000.0)))
    if fade_n > 1:
        t = np.linspace(0.0, math.pi * 0.5, fade_n, dtype=np.float32)
        fade_in = np.sin(t) ** 2
        fade_out = np.cos(t) ** 2
        trimmed[:fade_n] *= fade_in
        trimmed[-fade_n:] *= fade_out

    final_rms = float(np.sqrt(np.mean(trimmed * trimmed))) if len(trimmed) > 0 else 0.0
    final_peak = float(np.max(np.abs(trimmed))) if len(trimmed) > 0 else 0.0
    return trimmed, final_rms, final_peak


def parse_metrics(metrics_path: Path) -> Tuple[float, Dict[str, dict]]:
    white_f0 = 200.0
    records: Dict[str, dict] = {}
    if not metrics_path.exists():
        return white_f0, records
    for line in metrics_path.read_text(encoding="utf-8", errors="ignore").splitlines():
        if line.startswith("WHITE_REF "):
            m = re.search(r"f0=([0-9.]+)", line)
            if m:
                white_f0 = float(m.group(1))
        elif line.startswith("CAND "):
            cid = re.search(r"id=(\S+)", line)
            cat = re.search(r"cat=(\S+)", line)
            src = re.search(r"src=(\S+)", line)
            f0m = re.search(r"f0=([0-9.]+)", line)
            asrm = re.search(r'asr="(.*?)"', line)
            if cid:
                records[cid.group(1)] = {
                    "category": cat.group(1) if cat else "general",
                    "source": src.group(1) if src else "unknown",
                    "f0": float(f0m.group(1)) if f0m else 0.0,
                    "asr": asrm.group(1) if asrm else "",
                }
    return white_f0, records


CONTEXT_RULES = {
    "laughter": (["PLAYFUL", "EVERYDAY", "CELEBRATION", "AMUSED"], ["CONCERN", "WORRIED", "SAD", "FRUSTRATED", "FOCUSED"]),
    "warmth": (["AFFECTIONATE", "CARING", "EVERYDAY", "GRATITUDE"], ["FRUSTRATED", "FOCUSED"]),
    "surprise": (["SURPRISE", "CURIOUS", "PLAYFUL", "CELEBRATION"], ["SAD", "TIRED"]),
    "thoughtfulness": (["THOUGHTFUL", "CURIOUS", "EVERYDAY", "FOCUSED"], ["CELEBRATION"]),
    "frustration": (["PLAYFUL", "FRUSTRATED", "DISAPPOINTED"], ["CONCERN", "SAD", "FOCUSED"]),
    "calmness": (["CALM", "CARING", "TIRED", "CONCERN"], ["CELEBRATION"]),
    "celebration": (["CELEBRATION", "EXCITED", "HAPPY"], ["CONCERN", "WORRIED", "SAD", "FRUSTRATED", "FOCUSED"]),
}

EVENT_TYPE_MAP = {
    "laughter": "LAUGH",
    "warmth": "AWW",
    "surprise": "GASP",
    "thoughtfulness": "HUM",
    "frustration": "GROAN",
    "calmness": "SIGH",
    "celebration": "LAUGH",
}


def process_pilot(raw_dir: Path, out_assets_dir: Path) -> int:
    metrics_path = raw_dir / "pilot_metrics.txt"
    white_f0, meta = parse_metrics(metrics_path)
    out_assets_dir.mkdir(parents=True, exist_ok=True)
    # Clear old generated files in asset output dir before regenerating manifest
    for old in out_assets_dir.glob("*.wav"):
        old.unlink()

    manifest_entries: List[dict] = []
    rejected_entries: List[dict] = []

    for wav_path in sorted(raw_dir.glob("*.wav")):
        cid = wav_path.stem
        if cid == "ref_white_baseline":
            continue
        pcm = read_wav_mono_24k(wav_path)
        is_airflow = any(k in cid for k in ("sigh", "gasp", "breath"))
        trimmed, rms, peak = trim_and_normalize(pcm, is_airflow=is_airflow)
        dur_ms = int(round(len(trimmed) * 1000.0 / TARGET_SR))
        info = meta.get(cid, {})
        cat = info.get("category", "general")
        src = info.get("source", "kokoro" if cid.startswith("kok_") else "cb_ame_synth")
        f0 = float(info.get("f0", 0.0))
        asr_text = info.get("asr", "").strip()
        asr_words = set(re.findall(r"[a-z0-9]+", asr_text.lower()))

        # Event subtype refinement
        event_type = EVENT_TYPE_MAP.get(cat, "SPEECH")
        if "chuckle" in cid:
            event_type = "CHUCKLE"
        elif "giggle" in cid:
            event_type = "GIGGLE"
        elif "huh" in cid:
            event_type = "GASP"
        elif "breath" in cid:
            event_type = "BREATH"

        # Rejection checks:
        # 1) Empty / clipped / too long for atomic vocalization (> 2600 ms)
        # 2) Unintended spoken hallucinations detected on nonverbal clips
        # 3) Gross pitch mismatch (> 45% deviation from Kokoro White F0 when voiced)
        is_airflow = any(k in cid for k in ("sigh", "gasp", "breath"))
        min_rms = 0.008 if is_airflow else 0.015
        min_dur = 110 if is_airflow else 140
        reject_reason: Optional[str] = None
        if len(trimmed) < int(TARGET_SR * (min_dur / 1000.0)) or rms < min_rms:
            reject_reason = f"silent_or_too_short(durMs={dur_ms},rms={rms:.4f})"
        elif dur_ms > 2600:
            reject_reason = f"too_long_possible_babble(durMs={dur_ms},asr={asr_text!r})"
        elif any(w in REJECT_WORDS_FOR_NONVERBAL for w in asr_words):
            reject_reason = f"hallucinated_words(asr={asr_text!r})"
        elif src.startswith("cb") and f0 > 40.0 and abs(f0 - white_f0) / max(white_f0, 100.0) > 0.45:
            reject_reason = f"pitch_mismatch(f0={f0:.1f},whiteF0={white_f0:.1f})"

        if reject_reason is not None:
            rejected_entries.append({"assetId": cid, "source": src, "durMs": dur_ms, "f0Hz": f0, "asr": asr_text, "reason": reject_reason})
            continue

        out_wav = out_assets_dir / f"{cid}.wav"
        file_bytes, sha256 = write_wav_mono_24k(out_wav, trimmed)
        suitable, inappropriate = CONTEXT_RULES.get(cat, (["EVERYDAY"], []))
        intensity = 0.72 if ("delighted" in cid or "laugh" in cid or "gasp_huh" in cid) else 0.52
        license_str = "Apache-2.0 (Kokoro-82M af_heart)" if src == "kokoro" else "MIT (Chatterbox Turbo conditioned on Apache-2.0 Kokoro af_heart ref)"

        manifest_entries.append(
            {
                "assetId": cid,
                "fileName": out_wav.name,
                "category": cat,
                "eventType": event_type,
                "intensity": intensity,
                "durationMs": dur_ms,
                "sampleRateHz": TARGET_SR,
                "fileBytes": file_bytes,
                "rms": round(rms, 4),
                "peak": round(peak, 4),
                "f0Hz": round(f0, 1),
                "speakerReference": "kokoro_af_heart_ame_white",
                "sourceModel": src,
                "sha256": sha256,
                "license": license_str,
                "approvalStatus": "PILOT_CURATED_PENDING_OWNER_LISTEN",
                "asrCheck": asr_text,
                "suitableContexts": suitable,
                "inappropriateContexts": inappropriate,
            }
        )

    manifest = {
        "schemaVersion": 1,
        "whiteBaselineF0Hz": round(white_f0, 1),
        "targetSampleRateHz": TARGET_SR,
        "approvedCount": len(manifest_entries),
        "rejectedCount": len(rejected_entries),
        "totalBytes": sum(e["fileBytes"] for e in manifest_entries),
        "assets": manifest_entries,
        "rejected": rejected_entries,
    }
    manifest_out = out_assets_dir / "manifest.json"
    manifest_out.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"Processed {len(manifest_entries)} approved + {len(rejected_entries)} rejected -> {manifest_out} ({manifest['totalBytes']/1024:.1f} KB)")
    return 0


if __name__ == "__main__":
    raw = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(r"C:\Ame\pulse-evidence\alive\pilot_raw\alive_pilot")
    out = Path(sys.argv[2]) if len(sys.argv) > 2 else Path(r"C:\Ame\ame-andriod\upstream\opendroid\app\src\main\assets\alive_expressions")
    raise SystemExit(process_pilot(raw, out))
