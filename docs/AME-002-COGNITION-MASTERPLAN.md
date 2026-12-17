# AME-002 — COGNITION MASTERPLAN

**BEYOND ASSISTANT.**

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01. Vision & Scope

AME-002 (`COGNITION`) evolves **AME** (personal conversational identity: **Ameila**, pronouns: **she/her**) from a modular assistant stack into a unified personal intelligence architecture without rebuilding proven OpenDroid/AME components or altering the frozen **AME-001** voice baseline (**ANGELIC II**, commit `b89df47`).

- **Frozen Voice Foundation (`AME-001`):** Preserves `ANGELIC` (`res_07_soft_angelic`), `OmniVoiceTtsEngine` Adaptive, `Soft-Angelic-gratitude.wav` golden provenance, pitch-preserving CADENCE WSOLA, FLOW HAL onset timing, hard `THERMAL_STATUS_SEVERE` gates, Kokoro fallback (`MediaPipeKokoroTtsEngine` / `SherpaKokoroTtsEngine`), HEAR II, SOUL, and BLOOM. Known voice limitations (e.g., short `< 1 s` exclamation embeddings and Full-CFG `1.21–3.38` RTF thermal tradeoffs) remain explicitly tracked as deferred voice items.
- **Core Behavioral Principle:** **ZARRO FIRST. ALWAYS. ZARRO FIRST.** — encoded authoritatively in `NexusConstitution` (`ame-constitution-v1.0`) alongside `AmeIdentityCore` (`ame-identity-v4.0`). Loyalty means protecting owner privacy, autonomy, time, and well-being while offering honest mistake identification and constructive disagreement rather than sycophancy, dependency pressure, or blind compliance.

---

## 02. Architecture Audit Summary (Reuse vs. Extension vs. New)

| Subsystem | Existing Implementation Audited | Disposition in `COGNITION-01` |
| :--- | :--- | :--- |
| **Execution Loop & State** | `AgentLoop` (`ChatAgent`, session-pinned `activeTaskSessionId`, `proposedPlanSessionId`, `queryMutex`), `ChatViewModel` (`visibleAgentState`, `runningSessionId`) | **Reused & Extended:** `AgentLoop` delegates direct conversation preparation to `NexusCognitiveOrchestrator`, propagates `CognitiveCancellationToken`, and mirrors `CognitiveExecutionState` cleanly. |
| **Routing & Intent** | `IntentClassifier` (`classifyRouteRequiresAction`, `classifyComplexity`), `AliasResolver` | **Reused & Wrapped:** Added deterministic zero-LLM `NexusCognitiveRouter` classifying 12 `CognitiveCategory` values and blocking uncertain sensitive actions & offline/privacy mismatches. |
| **Providers & Capabilities** | `LLMProvider`, `LLMProviderFactory`, `WrappedLLMProvider`, `ProviderCatalog`, `ProviderSelectionPolicy`, `OnDeviceModelRegistry`, `HybridOnDeviceProvider`, `LiteRTLMProvider`, `PromptBudget` | **Extended (`PRISM` Foundation):** Added `PrismCapabilityResolver` + `ModelCapabilities` (`PrivacyTier`, streaming, tools, vision, configurable reasoning budget, local vs network, paid/metered flags). |
| **Identity & Constitution** | `AmeIdentityCore` (`ame-identity-v4.0`), `WrappedLLMProvider` boundary enforcement, `FlashSpeechPlanner` anti-manipulation check | **Extended:** Added versioned `NexusConstitution` (`ame-constitution-v1.0`) injected into compact and full prompts across every provider and legacy session migration. |
| **Understanding & Emotion** | `SpeechUnderstandingEngine` (HEAR II), `ConversationEmotionEngine` (BLOOM), `EmotionalReactionEngine` (SOUL), `FlashSpeechPlanner` (FLASH III) | **Reused:** Consolidated inside `NexusCognitiveOrchestrator.prepareTurn(...)` in one synchronous in-process pass (`0` extra LLM round-trips). |
| **Context & Memory** | `MemoryManager`, `WorkingMemory`, `EpisodicMemory`, `SemanticMemory`, `ProceduralMemory`, `PersonalGrowthEngine`, `PersonalKnowledgeGraph`, `MemoryTier` | **Prepared (`MNEMOSYNE` Interface):** Added typed `MemoryDomain`, `ContextSlice`, bounded `UnifiedContextEnvelope`, and `MemoryGovernancePort` (`SelectiveMemoryBridge`) with explicit consent and no background audio logging. |
| **Trust & Action Safety** | `ActionSchema`, `ActionRisk`, `ActionRiskPolicy`, `AutoApprovalPolicy`, `PlanPrivacy`, `PlanValidator`, `neutralizeFenceDelimiters()` | **Unified (`SENTINEL` Foundation):** Added `TrustLevel`, `TrustBoundaryEvaluator`, `ConsequenceType`, `ActionRiskAssessment`, and `NexusActionRiskClassifier`. |
| **Audio & Background Services** | `AudioSessionCoordinator`, `OpenDroidService`, `HabitRoutineEngine`, `ActionDispatcher` | **Preserved Intact:** Voice ownership, wake standby, and Android service bindings untouched; UI derives `cognitiveState` from `AgentState` + `AudioSessionState`. |

---

## 03. Program Roadmap (Phased Execution)

1. **COGNITION-01 — PROJECT NEXUS *(Current Milestone)*:**
   - Unified `CognitiveOrchestrator`, typed `CognitiveRequest` / `CognitiveEvent` contracts, `CognitiveExecutionState`, `NexusConstitution`, deterministic `NexusCognitiveRouter`, `PrismCapabilityResolver`, `UnifiedContextEnvelope`, `MemoryGovernancePort`, `TrustBoundaryEvaluator`, `NexusActionRiskClassifier`, `NexusDiagnosticsRecorder`, and integration into `AgentLoop` / `ChatViewModel`.
   - *Strict boundary:* No premature vector database, autonomous background planning loop, or UI redesign.
2. **COGNITION-02 — PROJECT MNEMOSYNE *(Planned)*:**
   - Cross-session selective episodic consolidation, explicit preference governance UI, project memory workspaces, correction/deletion workflows, and bounded semantic retrieval built onto `MemoryGovernancePort`.
3. **COGNITION-03 — PROJECT PRISM *(Planned)*:**
   - Live latency/cost/privacy-aware provider fallback routing, multi-modal capability negotiation, and structured tool-call adapter unification across cloud and `HybridOnDeviceProvider`.
4. **COGNITION-04 — PROJECT SENTINEL *(Planned)*:**
   - Pre-execution sandbox simulation, dynamic trust scoring across retrieved web/document/notification feeds, and granular risk confirmation UX.
5. **COGNITION-05 — AUTONOMOUS PERSONAL INTELLIGENCE *(Planned)*:**
   - Goal-directed background verification (`HabitRoutineEngine` + `PlanManager`), proactive low-intrusion nudges honoring `ZARRO FIRST`, and physical hardware end-to-end validation on Galaxy S24.
