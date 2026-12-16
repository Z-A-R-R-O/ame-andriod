# AME-001 PULSE-07 — Operation Butter Performance & Qualification Report

**Milestone:** AME-001 — PULSE-07 (Operation Butter: Performance, Reliability & Engineering Qualification)  
**Branch:** `feat/ame-001-pulse`  
**Baseline Reference:** `4a2180e` (`com.zarro.ame`, `versionName="0.1.0"`, `versionCode=1`)  
**Benchmark Script:** `C:\Ame\pulse-evidence\pulse-07\scripts\benchmark-ame.ps1`  

> **Scope Honesty:** All runtime timings, frame metrics, memory PSS/RSS figures, and offline voice measurements below were collected on Android Studio AVDs (`genesis-api36` x86_64 and `genesis-api26` x86_64) in airplane mode. Hardware 60 FPS targets, physical Samsung Galaxy S24 startup latency, acoustic microphone accuracy, battery drain, and screen-off behavior remain **DEFERRED to PULSE-08**.

---

## 1. Summary of Optimizations Implemented

### Operation Instant (Startup Path)
1. **Lazy Startup Dependency Injection (`OpenDroidApp.kt`):** Converted eager `@Inject` singletons (`LegacyPoisonedMemoryCleanup`, `PersonalGrowthEngine`, `CrashLogRepository`, `SettingsRepository`) to `dagger.Lazy<T>` and moved one-time memory cleanup and release monitoring setup into the background `appScope`.
2. **Deferred `TextToSpeech` Service Binding (`TextToSpeechEngine.kt`):** Removed eager `TextToSpeech(context, this)` creation from `OpenDroidApp`/`AudioSessionCoordinator` graph startup; initializes lazily on first `speak()` with `CompletableDeferred` + 1500 ms bound timeout.
3. **Deferred System `SpeechRecognizer` Allocation (`SpeechRecognitionEngine.kt`):** Moved `SpeechRecognizer.createSpeechRecognizer()` out of `init {}` until first foreground `startListening()`.
4. **Non-Blocking `SpeechModelManager` Init (`SpeechModelManager.kt`, `AppModule.kt`):** Avoided synchronous multi-hundred-MB SHA-256 disk hashing during Hilt singleton construction (defers `refreshAvailability()` to background coroutines in ViewModels) and deduplicated `SpeechModelManager` instances in `AppModule`.
5. **Fast Splash & On-Demand Tab ViewModels (`SplashScreen.kt`, `Navigation.kt`):** Shortened unnecessary splash delay (`500 ms + 320 ms` down to `120 ms` fade / `0 ms` reduced-motion) and scoped non-Home tab ViewModels (`ChatViewModel`, `PlanViewModel`, `MemoryViewModel`, `SocialViewModel`, `MacroViewModel`, `HistoryViewModel`, `SettingsViewModel`) lazily to their tab branches instead of instantiating all 8 ViewModels + Room DAOs on first Home frame.

### Operation Fluid (UI Recomposition & List Rendering)
1. **Isolated Live Audio RMS Recomposition (`AmePresenceIndicator.kt`, `HomeScreen.kt`, `ChatScreen.kt`):** Introduced `AmePresenceOrb` collecting `StateFlow<Float>` (`micRmsLevel`) locally so real-time audio amplitude ticks do not recompose the full Home or Chat screens.
2. **Lifecycle-Safe Animation Gating & Stable List Keys (`AmePresenceIndicator.kt`, `Navigation.kt`, `ChatScreen.kt`):** Migrated deprecated `ui.platform.LocalLifecycleOwner` to `androidx.lifecycle.compose.LocalLifecycleOwner`, added `key = { it.id }` to Chat's message `LazyColumn`, and hoisted `chatContactJson` out of composable bodies.

### Speech Intelligence & Endurance Hardening (`SpeechRecognitionModels.kt`, `OperationButterQualificationTest.kt`)
1. **Blank Noise Artifact Suppression:** Filtered spurious Whisper silence/noise markers (`[BLANK_AUDIO]`, `(silence)`, `[Pause]`, `[Music]`, `...`) in `PersonalVocabularyPostProcessor` while strictly preserving genuine multilingual transcripts and explicit wake pre-roll behavior without altering user intent.
2. **Release Compilation Verification:** Verified full R8/ProGuard shrinking (`minifyEnabled true`, `shrinkResources = true`) compatibility with Sherpa-ONNX static JNI bindings and Kotlin serialization (`-PallowUnsignedRelease`).

---

## 2. Comparable Before-vs-After Benchmark Results (`genesis-api36`)

**Environment:** `genesis-api36` (`SDK 36`, `ABI x86_64`, `-memory 3072 -gpu auto`, airplane mode ON, debug APK `135,201,337` bytes). Onboarding skipped cleanly prior to measurement so both runs measure returning-user launch to `HomeScreen`.

