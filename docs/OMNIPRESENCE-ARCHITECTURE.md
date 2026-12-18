# AME — OMNIPRESENCE ARCHITECTURE (ALWAYS ALIVE)

**Branch:** `feat/ame-003-lovq-aora`  
**Starting Checkpoint:** `0553bc8` (OPERATION APEX)  
**Target Device:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400 `s5e9945`)  
**Core Principle:** **ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01. Root-Cause Audit of Prior Wake-Word & Standby Failures

Before modifying the codebase, the existing wake-word and AORA implementation was audited against real background behavior:

1. **Unconditional Sentinel Teardown (`OpenDroidService.onDestroy`):**  
   Stopping `OpenDroidService` unconditionally called `AoraSentinelService.stop(this)`, terminating the `:aora` background foreground service even when Always-On / Always Alive was enabled. Neither `OpenDroidService` nor `AoraSentinelService` handled `onTaskRemoved()`.
2. **Missing `Amy` & `Hey Amy` Phrase Coverage (`WakeWordModels.kt` / `AoraModelsAndState.kt`):**  
   `WakeKeywordCatalog` previously contained phonemes only for `Ame`, `Hey Ame`, `Ameila`, and `Hey Ameila`, leaving `Amy` and `Hey Amy` without keyword patterns.
3. **Post-Trigger Trailing-Silence Rejection (`LocalWakeWordDetector.kt`):**  
   `SherpaOnnxWakeEngine` (`numTrailingBlanks`) emits a keyword trigger **after** trailing silence following the spoken wake word. `LocalWakeWordDetector` previously evaluated `AoraStrictSignalVerifier.verify(...)` against only that trailing silent slice (`samples`), causing genuine detections to be rejected as low-RMS silence.
4. **Incomplete Boot & App-Update Recovery (`BootReceiver.kt`):**  
   `BootReceiver` listened only for `BOOT_COMPLETED` / `LOCKED_BOOT_COMPLETED`, did not handle `MY_PACKAGE_REPLACED`, and did not persist explicit Always Alive state via a process-safe ledger or record Android 14+ OS FGS boot-start blocks (`ForegroundServiceStartNotAllowedException`).
5. **Lack of Microphone Recovery Backoff & Lockscreen Handoff Window (`AoraSentinelService.kt`):**  
   Failed or preempted `AudioRecord` acquisition lacked bounded exponential backoff (`1s -> 2s -> 4s -> 8s -> 15s`), and wake IPC handoff (`:aora` -> `OpenDroidService`) lacked a short `PARTIAL_WAKE_LOCK` window for screen-off wake dispatch.

---

## 02. Always Alive Pipeline Architecture

```
  [AudioRecord 16kHz Mono (VOICE_RECOGNITION)]  (Process: com.zarro.ame:aora)
         │
         ▼
  [AoraEnergyVadGate + Rolling 8-Frame (800 ms) Peak Window]
         │  (Skips ~100% quiet room frames without invoking ONNX; keeps 0.80s / 12,800-sample pre-roll)
         ▼
  [Sherpa-ONNX Zipformer 3M Offline KWS (zh-en-3m)]
         │  Simultaneous 6-phrase matching: Ameila, Hey Ameila, Ame, Hey Ame, Amy, Hey Amy (+ elongated)
         ▼
  [AoraStrictSignalVerifier + Echo/Self-Output Guard + AoraAdaptiveEchoPolicy Cooldown]
         │  Evaluates rolling 800 ms peak RMS/SNR/voiced frames instead of trailing blank frame
         ▼
  [3s PARTIAL_WAKE_LOCK + 0.80s Pre-Roll Handoff -> OpenDroidService (com.zarro.ame)]
         │
         ▼
  [FLASH / FLOW -> Whisper / Gemma 4 E2B -> ANGELIC II]  (Loaded on demand only after wake)
```

### Process Isolation & Standby Resource Discipline

- **Standby (`:aora` process):** Runs `AoraSentinelService` as a `microphone` foreground service (`foregroundServiceType="microphone"`). Keeps zero Activities, zero Whisper ASR sessions, zero Gemma `LiteRTLMProvider` weights, and zero OmniVoice synthesis graphs resident.
- **On-Demand Intelligence (`com.zarro.ame` main process):** Local LLM (`Gemma 4 E2B` GPU), Whisper/Zipformer ASR, and `OmniVoice` TTS are unloaded when `AoraState.ZERO` is entered (`AlwaysAliveS24QualificationTest` verifies `!liteRt.isEngineResident()` prior to `:aora` standby benchmarking) and are initialized only upon wake IGNITION or active chat.

---

## 03. Permissions, Privacy & User Control Boundaries

- **Microphone:** Dedicated runtime check before standby activation (`RECORD_AUDIO`).
- **Privacy Guarantee (`AlwaysAliveHealthStore`):** Persists operational counters, timestamps, last wake phrase label, RMS/SNR telemetry, and recovery history (`<= 25` entries) using `MODE_MULTI_PROCESS` SharedPreferences (`aora_always_alive_health_v1`). Never writes raw PCM, speaker embeddings, or conversation transcripts to disk.
- **Explicit Owner Control:** Master toggle (`Always Alive`) and `Screen-Off Standby` toggle live under **Settings -> Always Alive**. Stopping via toggle, sentinel notification stop action (`ACTION_STOP_SENTINEL`), or `emergencyStop()` halts `:aora` capture cleanly and prevents automatic restart until re-enabled.
- **System Restrictions (Honest Classification):** Standard third-party Android apps do not hold privileged `CAPTURE_AUDIO_HOTWORD` / DSP `SoundTrigger` access (`soundTriggerPublic=false`). When Android denies background mic FGS start on boot (`ForegroundServiceStartNotAllowedException`), `BootReceiver` records `BOOT_BLOCKED_BY_OS` instead of claiming recovery succeeded.
