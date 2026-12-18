# AORA ZERO MEMORY RECOVERY
## P4 — Isolated `:aora` Sentinel Process Audit & Galaxy S24 Breakdown

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Root Cause of `179–189 MB` `:aora` Standby PSS

Direct `dumpsys meminfo -d com.zarro.ame:aora` inspection on Samsung Galaxy S24 (`SM-S921B`, API 37) revealed the exact contributors to `:aora` bloat:

1. **Hilt `Hilt_OpenDroidApp.onCreate()` Executed Inside `super.onCreate()`:**
   - Although `OpenDroidApp.onCreate()` had `if (isSentinelProcess()) return`, `@HiltAndroidApp` injects `OpenDroidApp` inside `Hilt_OpenDroidApp.onCreate()` **before** `OpenDroidApp.onCreate()`'s guard executes.
   - Because `legacyPreferenceMigration` was an eager `@Inject` field (not `Lazy`), `:aora` constructed `DaggerOpenDroidApp_HiltComponents_SingletonC`, `LegacyPreferenceMigration`, `UserProfileStore`, `AppSettingsStore`, and Keystore/encrypted preference wrappers on every standby boot (`Dalvik Heap Private Dirty = 17.0 MB` pre-fix).
2. **Uncompiled Debug APK `.App dex` Private Dirty (`94.5 MB`):**
   - Immediately after `adb install` in debug builds (`minifyEnabled false`), before Android's `dex2oat` (`speed-profile`) runs, ART maps all `~95 MB` of uncompiled multidex bytecode privately (`App dex Private Dirty = 94,560 KB`, swapped out to `93,176 KB SwapPss` over time in BOTH `com.zarro.ame` and `com.zarro.ame:aora`).
3. **Why Earlier `AoraS24InstrumentedTest` Recorded `25.25 MB`:**
   - `AoraS24InstrumentedTest` polled every `250 ms` until `querySentinelProcessPssMb` returned non-null—capturing `:aora` right after Zygote fork **before** Sherpa-ONNX KWS finished loading (`kwsInitMs = 1,079 ms`). Once KWS initialization completes, ONNX Runtime + Zipformer-3M accounts for an irreducible `~40 MB` native heap floor.

## 2. Implemented Isolation (`OpenDroidApp.kt` & `AoraSentinelService.kt`)

- Replaced all `@Inject lateinit var` fields in `OpenDroidApp.kt` with `@EntryPoint @InstallIn(SingletonComponent::class) MainProcessDependencies`, instantiated lazily **only after** `if (isSentinelProcess()) return`. `:aora` now triggers **zero** Room DB, WorkManager, DataStore, LegacyPreferenceMigration, Gemma LiteRT, OmniVoice, or OkHttp creation.
- Pinned `:aora` sentinel KWS inference to `numThreads = 1` (`AoraSentinelService.kt`), removing redundant ORT worker arenas (`kws_frame_p50` remains sub-millisecond).
- Added `/proc/self/cmdline` fallback to `isSentinelProcess()` below API 28.

## 3. Exact Measured Galaxy S24 `dumpsys meminfo -d com.zarro.ame:aora` Comparison

| Memory Category | Baseline Pre-Fix (`pid 2676`, swapped) | Uncompiled Debug Post-Hilt Fix (`pid 14940`) | Post-`speed-profile` Dexopt (`pid 15429`) |
|---|---:|---:|---:|
| **Native Heap (PSS / Dirty)** | `19.1 MB + 34.4 MB swap` (`53.5 MB` active) | `60.3 MB` (`43.9 MB` size) | **`40.0 MB` (`40,995 KB`)** |
| **Dalvik Heap (PSS)** | `7.7 MB` (`2.1 MB` + `5.8 MB` swap pre-trim) | **`1.6 MB` (`1,676 KB`)** | **`2.1 MB` (`2,210 KB`)** |
| **`.App dex` / `.App vdex` Dirty** | `93.2 MB` `.dex mmap` SwapPss | `94.5 MB` `.App dex` Dirty | **`0 KB` Dirty (`8.4 MB` shared `.App vdex`)** |
| **`.apk mmap` / `.art mmap` / System** | `~27 MB` | `~29 MB` | `~31 MB` |
| **Views / SQL / Bitmaps** | `0 / 0 / 0` | `0 / 0 / 0` | **`0 / 0 / 0`** |
| **Total PSS (`totals`)** | **`179,705 KB` (`175.5 MiB`)** | `189,475 KB` (`185.0 MiB`) | **`86,910 KB` (`84.9 MiB`)** |

## 4. Honest `< 30 MB` Target Assessment

- Steady-state `:aora` PSS dropped by **~54% (`185.0 MiB` -> `84.9 MiB`)** with `Dalvik Heap = 2.1 MiB`, `SQL = 0`, `Views = 0`, `Bitmaps = 0`, and zero Hilt singleton graphs.
- **Unavoidable Platform / Runtime Floor:** On Android 17 (`SM-S921B`), Zygote/ART `.art` + `.apk` mmaps + system binders contribute **`~31–36 MiB`**, and Sherpa-ONNX 2.0.4 static ONNX Runtime + `zh-en-3M` Zipformer transducer (`~5.5 MB` assets + runtime arenas) sets an irreducible **`~40.0 MiB` `Native Heap` floor** (`~84.9 MiB` total compiled PSS). Achieving `< 30 MB` total PSS would require replacing Sherpa-ONNX/ORT in `:aora` with a significantly smaller fixed-buffer C/TFLite micro-KWS binary (kept cleanly scoped as a future follow-up).
