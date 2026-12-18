# HEAR VII CRYSTAL REPORT
## Live S24 Audio Pipeline Corrections & Multi-Model Offline ASR Benchmark

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Live Galaxy S24 (`SM-S921B`) Root Causes Fixed

1. **Double Hardware/Software Audio Processing Suppression:**
   - `AndroidWakeAudioSource` now skips redundant software `NoiseSuppressor` and `AcousticEchoCanceler` stacking when capturing on `VOICE_RECOGNITION` (Samsung Exynos HAL already applies NS/AEC), retaining software effects only on raw `MIC_UNPROCESSED`.
   - Added adaptive noise-floor Speech-Safe AGC (`AGC_TARGET_RMS = 0.065f`, `AGC_MAX_GAIN = 8.0f`, `AGC_PEAK_CEILING = 0.85f`), resolving the 10–18x attenuation observed on live `VOICE_RECOGNITION` mic streams (`rms=0.0042–0.0104`) without elevating ambient idle hiss.
2. **Adaptive VAD Floor Ratcheting Fix:**
   - Capped `AoraEnergyVadGate.floorRms` (`0.0004f..0.006f` active, `0.0004f..0.010f` idle), eliminating live S24 false-rejections where `floor` previously drifted to `0.0052` (`gate=0.0082`).
   - Verified live on `SM-S921B`: `STAGE=VAD_ACTIVE rms=0.0101 peak=0.0385 floor=0.0012 gate=0.0020 batch=2`.
3. **Continuous Wake-to-Command Handoff Without Overlapping Beep:**
   - `AoraSentinelService.handleWakeFromSentinel` invokes `wakeDetector.releaseCaptureHardwareSync()` BEFORE dispatching IPC to `OpenDroidService`, preventing AudioFlinger contention between `:aora` and `:app`.
   - `OpenDroidService` removed `playWakeAckToneIfAllowed()` from `ACTION_SENTINEL_WAKE` so continuous commands (`"Hey Ameila, open WhatsApp."`) are never masked by a notification tone.
   - Configured live pre-roll buffer at `1,400 ms` (`LLMConfig.toWakeEngineConfig()`, up to `22,400` samples in `WakeWordModels`) while keeping `800 ms` default `WakeEngineConfig` for unit regression compatibility.

## 2. Actual Galaxy S24 (`SM-S921B`) Installed ASR Model Benchmark

Measured via `FlowAsrAndWhatsAppS24Test` across all 4 offline models present on the target device (`asr_eval/en_02.wav`, `asr_eval/ta_01.wav`, `asr_eval/mix_en_hi.wav`):

| Model ID | State at Run | Load (ms) | EN Decode (ms) | TA Decode (ms) | Mix Decode (ms) | EN Output Fidelity | TA Output Fidelity |
|---|---|---|---|---|---|---|---|
| `zipformer-en-streaming` | `thermal=0`, avail RAM `2463 MB` | `1303` | `378` | N/A (EN-only) | N/A | All-caps accurate words | N/A |
| `whisper-base-int8` | `thermal=0` | `1021` | `445` | `724` | `606` | Punctuated & accurate | Approximate phonetic Tamil |
| `whisper-small-int8` | `thermal=0` | `2359` | `1425` | `2589` | `4501` | Punctuated & accurate | Cleanest Tamil script (`நானைக்கால 8 மணிக்கு நினைவோட்டல் அமை.`) |
| `omnilingual-300m-int8` | `thermal=0` | `1771` | `523` | `425` | `702` | Clean lowercase English | Fast Tamil (`நானே காலே எட்ணு மனிக்கு...`) |
| `whisper-base-int8` | `thermal=1`, batt `10%`, avail RAM `2329 MB` | `1827` | `595` | `1220` | `1180` | Accurate | Same |
| `omnilingual-300m-int8` | `thermal=1`, batt `10%` | `3660` | `865` | `670` | `1062` | Accurate | Same |

## 3. Routing Policy Recommendation (Verified)

- **English Real-Time Streaming + Balanced Commands:** `zipformer-en-streaming` (`378 ms` warm EN) + `whisper-base-int8` (`445 ms` EN) remain optimal everyday defaults.
- **Tamil / Tanglish (`ta` / `ta-en`):** `omnilingual-300m-int8` delivers the lowest Tamil latency (`425–670 ms`) while `whisper-small-int8` offers the highest script fidelity (`1.4–2.6 s` at `thermal=0`).
- Tanglish code `ta-en` is normalized cleanly in `LocalWhisperSpeechProvider` to multilingual decoder mode (`""`) rather than invalid ISO tag rejection.
