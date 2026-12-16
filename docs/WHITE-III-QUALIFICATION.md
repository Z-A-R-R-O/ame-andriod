# AME-001 — OPERATION WHITE III QUALIFICATION REPORT
## Signature Voice Hardware Acceleration (Exynos 2400 / Xclipse 940 GPU)

- **Branch:** `feat/ame-001-pulse`
- **Rollback Checkpoint:** Tag `white3-pre-checkpoint` at commit `697cec8`
- **Target Hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400 / `s5e9945`, Xclipse 940 GPU, Android SDK 37 preview)
- **Preserved Signature Identity:** **Ame White** (`af_heart`, default speed `0.96x`, `AmeIdentityCore`, `AudioSessionCoordinator`, plus preserved `Sherpa-ONNX` Kokoro CPU rollback fallback)

---

## 1. Exynos 2400 OpenCL GPU Findings

- MediaPipe Tasks Audio (`com.google.mediapipe:tasks-audio:1.4.0`) + Google's `litert-community/Kokoro-82M` (`kokoro_int8_gpu_fp16.litertlm`, `294,750,530` bytes, Apache-2.0) initially failed GPU initialization on Galaxy S24 with:
  `[ml_drift_cl_gl_accelerator.cc:119] OpenCL not supported on this platform. Using OpenGL instead.` -> `UNIMPLEMENTED: CreateSharedMemoryManager is not implemented.`
- **Root Cause:** Although `/vendor/etc/public.libraries.txt` exposes `/vendor/lib64/libOpenCL.so` on Galaxy S24, Android 12+ (`targetSdk 36`) linker namespaces block `dlopen("libOpenCL.so")` unless declared in `<application>`.
- **Fix Applied:** Added `<uses-native-library android:name="libOpenCL.so" android:required="false" />` in `AndroidManifest.xml`, plus `tools:overrideLibrary="com.google.mediapipe.tasks.audio,com.google.mediapipe.tasks.core"` paired with an API 28 (`Build.VERSION_CODES.P`) runtime guard so `minSdk 26` continues cleanly via `SherpaKokoroTtsEngine`.
- **Verified Genuine GPU Execution (`LITERT_CL`):**
  - Logcat confirmed `[gpu_environment.cc:297] Created OpenCL device` and `Replacing 1955 out of 1955 node(s) with delegate (LITERT_CL) node`.
  - Persistent GPU caches verified in `cacheDir`:
    - `kokoro_acoustic_1797454937_294750530.xnnpack_cache` (`19,012,032` B)
    - `kokoro_vocoder_1797454937_294750530_fp16_mldrift_weight_cache.bin` (`208` B)
    - `kokoro_vocoder_1797454937_294750530_fp16_mldrift_program_cache.bin` (`3,271,848` B)
  - Cold init dropped from `10,136 ms` to **`2,849–3,113 ms`** warm reload using the cached OpenCL shaders.
  - Acoustic fidelity check (`kokoro_int8_gpu_fp16` FP16 vs `kokoro_int8_fp16` CPU): `tailRms = 0.00000`, `0` clipped samples, identical Whisper Small INT8 round-trip transcription (`u3_stream` 100% verbatim).

---

## 2. Six-Candidate Head-to-Head Galaxy S24 Benchmark (`White3BenchmarkInstrumentedTest`)

All 6 candidates ran sequentially on `RZCX10CZKRZ` using identical utterances (`u1_short`, `u2_names`, `u3_stream`), battery temp `30.9–36.6°C`:

| Candidate | Load (Cold / Warm) | Warm `firstMs` | Warm `RTF` (`u1` / `u2` / `u3`) | Peak PSS | ASR Quality (Whisper Small) | License | Verdict |
|---|---|---|---|---|---|---|---|
| **1. Sherpa Kokoro CPU (`af_heart`, 4T)** | `2,873 ms` | `2,421–6,260 ms` | `2.093 / 1.924 / 1.925` | `616.8 MB` | Good (1 word drop on `u3`) | Apache-2.0 | **Preserved Rollback Fallback** |
| **2. LiteRT Kokoro CPU (`Delegate.CPU`)** | `1,089 ms / 515 ms` | `4,742–5,106 ms` | `2.371 / 1.689 / 2.267` | `1,094.8 MB` | Verbatim on `u3` | Apache-2.0 | CPU Fallback Option |
| **3. LiteRT Kokoro GPU FP16 (`Delegate.GPU`)** | `10,136 ms / 2,849–3,113 ms` | `952–988 ms` | **`0.476 / 0.350 / 0.356`** | `658.9 MB` | Verbatim on `u3` | Apache-2.0 | **SELECTED WINNER** |
| **4. Supertonic 3 INT8 (`numSteps=5`, 4T)** | `1,150 ms` | `1,296–2,600 ms` | `0.387 / 0.322 / 0.328` | `574.5 MB` | Verbatim on `u3` | OpenRAIL | Fast Alternative (non-Kokoro voice) |
| **5. KittenTTS Mini 0.8 (`lexicon` fallback)** | `2,490 ms` | `2,825–6,385 ms` | `0.984 / 0.930 / 1.032` | `727.7 MB` | Garbled without `piper_phonemize` | Apache-2.0 | Disqualified |
| **6. Pocket TTS INT8 (`bria.wav`, 4T)** | `1,135 ms` | `756–1,581 ms` | `0.378 / 0.375 / 0.343` | `894.8 MB` | Verbatim on `u3` | CC-BY-4.0 | High RAM (`895 MB`), non-`af_heart` |

