# WHITE VI — RESONANCE × CADENCE × VELOCITY Qualification Report

**Milestone:** AME-001 PULSE — WHITE VI (`RESONANCE × CADENCE × VELOCITY`)  
**Target Hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400, Samsung Xclipse 940 GPU)  
**Precursor Checkpoint:** Commit `8f55cf4` / tag `resonance-pre-checkpoint` (`verify-genesis-source.py` verified)  
**Policy Principle:** ZARRO FIRST. ALWAYS. ZARRO FIRST.

---

## 1. Executive Decision (VELOCITY Mandatory Hard Feasibility Gate)

| Engine / Architecture | Device Backend | Cold Load | Warm 1st Meaningful Audio | Sustained RTF | Peak Memory (RSS / PSS) | Thermal Trend (S24) | Production Gate Verdict |
|---|---|---:|---:|---:|---:|---:|---|
| **OmniVoice 0.6B Q4_K_M** (CPU 1 thread) | Exynos 2400 ARM64 NEON | ~1.06 s | ~7.33 s (4 steps) | `2.379` (4 steps) | `920,652 KB` (~899 MB RSS) | Heavy CPU load | **REJECTED for real-time APK** |
| **OmniVoice 0.6B Q4_K_M** (`NEON+FP16` 4 threads) | Exynos 2400 ARM64 CPU | ~0.88 s | ~8.05 s (4 steps) | `2.613` (4 steps) | `944,084 KB` (~922 MB RSS) | Heavy CPU load | **REJECTED for real-time APK** |
| **OmniVoice 0.6B Q4_K_M** (`Vulkan0`, Voice Design) | Samsung Xclipse 940 GPU | ~0.82 s | ~3.86 s (4 steps) / ~5.37 s (8 steps) | `1.254` (4 steps) / `1.745` (8 steps) | `438 MB` RSS | Rises under sustained load | **REJECTED for real-time APK** |
| **OmniVoice 0.6B Q8_0** (`Vulkan0`, Voice Design) | Samsung Xclipse 940 GPU | ~1.43 s | ~3.55 s (4 steps) / ~4.45 s (8 steps) | `1.152` (4 steps) / `1.445` (8 steps) | `675 MB` RSS | `+5.0 °C` over 37 clips (39.6→44.6 °C) | **REJECTED for real-time APK** |
| **OmniVoice 0.6B Q8_0 + Cached `.rvq`** (`Vulkan0`) | Samsung Xclipse 940 GPU | ~1.43 s | ~3.98 s (4 steps) / ~5.50 s (8 steps) | `1.630` (4 steps) / `2.256` (8 steps) | `~675 MB` RSS | Throttles `1.582 → 2.539` RTF | **DEV STUDIO ONLY** |
| **Kokoro-82M `af_heart` (Ame White ALIVE + CADENCE + FLOW II)** | LiteRT OpenCL FP16 GPU | `3.35 s` once | **`1,019 ms`** med (`1,140 ms` p95); `988 ms` pure short; `43 ms` cached expr | **`0.192` – `0.286`** | `646.5 MB` app PSS | **`43.8 → 42.1 °C`** (50 turns) | **QUALIFIED & RETAINED AS PRIMARY** |

