# A.M.E M2 — SONIC FLOW Root-Cause Report (P0 Premature Microphone Closure)

**Date:** 2026-12-31  
**Branch:** `refactor/ame-daily-use-m2`  
**Base M1 reference:** `29fc8ed5cd086c99695d10af8408561f682b6fd3`

## Summary

Premature microphone closure and low recognition accuracy are **pipeline architecture defects**, not merely ASR model quality issues. Every manual tap-to-talk, dictation, and voice query ran through a single countdown-timer endpointing path in `LocalWhisperSpeechProvider.kt` with **no** separation between `FLOW` (user-controlled continuous listening), `NATURAL` (adaptive conversational end-of-turn), and `PRECISION` (hold-to-record).

## Exact Premature Stop Triggers Found

| # | Stop Reason | File & Line | Observed Defect |
|---|---|---|---|
| 1 | `vad_segment_direct` | `LocalWhisperSpeechProvider.kt:364–366` | Any completed VAD segment immediately terminated the **entire microphone capture session**. |
| 2 | `adaptive_vad_hangover` | `LocalWhisperSpeechProvider.kt:368–370`, `938–984` | Normal pause cutoff was **0.50–0.74 s** (`0.36–0.50 s` for short partial text!). Any 1–10 s human pause killed the mic immediately. |
| 3 | `acoustic_silence_ceiling` | `LocalWhisperSpeechProvider.kt:372–374`, `995–1002` | Parallel RMS silence timer closed the mic even when VAD still reported active speech (capped at `1.45 s`). |
| 4 | `MAX_INITIAL_SILENCE_SAMPLES` / `noSpeechWatchdogFuture` | `LocalWhisperSpeechProvider.kt:193–197`, `376–395` | Initial hesitation before speaking killed the session automatically. |
| 5 | `MAX_UTTERANCE_SAMPLES` (25 s) | `LocalWhisperSpeechProvider.kt:46`, `396–399` | Hard-capped dictation at 25 seconds, truncating long thoughts. |

## Additional Accuracy & Safety Defects Found

| # | Defect | File & Line | Root Cause |
|---|---|---|---|
| 6 | English-only ASR hijacking multilingual input | `LocalWhisperSpeechProvider.kt:148–152`, `569–583` | `languageCode.isBlank()` (auto/Tamil/Tanglish) allowed `zipformer-en-streaming` to run and finalize with hardcoded `detectedLanguage = "en"`. |
| 7 | Uncalibrated SNR reported as `HIGH` confidence | `LocalWhisperSpeechProvider.kt:1112–1133` | `estimatedSnrDb >= 14f && transcript.length >= 6` emitted `AsrConfidenceLevel.HIGH`, even on hallucinated text. |
| 8 | Narrow silence hallucination list | `LocalWhisperSpeechProvider.kt:1078–1082` | Missed common Whisper silence hallucinations (`"thank you"`, `"thanks"`, `"blank_audio"`, `"[music]"`, `"(silence)"`, `"subscribe"`). |

## Fix Strategy

- **P0/P1:** Introduce `ListeningPolicy` (`FLOW`, `NATURAL`, `PRECISION`) on `SpeechRecognitionOptions` backed by the **same single authoritative capture session**. Under `FLOW` and `PRECISION`, disable all 4 automatic stop timers (`vad_segment_direct`, `adaptive_vad_hangover`, `acoustic_silence_ceiling`, `initial_no_speech_timeout`) and extend the bounded safety buffer. Record `lastStopReason` (diagnostics only — zero audio/transcripts).
- **P2–P4:** Keep fixes #6–#8 in place (`isExplicitEnglish`, `uncalibrated_acoustic_snr` → `UNKNOWN`, expanded hallucination filter, extended `NATURAL` pause windows).
