# AME — Phase 1 Intelligence Core Audit

**Date:** 2027-01-01  
**Branch:** `refactor/ame-intelligence-core` (branched from frozen M2 `ead4b986d39f26806d0c1af2d41f4f8db0fd61db`)

## 1. Local & Cloud LLM Providers (`core/llm/`)

| Component | Path | Status | Notes |
|---|---|---|---|
| `LiteRTLMProvider` / `LiteRTEngineHost` | `core/llm/providers/` | **Functional (on S24)** | Runs restored `Gemma4-E2B` (`2.3G`, `gemma-4-E2B-it.litertlm`) and `Qwen2.5-0.5B` (`521M`, `.task`) |
| `OnDeviceModelRegistry` & `ModelArtifactIntegrity` | `core/llm/` | **Functional** | SHA-256 verification, model catalog, release monitor |
| `ModelDownloadWorker` / `ModelFetcher` | `core/llm/` | **Functional** | WorkManager background downloads with retry & stop reasons |
| Cloud providers (`GeminiProvider`, `ClaudeProvider`, `OpenAIProvider`, `GroqProvider`, `DeepSeekProvider`, `MistralProvider`, `CohereProvider`, `OpenRouterProvider`, `TogetherAIProvider`, `OllamaProvider`, `CustomOpenAIProvider`, `CopilotProvider`, `OpencodeGoProvider`) | `core/llm/providers/` | **Implemented (API keys required)** | Note: previous S24 Keystore-encrypted `opendroid_provider_credentials.xml` was unrecoverable after cert migration; cloud keys must be explicitly re-entered by owner |
| `PromptBudget` & `UntrustedText` | `core/llm/` | **Functional** | Token budgeting & prompt-injection fencing |

## 2. Agent Loop, Planning & Routing (`core/agent/` & `core/cognition/`)

| Component | Status | Assessment |
|---|---|---|
| `AgentLoop.kt` | **Functional** | Core turn execution loop; needs clean decoupling from voice states (`AgentState.Listening`) |
| `ReEvaluationEngine.kt` & `ActionSchema.kt` | **Functional** | Action parsing, schema validation, and re-evaluation |
| `IntentClassifier.kt` & `ReflexFastActionRouter.kt` | **Functional (M1 hardened)** | Negation, ambiguity, partial-blocking, and empty-app-list fail-closed guards |
| `CognitiveOrchestrator.kt`, `NexusCognitiveRouter.kt`, `PrismOrchestrationEngine.kt` | **Partially functional / Overlapping** | Heavy layering across NEXUS/PRISM/EVOLUTION; consolidate into a single authoritative `CHAT` / `AGENT` / `SKYDIVE` dispatcher |
| `EvolutionEngine.kt`, `OriginLocalEngine.kt`, `ReflexAndDreamEngine.kt` | **Experimental** | Keep isolated; do not let background evolution interfere with core task reliability |

## 3. Android Actions & Execution (`actions/` & `accessibility/`)

- **Functional:** `SystemActions`, `RadioToggleActions`, `CalendarActions`, `CommunicationActions`, `MediaActions` (+ `MediaPlaybackVerifier`), `NotificationActions`, `InformationActions`, `FinanceActions`, `SmartHomeActions`, `RoutineActions`, `MacroActions`, `TransportActions`, `FoodShoppingActions`, `ConfirmationReply`.
- **Partially functional / Experimental:** `SocialActions` (experimental), `OpenDroidAccessibilityService` (requires explicit user enablement in Android Accessibility settings).
- **Storage & Workspace:** `StorageWorkspaceProvider.kt` — **Functional & hardened** (strict canonical path containment; verified cross-drive Windows test fixture).

## 4. Memory, Persistence & Permissions

- **Room DB (`opendroid_database` v13):** **Functional** (restored cleanly on S24: `1.1M`, `MnemosyneDao`, `EvolutionDao`, migrations tested).
- **Foreground service (`OpenDroidService`):** **Hardened in Phase 0** to `specialUse` only (no `RECORD_AUDIO`, no `FOREGROUND_SERVICE_MICROPHONE`).
- **Voice/Mic Shutdown (`VoiceSubsystemPolicy.VOICE_ENABLED = false`):**
  - Manifest: removed `RECORD_AUDIO`, `FOREGROUND_SERVICE_MICROPHONE`, `AoraSentinelService`, `AmeVoiceInteractionService`, `AmeVoiceInteractionSessionService`.
  - Runtime: `AndroidWakeAudioSource.start()` returns `false`, `BootReceiver.onReceive()` returns immediately, `OpenDroidService` passes `micGranted = false`, `RoutedSpeechRecognitionEngine.prewarm()` is a no-op.