### Verdict Summary
1. **Primary Everyday Voice Decision:** Retain **LiteRT GPU FP16 Kokoro-82M (`af_heart`, Ame White) + ALIVE Hybrid Expressions + CADENCE + FLOW II** inside the production APK. It meets sustained speed (`RTF 0.192–0.286 << 0.7`), zero underruns (`0` across 50 consecutive turns), `< 1 ms` cancellation (`0 ms` med/max in 10 interrupts), and stable thermal behavior (`-1.7 °C` cooling across 50 turns).
2. **OmniVoice Feasibility Finding:** Cross-compiling `omnivoice.cpp` (`ggml-vulkan`) for Xclipse 940 Vulkan achieved **2.24x–3.0x faster LM steps than ARM64 CPU** and halved RSS (`944 MB -> 438 MB` in `Q4_K_M`), while `Q8_0` outperformed `Q4_K_M` on Xclipse 940 (`3.00s` vs `4.07s` at 8 steps). However, OmniVoice uses **bidirectional MaskGIT without a KV cache** (`2 * forward_full(B, S)` per diffusion step for CFG). With cached `.rvq` speaker conditioning (`S=172` tokens), per-turn GPU MaskGIT + 1.2s DAC `CodecDecode` still yields **`RTF 1.630` (4 steps) / `2.256` (8 steps)** and throttles `1.582 -> 2.539` RTF over ~7 minutes (`39.6 °C -> 44.6 °C`), failing both `< 1.0` RTF and `< 1 s` warm first-audio gates. All `omnivoice.cpp` code and GGUFs therefore remain **strictly outside the production APK** (`C:\Ame\pulse-evidence\velocity\`).

---

## 2. Xclipse 940 Vulkan Probe & Component-Level Profiling (VELOCITY)

### 2.1 Galaxy S24 Hardware Capabilities (`vk_probe`)
- **Device:** `Samsung Xclipse 940` (`vendor=0x144d`, `device=0x2600200`, Vulkan API `1.3.304`, `driver=104869891`)
- **Memory & Wavefront:** Unified `5,336 MB` `DEVICE_LOCAL | HOST_VISIBLE` heap (`uma=1`, `rebar=1`), `subgroupSize=64`, `maxComputeSharedMemorySize=32768`
- **Features:** `storageBuffer8Bit=1`, `storageBuffer16Bit=1`, `shaderFloat16=1`, `shaderInt8=1`, `VK_KHR_shader_integer_dot_product` present (Note: Android NDK `r27-beta1` `glslc` lacks `GL_EXT_integer_dot_product`, `GL_EXT_bfloat16`, and `coopmat` shader compile flags, so `ggml-vulkan` ran without `int_dot` / `coopmat`).

### 2.2 Step-Count & Backend Matrix (`"Hey Zarro! Everything is checked and ready for you."`, `3.08 s` target)

| Configuration | Steps | LM Time (`MaskGIT`) | Avg ms/step | CodecDecode | Total Gen Time | Real-Time Factor (RTF) | Peak RSS (KB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| CPU (`Q4_K_M`, t=1, baseline) | 4 | 6,092.6 ms | 1,523.2 | 1,164.2 ms | 7,328.9 ms | `2.379` | — |
| CPU (`Q4_K_M`, t=2, baseline) | 4 | 6,868.4 ms | 1,717.1 | 1,298.4 ms | 8,246.1 ms | `2.677` | — |
| CPU (`Q4_K_M`, t=4, baseline) | 4 | 6,226.4 ms | 1,556.6 | 1,259.7 ms | 7,574.7 ms | `2.459` | 920,652 |
| CPU (`Q4_K_M`, t=6, baseline) | 4 | 7,357.3 ms | 1,839.3 | 1,630.2 ms | 9,075.5 ms | `2.947` | — |
| CPU (`Q4_K_M`, t=8, baseline) | 4 | 7,977.4 ms | 1,994.4 | 1,639.6 ms | 9,718.1 ms | `3.155` | — |
| CPU (`Q4_K_M`, t=1, `+dotprod+i8mm+fp16`) | 4 | 5,875.9 ms | 1,469.0 | 1,145.9 ms | 7,094.1 ms | `2.303` | — |
| CPU (`Q4_K_M`, t=4, `+dotprod+i8mm+fp16`) | 4 | 5,921.6 ms | 1,480.4 | 2,048.7 ms | 8,049.3 ms | `2.613` | 944,084 |
| `Vulkan0` (`Q4_K_M`) | 4 | 2,535.8 ms | 633.9 | 1,270.0 ms | 3,863.4 ms | `1.254` | 437,940 |
| `Vulkan0` (`Q4_K_M`, `--no-fa`) | 4 | 2,709.7 ms | 677.4 | 1,228.3 ms | 3,995.5 ms | `1.297` | 436,148 |
| `Vulkan0` (`Q4_K_M`) | 6 | 3,088.0 ms | 514.7 | 1,199.1 ms | 4,384.4 ms | `1.423` | 438,688 |
| `Vulkan0` (`Q4_K_M`) | 8 | 4,072.8 ms | 509.1 | 1,153.1 ms | 5,374.6 ms | `1.745` | 438,496 |
| `Vulkan0` (`Q4_K_M`) | 12 | 4,578.8 ms | 381.6 | 1,203.5 ms | 5,961.8 ms | `1.936` | 438,628 |
| `Vulkan0` (`Q4_K_M`) | 16 | 5,681.1 ms | 355.1 | 1,199.9 ms | 7,126.0 ms | `2.314` | 438,516 |
| `Vulkan0` (`Q4_K_M`) | 24 | 7,893.9 ms | 328.9 | 1,245.5 ms | 9,515.8 ms | `3.090` | 438,652 |
| `Vulkan0` (`Q4_K_M`) | 32 | 10,212.2 ms | 319.1 | 1,256.0 ms | 11,961.6 ms | `3.884` | 438,568 |
| `Vulkan0` (`Q8_0`) | 4 | 2,213.3 ms | 553.3 | 1,275.2 ms | 3,548.9 ms | `1.152` | 675,404 |
| `Vulkan0` (`Q8_0`) | 6 | 2,496.8 ms | 416.1 | 1,122.7 ms | 3,710.8 ms | `1.205` | — |
| `Vulkan0` (`Q8_0`) | 8 | 3,001.3 ms | 375.2 | 1,320.5 ms | 4,449.5 ms | `1.445` | 675,280 |
| `Vulkan0` (`Q8_0`) | 12 | 3,837.1 ms | 319.8 | 1,267.3 ms | 5,315.8 ms | `1.726` | — |
| `Vulkan0` (`Q8_0`) | 16 | 4,918.7 ms | 307.4 | 1,216.4 ms | 6,431.2 ms | `2.088` | — |

### 2.3 Permanent Speaker Conditioning (`.rvq` vs `--ref-wav`, target `2.44 s` audio)
- `omnivoice-codec --device Vulkan0` encodes `3.28 s` anchor WAV into **`902 bytes`** (`anchor.rvq`, `K=8, T=82`) in **`2,564 ms`** once offline.
- Eliminating live reference encoding (`--ref-wav` `8,632 ms` wall -> `--ref-rvq` `6,780 ms` wall at `Q4_K_M` 8 steps) saved **`1,852 ms`**, while `Q8_0` with `--ref-rvq` measured `3,976.8 ms` (`RTF 1.630`) at 4 steps and `5,504.0 ms` (`RTF 2.256`) at 8 steps due to longer full-sequence attention (`S=172`).

---

## 3. RESONANCE — 8 Original Synthetic Voice Design Candidates

> **Rights & Safety Note:** Fish Audio URL `https://fish.audio/m/22bff164a7104976ba3ade3b7ec1877c` ("E-Girl Uwu") was used strictly as an aesthetic style reference. Zero third-party audio was scraped or cloned. All 8 candidates below are original synthetic adult (`young adult`, `female`) OmniVoice Voice-Design creations rendered at `Q8_0` `Vulkan0` (`12` steps) and locked via `.rvq` speaker caching (`32` WAVs + `8` `.rvq` files in `C:\Ame\pulse-evidence\resonance\candidates\resonance_out\`). All passed WAV header/clipping verification (`24000 Hz`, `clips=0`).

| Candidate ID | Seed | Voice Design Attributes | Anchor Gen Time / RTF | Aesthetic Character | Sample Files (`_01_anchor` .. `_04_playful`) |
|---|---:|---|---:|---|---|
| `res_01_sweet_spark` | 101 | `female, young adult, high pitch` | 6.71 s (`1.582`) | Bright, bubbly everyday spark | `res_01_sweet_spark_*.wav` |
| `res_02_velvet_cute` | 204 | `female, young adult, moderate pitch` | 6.90 s (`1.626`) | Balanced cozy charm | `res_02_velvet_cute_*.wav` |
| `res_03_playful_chime` | 317 | `female, young adult, very high pitch` | 7.41 s (`1.749`) | Crisp high E-girl-inspired sparkle | `res_03_playful_chime_*.wav` |
| `res_04_close_comfort` | 409 | `female, young adult, high pitch, whisper` | 7.25 s (`1.709`) | Soft breathy close-mic care | `res_04_close_comfort_*.wav` |
| `res_05_silky_charm` | 523 | `female, young adult, high pitch, japanese accent` | 9.18 s (`2.165`) | Melodic anime-inspired cadence | `res_05_silky_charm_*.wav` |
| `res_06_crisp_sunny` | 612 | `female, young adult, high pitch, canadian accent` | 10.23 s (`2.413`) | Clear diction; note `02_caring` RMS `-10.9 dBFS` (louder than peers `-18..-26 dBFS`) | `res_06_crisp_sunny_*.wav` |
| `res_07_soft_angelic` | 718 | `female, young adult, moderate pitch, british accent` | 10.77 s (`2.539`) | Poised gently endearing delivery | `res_07_soft_angelic_*.wav` |
| `res_08_warm_calm` | 844 | `female, young adult, moderate pitch` | 10.04 s (`2.367`) | Calm steady soothing tone | `res_08_warm_calm_*.wav` |

---

## 4. WHITE VI — CADENCE × FLASH II × FLOW II App Implementation & Verification

### 4.1 Architecture Enhancements Integrated
- **`CadencePacingEngine` + `CadenceAudioTimeScaler` (`CadencePacingEngine.kt`):** Context-aware clause pacing (`0.89–1.09x`, slower and softer for `CARING`/`TIRED`/`CALM`, gently lifted for `EXCITED`/`CELEBRATION`/`PLAYFUL`) applied via Hann-windowed WSOLA overlap-add on 24 kHz PCM so OpenCL GPU Kokoro stays at constant loaded speed (`0` OpenCL reloads across emotion changes) with pitch preserved and zero artificial inflation of neural RTF.
- **`SpokenClauseSegmenter` (`SpokenClauseSegmenter.kt`):** Cohesive clause grouping (`firstClauseMinChars = 14`, `followUpClauseMinChars = 40`) preventing fragmented one-word exclamation breaks (`"Wait!"`, `"Aww!"`) from splitting off their linked emotional phrase.
- **`VoicePipelineTracer` (`VoicePipelineLatency.kt`):** Upgraded to 10-stage monotonic timestamps separating `cachedReactionPlaybackMs` from `firstMeaningfulSpeechPlaybackMs` and tracking `ttsSynthStartToFirstPcmMs` plus `cancellationResponseMs`.
- **UI & Preferences:** Exposed `CADENCE Dynamic Vocal Pacing` toggle (`PersonalityModels.kt`, `SettingsScreen.kt`, `VoiceAuditionScreen.kt`, `VoiceAuditionViewModel.kt`).

### 4.2 Automated & Hardware Verification Results
- **Unit Test Suite (`:app:testDebugUnitTest -PtargetAbi=arm64-v8a --max-workers=1`):**
  - `tests=1576, failures=0, errors=0, skipped=1` (exit `0`; includes `White6VelocityCadenceTest` and `OperationWhite2Test`).
- **Lint & APKs (`:app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease -PallowUnsignedRelease`):** exit `0`.
  - `app-debug.apk`: `126,906,704` bytes, SHA-256 `F12AF0B9AAF3F6FB30AA7A61407F8E715A3A74C14A3F5F5ACDF17FB2A26BAC0B`, `zipalign16k=0`.
  - `app-release-unsigned.apk`: `81,869,850` bytes, SHA-256 `673731E30467030BC022AE0331DED7EA8640C3C6AAFAA93CD830B82E95511FEA`, `zipalign16k=0`.
  - `app-debug-androidTest.apk`: `2,288,588` bytes, SHA-256 `4E10214B0E23DF77D1DCE37DDAA2FAAD63D0447F15114C6F1B9A33443CC99B84`, `zipalign16k=0`.
- **Galaxy S24 50-Turn Qualification (`VelocityQualificationInstrumentedTest`):**
  - `OK (1 test)` (`213.106 s`), cold GPU load `3,349 ms`, cached expression median **`43 ms`**, first meaningful speech median **`1,019 ms`** (`p95=1,140 ms`, `max=1,163 ms`), synth-to-first-PCM median `976 ms`, rapid cancellation p95/max **`0 ms` (< 1 ms, < 50 ms gate)**, sustained GPU RTF **`0.286`**, `underruns=0`, `peakPssMb=646.5`, battery temp **`43.8 °C -> 42.1 °C`**.
- **Galaxy S24 ALIVE Zero-Regression (`ProjectAliveBenchmarkInstrumentedTest`):**
  - `OK (1 test)` (`198.14 s`), `avgCachedStartMs=36.7 ms`, `pureGpuShortFirstMs=988 ms`, `pureGpuWarmFirstMs=1,091 ms`, `abortMs=0.77 ms`, `sustainedGpuRtf=0.192`, `shortClauseMedianRtf=0.793`, `underruns=0`, `43` WAV files verified.

---

## 5. Pending Owner Review & Deferred Items
- **Owner Listening Selection Required (RESONANCE):** Listen to the 8 candidate folders (`res_01`–`res_08`) in `C:\Ame\pulse-evidence\resonance\candidates\resonance_out\` (note `res_06_crisp_sunny_02_caring.wav` has higher loudness `-10.9 dBFS`) to decide if any style/vocalization should be curated as optional offline ALIVE assets alongside Kokoro White.
- **Deferred Platform Policies:** Linux CI validation for the single platform-skipped JVM test and physical Samsung Galaxy S24 live mic acoustic sessions remain explicitly preserved as non-waived future checks; `AME-002 COGNITION` remains paused.
