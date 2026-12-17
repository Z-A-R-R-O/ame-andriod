# AME — SINGULARITY II: NEURALIS Qualification Report

**Product:** AME  
**Personality:** Ameila (`she/her`)  
**Signature Voice:** ANGELIC (OmniVoice Primary, Kokoro Af_heart Preserved Fallback)  
**Target Device:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400, Xclipse 940 GPU, ARM64)  
**Starting Baseline:** Commit `2193fae` (`feat/ame-002-cognition`, protected by tag `neuralis-pre-checkpoint`)

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01 — Real-World Production Conversational Acceptance

Verified against the live production `AgentLoop`, `AudioSessionCoordinator`, `Resonance` / `OmniVoice`, `LiteRT-LM` (`Qwen2.5-0.5B-Instruct`, `546.66 MB` SHA-256 verified), and `Google Gemini` (`gemini-2.5-flash`) on Samsung Galaxy S24 (`NeuralisAcceptanceS24InstrumentedTest` + `ResonanceS24InstrumentedTest`):

| Acceptance Scenario | Verified Hardware Result |
| :--- | :--- |
| **Offline Typed Chat → Audible ANGELIC** | Spoken playback started (`SPEAKING`) in `7720 ms` (`backend='ANGELIC (OmniVoice)'`), reply: `"Hello Zarro, I am Ameila. My name is Ameila, and this app is AME..."` |
| **Voice Clause Streaming & Stop Controls** | `ResonanceS24`: command speak `onsetMs=2273`, clause stream `onsetMs=1299`, stop settle `11 ms`. Replay, Stop (`IDLE`), and Mute (`IDLE` suppressed) verified cleanly. |
| **Microphone Coordinator Lifecycle** | `RECORD_AUDIO` granted (`micReady=true`), `startDictation()` minted `token=1` (`LISTENING`), `cancelDictation(1)` settled cleanly to `DISABLED` with zero orphaned sessions. |
| **Real Cloud Chat (`Google Gemini`)** | Note: initial diagnostic uncovered stale-model mismatch when switching providers without updating `activeModel` (`httpStatus=404`). Updated switch with `selectedModelFor`: completed cleanly in `8266 ms` (`model=gemini-2.5-flash`, `stage=SPEAKING`, `chatErr='null'`). |
| **Provider-Switch Identity Consistency** | Prompt identity checks confirm `"Ameila"` and `"AME"` preserved across both `Google Gemini` and `LiteRT-LM (On-device)` with zero `"I'm OpenDroid"` regressions. |
| **Live Acoustic Spoken Mic Session** | Deferred to owner-led acoustic environment session; coordinator microphone grant, session token, and cancellation verified on S24. |

---

## 02 — ORIGIN Neural Learning Audit & Honest Personalization Bounds

Inspected `ame_origin_train_jni.cpp`, `OriginLearningSystem.kt`, `OriginLocalEngine.kt`, `LiteRTLMProvider.kt`, and `litertlm-android-0.14.0-api.jar` (`javap` inspection):

1. **What `libame_origin_train_jni.so` Actually Trains (`OriginNeuralAuditSpec`):**
   - **Trained Component:** Auxiliary rank-8 LoRA linear classification & style-conditioning head: `W = W_base + 2.0 * (B @ A) + bias`.
   - **Dimensions:** `INPUT_DIM = 64`, `LORA_RANK = 8`, `OUTPUT_DIM = 16` (`OriginTrainingClass`), totaling **`656` FP32 trainable parameters** (`(8 * 64) + (16 * 8) + 16`).
   - **Objective & Optimizer:** AdamW (`beta1 = 0.9`, `beta2 = 0.999`, `wd = 1e-4`) minimizing softmax cross-entropy + L2 decay on ARMv8.2-A NEON (`-O3`).
2. **Genuine LLM Transformer Capabilities in `litertlm-android:0.14.0`:**
   - **On-device backpropagation / gradient training:** **NOT SUPPORTED** by `litertlm-android:0.14.0` (`ConversationConfig` exposes no backward, loss, or optimizer APIs).
   - **External Transformer LoRA Inference:** **SUPPORTED** via `ConversationConfig(..., loraConfig = LoraConfig(loraPath, ...))` (param 8), wired in `LiteRTLMProvider.kt` (`OriginNeuralAuditSpec.findExternalTransformerLoraPath` reading `.tflite`/`.bin` adapters from `files/origin_adapters/transformer` while keeping the base model immutable).
