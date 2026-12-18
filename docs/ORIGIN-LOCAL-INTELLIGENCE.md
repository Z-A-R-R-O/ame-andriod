# AME-002 — ORIGIN: Local On-Device Intelligence Runtime

**Product:** AME (`com.zarro.ame`)  
**Engine Wrapper:** [`OriginLocalEngine.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/cognition/OriginLocalEngine.kt)  
**Underlying Runtimes:** `com.google.ai.edge.litertlm:0.19.1` (for `.litertlm` packages, GPU/CPU) and `com.google.mediapipe:tasks-genai:0.10.35` (`LlmInference` for legacy `.task` packages) via [`LiteRTLMProvider.kt`](../upstream/opendroid/app/src/main/java/com/opendroid/ai/core/llm/providers/LiteRTLMProvider.kt)

---

## 1. Promoted Default Model (`ORIGIN X`)

- **Default Model ID:** `gemma-4-e2b-it-litert` (`Gemma 4 E2B-it (LiteRT)`)
- **Artifact:** `gemma-4-E2B-it.litertlm` (`litert-community/gemma-4-E2B-it-litert-lm`, rev `c6a1202a829ddd234650c1adaebfa7215c935c8b`)
- **Verified Size:** `2,481,831,936` bytes
- **SHA-256:** `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415`
- **Verified S24 Hardware Metrics (`GPU`, Xclipse 940 OpenCL):**
  - Cached engine init: `3,555 ms` (`27,891 ms` first uncached shader compile)
  - Warm TTFT: `1,070 ms`
  - Warm decode throughput: `18.73 tok/s`
  - Peak PSS: `2,241.6 MB`
  - Unloads cleanly to `isEngineResident() == false` in `AoraState.ZERO`.

---

## 2. Emergency Fallback Model (Retained)

- **Model ID:** `qwen-2.5-0.5b-it-litert` (`Qwen 2.5 0.5B-it (LiteRT)`)
- **Artifact:** `Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task`
- **Verified Size:** `546,660,344` bytes
- **SHA-256:** `e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2` (rev `6c237a59eedeb06a821b21f0a59b03d346ac8bc3`)
- **Backend:** Routed to `MediaPipe-CPU` (`LlmInference`) when `.task` extension is detected, because `litertlm-android:0.19.1` enforces `.litertlm` metadata limits on legacy `.task` executors.
- **Measured on S24 (`MediaPipe-CPU`):** `initMs=162 ms`, `warmTtftMs=2,697 ms`, `warmTotalMs=2,760 ms`, `pssMb=1,178.2 MB`. Used automatically if Gemma 4 E2B is absent or constrained by thermals/RAM.
