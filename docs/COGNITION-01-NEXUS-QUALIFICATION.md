# AME-002 — COGNITION-01: PROJECT NEXUS QUALIFICATION

**Product:** AME (`com.zarro.ame`, v0.1.0)
**Personal Identity:** Ameila (`she/her`)
**Behavioral Principle:** **ZARRO FIRST. ALWAYS. ZARRO FIRST.**
**Development Branch:** `feat/ame-002-cognition` (branched cleanly from frozen baseline commit `b89df47`, tag `ame-001-angelic2-freeze`)

---

## 01. AME-001 Voice Freeze & Rollback Foundation

- Frozen voice commit `b89df47` is preserved intact and tagged as `ame-001-angelic2-freeze`.
- Verified freeze Git bundle archived before COGNITION edits:
  `C:\Ame\cognition-evidence\ame-001-freeze-b89df47.bundle` (`git bundle verify` passed; bare clone check verified).
- Preserved without modification: `ANGELIC` (`res_07_soft_angelic`), `OmniVoiceTtsEngine` Adaptive, CADENCE WSOLA pacing, FLOW HAL `playbackHeadPosition` onset telemetry, `VoiceThermalPolicy` hard `THERMAL_STATUS_SEVERE` gates, Kokoro fallback (`MediaPipeKokoroTtsEngine` / `SherpaKokoroTtsEngine`), HEAR II, BLOOM, and SOUL. Known voice tradeoffs from `docs/ANGELIC-II-PURE.md` remain explicitly tracked as deferred voice items.

---

## 02. Implemented NEXUS Architecture (`com.opendroid.ai.core.cognition`)

| Deliverable | Component | Role & Reuse Strategy |
| :--- | :--- | :--- |
| **Cognitive Orchestrator** | `CognitiveOrchestrator` / `NexusCognitiveOrchestrator` | Coordinates HEAR II understanding, BLOOM/SOUL emotional reaction planning, PRISM capabilities, MNEMOSYNE context assembly, SENTINEL risk/trust gates, deterministic routing, and direct streaming conversation in one pass (`0` extra LLM calls), wired into `AgentLoop` (`AppModule` `@Singleton`). |
| **Request & Response Contracts** | `CognitiveRequest`, `CognitiveEvent`, `CognitiveExecutionState`, `CognitiveCancellationToken`, `CognitiveTextSanitizer` | Typed 13-field request contract, 12 typed response/lifecycle events, unified 11-state execution lifecycle derived cleanly alongside `AgentState` + `AudioSessionState`, atomic cancellation propagation, and stripping of hidden `<think>`/`<reasoning>` blocks. |
| **Behavioral Constitution** | `NexusConstitution` (`ame-constitution-v1.0`) | Versioned behavioral clauses (privacy, autonomy, legitimate objectives, accuracy, constructive disagreement/mistake spotting, well-being, security integrity) integrated into `AmeIdentityCore.buildIdentityHeader(...)` for all cloud and on-device models plus outgoing manipulation/permission-bypass checks. |
| **Capability Abstraction (`PRISM`)** | `ModelCapabilities`, `PrismCapabilityResolver` | Resolves truthful provider/model capabilities across `ProviderCatalog` + `OnDeviceModelRegistry` (context limits, vision, streaming, tool calling, structured output, configurable `thinkingBudget`, `PrivacyTier`, local vs network, paid/metered flags); blocks silent cloud/paid switches. |
| **Cognitive Router** | `NexusCognitiveRouter` | Deterministic zero-round-trip classifier across 12 `CognitiveCategory` values (`CASUAL_CONVERSATION`, `EMOTIONAL_CONVERSATION`, `FACTUAL_QUESTION`, `CREATIVE_REQUEST`, `TECHNICAL_ASSISTANCE`, `MEMORY_RECALL`, `PLANNING`, `RESEARCH`, `DEVICE_INTERACTION`, `EXTERNAL_ACTION`, `SENSITIVE_ACTION`, `AMBIGUOUS`); routes uncertain action intent to `CLARIFY_AMBIGUOUS`. |
| **Context & Memory Prep (`MNEMOSYNE`)** | `MemoryDomain`, `ContextSlice`, `UnifiedContextEnvelope`, `MemoryGovernancePort`, `SelectiveMemoryBridge` | Separates 6 memory domains (`WORKING`, `CONVERSATION`, `EXPLICIT_PREFERENCE`, `PROJECT`, `EPISODIC`, `LONG_TERM_FACTUAL`) with bounded character budgets, timestamps, provenance, explicit consent enforcement, and zero private audio persistence. |
| **Trust & Action Classification (`SENTINEL`)** | `TrustLevel`, `TrustBoundaryEvaluator`, `ConsequenceType`, `NexusActionRiskClassifier` | Distinguishes policy/owner input from web/document/tool/third-party content via fence neutralization (`neutralizeFenceDelimiters`) + injection checks; classifies financial, deletion, messaging, security, external command, and read-only risks over `ActionSchema`/`AutoApprovalPolicy`. |
| **Structured Diagnostics** | `CognitiveDiagnosticRecord`, `NexusDiagnosticsRecorder` | Ring buffer (`100` records max) logging category, route, provider/model, profile, privacy tier, context domain names, risk, approval requirement, orchestration vs provider latency, error codes, and cancellation without API keys, credentials, hidden reasoning, or message bodies. |

