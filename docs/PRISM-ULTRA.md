# AME-002 — PRISM ULTRA: Multi-Provider Registry & Parallel Orchestration

**Product:** AME (`com.zarro.ame`)  
**Identity:** Ameila (she/her)  
**Version:** PRISM ULTRA / NEXUS

---

## 1. Multi-Provider Registry & Role Assignment

[`PrismModelHub.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/PrismModelHub.kt) synthesizes live connection specs (`ProviderConnectionSpec`) from configured credentials (`Keystore` references only, never raw embedded secrets), custom/self-hosted URLs, local `ORIGIN` (`LiteRT-LM`) availability, estimated latency, estimated per-turn cost, and `PrivacyTier`:

- **`ProviderRole` Assignments:** `CHAT`, `FAST_VOICE`, `PLANNER`, `CRITIC`, `LOCAL_FALLBACK`, `CODE`, `RESEARCH`, `MULTIMODAL`, `TRAINING`.
- **`BudgetGuardConfig`:** enforces `maxCallsPerTurn` (default `3`, max `5`) and `maxDailyEstimatedCostUsd` (never exceeding remaining budget; local/self-hosted runs are \$0).

---

## 2. Execution Modes ([`PrismOrchestrationEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/PrismOrchestrationEngine.kt))

| Mode | Behavior | Tool Side-Effects |
| :--- | :--- | :--- |
| `MANUAL` | Single explicitly selected provider/model | Centralized in NEXUS/SENTINEL |
| `SMART_AUTO` | Role & complexity routing (`FAST_VOICE` vs `PLANNER`/`CRITIC`) | Centralized in NEXUS/SENTINEL |
| `HYBRID` | Local `ORIGIN` + permitted cloud context when online | Read-only fan-out only |
| `PARALLEL` | Concurrent specialist branches capped by `maxCallsPerTurn` | Read-only fan-out only |
| `COUNCIL` | Multi-model independent reasoning + evidence-consistency scoring + attribution | Read-only fan-out only |
| `RACE` | Concurrent dispatch; first valid non-empty response wins & cancels losers | Read-only fan-out only |
| `LOCAL_ONLY` | Hard offline/privacy gate (`PrivacyTier.LOCAL_PRIVATE` only) | Local only |
| `FAILOVER` | Ordered backup retry chain (cloud excluded under `LOCAL_ONLY` privacy) | Centralized in NEXUS/SENTINEL |

Every winning branch converges through `BLOOM ULTRA` (`ValidatedResponseEnvelope.buildFrom(...)`) before Room persistence and `RESONANCE` audio dispatch.

---

## 3. Verification

- Host tests (`PrismAndOriginTest`):
  - `LOCAL_ONLY` privacy exclusion under active network.
  - `RACE` fastest-valid winner selection with active coroutine cancellation of slower contenders.
  - `COUNCIL` evidence-consistency scoring preferring grounded technical responses over robotic/legacy outputs.
  - `FAILOVER` automatic recovery across provider failures.
