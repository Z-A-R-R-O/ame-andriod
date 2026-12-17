# AME-002 — COGNITION: PROJECT SINGULARITY Master Architecture

**Product:** AME (`com.zarro.ame`)  
**Personal Identity:** Ameila (she/her)  
**Core Principle:** ZARRO FIRST. ALWAYS. ZARRO FIRST.  
**Frozen Voice Baseline Preserved:** `b89df47` (ANGELIC II `res_07_soft_angelic`, Kokoro White fallback)

---

## Implemented Cognitive Stack

1. **PHASE A — RESONANCE (`6e3e67d`, [`RESONANCE-VOICE-INTEGRATION.md`](./RESONANCE-VOICE-INTEGRATION.md)):**
   - Fixed async streaming race between `enqueueSpeechClause` & `finishSpeechStream`.
   - Removed service-only TTS dependency by injecting `AudioSessionCoordinator` into `AgentLoop`.
   - Added `ResponseModalityPolicy` (`ALWAYS_SPEAK` default, `ADAPTIVE`, `TEXT_ONLY`), `NexusVoiceCommandRouter`, and per-message Speak/Replay/Stop + top-bar Mute/Modality controls.
2. **PHASE B — BLOOM ULTRA ([`BLOOM-ULTRA.md`](./BLOOM-ULTRA.md)):**
   - Centralized expressive conversational crafting (`BloomUltraPersonalityEngine`) and validated response separation (`ValidatedResponseEnvelope`) across all providers without duplicate persona headers.
3. **PHASES C & E — PRISM FOUNDATION & PRISM ULTRA ([`PRISM-ULTRA.md`](./PRISM-ULTRA.md)):**
   - Added `ProviderConnectionSpec`, `ProviderRole`, `BudgetGuardConfig`, and `PrismOrchestrationEngine` supporting `MANUAL`, `SMART_AUTO`, `HYBRID`, `PARALLEL`, `COUNCIL`, `RACE`, `LOCAL_ONLY`, and `FAILOVER` with centralized tool gating.
4. **PHASE D — ORIGIN ([`ORIGIN-LOCAL-INTELLIGENCE.md`](./ORIGIN-LOCAL-INTELLIGENCE.md)):**
   - Reused `LiteRTLMProvider`, resolved `litertlm-android` Flow binary incompatibility via `MessageCallback -> callbackFlow`, and verified `Qwen2.5-0.5B` offline execution on Galaxy S24 (`2604 ms` warm TTFT, `32.5–33.9 tok/s`).
5. **PHASE F — ORIGIN LEARN ([`ORIGIN-TRAINING-QUALIFICATION.md`](./ORIGIN-TRAINING-QUALIFICATION.md)):**
   - Implemented opt-in `OriginDatasetStore`, SHA-256 `OriginAdapterRegistry`, and ARM64 C++17 `libame_origin_train_jni.so` LoRA gradient backpropagation + AdamW checkpoints with 1-tap rollback.
6. **PHASE G — HYPERMIND UNITY & Model Hub UI ([`HypermindUnity.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/HypermindUnity.kt), [`ModelHubScreen.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/ui/screens/ModelHubScreen.kt)):**
   - Integrated `SynapseProjectContext`, `ChronosScheduleContext`, `ReflectEngine`, `ReflexEventBus`, and `ResourceOrchestrator` (preempts background training on voice sessions or thermal `>= SEVERE`).
   - Added monochrome Settings -> `PRISM & ORIGIN Model Hub` dashboard covering Modes, Providers, ORIGIN Telemetry, Training Studio, and Budgets.