---

## 03. Measured Performance & Physical Galaxy S24 Evidence

- **Physical Hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400, ARM64 Android, ADB serial `RZCX10CZKRZ`).
- **On-Device NEXUS Orchestration Overhead (`NexusCognitionS24InstrumentedTest`):**
  - 10 warm `prepareTurn(...)` iterations on S24 ART (`INSTANT`, Gemini 2.5 Flash target): `samples = [12, 12, 11, 11, 11, 11, 12, 11, 11, 11] ms`
  - **Median overhead:** **`11 ms`** (`Max: 12 ms`), zero extra LLM calls.
- **S24 Instrumentation Suite (`am instrument`):**
  - `NexusCognitionS24InstrumentedTest` (`1` test), `TrueSelf2S24InstrumentedTest` (`2` tests), `SherpaOnnxWakeEngineInstrumentedTest` (`2` tests): **`5 / 5 OK` (`Time: 11.009 s`)**.
- **S24 Application Launch (`com.zarro.ame/com.opendroid.ai.MainActivity`):**
  - `LaunchState: COLD`, `Status: ok`, `TotalTime: 801 ms`, `WaitTime: 803 ms`.

---

## 04. Verification, Regression, Lint & APK Receipts

- **Full Unit Regression (`:app:testDebugUnitTest`):**
  - **`tests = 1601`, `failures = 0`, `errors = 0`, `skipped = 1`** (pre-existing G0 Windows platform-specific skip; includes `8/8` passing tests in `NexusCognitionTest`, `TrueSelf2IdentityTest`, `AmeIdentityCoreAndVoiceTest`, `FlashFlowQualificationTest`, `ChatViewModelTaskAttributionTest`, and `OmniVoiceArchitectureTest`).
- **Android Lint (`:app:lintDebug`, `:app:lintVitalRelease`):**
  - Passed (`0` new errors/warnings; `:app:lintDebug` exited `0`, `:app:lintVitalRelease` found `0` issues).
- **Source Integrity (`verify-genesis-source.py`):**
  - Exited `0` (`DOWNSTREAM_AME_DEVELOPMENT` cleanly audited against OpenDroid upstream tree `4a3c91e0d9770c28036a52c192c97f72fd11d8ab`).
- **ARM64 Build Artifacts (`-PtargetAbi=arm64-v8a`):**
  - `app-debug.apk`: `164,623,019` bytes — SHA-256 `0FCD6B2D1E2601C93AE71491C56BC843E111BCEE75A791A543E5513D8A9D2449`
  - `app-release-unsigned.apk` (`-PallowUnsignedRelease=true`, R8 minified): `105,322,017` bytes — SHA-256 `4B5C1603FBED01619C32F4E3FABF195AD5D36346606E733F03B4DA8C0DFB1558`
  - `app-debug-androidTest.apk`: `2,299,583` bytes — SHA-256 `B4099509B563E3984BDEF9642F5C612255841D4F9871F20332B1F04BD4C381B7`

---

## 05. Known Limitations & Reserved Boundaries for `COGNITION-02+`

1. Full semantic vector indexing, cross-session episodic consolidation, and selective memory editing/deletion UI are intentionally stubbed behind `MemoryGovernancePort` (`SelectiveMemoryBridge`) for **COGNITION-02 (MNEMOSYNE)**.
2. Dynamic multi-provider capability negotiation for streaming structured tool calls (`StreamChunk.ToolCall` unified adapter across all 13+ vendors) and live latency-driven fallback routing remain reserved for **COGNITION-03 (PRISM)**.
3. Pre-execution sandbox simulation for untrusted web/notification automation feeds remains reserved for **COGNITION-04 (SENTINEL)**.
4. Physical device tests exercised the deterministic NEXUS pipeline, ART latency, privacy/SENTINEL guards, wake word, identity assets, and cold startup; live end-to-end cloud LLM/microphone interactive chat depends on owner runtime API credentials and was verified on host JVM via deterministic streaming mocks (`NexusCognitionTest`).
