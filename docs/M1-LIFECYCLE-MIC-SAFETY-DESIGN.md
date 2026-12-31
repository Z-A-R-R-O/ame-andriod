# AME — M1 Lifecycle & Microphone-Safety Design

**Status:** Design ready — **implementation held until M0 physical-device baseline closes.**  
**Scope:** Narrow lifecycle and microphone-safety fixes only. No UI redesign, learning/memory changes, or model replacements.

## 1. Safety Invariants

1. **Saved mic-off wins over restarts:** Service restart, boot receiver, or process recreation must read the persisted mic-enabled state before acquiring `AudioRecord`. If disabled, stay idle and emit a single truthful state event.
2. **Current permission wins over saved intent:** Before starting or resuming capture, check `RECORD_AUDIO` runtime permission. If revoked, stop capture immediately, transition to `PERMISSION_REVOKED`, and do not retry-loop.
3. **Single active capture owner:** At most one component holds `AudioRecord` at a time across wake standby and active turn capture. Handoff must explicitly release or transfer ownership with monotonic sequence IDs.
4. **No stale callbacks across turns:** Every capture/ASR/TTS callback carries a `turnId` or `sessionEpoch`. Callbacks from superseded turns are dropped before mutating UI state, playback, or action execution.
5. **Cancellation stops audio immediately:** Barge-in, cancel, or mic-off stops playback and capture synchronously on the coordinator thread, clearing queued audio buffers.

## 2. Targeted Code Surface

| Area | Existing File | Planned Narrow Fix |
|---|---|---|
| Audio session ownership & epoch guard | `app/src/main/java/com/opendroid/ai/core/voice/AudioSessionCoordinator.kt` | Enforce `sessionEpoch` on all ASR/TTS callbacks; deterministic release on cancel/stop |
| Wake-to-command handoff | `app/src/main/java/com/opendroid/ai/core/voice/LocalWakeWordDetector.kt`, `AndroidWakeAudioSource.kt` | Honor saved mic-off & live `RECORD_AUDIO` check before reopening mic after standby/restart |
| Sentinel & boot restart | `app/src/main/java/com/opendroid/ai/core/service/AoraSentinelService.kt`, `BootReceiver.kt` | Gate restart recovery on persisted mic state + runtime permission |
| Endpointing & capture close | `app/src/main/java/com/opendroid/ai/core/voice/WhisperCppDecoder.kt` | Ensure native decoder cancellation does not hang or deliver post-cancel partials |

## 3. Verification & Exit Criteria for M1

- New JVM unit tests covering:
  - Restart while mic-off → `AudioRecord` never started.
  - Permission revoked mid-session → capture stops, state transitions cleanly, no retry storm.
  - Stale `turnId` callback arriving after interruption → dropped without playback or action effect.
  - Rapid double-tap cancel/restart → exactly one active capture session.
- Existing `:app:testDebugUnitTest` and `:app:lintDebug` remain green (0 new lint issues).
- Physical S24 verification of M0 smoke journeys (especially "Mic off and revoked permission" and "Short spoken question, then interruption").
