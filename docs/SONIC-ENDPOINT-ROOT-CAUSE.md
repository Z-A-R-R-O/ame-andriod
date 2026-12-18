# SONIC ENDPOINT ROOT CAUSE & RECONSTRUCTION
## P2 — Resolving Stuck `LISTENING` and Unbounded Endpoint Delays

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Root Causes Identified in Baseline (`08cd8e8`)

Inspection of `LocalWhisperSpeechProvider.kt`, `AndroidWakeAudioSource.kt`, `AudioSessionCoordinator.kt`, and `AoraExperienceController.kt` identified five concrete causes of stuck `LISTENING` states and delayed completion:

1. **Infinite `sawSpeech` Loop Without Acoustic Ceiling:** Once `sawSpeech = true` (including when `preBufferedPcm` triggered VAD transiently at sample `0`), `LocalWhisperSpeechProvider` only ended `LISTENING` when `!vadPort.isSpeechDetected() && trailingSilenceSamples >= requiredHangover`, OR at `MAX_UTTERANCE_SAMPLES` (`25 seconds`). Ambient room hum, breathing, or Samsung `AGC` hangover flickering `vadPort.isSpeechDetected()` reset `trailingSilenceSamples = 0` repeatedly.
2. **Slow AGC Floor Decay (`AndroidWakeAudioSource.kt`):** `noiseFloorRms` decayed slowly (`* 0.90f + raw * 0.10f`) and `agcGain` released at `* 0.45f`, briefly holding elevated gain into trailing pauses after loud syllables.
3. **Sample-Only Initial Timeout (`MAX_INITIAL_SILENCE_SAMPLES = 6 s`):** No-speech timeout (`6 s`) existed only inside `onAudioChunk` callbacks; if audio HAL delivery stalled, `LISTENING` never timed out.
4. **Shared Single-Thread Worker & Unbounded Decode:** `prewarmStreamingCompanion()` shared the same single-thread `workerExecutor` as final decode, and finalization lacked a decode timeout/abort watchdog.
5. **UI / EDGE Listening Indicator & Stuck Task ID (`AoraExperienceController.kt`):** `upsertTask("agent_plan", ...)` was filtered on `AgentState.Idle` using `it.id.startsWith("agent_plan_")` (missing underscore match), leaving `"agent_plan"` permanently in `_experience.value.tasks`.

## 2. Implemented Endpoint Reconstruction

- **Dual Silero VAD + Adaptive Acoustic Floor Tracking (`LocalWhisperSpeechProvider.kt`):**
  - Tracks per-chunk RMS against an adaptive noise floor (`MIN_ACOUSTIC_SILENCE_RMS = 0.0075f`, `1.45x` floor margin).
  - Even if Silero VAD lingers active, sustained quiet room energy triggers `"acoustic_silence_ceiling"` cleanly rather than waiting `25 seconds`.
- **Intentional Adaptive Hangover Bands (`adaptiveTargetSeconds`):**
  - Short complete commands (`>= 2` partial words, `400 ms–2.4 s`, no trailing continuation word): **`360–500 ms`** (`420 ms` `BALANCED`).
  - Normal complete utterances: **`500–740 ms`** (`600 ms` `BALANCED`).
  - Incomplete / hesitation pauses (trailing `"and"`, `"actually"`, `"illa"`, `"um"`, `"..."`, `","`, or `< 950 ms` early speech): **`840–1,150 ms`** (`960 ms` `BALANCED`).
- **Wall-Clock Watchdogs (`AmeSpeechEndpointWatchdog`):**
  - `5,000 ms` initial no-speech timeout (`INITIAL_NO_SPEECH_TIMEOUT_MS = 5_000L` wall-clock + `16000 * 5` sample counter).
  - `12,000 ms` bounded finalization watchdog (`FINALIZATION_WATCHDOG_MS`) guarded by single-delivery `AtomicBoolean` calling `whisperDecoder.abortDecode()` on native `whisper.cpp` / ONNX sessions.
  - Separate `prewarmExecutor` prevents VAD/Zipformer/GTCRN prewarming from queueing behind decode.
- **Fast AGC Release (`AndroidWakeAudioSource.kt`):** Updated downward floor adaptation to `* 0.78f + raw * 0.22f` and AGC release to `* 0.28f + desired * 0.72f`.
- **Verification Status:** Verified in `SonicUltraEndpointAndModelTest` (silero-stuck acoustic ceiling exit, 5 s no-speech watchdog mic release, bounded finalization abort, single `onEndOfSpeech` invocation); live S24 room-speech sweep remains **PENDING S24 RECONNECTION**.