3. **Observable Physical S24 Generation Shift (`GEN_COMPARE` in `NeuralisFullQualificationS24InstrumentedTest`):**
   - Training the native `libame_origin_train_jni.so` adapter (`loss: 2.7767 -> 0.0000`) and wiring `OriginLocalEngine.resolveLearnedStyleGuidance(...)` directly into `Qwen2.5-0.5B-Instruct` inference produced measurable, reversible output changes on unseen prompts:
   - **BEFORE:** `'Hello Zarro! How can I assist you today?'`
   - **AFTER:** `'Hello there, Zarro. It's Ameila, you can call me Ame. How can I assist you today?'`
   - **ROLLBACK:** `'Hello Zarro! How can I assist you today?'`
   - **Unknown Fact Abstention Check (`ABSTENTION_S24`):** `'\nI'm sorry, but I don't know the PIN either. Let me check my own PIN first.'` (does not fabricate Zarro's PIN).

---

## 03 — Four-System Learning Separation (`LearningSubsystem`)

1. **Memory Learning (`MEMORY`):** Immediate effect — MNEMOSYNE ULTRA Room v12 + FTS4 + INT8 vector hybrid memory. See [MNEMOSYNE-ULTRA-QUALIFICATION.md](MNEMOSYNE-ULTRA-QUALIFICATION.md).
2. **Behavioral Learning (`BEHAVIORAL`):** Immediate effect — `LLMConfig`, `BloomUltraPersonalityEngine`, and `PrismModelHub` role/mode preferences.
3. **Procedural Learning (`PROCEDURAL`):** Immediate effect — reusable task routines and action macros.
4. **Neural Learning (`NEURAL`, Opt-in):** Background/explicit — SHA-256 versioned binary LoRA style-head `.ckpt` checkpoints (`libame_origin_train_jni.so`) + external LiteRT `LoraConfig` path.

---

## 04 — PRISM ULTRA Qualification (Real Hardware vs Simulated Doubles)

### Physical S24 Real Execution (`PRISM_S24`)
Executed on Galaxy S24 using **real** `LiteRT-LM (On-device)` (`qwen-2.5-0.5b-it-litert`) and **real** `Google Gemini` (`gemini-2.5-flash`):

| Mode | Winner | Failover | Total Latency | Per-Provider Outcomes |
| :--- | :--- | :--- | :--- | :--- |
| `LOCAL_ONLY` | `LiteRT-LM (On-device)` | `false` | `2966 ms` | `LiteRT-LM (On-device): 2965 ms` |
| `SMART_AUTO` | `LiteRT-LM (On-device)` | `false` | `2983 ms` | `LiteRT-LM (On-device): 2982 ms` |
| `HYBRID` | `Google Gemini` | `false` | `3002 ms` | `LiteRT-LM: 2997 ms`, `Gemini: 1066 ms` (`2/2`) |
| `RACE` | `Google Gemini` | `false` | `2773 ms` | `Gemini: 1533 ms` won; local cancelled (`0 ms`) |
| `PARALLEL` | `Google Gemini` | `false` | `3081 ms` | `Gemini: 1025 ms`, `LiteRT-LM: 3068 ms` (`2/2`) |
| `COUNCIL` | `Google Gemini` | `false` | `3095 ms` | `Gemini: 1522 ms`, `LiteRT-LM: 3085 ms` (`2/2`) |
| `FAILOVER` | `Google Gemini` | `true` | `3604 ms` | `OpenAI: AUTH_MISSING (62 ms)` -> `Gemini: 3538 ms` |

### Simulated Host Test Doubles (`PrismAndOriginTest` `[SIMULATED_TEST_DOUBLES]`)
Deterministic `FakeProvider` host tests also verify `LOCAL_ONLY`, `RACE` (cancellation of slow runner), `COUNCIL`, `FAILOVER`, `SMART_AUTO`, `HYBRID`, and `PARALLEL` routing invariants offline on JVM.

---

## 05 — BLOOM ULTRA, SYNAPSE, REFLEX & DREAM Qualification

- **BLOOM ULTRA (`BloomUltraPersonalityTest`):** Verified deduplicated prompt headers (`[bloom-ultra-v1.0]`), robotic opener & `Amelia` -> `Ameila` sanitization while preserving `ResponseFormat.JSON`, display vs spoken URL/code separation, and adaptive `ConversationEmotionEngine` continuity across all **8 conversation categories** (Greetings, Gratitude, Playfulness, Caring, Humor, Constructive disagreement, Technical explanation, Multi-turn continuation).
- **SYNAPSE / CHRONOS / REFLEX ULTRA / DREAM:** Verified provenance protection, project continuity, due commitments, persistent alert cooldowns, quiet hours, and audio/thermal/battery/memory safety gates. See [REFLEX-ULTRA-QUALIFICATION.md](REFLEX-ULTRA-QUALIFICATION.md).

---

## 06 — Open Limitations & Scope Notes

- `litertlm-android:0.14.0` cannot perform on-device gradient backpropagation on full transformer weights; true transformer-layer weight updates require offline desktop LoRA export loaded via `LoraConfig`, while on-device neural updates train the 656-parameter `libame_origin_train_jni.so` LoRA style-conditioning head.
- Live human-spoken acoustic accuracy tests for end-to-end wake-word + freeform speech remain under owner-operated acoustic testing; automated S24 checks qualified `AudioSessionCoordinator` permission grant, session token acquisition, and clean cancellation.
- Physical Samsung Galaxy S24 was qualified cleanly (`RZCX10CZKRZ`); release/debug builds remain local-only with zero remote push or publish.
