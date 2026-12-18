# AME-002 — PRISM ULTRA: Multi-Provider Registry & Parallel Orchestration

**Product:** AME (`com.zarro.ame`)  
**Identity:** Ameila (she/her)  
**Version:** PRISM ULTRA / ORIGIN X

---

## 1. Multi-Provider Registry & Role Assignment

[`PrismModelHub.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/PrismModelHub.kt) synthesizes live connection specs (`ProviderConnectionSpec`) from configured credentials (`Keystore` references only, never raw embedded secrets), custom/self-hosted URLs, local `ORIGIN` (`Gemma 4 E2B` default / `Qwen 2.5 0.5B` fallback) availability, estimated latency, estimated per-turn cost, and `PrivacyTier`:

- **`ProviderRole` Assignments:** `CHAT`, `FAST_VOICE`, `PLANNER`, `CRITIC`, `LOCAL_FALLBACK`, `CODE`, `RESEARCH`, `MULTIMODAL`, `TRAINING`.
- **`BudgetGuardConfig`:** enforces `maxCallsPerTurn` (default `3`, max `5`) and `maxDailyEstimatedCostUsd` (never exceeding remaining budget; local/self-hosted runs are \$0).

---

## 2. Execution Modes ([`PrismOrchestrationEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/PrismOrchestrationEngine.kt))

| Mode | Behavior | Tool Side-Effects |
| :--- | :--- | :--- |
| `MANUAL` | Single explicitly selected provider/model | Centralized in NEXUS/SENTINEL |
| `LOCAL` | Gemma 4 E2B default on-device execution with Qwen fallback | Local only |
| `SMART_AUTO` | Gemma-first routing for everyday/emotional/memory turns; stronger role-matched reasoning when required | Centralized in NEXUS/SENTINEL |
| `HYBRID` | Local `ORIGIN` + permitted cloud context when online | Read-only fan-out only |
| `PARALLEL` | Concurrent specialist branches capped by `maxCallsPerTurn` | Read-only fan-out only |
| `COUNCIL` | Multi-model independent reasoning + evidence-consistency scoring + attribution | Read-only fan-out only |
| `RACE` | Concurrent dispatch; first valid non-empty response wins & cancels losers | Read-only fan-out only |
| `DEEP` | Expanded reasoning/thinking budget (`>= 1024` tokens, `2048` thinking budget default) | Centralized in NEXUS/SENTINEL |
| `LOCAL_ONLY` | Offline privacy gate (`PrivacyTier.LOCAL_PRIVATE` only) | Local only |
| `FAILOVER` | Ordered backup retry chain (cloud excluded under `LOCAL_ONLY` privacy) | Centralized in NEXUS/SENTINEL |

Every winning branch converges through `BLOOM ULTRA` (`ValidatedResponseEnvelope.buildFrom(...)`) before Room persistence and `RESONANCE` audio dispatch.

---

## 3. Verification

- Host tests (`PrismAndOriginTest`, `EvolutionEngineTest`):
  - `SMART_AUTO` Gemma-first selection for casual/emotional/memory turns and `LOCAL` offline execution.
  - `DEEP` reasoning selection while blocking cloud leaks under `LOCAL_ONLY_REQUIRED`.
  - `RACE` fastest-valid winner selection, `COUNCIL` evidence-consistency scoring, and `FAILOVER` recovery.
