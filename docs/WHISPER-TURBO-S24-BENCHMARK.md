# WHISPER TURBO S24 BENCHMARK
## PROJECT SONIC ULTRA — Multilingual Whisper Large-v3 Turbo Q5 Integration & S24 Findings

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Native `whisper.cpp` JNI Integration (`P1`)

- **Runtime Integrated:** Vendored `ggml-org/whisper.cpp` `v1.9.6` (MIT License, `app/src/main/cpp/whisper/`) compiled statically with the existing `ggml` v1.2.0 (`ggml-base`, `ggml-cpu` with `-march=armv8.2-a+dotprod+i8mm+fp16 -O3`, and `ggml-vulkan`) into `libame_whisper_jni.so` (`app/src/main/cpp/ame_whisper_jni.cpp`, 16 KB ELF alignment).
- **Kotlin Architecture (`WhisperCppDecoder.kt`, `SpeechRecognitionModels.kt`, `AppModule.kt`):**
  - Added `SpeechModelArchitecture.WHISPER_GGML`.
  - Registered pinned downloadable models with exact SHA-256 verification:
    - `WHISPER_LARGE_V3_TURBO_Q5` (`ggml-large-v3-turbo-q5_0.bin`, `574,041,195` bytes, SHA-256 `394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2`).
    - `WHISPER_SMALL_Q5_1` (`ggml-small-q5_1.bin`, `190,085,487` bytes, SHA-256 `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb`).
  - `RoutedOfflineWhisperDecoder` dispatches `WHISPER_GGML` to `WhisperCppDecoder` and `WHISPER`/`OMNILINGUAL_CTC` to `SherpaWhisperDecoder`, unloading the inactive runtime before switching so dual heavy graphs never coexist in RAM.
  - Honest telemetry: `SpeechInputDiagnosticSnapshot.backendDetail` and `modelIdUsed` report the exact executing backend (`whisper.cpp (CPU NEON)` / `whisper.cpp (Vulkan GPU)` vs `Sherpa-ONNX (INT8)`), never misreporting Turbo when fallback executes.

## 2. Measured Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`) Observations

### Baseline Pre-SONIC S24 Measurements (Commit `08cd8e8`, `thermal=0`)
- `zipformer-en-streaming`: EN decode `462 ms`
- `whisper-base-int8`: EN decode `448 ms`, TA decode `727 ms`
- `whisper-small-int8`: EN decode `1,449 ms`, TA decode `2,666 ms`
- `omnilingual-300m-int8`: EN decode `511 ms`, TA decode `422 ms`

### Whisper Large-v3 Turbo Q5 (`ggml-large-v3-turbo-q5_0.bin`) on S24
- **Staging & Native Load:** Verified SHA-256 (`394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2`) staged on device (`547 MiB`). Loaded via `AmeWhisperJNI` (`requested_gpu=0`, `backend=CPU NEON`, `flash_attn=1`) in **~1.11 seconds** (`23:21:52.387` -> `23:21:53.496`).
- **Observed CPU NEON Behavior:** Executing the 32-layer encoder across the default 30-second Mel context (`audio_ctx=0`, `1,500` frames) sustained `349–360%` CPU across 4 threads and ran `> 78 seconds` across 5 sequential utterances (`> 15 s/utterance`), elevating S24 thermals to **`Thermal Status = 2`** (`SKIN = 43.5°C`, `AP = 53.5°C`).
- **Device Disconnect:** The Galaxy S24 (observed at `batt=6%` prior to the benchmark) powered off/disconnected during the prolonged CPU NEON pass before the Vulkan GPU (`use_gpu=true`) and `whisper-small-q5` passes completed.

## 3. Default Policy Decision & Next Hardware Sweep

- Because `CPU NEON` Turbo Q5 exceeded acceptable interactive latency (`> 15 s/turn`) and thermal limits (`Thermal Status = 2`), **`WHISPER_BASE_INT8` + `ZIPFORMER_STREAMING_EN` / `OMNILINGUAL_300M_INT8`** remain the default everyday models until **`Whisper Large-v3 Turbo Q5` on Xclipse 940 `Vulkan GPU` (`use_gpu=true`)** and **`Whisper Small Q5_1`** complete full S24 qualification once the phone is charged and reconnected (`adb`).
- Unit verification: `SonicUltraEndpointAndModelTest` verified SHA-256 metadata pinning, `WHISPER_GGML` architecture routing, and `abortDecode()` cancellation (`tests=1691, failures=0, errors=0, skipped=1`).
