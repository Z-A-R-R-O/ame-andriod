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

## 4. Software Regression & Artifact Receipts (Final Polish)

- **Genesis Source Guard:** Updated `.github/scripts/verify-genesis-source.py` with WHITE III downstream paths (validated clean on committed tree).
- **Full JUnit Suite (`:app:testDebugUnitTest`):** `tests=1546, failures=0, errors=0, skipped=1` (includes 6 Robolectric unit tests in `MediaPipeAndRoutedTtsTest`; 1 platform-specific Linux test remains intentionally skipped on Windows).
- **Lint (`:app:lintDebug` & `:app:lintVitalRelease`):** Passed with **0** new issues (`warningsAsErrors = true`).
- **Galaxy S24 Hardware Regression (`White3BenchmarkInstrumentedTest#verifyRoutedFlashFlowWithLiteRtGpuOnGalaxyS24`, `SherpaKokoroTtsInstrumentedTest`, `SherpaOnnxWakeEngineInstrumentedTest`, `SherpaOnnxSpeechEngineInstrumentedTest`):** `OK (6 tests)` in `57.228s` (with `underruns=0`, `abortMs=0`, Sherpa rollback `ok=true`).
- **`arm64-v8a` APK Size Reduction & Receipts (16 KB `zipalign -c -P 16 -v 4` verified):**
  - Excluded unused `libmediapipe_tasks_jni.so` (`17,020,632` B, used only by `AudioClassifier`/vision runners) in `app/build.gradle` while preserving `libmediapipe_tasks_audio_jni.so` for GPU Kokoro.
  - Debug APK: `app/build/outputs/apk/debug/app-debug.apk` (**`108,538,438`** B, **`-17,956,949` B** / `-17.1 MiB`, SHA-256 `788088B4DB59151A89A8ACC58A18E88AEB6FFCAB1105A781BCACEF845617A755`)
  - Unsigned Release APK (R8 minified): `app/build/outputs/apk/release/app-release-unsigned.apk` (**`80,927,992`** B, **`-17,023,057` B** / `-16.2 MiB`, SHA-256 `DA1DE9E25B25B43AFA6D4D488A4F90B3F3B2A3B51EAC0E56C1B47DB8CFF1E913`)

---

## 5. Final Polish Qualification (`benchmarkPolishMetricsOnGalaxyS24`)

- **Prewarm & Adaptive Residency:**
  - `OpenDroidApp` never initializes GPU TTS on app startup or during idle wake `STANDBY`.
  - `AudioSessionCoordinator` triggers `ttsEngine.warmUp()` on voice capture / moving to `THINKING`, overlapping LLM generation (`900 ms` simulated overlap cut remaining load wait from `3,209 ms` to `2,311 ms`; subsequent turns `0 ms`).
  - Foreground conversational TTL increased to `300 s` (`45 s` when `TRIM_MEMORY_UI_HIDDEN`; immediate idle unload on `TRIM_MEMORY_RUNNING_LOW+` via `OpenDroidApp.onTrimMemory`).
- **Jitter-Buffer Policy Sweep (staggered 450 ms streaming clauses):**
  - `short_lead` (`"Sure Zarro."` + `"Your afternoon schedule..."`): `0 ms → firstPlayMs=830, underruns=0`; `250 ms → firstPlayMs=989, underruns=0`; `500 ms → firstPlayMs=972, underruns=0`; `750 ms → firstPlayMs=1045, underruns=0`; `950 ms → firstPlayMs=2135, underruns=0`.
  - `medium_lead`: all thresholds `0..950 ms` yielded `firstPlayMs=1006–1057, underruns=0`.
  - Selected **`DEFAULT_START_JITTER_MS = 250 ms`** paired with producer short-clause coalescing (`COALESCE_MIN_CHARS = 28`), cutting short-lead latency by **`-1,146 ms`** vs `950 ms` with **`0` underruns**.
- **Live Cloud AI Latency (`Google Gemini` `gemini-2.5-flash`, `INSTANT` profile, 3 live turns):**
  - Turn 1–3: AI TTFT `949–1,512 ms`, first speakable clause `956–1,513 ms`, **end-to-end audible LiteRT GPU start `1,976–2,465 ms`**, `underruns=0`.
- **12-Turn Sustained GPU Endurance:**
  - Continuous 12 multi-clause turns: `firstPlayMs=994–1,138 ms`, `underruns=0` across all 12 turns, PSS stable (`631.6 → 626.9 MB`), native heap flat (`149.9 → 149.6 MB`), battery temp `32.6°C → 32.7°C` (`+0.1°C`), battery level flat (`44%`).
- **Pronunciation Polish (`Zarro = Zaa - Roo`):**
  - Updated [SpokenTextPreparer.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/SpokenTextPreparer.kt) (`Zarro` → `Zah-roo`) and [lexicon-ame-custom.txt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/assets/tts/lexicon-ame-custom.txt) (`zarro z ˈ ɑ ɹ u`) with byte-equality asset sync in [VoiceModelManager.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/VoiceModelManager.kt).
- **Pending Owner Verification (Operation SYNC):**
  - Consecutive live physical microphone conversations and owner listening approval for pronunciation (`Ame`, `Zarro` / `Zaa-Roo`, `Zenro`), natural pauses, and clarity before starting COGNITION.
  - Linux verification of the single skipped host unit test (carried from Genesis).
