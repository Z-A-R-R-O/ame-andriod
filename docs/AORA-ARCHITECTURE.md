# AORA Architecture — Always On Reactive Agent

## 1. Two-Process Energy Architecture

```
+-------------------------------------------------------------------+
| Isolated Sentinel Process (:aora)  -- AoraSentinelService        |
| - Process Guard in OpenDroidApp.onCreate()                        |
|   NO Hilt singletons · NO Room DB · NO Compose · NO LLM · NO TTS  |
| - AndroidWakeAudioSource (16 kHz PCM16, 100 ms frames)            |
| - AoraEnergyVadGate (500 ms pre-gate, 1.0 s hangover, zero idle)  |
| - SherpaOnnxWakeEngine (3M Zipformer KWS, offline SHA-256 assets) |
| - AoraStrictSignalVerifier (RMS/SNR/frame gate on standalone Ame) |
+--------------------------+----------------------------------------+
                           |
   Explicit Package Intent | (ACTION_SENTINEL_WAKE + <=300ms tail)
                           v
+-------------------------------------------------------------------+
| Main Intelligence Process (com.zarro.ame)                         |
| - OpenDroidService + AudioSessionCoordinator (10-state machine)   |
| - Parallel IGNITION: speechEngine.prewarm() || ttsEngine.warmUp() |
| - HEAR V ASR -> FLASH VI -> BLOOM LIVE -> ANGELIC II OmniVoice    |
| - ECHO dynamic warm residency (0..45 s scaled by thermal/battery) |
| - AmeVoiceInteractionService (ROLE_ASSISTANT) + PHANTOM UI        |
+-------------------------------------------------------------------+
```

## 2. Deterministic State Machine (`AoraState`)

```
DISABLED ──(opt-in / service ready)──> ZERO (VAD-gated KWS standby)
                                        │
                         (speech onset) v
                                    VERIFYING (strict check / echo gate)
                                        │
                         (accepted)     v
                                    IGNITION (<300 ms parallel ASR/TTS warm + 300ms pre-roll)
                                        │
                                        v
                                    LISTENING ──> THINKING ──> SPEAKING (self-echo gate ON)
                                        ^                         │
                                        │ (follow-up)             v
                                      ECHO <────────────── (TTS finished + released)
                                        │
                         (adaptive timer 0..45s expires)
                                        v
                                      ZERO

Interruptions (temp suspend, screen lock if off, phone focus loss, battery saver):
  any standby ──> SUSPENDED ──(cleared)──> RECOVERING ──> ZERO
```

## 3. Single-Owner Microphone & Echo Protection Guarantee
1. When `aoraIsolatedSentinel = true`, `AudioSessionCoordinator.setExternalSentinelHandlesStandby(true)` prevents the main process `LocalWakeWordDetector` from acquiring `AudioRecord` during standby, ensuring only `:aora` owns the microphone.
2. On wake detection in `:aora`, `AoraSentinelService` stops its capture stream immediately before sending `ACTION_SENTINEL_WAKE` to `OpenDroidService`, preventing dual-recorder contention on Android.
3. During `SPEAKING`, `AudioSessionCoordinator` asserts `wakeWordEngine.setSelfOutputPlaybackActive(true)` before playback begins and clears it only after TTS stops and audio sink resources release.
4. `LocalWakeWordDetector.MAX_HANDOFF_TAIL_SAMPLES = 4800` (`300 ms` at `16 kHz`) captures post-wake trailing speech seamlessly via `SpeechRecognitionPort.acceptWakePreRoll`, automatically skipping optional wake greetings whenever trailing speech RMS crosses speech threshold.

## 4. Key Implementation Files
- `core/aora/AoraModelsAndState.kt` — `AoraState`, `AoraWakePhrase`, `AoraEnergyVadGate`, `AoraStrictSignalVerifier`, `AoraAdaptiveEchoPolicy`, `AoraHardwareCapabilityAudit`
- `core/aora/AoraProcessBridge.kt` — Cross-process package-scoped intents and `ActivityManager` PSS inspection
- `core/service/AoraSentinelService.kt` — Isolated `:aora` FGS sentinel
- `core/service/AmeVoiceInteractionService.kt` — Digital Assistant service & keyguard-safe session sheet
- `core/voice/LocalWakeWordDetector.kt` & `AudioSessionCoordinator.kt` — VAD gate, verification, echo suppression, parallel IGNITION, and ECHO state orchestration