### Waveform & Chunk Padding Discovery
- LiteRT Kokoro chunks include `~300–450 ms` of trailing/leading zero padding (`u1_short` `4.01 s` padded vs `2.70 s` active speech). Active-speech-adjusted GPU FP16 RTF across `u1/u2/u3` is `~0.706 / 0.510 / 0.481` (`4.4x–5.5x` speedup over Sherpa CPU).
- `MediaPipeKokoroTtsEngine.trimChunkEdges()` trims chunk boundaries (`25 ms` lead / `70 ms` tail + `8 ms` cosine fade), paired with `MIN_START_JITTER_MS = 950` + `TAIL_CUSHION_MS = 80` pre-buffered `AudioTrack(MODE_STREAM)`, eliminating inter-clause stalls and yielding **`0` AudioTrack underruns**.

---

## 3. Integrated Conversational Qualification (`verifyRoutedFlashFlowWithLiteRtGpuOnGalaxyS24`)

Executed against the final `arm64-v8a` APK (`app-debug.apk`) with `kokoro_int8_gpu_fp16.litertlm` staged in `files/voice_models/kokoro-litert-lm/`:
- **Warm GPU Load (cached kernels):** `2,891 ms` (PSS `527.3 MB`, native heap `134.8 MB`, `29.9°C`).
- **Continuous 2-Clause FLASH x FLOW Turn (`af_heart`, `0.96x`, custom pronunciations `Ame` / `Zarro` / `Zenro` -> `Ah-meh` / `Zah-roh` / `Zen-roh`):**
  - `firstAudioMs = 1,191 ms`, `clauseTo1stAudioMs = 1,142 ms`, `playDurMs = 5,586 ms`, `totalMs = 6,780 ms`, **`underruns = 0`**, PSS `610.5 MB`.
- **Immediate Barge-In Abort (`abort()`):** `abortMs = 1 ms`, `completedNaturally = false`.
- **Sherpa-ONNX CPU Rollback Switch (`KokoroBackendMode.SHERPA_CPU`):** Unloaded LiteRT cleanly and spoke naturally via Sherpa CPU (`elapsedMs = 8,468 ms`, `ok = true`).

### Target Assessment (Honest Evidence)
- **RTF < 0.7:** **MET** (`0.350–0.476` raw; `~0.481–0.706` active-speech adjusted).
- **Warm first-audio latency < 800 ms:** **NOT MET (`941–967 ms` single short clause floor / `1,191 ms` multi-clause jitter-buffered start)** due to LiteRT Kokoro's fixed vocoder graph bucket on Exynos 2400 (`941 ms` minimum for even a 2-word clause), though `2.5x–6.5x` faster than Sherpa CPU (`2,421–6,260 ms`).
- **Zero computational pauses / underruns:** **MET** (`0` underruns observed).
- **Clarity >= baseline Ame White:** **MET** (`u3_stream` Whisper Small transcript improved from 1 dropped word on Sherpa CPU to 100% verbatim on LiteRT GPU FP16).

---

## 4. Software Regression & Artifact Receipts

- **Genesis Source Guard:** Updated `.github/scripts/verify-genesis-source.py` with WHITE III downstream paths (validated clean on committed tree).
- **Full JUnit Suite (`:app:testDebugUnitTest`):** `tests=1545, failures=0, errors=0, skipped=1` (includes 5 new Robolectric unit tests in `MediaPipeAndRoutedTtsTest`; 1 platform-specific Linux test remains intentionally skipped on Windows).
- **Lint (`:app:lintDebug` & `:app:lintVitalRelease`):** Passed with **0** new issues (`warningsAsErrors = true`).
- **Existing Hardware Voice Suite on S24 (`SherpaKokoroTtsInstrumentedTest`, `SherpaOnnxWakeEngineInstrumentedTest`, `SherpaOnnxSpeechEngineInstrumentedTest`):** `OK (5 tests)` in `30.896s`.
- **`arm64-v8a` APK Receipts (both verified with `zipalign -c -P 16 -v 4`):**
  - Debug APK: `app/build/outputs/apk/debug/app-debug.apk` (`126,495,387` bytes, SHA-256 `006AD6394788129F3D26A47CB5D47C15F66D94364A6C723FA95851E8FE3E1114`)
  - Unsigned Release APK (R8 minified): `app/build/outputs/apk/release/app-release-unsigned.apk` (`97,951,049` bytes, SHA-256 `92023A3F6D1DE2E47533173D911E34EB34882D8C6497E92777C9F06C46DD4204`)
- **Deferred / Unverified on Hardware:**
  - Extended owner listening comparison & conversational 30-turn live acoustic session with physical microphone / long-duration thermal & battery drain logging (`White3` acoustic metrics above used offline Whisper ASR + `AudioTrack` output).
  - Linux verification of the single skipped host unit test (carried from Genesis).