| Metric | Baseline (`4a2180e`) | After (`PULSE-07`) | Measured Delta |
|---|---|---|---|
| **Cold Startup — Samples (5 runs, ms)** | `[2041, 2044, 2086, 2118, 2154]` | `[1165, 1199, 1200, 1206, 1252]` | All 5 runs faster |
| **Cold Startup — Median / Mean** | `2086 ms` / `2088.6 ms` | `1200 ms` / `1204.4 ms` | **`-886 ms` median (`-42.5%`)** |
| **Warm Startup — Samples (5 runs, ms)** | `[58, 68, 74, 84, 97]` | `[52, 60, 64, 66, 67]` | Consistently faster |
| **Warm Startup — Median / Mean** | `74 ms` / `76.2 ms` | `64 ms` / `61.8 ms` | **`-10 ms` median (`-13.5%`)** |
| **Idle Home Memory (`dumpsys meminfo`)** | `141,508 KB` PSS / `275,636 KB` RSS | `136,536 KB` PSS / `267,460 KB` RSS | **`-4,972 KB` PSS (`-3.5%`)** |
| **Multi-Screen Traversal Memory** | `151,842 KB` PSS / `289,724 KB` RSS | `153,153 KB` PSS / `289,300 KB` RSS | Within `~0.9%` steady variance |
| **GfxInfo Frames Rendered** | `65` | `66` | Comparable traversal (~65–66) |
| **GfxInfo p50 / p90 / p95 / p99** | `42 / 200 / 250 / 400 ms` | `32 / 150 / 200 / 250 ms` | **`p50 -23.8%`, `p99 -37.5%`** |
| **Janky Frames / Missed Vsync (AVD GPU)** | `32 (49.23%)` / `12` missed | `31 (46.97%)` / `11` missed | `-1` jank, `-1` missed Vsync |

*Note: Emulator `gfxinfo` timings reflect host virtualized rendering (`-gpu auto`), not Galaxy S24 60/120 Hz hardware frame pacing.*

---

## 3. Offline Native Voice Telemetry (`genesis-api36`, Airplane Mode)

Measured from `am instrument` + `logcat` (`C:\Ame\pulse-evidence\pulse-07\logs\voice_telemetry_api36.txt`) with staged SHA-256 verified `whisper-tiny-int8`:
- **Offline Wake (`SherpaOnnxWakeEngineInstrumentedTest`):**
  - Model init: `367 ms` (`heapDeltaKb=5022`), avg 100 ms frame: `2.51 ms`, peak frame: `40.24 ms`, avg clip processing: `46.45 ms`
  - Detection accuracy on bundled fixtures: `heyAmeHits=2/2`, `standaloneAme=Ame`, `negFalsePos=0/6`
- **Bundled Silero VAD (`bundledSileroVadInt8PassesIntegrityAndDetectsSpeechOffline`):**
  - Init: `14 ms`, processing: `40 ms`, extracted speech samples: `44,928` (`~2.81 s`)
- **Offline Whisper Tiny INT8 (`offlineWhisperModelTranscribesPriorityLanguagesWithoutNetworkWhenStaged`):**
  - Model load: `407 ms` (`heapDeltaKb=2800`)
  - English (`en_02.wav`, `3887 ms`): `258 ms` (`RTF 0.066`) -> `"Check my calendar for tomorrow morning and open settings."`
  - Tamil (`ta_01.wav`, `3287 ms`, detected `si`): `277 ms` (`RTF 0.084`) -> Latinized phonetic output (`"naanay kali yettu maniku..."`, script limitation documented)
  - Hindi (`hi_01.wav`, `4223 ms`, detected `hi`): `316 ms` (`RTF 0.075`) -> `"Kalsuba 8.5% per neki yaad delaana"` (Latinized Roman script output)
  - Tagalog (`tl_01.wav`, `3839 ms`, detected `tl`): `355 ms` (`RTF 0.092`) -> `"Paala lang musahaki naman gara l-mama yang alas Otso."`
  - En+Hi Code-Switch (`mix_en_hi.wav`, `5111 ms`, detected `hi`): `348 ms` (`RTF 0.068`) -> `"hey, ami please tomorrow morning 8.Bajay Reminders Set Kardu"`

**Multilingual Honesty Conclusion:** Whisper Tiny/Base INT8 run offline at low latency (`0.06x–0.09x` real-time on x86_64 AVD), but Tamil and Hindi outputs frequently emit Romanized transliterations or misdetect language tags (`si` for Tamil). Multilingual ASR is therefore reported transparently as best-effort / experimental rather than qualified.

---

