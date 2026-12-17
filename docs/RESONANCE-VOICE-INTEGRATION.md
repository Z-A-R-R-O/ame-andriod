# AME-002 — RESONANCE: Voice Integration Qualification Report

**Product:** AME (`com.zarro.ame`)  
**Identity:** Ameila (she/her)  
**Core Principle:** ZARRO FIRST. ALWAYS. ZARRO FIRST.  
**Milestone Phase:** PHASE A — RESONANCE (P0 Audible Chat Voice Recovery)

---

## 1. Root Causes Identified in Live App Pipeline

Inspection of the actual UI -> Agent -> Service -> Audio pipeline revealed four concrete failure points causing chat responses to remain silent or uncontrollable:

1. **Asynchronous Streaming Race in `TextToSpeechEngine.kt`:**
   - `enqueueSpeechClause()` launched a background coroutine that suspended on `settingsRepository.llmConfig.first()` before setting `turn.useOmniVoice`, `turn.useKokoro`, or `turn.pendingAndroidClauseIds`.
   - `finishSpeechStream()` launched a parallel coroutine that acquired `streamLock` first on short replies, saw empty flags, nulled `activeStream`, and fired `onCompletionListener` early, causing queued clauses to drop at `if (activeStream !== turn)`.
2. **Service-Only TTS & State Binding (`MainActivity.kt`, `OpenDroidService.kt`):**
   - `AgentLoop` previously depended exclusively on `OpenDroidService` populating `onSpeak*Callback` and mirroring `AudioSessionState.SPEAKING -> AgentState.Idle`. When `RECORD_AUDIO` was not granted or `OpenDroidService` had not bound yet, typed chat turns stayed muted or hung in `AgentState.Speaking`.
3. **Unobserved Audio Focus / Route State & Missing `AudioRouteMonitor` Startup:**
   - `audioRouteMonitor.start(...)` was tied to `onServiceStarted()`, and audio focus denials / errors returned empty utterance IDs without UI feedback.
4. **Missing Response Modality Policy, Voice Control Routing, and Message Playback Controls:**
   - User utterances like `"Can you speak?"`, `"Say that aloud."`, `"Read your last message."`, `"Talk to me."`, and `"Stop speaking."` had no deterministic command router and fell through into LLM planning/generation.
   - `ChatScreen` / `ChatBubble` lacked live playback state, global mute/modality controls, and per-message `Speak` / `Replay` / `Stop` controls.

---

## 2. Implemented Changes

- **Streaming Turn Synchronization ([`TextToSpeechEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt)):**
  - Added per-turn `opMutex` and `pendingEnqueueJobs: MutableList<CompletableDeferred<Unit>>` so `finishSpeechStream()` awaits all in-flight clause dispatches before finalizing playback.
  - Added unified `playbackStartedListener` and `failureListener` across `ANGELIC (OmniVoice)`, `Kokoro White`, `ElevenLabs`, and `Android TTS` `UtteranceProgressListener.onStart()`.
- **Centralized Modality & Per-Message Playback State ([`AudioSessionModels.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/AudioSessionModels.kt), [`AudioSessionCoordinator.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/AudioSessionCoordinator.kt), [`LLMConfig.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/data/models/LLMConfig.kt)):**
  - Introduced `ResponseModalityPolicy` (`ALWAYS_SPEAK` default, `ADAPTIVE`, `TEXT_ONLY`), `voiceOutputMuted`, and reactive `StateFlow<VoicePlaybackStatus>` (`IDLE`, `PREPARING`, `SPEAKING`, `FAILED`, `activeMessageId`, `lastSpokenMessageId`, `backendLabel`, `failureReason`).
  - Added `speakMessage()`, `replayMessage()`, `beginSpeechStream(utteranceId, messageId)`, and lazy `ensureAudioRouteMonitorStartedLocked()`.
- **Headless-Safe Agent Wiring & Deterministic Voice Commands ([`NexusVoiceCommandRouter.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/NexusVoiceCommandRouter.kt), [`AgentLoop.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt), [`OpenDroidService.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt)):**
  - Injected `AudioSessionCoordinator` directly into `AgentLoop`, removing service-only TTS dependency and mirroring `SPEAKING -> Idle` unconditionally.
  - Added `NexusVoiceCommandRouter` ahead of `IntentClassifier` / planner routing in `AgentLoop.processQueryLocked()`.
  - Gated automatic reply playback through `shouldSpeakAutoResponse(...)` (`ALWAYS_SPEAK`, `ADAPTIVE`, `TEXT_ONLY`, `voiceOutputMuted`).
- **Chat Controls ([`ChatViewModel.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/ui/viewmodel/ChatViewModel.kt), [`ChatScreen.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt)):**
  - Added TopAppBar speaker Mute toggle & `VOICE / ADAPT / TEXT` modality selector, live active-backend playback banner with `Stop` / `Dismiss`, and per-message `Speak` / `Replay` / `Stop` controls on assistant bubbles.

---

## 3. Physical Samsung Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Qualification

Executed `com.opendroid.ai.core.voice.ResonanceS24InstrumentedTest` directly against live Hilt singletons (`ResonanceSingletonEntryPoint`) inside `com.zarro.ame`:

- **Models verified on device:** `omnivoice-gguf = true`, `kokoro-int8-multi-lang-v1_0 = true`
- **Command Speech (`"Can you speak?"` -> `AgentLoop` -> `AudioSessionCoordinator` -> `TextToSpeechEngine`):**
  - Active backend: `ANGELIC (OmniVoice)`
  - Cold playback onset latency: `3845 ms` (includes initial OmniVoice Vulkan warm/synthesis startup + AudioTrack playback start)
- **Incremental Clause Streaming (`beginSpeechStream` + 2 clauses -> `finishSpeechStream`):**
  - Active backend: `ANGELIC (OmniVoice)`
  - Warm playback onset latency: `1595 ms`
- **Barge-In / Stop Cancellation (`stopSpeaking()`):**
  - Settle to `VoicePlaybackStage.IDLE`: `17 ms`
- **Replay & `TEXT_ONLY` gating:** Verified on hardware (`OK (1 test)` in `10.265 s`).

---

## 4. Known Limitations & Remaining Scope

- Live acoustic capture & spoken cloud-LLM roundtrip depend on an active external LLM credential when testing online chat; Phase A instrumentation verified both live Hilt `AgentLoop` voice-command execution and direct multi-clause `TextToSpeechEngine` -> `ANGELIC (OmniVoice)` `AudioTrack` output on device without requiring external network keys.
- Bluetooth SCO / headset disconnection handling relies on `AndroidAudioRouteMonitor` registered lazily inside `AudioSessionCoordinator`; host fake-port tests and S24 internal speaker playback passed, while live Bluetooth A2DP/SCO hardware switch requires an owner Bluetooth audio session.
