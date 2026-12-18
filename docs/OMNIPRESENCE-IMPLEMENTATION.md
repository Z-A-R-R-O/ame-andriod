# AME — OMNIPRESENCE IMPLEMENTATION REPORT

**Branch:** `feat/ame-003-lovq-aora`  
**Baseline Commit:** `0553bc8`  
**Core Principle:** **ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01. Implemented Modules & Changes

| Component / File | Implemented Changes | Classification |
|---|---|---|
| `core/aora/AlwaysAliveHealthStore.kt` | New cross-process ledger (`aora_always_alive_health_v1`) recording `alwaysAliveEnabled`, `allowScreenOffStandby`, phrase/sensitivity/pronunciation settings, `sentinelHeartbeatEpochMs`, last wake phrase/RMS/SNR, activation count, mic error, recovery count, and bounded recovery history (`<= 25` entries) using AndroidX `SharedPreferences.edit(commit = true)`. Stores zero PCM or transcripts. | **Implemented & Tested** |
| `core/voice/WakeWordModels.kt` | Added `AMY_PHONEMES` (`@Amy`) and `HEY_AMY_PHONEMES` (`@Hey_Amy`) to `WakeKeywordCatalog`; calibrated `WakeSensitivity.BALANCED` (`1.85f` score / `0.14f` threshold); added `lastWakeRms` and `lastWakeSnrRatio` to `WakeDiagnostics`. | **Implemented & Tested** |
| `core/aora/AoraModelsAndState.kt` | Added `AoraWakePhrase.AMY` and `AoraWakePhrase.HEY_AMY`; calibrated `STRICT_AME_MIN_RMS = 0.0085f` and `STRICT_AME_MIN_SNR_RATIO = 1.9f`. | **Implemented & Tested** |
| `core/voice/SherpaOnnxWakeEngine.kt` | Tuned `numTrailingBlanks = 1` for faster keyword finalization and reduced post-word silence lag. | **Implemented & Tested** |
| `core/voice/LocalWakeWordDetector.kt` | Added rolling 8-frame (`800 ms`) `recentPeakRms` / `recentPeakSamples` / `recentPeakVoicedFrames` tracking so `AoraStrictSignalVerifier.verify(...)` evaluates real utterance energy rather than trailing blank frames; increased `MAX_HANDOFF_TAIL_SAMPLES` from `4800` to `12800` (`0.80 s` pre-roll @ 16 kHz). | **Implemented & Tested** |
| `core/service/AoraSentinelService.kt` | Added `START_STICKY` null-intent state restoration from `AlwaysAliveHealthStore`, bounded exponential mic retry backoff (`1s -> 2s -> 4s -> 8s -> 15s`), `onTaskRemoved()` restart scheduling, `3000 ms` `PARTIAL_WAKE_LOCK` on wake handoff to `OpenDroidService`, and activation/error telemetry updates. | **Implemented & Physically Qualified** |
| `core/service/OpenDroidService.kt` | Preserved `:aora` sentinel on `OpenDroidService.onDestroy()` whenever `alwaysAliveEnabled && !emergencyStopped && hasMicPermission`; added `onTaskRemoved()` re-arming and preference sync into `AlwaysAliveHealthStore`. | **Implemented & Physically Qualified** |
| `core/receiver/BootReceiver.kt` & `AndroidManifest.xml` | Added `MY_PACKAGE_REPLACED` intent filter, gated reboot/update re-arming behind `AlwaysAliveHealthStore` + `hasMicPermission`, and handled OS start denials (`ForegroundServiceStartNotAllowedException`) via `BOOT_BLOCKED_BY_OS` diagnostics. | **Implemented** (`BOOT_COMPLETED` live reboot cycle not triggered over USB turn) |
| `ui/viewmodel/SettingsViewModel.kt` & `ui/screens/SettingsScreen.kt` | Added **Settings -> Always Alive** panel (`SettingsCategory.ALWAYS_ALIVE`) with master toggle, Screen-Off Standby switch, Pause switch, real `:aora` standby/heartbeat/PSS telemetry, Mic/Notification/Battery-Exemption/Assistant-Role/Overlay action buttons, live 6-second interactive wake self-test (`runLiveWakeWordTest()`), last activation stats, recovery log, and battery status. | **Implemented & Compiled / Lint Clean** |
| `.github/scripts/verify-genesis-source.py` | Registered `AlwaysAliveHealthStore.kt` and `AlwaysAliveS24QualificationTest.kt` in `DOWNSTREAM_ALLOWED_PATHS`. | **Implemented & Verified (`exit 0`)** |

---

## 02. Verification Status Summary

- **Targeted Unit Tests (`AoraArchitectureTest`, `LocalWakeWordDetectorTest`, `TrueSelf2IdentityTest`):** Passed (`BUILD SUCCESSFUL`), including new `alwaysAliveCatalogIncludesAmyAndHeyAmyAndRollingPeakWindowSurvivesTrailingSilence` and `@Amy` / `@Hey_Amy` catalog tests.
- **Full Unit Regression (`:app:testDebugUnitTest` after final edit):** `1674` tests, `0` failures, `0` errors, `1` skipped (deferred desktop Linux test from `AME-000`).
- **Android Lint (`:app:lintDebug` after final edit):** Passed (`0` new errors; `11` pre-existing baseline items filtered by `lint-baseline.xml`).
- **Debug APK Artifact (`upstream/opendroid/app/build/outputs/apk/debug/app-debug.apk`):**
  - Size: `309,601,851` bytes
  - SHA-256: `6F18C13973A82F2C730B2F127C22B4202EF9D066B89A8A5375A138F28AEDD3F4`
- **Physical Galaxy S24 Instrumentation (`SM-S921B`, post-edit):**
  - `AlwaysAliveS24QualificationTest`: **PASS**
  - `AoraS24InstrumentedTest`: **PASS** (`323` corpus trials, `0` non-wake conversation false triggers)