## 4. Security, Privacy & Reliability Qualification

- **Audio Endurance (`OperationButterQualificationTest`):** Verified 50 consecutive `Wake -> Listening -> Transcribing -> Thinking -> Speaking -> Standby` transitions with single-mic enforcement, RMS reset on `MicOwner.NONE`, 40 rapid cancel cycles, permission revocation fail-closed (`DISABLED`), stale callback rejection, expired plan approval rejection, transient/permanent audio focus loss, and `shutdown()` cleanup.
- **Manifest & Storage Security Audit (`AndroidManifest.xml`, `network_security_config.xml`):**
  - `android:allowBackup="false"`, cleartext traffic disabled globally (`base-config cleartextTrafficPermitted="false"`, only `localhost`/`127.0.0.1`/`10.0.2.2` exempted for local Ollama/Copilot servers).
  - `OpenDroidService` is `exported="false"`, `foregroundServiceType="microphone|specialUse"`.
  - Accessibility (`BIND_ACCESSIBILITY_SERVICE`) and Notification Listener (`BIND_NOTIFICATION_LISTENER_SERVICE`) require privileged system bindings; Shizuku requires `INTERACT_ACROSS_USERS_FULL`.
  - Wake standby remains opt-in (`DISABLED` by default), raw microphone audio is never written to disk by default, `LOCAL` speech mode strictly rejects unconsented cloud fallback, and plan approvals retain explicit user confirmation gates.

---

## 5. Full Qualification Suite & APK Receipts

| Check | Outcome | Evidence |
|---|---|---|
| **JVM Unit Suite (`:app:testDebugUnitTest --rerun`)** | **`tests=1524, failures=0, errors=0, skipped=1`** | `final_unit_summary.txt` (1 deferred Linux/NTFS permission test skipped) |
| **Android Lint (`:app:lintDebug`)** | **PASSED (`0` new issues)** | `full_regression_and_release.log` (15 pre-existing baseline issues) |
| **API 36 Instrumentation (Offline Airplane Mode)** | **`OK (18 tests)` in `8.221 s`** | `api36_instrumentation.log` |
| **API 26 Instrumentation (`genesis-api26`)** | **`OK (18 tests)` in `10.561 s`** | `api26_instrumentation.log` |
| **Unsigned Release R8 Build (`:app:assembleRelease -PallowUnsignedRelease`)** | **PASSED (`minifyEnabled=true`, `shrinkResources=true`)** | `ame-0.1.0-pulse07-release-unsigned.apk` (`117,847,165` B) |
| **ARM64 Native ELF 16 KB Alignment (`arm64-v8a`)** | **PASSED (`4/4 .so` `0x4000` / `16KB_OK=True`, stored uncompressed)** | `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`, `liblitertlm_jni.so`, `libsherpa-onnx-jni.so` |
| **Source Integrity (`verify-genesis-source.py`)** | **PASSED (`DOWNSTREAM_AME_DEVELOPMENT`)** | Upstream commit `d2e5f32c...` & tree `4a3c91e0...` preserved |

### APK Artifacts (`C:\Ame\pulse-evidence\pulse-07\receipts\`)
- **ARM64 Debug APK:** `ame-0.1.0-pulse07-arm64-debug.apk` — `80,665,892` bytes (`native-code: 'arm64-v8a'`, SHA-256 `4F7D3E68471EC9944892DD77990D04CAF642C95733DB4F88398E306568E704A8`)
- **Universal Debug APK:** `ame-0.1.0-pulse07-universal-debug.apk` — `135,201,337` bytes (`native-code: 'arm64-v8a' 'x86_64'`, SHA-256 `C096E3332D3034F4043E19137CA4F24642F174E6C73A7875C1D2F2680714F445`)
- **Unsigned Release APK:** `ame-0.1.0-pulse07-release-unsigned.apk` — `117,847,165` bytes (`native-code: 'arm64-v8a' 'x86_64'`, SHA-256 `93980EDA6A3A2887F1B4F14468B666F37F1FF74B9D5180A23544F66C8E2968E0`)

---

## 6. Deferred Items & Readiness for PULSE-08
- **Explicitly Deferred (NOT PASSED):**
  1. Linux environment verification for the `1` skipped NTFS unit test.
  2. Physical **Samsung Galaxy S24** verification (**PULSE-08**): real hardware cold/warm startup, 60/120 Hz hardware frame timing, acoustic wake/ASR accuracy in real environments, Samsung battery/screen-off behavior, and physical install tests.
- **Ready for PULSE-08:** All local regressions, startup/recomposition optimizations, release R8 verification, API 26 + API 36 offline instrumentation, and installable ARM64 (`80.66 MB`) debug builds are verified and ready for owner-authorized Galaxy S24 testing.
