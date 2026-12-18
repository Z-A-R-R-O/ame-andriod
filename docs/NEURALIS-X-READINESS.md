# AME — NEURALIS X COMPLETE: HARDWARE READINESS & BLOCKING AUDIT

**Branch:** `feat/ame-003-lovq-aora`  
**Honest Scope:** Separates verified code/cryptographic readiness from desktop GPU weight fine-tuning execution.

---

## 01. Desktop Host Hardware & Toolchain Audit

| Resource / Dependency | Inspected Host State | Requirement for Live QLoRA + LiteRT Export | Readiness Status |
|---|---|---|---|
| **GPU** | `NVIDIA GeForce RTX 3050 6GB Laptop GPU` (`6,144 MiB` VRAM) | Minimum ~6 GB VRAM (4-bit NF4 QLoRA + gradient checkpointing + paged optimizer for 2B model, tiny batch size) or >= 16 GB VRAM workstation for unquantized merge/export headroom | **Tight / Borderline** (training possible in 4-bit; `merge_and_unload()` + FP16 conversion requires heavy CPU RAM swap) |
| **System RAM** | `15.69 GB` | >= 24–32 GB recommended for loading/merging BF16/FP16 Gemma 4 E2B weights during `.litertlm` conversion | **Tight** |
| **Disk Storage** | `678.4 GB` free on `C:` | ~25–40 GB for HuggingFace model shards, merged checkpoint, and `.litertlm` export | **Ready** |
| **Python / ML Stack** | Python `3.10.11` & `3.14`; `torch`, `transformers`, `peft`, `bitsandbytes`, `accelerate`, `datasets`, `litert-torch`, `ai-edge-torch` ALL **`MISSING`** | Install `scripts/evolution/requirements-peft.txt` (`torch>=2.4.0,<2.16.0`, `transformers>=4.49.0`, `peft>=0.14.0`, `bitsandbytes>=0.45.0`, `litert-torch==0.11.1`) | **BLOCKED (Missing Packages)** |
| **HuggingFace Access** | `HF_TOKEN_SET: False` | Valid `HF_TOKEN` with accepted Google Gemma license on `google/gemma-4-E2B-it` | **BLOCKED (Missing Credentials)** |

---

## 02. Verified Implemented Components (`Ready` vs. `Blocked`)

1. **Android Auxiliary Style Head (`libame_origin_train_jni.so`):** **Implemented & Tested** (`656` FP32 rank-8 parameters only; explicitly labeled `OriginNeuralAuditSpec.FULL_LLM_TRAINING_SUPPORTED_ON_DEVICE == false`).
2. **Android Cryptographic Manifest & Rollback Gate (`EvolutionEngine.verifyAndGateSignedManifest`, `NeuralisManifestVerifier`):** **Implemented, Tested & Physically Qualified on S24.** Verifies HMAC-SHA256, `artifactSha256`, `baseModelSha256` pin, owner consent flag, `heldOutSamples >= 3`, held-out regression guard, and behavioral eval threshold (`>= 0.70`), rejecting tampered or regressing manifests.
3. **Desktop PEFT & Manifest Pipeline ([train_gemma4_lora.py](../scripts/evolution/train_gemma4_lora.py), [requirements-peft.txt](../scripts/evolution/requirements-peft.txt)):**
   - **Implemented & Schema-Validated (`--validate-schema --consent-verified` -> exit `0`):** Official Gemma chat template formatting, `-100` response-only label masking (`apply_response_only_mask`), secret-pattern rejection, SHA-256 deduplication, contradiction-group resolution, zero train/held-out leakage check, 4-bit QLoRA config, behavioral harness hooks, `merge_and_unload()`, `litert_torch` export hook, and HMAC-SHA256 `NeuralCheckpointManifest` output.
   - **Live Weight Fine-Tuning & `.litertlm` Conversion Status:** **BLOCKED** until the host (or authorized local GPU workstation) installs `requirements-peft.txt` and `HF_TOKEN` is supplied by Zarro. No synthetic weights or fake loss curves were generated.
