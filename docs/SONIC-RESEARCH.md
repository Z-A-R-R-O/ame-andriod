# A.M.E M2 — SONIC FLOW Research Notes

**Date:** 2026-12-31  
**Policy:** Separate **documented product behavior**, **open-source implementation evidence**, **engineering hypotheses**, and **measured A.M.E results**. Never invent proprietary internals.

## 1. Documented Product Behavior (Interaction Patterns)

- **Wispr Flow** (https://wisprflow.ai/): Emphasizes user-controlled continuous dictation (toggle hands-free / hold-to-talk), tolerant pause handling without abrupt timer cutoffs, spoken self-correction, formatting cleanup separated from raw speech, and user-managed personal dictionary. *(Proprietary internals are not public and are not speculated on here.)*
- **Open-source local dictation tools** — **Handy** (https://github.com/cjpais/Handy), **VoiceInk** (https://github.com/Beingpax/VoiceInk), **Superwhisper** (https://superwhisper.com/): Converge on explicit start/stop or push-to-talk session ownership, keeping the mic open through natural pauses, local Whisper/Parakeet/Sherpa decoding after user stop (or chunked streaming previews), and separate formatting/post-processing passes.

## 2. Open-Source Technical Foundations (Verified Installed / Available)

| Component | License / Source | Key Finding for A.M.E | Adoption Decision |
|---|---|---|---|
| **Android `AudioRecord` / FGS mic** | Android SDK 26–37 docs (https://developer.android.com/develop/background-work/services/fg-service-types#microphone) | Requires `RECORD_AUDIO` + foreground service `microphone` type for background capture; single active reader prevents underruns/focus fights. | **Keep** single `MicCaptureLeaseManager` + `AoraSentinelService`. |
| **Sherpa-ONNX** | Apache 2.0 (https://github.com/k2-fsa/sherpa-onnx) | Already integrated (`2.0.4` static AAR). Supports `zipformer-en-streaming` (English-only), `whisper-base-int8`, `whisper-small-int8`, `omnilingual-300m-int8`, and `silero_vad.int8.onnx`. | **Keep**; fix routing so English-only Zipformer never hijacks `languageCode == ""`. |
| **Whisper.cpp** | MIT (https://github.com/ggml-org/whisper.cpp) | Already integrated via `ame_whisper_jni.cpp` with `ggml-large-v3-turbo-q5_0.bin` (`547M` on S24). High multilingual accuracy for EN/TA/Tanglish when given full complete utterances. | **Keep**; benchmark on S24 against Sherpa INT8 models using identical PCM. |
| **Silero VAD** | MIT (https://github.com/snakers4/silero-vad) | Good at speech region detection, **not** an interaction lifecycle controller. Short `minSilenceDuration` fragments hesitant thoughts. | **Keep** for speech region tracking only; never let VAD kill `FLOW` sessions. |
| **GTCRN** | MIT (https://github.com/Xiaobin-Rong/gtcrn) | Lightweight neural speech enhancement (`gtcrn_simple.onnx`). Risk: can attenuate quiet Tamil/English consonants when stacked with platform `NoiseSuppressor` / AGC. | **A/B benchmark** raw vs GTCRN on identical S24 owner audio before keeping enabled by default. |
| **Omnilingual 1B / AI4Bharat Indic-Transcribe** | Research candidates (https://github.com/facebookresearch/omnilingual-asr, https://github.com/AI4Bharat/Indic-Transcribe) | Promising for Indic/Tamil code-switching, but require checking RAM/latency/quantization feasibility on S24 Exynos 2400 before adding any dependency. | **Research only** — no production dependency until benchmarked. |

## 3. Engineering Hypotheses (To Be Measured on S24)

1. Switching manual dictation to `FLOW` (explicit Done/Cancel) eliminates **100%** of premature pause-induced session closures.
2. Routing `languageCode == ""` (auto/multilingual) away from English-only `zipformer-en-streaming` immediately reduces Tamil/Tanglish gibberish.
3. Extending `NATURAL` pause windows (`0.95s` BALANCED / `1.20s` ACCURATE, `1.50–1.80s` on incomplete clauses) preserves mid-sentence pauses without excessive turn latency.
4. Comparing raw audio vs GTCRN on real Tamil/Tanglish recordings will reveal whether GTCRN helps or hurts quiet syllable recall.

## 4. Measured A.M.E Results So Far

- **Unit tests:** M1 `1726/1726` passed on CI run `52968327564`.
- **S24 migration & smoke:** Completed on `SM-S921B` (Android 17 / SDK 37, Exynos 2400 `s5e9945`), all 5 ASR models verified on device (`zipformer-en-streaming`, `whisper-base-int8`, `whisper-small-int8`, `omnilingual-300m-int8`, `whisper-large-v3-turbo-q5`).
- **Owner-spoken WER/CER benchmarks:** Pending 30-utterance corpus in `e:\A.M.E\.m2-sonic-corpus\`.
