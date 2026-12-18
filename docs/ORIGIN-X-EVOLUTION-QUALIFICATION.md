# AME — PROJECT ORIGIN X (GEMMA 4 E2B × EVOLUTION) QUALIFICATION

**Branch:** `feat/ame-003-lovq-aora`  
**Target Device Tested:** Samsung Galaxy S24 (`RZCX10CZKRZ`, Exynos 2400 `s5e9945`, Xclipse 940 GPU, Android SDK 37)  
**Checkpoints:**
- `omnipresence-qualified` (`319a6bf`): AORA ULTRA standby weight unload + dynamic EDGE (`ECHO`, DND & Power-Saver suppression)
- `origin-x-evolution-qualified` (`09ad162` + docs): Gemma 4 E2B default intelligence promotion + PROJECT EVOLUTION

---

## 1. AORA ULTRA & Dynamic EDGE (`omnipresence-qualified`)
- **Zero-standby memory discipline:** [`LiteRTLMProvider.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/llm/providers/LiteRTLMProvider.kt) exposes `releaseEngine()`, `isEngineResident()`, `activeResidentModelPath()`, and `prewarmIfSafe()`. [`OpenDroidService.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt) unloads any resident local LLM engine when settling into `AoraState.ZERO`, `DISABLED`, `SUSPENDED`, `ThermalZone.CRITICAL`, or `onTrimMemory`.
- **Non-blocking wake path:** Post-wake model prewarm launches asynchronously on `Dispatchers.IO` only once `AudioSessionState.LISTENING` is already capturing microphone frames.
- **Dynamic EDGE:** [`AoraModelsAndState.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/aora/AoraModelsAndState.kt), [`AoraExperienceController.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/aora/AoraExperienceController.kt), [`AoraEdgeOverlayService.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/aora/AoraEdgeOverlayService.kt), and [`EdgeStudioSection.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/ui/lovq/EdgeStudioSection.kt) implement `EdgeActivityLighting.ECHO` (non-animating perimeter warm follow-up state) and suppress background `WORKING` edge illumination during Do Not Disturb (`dndQuietActive`) or Power Saver (`powerSaveActive`).

---

## 2. Gemma 4 E2B Hardware Qualification (Samsung Galaxy S24)
- **Runtime Bridge:** [`app/build.gradle`](../upstream/opendroid/app/build.gradle) uses `com.google.ai.edge.litertlm:litertlm-android:0.19.1` (Java 21 compatible bytecode) for `.litertlm` packages and `com.google.mediapipe:tasks-genai:0.10.35` (`LlmInference`) for legacy `.task` packages, avoiding `.so` and Java class conflicts.
- **Verified Model:** `gemma-4-E2B-it.litertlm` (`litert-community/gemma-4-E2B-it-litert-lm` rev `c6a1202a829ddd234650c1adaebfa7215c935c8b`), `2,481,831,936` bytes, SHA-256 `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415`.

| Metric (`Gemma4E2BQualificationS24InstrumentedTest`) | Qwen 2.5 0.5B (`.task`, fallback) | Gemma 4 E2B-it (`.litertlm`, promoted default) |
| :--- | :--- | :--- |
| Verified Backend | `MediaPipe-CPU` | `GPU` (Exynos 2400 Xclipse 940) |
| First Uncached Shader Init | — | `27,891 ms` |
| Cached Engine Init | `162 ms` | `3,555 ms` |
| Cold TTFT / Total | `2,955 ms` / `3,606 ms` | `6,497 ms` / `7,308 ms` |
| **Warm TTFT** | `2,697 ms` | **`1,070 ms`** |
| Warm Total / Speed | `2,760 ms` / `0.36 tok/s` | `2,832 ms` / **`18.73 tok/s`** |
| Peak PSS | `1,178.2 MB` | `2,241.6 MB` |
| Battery / Thermal Delta | — | `19% -> 19%` / `0 -> 0` |
| Math (`27 / 3`) | Failed (`"13"`) | **Passed (`"nine"`)** |
| Ameila / Zarro / AME Identity | Partial | **Accurate** |
| Tool JSON Formatting | N/A | **Valid JSON** |
| AORA ZERO Release | Passed (`isEngineResident() == false`) | **Passed (`isEngineResident() == false`)** |

---

## 3. Default Intelligence Promotion & PRISM Orchestration
- Promoted `gemma-4-e2b-it-litert` across `OnDeviceModelRegistry`, `ProviderCatalog`, `LLMConfig.preferredOriginModelId`, `OriginLocalEngine`, and `PrismModelHub` / `PrismOrchestrationEngine`.
- Retained `qwen-2.5-0.5b-it-litert` as automatic lightweight emergency fallback when Gemma 4 E2B is not staged or thermal/RAM constraints apply.
- PRISM modes: `MANUAL`, `LOCAL`, `SMART_AUTO` (Gemma-first for casual, emotional, and memory turns), `HYBRID`, `PARALLEL`, `DEEP`, `LOCAL_ONLY` (Offline), `COUNCIL`, `RACE`, and `FAILOVER`.

---

## 4. PROJECT EVOLUTION & Honest Neural Accounting
- [`EvolutionEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/EvolutionEngine.kt) unifies `CURIOSITY`, `MENTOR`, `CODEX` (Room `macros` + `files/evolution/codex_skills.json`), `SCHOLAR` (privacy-gated fetch + offline Gemma distillation + Chrome intent), `ASCENSION`, `NEURALIS X`, and idle-safe `DREAM` consolidation, integrated with [`AgentLoop.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt) and [`AppModule.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/di/AppModule.kt).
- **Honest Neural Scope:** On-device JNI (`libame_origin_train_jni.so`) trains only the 656-parameter FP32 rank-8 auxiliary style classification head (`OriginNeuralAuditSpec.FULL_LLM_TRAINING_SUPPORTED_ON_DEVICE == false`). Full Gemma 4 E2B transformer LoRA/PEFT fine-tuning runs offline via [`scripts/evolution/train_gemma4_lora.py`](../scripts/evolution/train_gemma4_lora.py) and imports through `EvolutionEngine.verifyAndGateNeuralCheckpoint(...)` with held-out regression checks and rollback.

---

## 5. Verification Results
- **Unit Tests (`:app:testDebugUnitTest`):** `tests=1663, failures=0, errors=0, skipped=1` (`1` deferred Linux-only `StorageCustomFolderTest`).
- **Lint (`:app:lintDebug`):** `0` new issues.
- **Galaxy S24 Instrumented Suite:** `OK (7 tests)` in `74.378 s` (`EvolutionS24QualificationTest`, `Gemma4E2BQualificationS24InstrumentedTest`, `OriginAndPrismS24InstrumentedTest`, `AoraS24InstrumentedTest`, `LovqAoraS24InstrumentedTest`).
- **Process Death Persistence (`am force-stop com.zarro.ame`):** Verified `files/evolution/` artifacts (`ascension_outcomes.json`, `codex_skills.json`, `curiosity_gaps.json`, `neuralis_x_evals.json`) survived forced process termination.
- **PEFT Schema Check (`train_gemma4_lora.py --validate-schema`):** exit `0`.
- **Source Integrity (`verify-genesis-source.py --base origin/main`):** exit `0`.
