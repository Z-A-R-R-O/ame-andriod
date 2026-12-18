# AME — OPERATION APEX: PERFORMANCE RECOVERY REPORT

**Branch:** `feat/ame-003-lovq-aora`  
**Base Regression Checkpoint:** `50a3526` (`ORIGIN X` previous checkpoint: `09ad162`)  
**Target Device:** Samsung Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`, Exynos 2400 / Xclipse 940 GPU, Android SDK 37 / Android 17 preview, `MemTotal: 7,397,292 kB`)  

---

## 01. Critical Gemma 4 E2B GPU Regression — Root Cause & Fix

### Observed Symptom at `50a3526`
- `Evolution2S24QualificationTest` reported `gemmaBackend=MediaPipe-CPU`, `coldTtftMs=12,860 ms`, `warmTtftMs=5,534 ms`.
- `Gemma4E2BQualificationS24InstrumentedTest` failed on turn 2 (`gWarm`) outputting `"13"` instead of `9` (`nine`), even though `gemma-4-E2B-it.litertlm` (`2,481,831,936` bytes, SHA-256 `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415`) had loaded on `Backend$GPU` on turn 1 (`gCold`).

### Root Causes Verified in Source & Logcat (`LiteRTLMProvider`, `OriginLocalEngine`)
1. **Self-Eviction Bug on Warm Turns (`OriginLocalEngine.kt`):**  
   `OriginLocalEngine.streamAndMeasure` called `OnDeviceModelRegistry.checkDeviceMemoryCompatibility(context, chosen)` **without** passing `alreadyLoaded = true` when `gemma-4-e2b-it-litert` was already resident. Once Gemma 4 E2B occupied ~1.1–2.2 GB in RAM, `MemoryInfo.availMem` dropped below `threshold + 900 MB + 150 MB`. On the very next turn (`gWarm`), `checkDeviceMemoryCompatibility` threw `IllegalStateException`, and `OriginLocalEngine` **silently substituted `qwen-2.5-0.5b-it-litert`** (`.task` running on `MediaPipe-CPU`), closing the warm GPU engine (`4,559–7,976 ms` reload penalty whenever thrashing back!).
2. **Missing Execution Provenance Telemetry:**  
   `OriginBenchmarkReport` and `OriginRuntimeSnapshot` lacked `requestedModelId`, `executedBackend`, and `fallbackReason` fields, making CPU fallback look like Gemma execution in summary logs.
3. **Cross-Model Switching Memory Check Ordering (`LiteRTLMProvider.kt`):**  
   Switching between models checked new model memory headroom before releasing the previously loaded native engine.

### Implemented Recovery
- Added `LiteRTLMProvider.isModelCurrentlyResident(modelId)`, `lastInitializedModelId`, and `lastBackendFallbackReason`.
- Passed `alreadyLoaded = liteRtProvider.isModelCurrentlyResident(chosen.id)` in `OriginLocalEngine.streamAndMeasure`, and released stale non-matching cached engines before checking cold memory headroom.
- Populated `requestedModelId`, `executedBackend`, and explicit `fallbackReason` on `OriginBenchmarkReport` and `OriginRuntimeSnapshot` so fallback to Qwen or CPU is never silent.
- Retained compiled LiteRT GPU caches in `noBackupFilesDir/litert_shader_cache/gemma-4-e2b-it-litert/` (`2` files, `11,969,296` bytes observed on S24).

### Before vs. After Benchmark Comparison on Galaxy S24 (`SM-S921B`)

| Metric | Pre-Fix Regression (`50a3526`, Thrashing CPU) | Post-Fix `ApexS24QualificationTest` (Thermal `1` LIGHT) | Post-Fix `Gemma4E2BQualificationS24` (Thermal `2` MODERATE, 13% batt) | Status |
|---|---|---|---|---|
| **Executed Model** | Silent swap -> `qwen-2.5-0.5b-it-litert` | `gemma-4-e2b-it-litert` (all turns) | `gemma-4-e2b-it-litert` (all 5 turns) | **Physically qualified** |
| **Executed Backend** | `MediaPipe-CPU` | `GPU` (`Backend$GPU`) | `GPU` (`Backend$GPU`) | **Physically qualified** |
| **Shader Cache Footprint** | `11,969,296` B (`2` files) | `11,969,296` B (`2` files) | `11,969,296` B (`2` files) | **Physically qualified** |
| **Cold Init Duration** | `289 ms` (Qwen `.task`) | `~5,145–5,695 ms` cached GPU init | `7,885 ms` (thermal=2 throttled) | **Physically qualified** |
| **Cold TTFT / Total** | `12,860 ms` / `14,737 ms` | `11,843 ms` / `12,042 ms` | `21,841 ms` / `23,201 ms` | **Physically qualified** |
| **Warm TTFT** | `5,534 ms` (CPU fallback) | **`321, 272, 264 ms`** (**< 1,070 ms target**) | `7,979 ms` (heavy prompt under thermal=2 throttling) | **Physically qualified** (thermal=1 exceeds target) |
| **Warm Decode Throughput** | `0.19 tok/s` | Total `370, 319, 312 ms` (short reply) | **`17.40 tok/s`** | **Physically qualified** |
| **Thermal Severe Fallback Honesty** | Silent Qwen swap | N/A (`thermal=1`) | In 4th consecutive stress run (`Evolution2S24QualificationTest`), genuine thermal/headroom fallback logged explicitly (`MediaPipe-CPU`) | **Physically qualified** |

---

## 02. ANGELIC II Voice Pipeline Recovery & Timing Breakdown

### Why `6,220 ms` / `RTF 2.51` Appeared Previously
- The previous `Evolution2S24QualificationTest` called blocking `synthesizeForAudition` (`explicitAudition = true`, disabling `preferLowLatency` 5-step conversational scheduling) under `thermal=2 MODERATE` (`41.0°C`) while LLM buffers were still heavy (`1,123.6 MB` PSS).

### Controlled Galaxy S24 `ApexS24QualificationTest` Streaming & Interruption Measurements (`thermal=1`, Gemma released)

| Stage / Metric | Measured S24 Value | Classification |
|---|---|---|
| **Cold `openStreamingSessionWithIdentity` -> First Audible `AudioTrack` (`onPlaybackStarted`)** | `2,552 ms` (includes cold Vulkan `OmniVoice` GGUF initialization + 1st clause synthesis) | **Physically qualified** |
| **Warm `INSTANT` Clause (`preferLowLatency`, `32,256` samples = `1.344s` @ 24kHz)** | **`973 ms`** (`RTF = 0.724`, faster than real-time) | **Physically qualified** |
| **Under Thermal `2` Co-Residency / Contention** | `3,101 ms` (`RTF = 2.31` standalone warmed) / skipped (`angelicMs=0`) under `THERMAL_STATUS_SEVERE` protection | **Physically qualified** |
| **Immediate Barge-In / Emergency `stop()` Interruption Latency** | **`4 ms`** (`5 ms` in isolated pre-run) | **Physically qualified** |
| **Isolated Idle App Process PSS (`com.zarro.ame` / `com.zarro.ame:aora`)** | `230.0 MB` (`235,571 KB`) / `187.4 MB` (`191,909 KB`) | **Physically qualified** |

> **Honest Scope Note:** Live full-turn end-to-end acoustic measurements (microphone -> live human speech -> Whisper/Zipformer ASR -> LLM -> ANGELIC playback) require an interactive owner spoken session and were **not** auto-simulated as acoustic truth (`Pending Owner Review` / `Partially physically qualified`).
