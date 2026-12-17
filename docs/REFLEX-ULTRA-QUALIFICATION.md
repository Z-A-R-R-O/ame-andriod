# SYNAPSE, CHRONOS, REFLEX ULTRA & DREAM — Qualification Report

**Product:** AME  
**Personality:** Ameila (`she/her`)  
**Baseline Commit:** `2193fae` (`feat/ame-002-cognition`, protected by tag `neuralis-pre-checkpoint`)

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01 — Architecture & Source Modules

- **SYNAPSE & CHRONOS:** `upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/SynapseAndChronosEngine.kt`
- **REFLEX ULTRA & DREAM:** `upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/ReflexAndDreamEngine.kt`
- **HYPERMIND Wiring:** `HypermindUnity.kt` (`HypermindCoordinator.reflexUltra`)
- **UI Controls:** `ModelHubViewModel.kt`, `ModelHubScreen.kt` (`Memory` tab: Quiet Hours toggle & manual `Run DREAM`)
- **Unit Qualification Suite:** `NeuralisReflexDreamAndLearningTest.kt` (`3/3 passed`, `0` failures)

---

## 02 — SYNAPSE & CHRONOS Capabilities

1. **Provenance Conflict Protection (`SynapseAndChronosEngine.recordWithProvenanceGuard`):**
   - Prevents `AGENT_INFERRED` speculation from overwriting `OWNER_CONFIRMED` or `OWNER_CORRECTION` entries sharing the same `logicalKey` (returns `null` without mutating the confirmed record).
   - Allows `OWNER_CONFIRMED` and `OWNER_CORRECTION` writes to supersede prior facts cleanly.
2. **Project Continuity (`getProjectContinuity`):**
   - Aggregates project-scoped MNEMOSYNE memories into `ProjectContinuityBundle` while respecting `allowLocalOnly` privacy boundaries.
3. **Chronological Commitments (`getDueCommitments`):**
   - Queries upcoming `PROSPECTIVE` commitments within a configurable time horizon (`withinHorizonMs`).

---

## 03 — REFLEX ULTRA: Event-Driven Proactive Guards

`ReflexUltraEngine` operates strictly event-driven (without polling loops or idle LLM wakeups) across `ReflexEventKind`:
- `TASK_COMPLETED`, `UPCOMING_COMMITMENT`, `MEMORY_CORRECTION`, `PROJECT_CHANGED`, `NETWORK_RESTORED`, `PROVIDER_FAILED`, `AUTHORIZED_NOTIFICATION`.

### Enforced Suppression & Persistence Guarantees
1. **Master Switch & Permission Gate:** Suppresses dispatch immediately when `prefs.enabled = false` or notification/authorization permission is missing.
2. **Quiet Hours (`isWithinQuietHours`):** Supports overnight wrap-around ranges (default `23:00`–`07:00`) controllable from UI (`Memory` tab) and persists dispatch history.
3. **Persisted Deduplication Ledger & Cooldown (`evaluateAndRecord`):** Writes alert history and `lastSeenByKey` timestamps to disk (`stateFile`) so duplicate `dedupKey` events within `cooldownMillis` (default `60,000 ms`) are suppressed cleanly across restarts.

---

## 04 — DREAM: Safe Idle Consolidation & Resource Gates

`DreamConsolidator.runMaintenanceIfAllowed` consolidates active MNEMOSYNE records into compact project summaries and prunes duplicate/contradictory entries **only** when all device safety preconditions pass:

1. **Audio Session Gate:** Blocks execution (`executed = false`) whenever `AudioSessionState` is `LISTENING`, `SPEAKING`, or `TRANSCRIBING` — never competes with ANGELIC TTS or user microphone capture.
2. **Thermal Gate:** Blocks execution whenever `thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE`.
3. **Battery Gate:** Blocks execution on low battery (`1%–14%`).
4. **Memory Gate:** Blocks execution when Android `lowMemory = true`.

When allowed, DREAM:
- Groups active records by non-blank `logicalKey`, cascade-deletes exact older duplicates, and marks older contradictions as superseded (`markSupersededByLogicalKey`).
- Rebuilds `mnemosyne_summaries` per project while preserving `LOCAL_ONLY_NEVER_CLOUD` flags so consolidated digests never bypass cloud privacy boundaries.
- Calls `mnemosyne.invalidateWarmIndex()` after removals/supersessions to keep the in-memory vector matrix synchronized with SQLite.
