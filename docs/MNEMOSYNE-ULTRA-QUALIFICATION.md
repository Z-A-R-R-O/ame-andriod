# MNEMOSYNE ULTRA — Qualification Report

**Product:** AME  
**Personality:** Ameila (`she/her`)  
**Signature Voice:** ANGELIC (OmniVoice / Kokoro fallback preserved)  
**Baseline Commit:** `2193fae` (`feat/ame-002-cognition`, protected by tag `neuralis-pre-checkpoint`)

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01 — Architecture & Persistence Implementation

MNEMOSYNE ULTRA provides durable, local-first hybrid memory backed by Room/SQLite (`OpenDroidDatabase` `version = 12`, migrated cleanly via `MIGRATION_11_12` with exported schema `upstream/opendroid/app/schemas/com.opendroid.ai.data.db.OpenDroidDatabase/12.json`).

### Core Source Files
- Entities & enums: `upstream/opendroid/app/src/main/java/com/opendroid/ai/data/db/entities/MnemosyneMemoryEntity.kt`
- Room DAO & transactional cascades: `upstream/opendroid/app/src/main/java/com/opendroid/ai/data/db/dao/MnemosyneDao.kt`
- Database migration & DI: `OpenDroidDatabase.kt`, `DatabaseModule.kt`
- Hybrid retrieval engine & INT8 embedder: `upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/MnemosyneUltraEngine.kt`
- Cognitive orchestrator integration: `CognitiveOrchestrator.kt`
- User controls UI (`Memory` tab): `ModelHubViewModel.kt`, `ModelHubScreen.kt`

### Eight Memory Categories (`MnemosyneCategory`)
1. `EPISODIC` — Past interactions & conversation episodes.
2. `SEMANTIC` — Durable facts about Zarro and his context.
3. `PROJECT` — Ongoing projects, architecture, and milestones.
4. `PREFERENCE` — Tastes, formatting, voice, and everyday preferences.
5. `PROCEDURAL` — Reusable action steps & tool workflows.
6. `PROSPECTIVE` — Future commitments, deadlines, and follow-ups (`dueAtMs`).
7. `TEMPORAL` — Time-bound states and superseded beliefs (`logicalKey`, `isCurrentValid`, `supersededById`, `supersededAtMs`).
8. `EXPLICIT_CORRECTION` — Owner corrections prioritized over inferred entries.

### Provenance & Access Scope
- **Provenance (`MemoryProvenance`):** `OWNER_CONFIRMED`, `OWNER_CORRECTION`, `AGENT_INFERRED`, `SYSTEM_TOOL`, `DREAM_CONSOLIDATED`.
- **Cloud Privacy Gate (`MemoryAccessScope`):** `ALL_ALLOWED_PROVIDERS` vs `LOCAL_ONLY_NEVER_CLOUD`. Cloud queries strictly exclude `LOCAL_ONLY_NEVER_CLOUD` records before prompt assembly; local providers (`LiteRT-LM (On-device)`, `ORIGIN`) may retrieve permitted private context.

---

## 02 — Hybrid Retrieval Design

`MnemosyneUltraEngine` combines:
1. **Priority Structured Slice (`getPriorityStructured`)**: Loads confirmed corrections, active project entries, and upcoming commitments bounded cleanly rather than dumping unbounded tables into prompts.
2. **SQLite FTS4 Candidate Generation (`@Fts4 MnemosyneFtsEntity`)**: Lexical matching over indexed content, project tags, and logical keys.
3. **Contiguous 64-Dim INT8 Flat Vector Matrix (`FlatVectorIndex`)**: `LocalSemanticEmbedder` hashes normalized tokens + domain synonym buckets (`drink`/`drinks`/`drinking`/`beverage`, etc.) into a compact `ByteArray(DIM)` (`64 bytes` per record).
4. **Temporally Valid & Category-Weighted Scoring**: Current valid records supersede historical `logicalKey` values on ordinary queries, while historical queries (`before`, `used to`, `previously`, etc.) can inspect superseded history. `EXPLICIT_CORRECTION` and `PREFERENCE` receive an explicit prioritization boost (`catBoost`).
5. **Cascade Deletion & Summary Invalidation**: `MnemosyneDao.cascadeDeleteMemory` removes the primary row, removes its `mnemosyne_fts` entry, and invalidates affected `mnemosyne_summaries`; `wipeAllWithIndexes` clears all three tables transactionally and invalidates the warm index.

---

## 03 — Scaling, Latency & Recall Benchmarks

**Target Threshold:** Warm p95 retrieval latency `< 200 ms` at `10,000` records.

### Host JVM Benchmarks (`MnemosyneUltraTest`, Robolectric + in-memory SQLite)
| Scale | Warm p50 Latency | Warm p95 Latency | Recall@3 | Vector Matrix Footprint | Process JVM Heap |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `1,000` records | `4 ms` | `27 ms` | `15/15` | `64,000 bytes` (`0.06 MB`) | `96.9 MB` |
| `10,000` records | `4 ms` | `5 ms` | `15/15` | `640,000 bytes` (`0.61 MB`) | `94.8 MB` |
| `100,000` records | `11 ms` | `12 ms` | `15/15` | `6,400,000 bytes` (`6.10 MB`) | `171.5 MB` |

### Physical Samsung Galaxy S24 (`SM-S921B`, Exynos 2400) Instrumented Benchmarks
Measured via `NeuralisFullQualificationS24InstrumentedTest.mnemosyneUltraS24DiskPersistencePrivacyAnd10kScaling` on real on-disk Room SQLite (`NEURALIS_QUAL_S24`):

| Scale | Warm p50 Latency | Warm p95 Latency | Recall@3 | Test Process PSS |
| :--- | :--- | :--- | :--- | :--- |
| `1,000` records | `9 ms` | `21 ms` | `15/15` | `1975.5 MB` *(process includes native runtime)* |
| `10,000` records | `29 ms` | `45 ms` | `15/15` | `1997.8 MB` *(delta `+22.3 MB`)* |

Both host JVM and physical Galaxy S24 measurements comfortably clear the `< 200 ms` p95 requirement (`45 ms` on S24 at `10,000` records) with `15/15` Recall@3 accuracy.

---

## 04 — Privacy, Temporal Supersession & Lifecycle Controls

Verified on S24 and JVM:
- **Supersession:** Updating `"matcha latte"` over `"black coffee"` on shared `logicalKey` marks the older entry `isCurrentValid = false` while leaving historical queries able to inspect it.
- **Deletion Cascade:** Deleting a memory removes its primary row, FTS4 index row, and cached project summaries (`0` stale retrieval leaks after deletion or wipe).
- **Cloud Exclusion:** `LOCAL_ONLY_NEVER_CLOUD` facts are withheld when `allowLocalOnly = false`, preventing leakage to cloud providers while remaining accessible to local on-device models.
- **UI Owner Controls:** Model Hub → `Memory` tab exposes active/total counts, REFLEX Quiet Hours toggle, manual `Run DREAM`, full JSON export (`MnemosyneExportEnvelope`), per-entry Delete, and Wipe All.
