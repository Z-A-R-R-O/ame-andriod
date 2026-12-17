# AME-002 — ORIGIN LEARN: On-Device Training & Qualification Report

**Product:** AME (`com.zarro.ame`)  
**Native Engine:** `libame_origin_train_jni.so` ([`ame_origin_train_jni.cpp`](../upstream/opendroid/app/src/main/cpp/ame_origin_train_jni.cpp))  
**Management Layer:** [`OriginLearningSystem.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/OriginLearningSystem.kt)

---

## 1. Honest Architectural Capabilities & Limits

- **What trains natively on-device (`libame_origin_train_jni.so`, ARM64 C++17 `-O3` NEON):**
  - Low-Rank Adaptation (`W = W_base + scale * (B @ A) + bias`) with `d_in = 64`, `rank = 8`, `d_out = 16` (`656` trainable FP32 parameters, `loraAlpha = 16.0`, `scale = 2.0`).
  - Executes analytical forward log-softmax cross-entropy pass, exact backward Jacobian gradients (`dL/dbias`, `dL/dB`, `dL/dA`), and stateful AdamW weight updates (`beta1 = 0.9`, `beta2 = 0.999`, weight decay `1e-4`), persisting atomic binary `.ckpt` files (`'OMOR'` header) verified via SHA-256.
  - Supports immediate atomic abort (`nativeRequestAbort()`) via `ResourceOrchestrator` whenever microphone listening/TTS speaking or Android thermal status `>= SEVERE` occurs.
- **What remains frozen (`litertlm-android` Q8 inference runtime limit):**
  - Full autoregressive token weights inside `.task`/`.litertlm` quantized LLM packages (`Qwen2.5-0.5B`) remain read-only inference graphs; `litertlm-android:0.14.0` provides no backward pass or gradient tape API. Full LLM autoregressive fine-tuning is therefore NOT claimed on-device — on-device adaptation modifies the personal style/preference LoRA adapter head plus opt-in prompt grounding while full-model fine-tuning remains an offline workstation/export path.

---

## 2. Privacy & Safety Controls

- **Opt-In Required:** `originDatasetOptIn` defaults to `false`.
- **Inspect / Edit / Export / Delete:** Managed via `OriginDatasetStore` (`origin_dataset.json`) and exposed in `ModelHubScreen`.
- **Secret Exclusion:** API keys (`sk-...`, `AIza...`) and password literals are rejected before entering `OriginDatasetStore`; raw voice audio is never stored.
- **Contradiction & Regression Guards:** Newer preference records in the same `contradictionGroup` supersede older ones; adapters only auto-activate when `finalLoss < initialLoss`; 1-tap rollback restores the prior SHA-256-verified checkpoint.

---

## 3. Physical Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Native Training Proof

Measured via `OriginAndPrismS24InstrumentedTest.originLearnRunsNativeArm64LoRaTrainingAndRollbackOnPhysicalS24`:

- **Native ARM64 JNI Loaded:** `nativeJni = true`
- **Trainable Parameters:** `656` (`A[8x64]`, `B[16x8]`, `bias[16]`)
- **v1 Run (35 AdamW epochs):**
  - Training Loss: `2.77825 -> 5.36442e-07`
  - Validation Loss (held-out split): `2.77279 -> 4.95935e-05`
  - Validation Accuracy: `0.00 -> 1.00`
  - Checkpoint `v1` SHA-256 prefix: `0e6d6b9fa30eeb60`
  - Native C++ runtime: `1 ms`
- **v2 Run (50 epochs) & Rollback:**
  - Training Loss: `2.77825 -> 1.13249e-06`
  - Checkpoint `v2` SHA-256 prefix: `8e509719bcbcfb08` (cryptographically distinct from `v1`)
  - Instant rollback verified back to `origin_lora_v1` (`0e6d6b9fa30eeb60`).
