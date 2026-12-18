# AME-002 — ORIGIN LEARN × NEURALIS X: Adaptive & Neural Qualification

**Product:** AME (`com.zarro.ame`)  
**Native Engine:** `libame_origin_train_jni.so` ([`ame_origin_train_jni.cpp`](../upstream/opendroid/app/src/main/cpp/ame_origin_train_jni.cpp))  
**Management & Evolution Layers:** [`OriginLearningSystem.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/OriginLearningSystem.kt), [`EvolutionEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/EvolutionEngine.kt)  
**Desktop PEFT/LoRA Pipeline:** [`scripts/evolution/train_gemma4_lora.py`](../scripts/evolution/train_gemma4_lora.py)

---

## 1. Honest Architectural Capabilities & Limits

- **What trains natively on-device (`libame_origin_train_jni.so`, ARM64 C++17 `-O3` NEON):**
  - Auxiliary Low-Rank Adaptation linear classifier/style head (`W = W_base + scale * (B @ A) + bias`) with `d_in = 64`, `rank = 8`, `d_out = 16` (`656` trainable FP32 parameters, `loraAlpha = 16.0`, `scale = 2.0`).
  - Executes analytical forward log-softmax cross-entropy pass, exact backward Jacobian gradients (`dL/dbias`, `dL/dB`, `dL/dA`), and stateful AdamW weight updates, persisting SHA-256 verified binary `.ckpt` files.
  - Supports immediate atomic abort (`nativeRequestAbort()`) via `ResourceOrchestrator` whenever microphone listening/TTS speaking or Android thermal status `>= SEVERE` occurs.
- **What runs via desktop PEFT + external adapter loading (`NEURALIS X`):**
  - `OriginNeuralAuditSpec.FULL_LLM_TRAINING_SUPPORTED_ON_DEVICE == false`: quantized Gemma 4 E2B autoregressive transformer layers do not train on-device via `litertlm-android:0.19.1`.
  - Full Gemma 4 E2B LoRA/PEFT fine-tuning runs offline on desktop via `scripts/evolution/train_gemma4_lora.py` against opt-in exported JSONL pairs, evaluated on held-out samples (`held_out=true`).
  - External transformer adapters are loaded read-only through LiteRT `LoraConfig` (`OriginNeuralAuditSpec.findExternalTransformerLoraPath`) and gated by `EvolutionEngine.verifyAndGateNeuralCheckpoint(...)`, rejecting/rolling back regressions whenever candidate held-out score `< baseline`.

---

## 2. Privacy & Safety Controls

- **Opt-In Required:** `originDatasetOptIn` defaults to `false`.
- **Inspect / Edit / Export / Delete:** Managed via `OriginDatasetStore` (`origin_dataset.json`), `EvolutionFileStore` (`files/evolution/`), and `ModelHubScreen`.
- **Secret Exclusion:** API keys (`sk-...`, `AIza...`) and password literals are rejected before entering `OriginDatasetStore`; raw voice audio is never stored.
- **Contradiction & Regression Guards:** Newer preference records supersede conflicting entries; `NEURALIS X` records before/after held-out comparisons and rolls back regressions automatically.

---

## 3. Physical Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Measurements

- **`OriginAndPrismS24InstrumentedTest` (`libame_origin_train_jni.so`):**
  - `nativeJni = true`, `trainableParams = 656`, `loss = 2.7782 -> 0.0000`, `valAcc = 0.00 -> 1.00`, `elapsedMs = 1`, `v1Sha = 0e6d6b9fa30eeb60`, `v2Sha = 8e509719bcbcfb08`, with verified instant rollback to `v1`.
- **`EvolutionS24QualificationTest` (`NEURALIS X` + `PROJECT EVOLUTION`):**
  - Verified held-out pass gate (`0.75 -> 0.88`, `accepted = true, rolledBack = false`) and automatic regression rollback (`0.88 -> 0.71`, `accepted = false, rolledBack = true`), persisted to `files/evolution/neuralis_x_evals.json` across `am force-stop`.
