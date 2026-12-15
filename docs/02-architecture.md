# 02 — Architecture and upstream migration

## Source baseline
[OpenDroid v1.0.9 README](https://github.com/JMAN730/opendroid/blob/v1.0.9/README.md) documents Kotlin/Compose, Hilt, AgentLoop, PlanManager, IntentClassifier, VisionEngine, action executors, provider fallback, Room/DataStore, four memory tiers, LiteRT-LM downloads/import, wake word and TTS. Counts and capabilities are upstream claims until exercised. [Manifest](https://github.com/JMAN730/opendroid/blob/v1.0.9/app/src/main/AndroidManifest.xml) declares microphone/specialUse foreground service, accessibility, boot receiver, notification listener, broad permissions and Shizuku integration. No VoiceInteractionService declaration appears in that manifest. Do not assume assistant-role support is already implemented.

## Proposed topology
```mermaid
flowchart TD
  U[User: wake, IME, tap or text] --> P[Pulse / session coordinator]
  P --> F[Flow: audio capture and STT]
  F --> L[Lingua: language and intent]
  L --> R[Router: local commands or model]
  R --> A[Existing agent / planner]
  A --> G[Typed policy and confirmation gate]
  G --> E[Action adapters]
  E --> V[Verification and receipt]
  V --> S[Voice and Compose presentation]
  A --> M[Consent-scoped memory]
  K[Kill switch] --> P
  K --> G
```

Keep standby separate logically from heavy UI/agent/model initialization; evaluate separate process only after profiling IPC, memory and microphone ownership. Use one session coordinator, bounded queues, cancellation tokens, monotonic timestamps and structured coroutine scopes. Only one microphone owner at a time. State machine: Disabled → Standby → WakeDetected → Capturing → Transcribing → Planning → AwaitingApproval/Executing → Responding → Standby; Error/Cancelled releases resources and returns to a safe state.

## Interfaces (proposed; map to actual classes after import)
- WakeDetector: start/stop, confidence and timestamp events; no cloud.
- AudioSession: PCM frames, monotonic timestamp, pre-roll, route changes, cancellation.
- SpeechEngine: partial/final transcript, language confidence, offline capability, errors.
- DictationFormatter: raw input to meaning-preserving editable draft; no tool execution.
- ModelRouter: capability, user preferences, offline status, budget, timeout; no silent escalation from local to cloud.
- ActionPolicy: typed action + target + risk + consent => allow/confirm/deny. Revalidate before side effect.
- ActionExecutor: idempotency key, deadline, result and verification evidence.
- MemoryStore: provenance, retention, sensitivity, consent, user deletion.
- SpeechOutput: stream, cancel, audio focus and fallback.

## Migration
1. Pin tag and resolve immutable commit SHA; inventory licenses, dependencies and build inputs. Fetch into private Android workspace with Git history/attribution preserved; do not overwrite unrelated repositories.
2. Keep original package and build settings for a baseline build. Use independent application ID proposed com.zarro.ame and signing in a subsequent isolated change; audit providers, authorities, deep links, native bindings, migrations, permissions and resources. Keep namespace unchanged initially if practical.
3. Preserve original OpenDroid APK alongside Ame; do not migrate its private app data automatically. User-directed export/import only after schema and security review.
4. Establish baseline capability matrix and device tests before replacing voice or UI. Use adapters and feature flags to isolate regressions; maintain an upstream sync strategy.
5. Existing [ame-upstream](https://github.com/Z-A-R-R-O/ame-upstream) is an older OpenClaw-based project with ZETRO work, not OpenDroid. Leave it untouched; optionally implement ZETRO through a versioned, opt-in backend interface with separate compatibility tests.

Open questions: exact Gradle files/toolchain and dependency graph, source commit, voice engine implementation, assistant role feasibility, supported hardware hotword path, model licenses and runtime capacity. Verify before coding.

## Revision 2 — Symbiosis architecture
Add capability registry, context assembler, scoped memory/project index, model gateway, typed tool broker, source/citation store, artifact exporter and job coordinator around verified upstream agent. Local-first deterministic execution and wake independent of backend. Optional remote service only for durable jobs/managed keys; no dependency on it for local operation. See [11](11-second-brain.md), [13](13-models-tools-research.md). Map interfaces to real source after import.
