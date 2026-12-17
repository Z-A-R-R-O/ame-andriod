# AME — PROJECT ALIVE (WHITE V × SOUL × BLOOM) Qualification Report

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

- **Milestone:** `AME — PROJECT ALIVE (WHITE V × SOUL × BLOOM)`
- **Branch:** `feat/ame-001-pulse`
- **Pre-ALIVE Checkpoint:** `1921ea5` (tag `alive-pre-checkpoint`, bundle `C:\Ame\ame-andriod-backup-pre-alive.bundle`)
- **Application:** `Ame` (`com.zarro.ame`, `v0.1.0`)
- **Target Device:** Physical Samsung Galaxy S24 (`SM-S921B`, Exynos 2400 / Xclipse 940 GPU, serial `RZCX10CZKRZ`)
- **Primary Architecture:** **Ame White** (`Kokoro-82M af_heart`, LiteRT OpenCL GPU FP16 + Sherpa-ONNX CPU fallback) paired with **White Prosody** (`ExpressiveSpeechRenderer`) and curated offline **White Expressions** (`ExpressionAssetLibrary` + `EmotionalAudioComposer`) on **one continuous 24 kHz `AudioTrack` (`FLOW`)**.

---

## 1. Executive Summary & Architectural Decision

Following the owner directive halting `TURBO DRIVE` real-time Chatterbox optimization, **Ame White (`Kokoro-82M af_heart`)** is permanently locked as Ame's signature everyday voice. Rather than shipping multiple redundant heavyweight experimental TTS runtimes in production:

1. **Production Cleanup (Phase A):** Removed `Chatterbox Turbo` (`ChatterboxTurboTtsEngine.kt`, `Gpt2BpeTokenizer.kt`, `onnxruntime-android:1.32.0`), `Supertonic 3`, `Pocket TTS`, and `KittenTTS v0.8` from the production dependency graph, model downloader, capability registry, and voice settings UI.
2. **APK & Dependency Shrink:** Removing redundant ONNX Runtime removed **`36.43 MB`** of native shared libraries (`libonnxruntime.so` + `libonnxruntime4j_jni.so`), reducing `app-debug.apk` from **`163,228,456` bytes (`155.67 MiB`)** to **`126,906,704` bytes (`121.03 MiB`)** even after bundling the curated `837,724`-byte (`818.1 KB`) offline expression library. Unsigned release APK (`app-release-unsigned.apk`) built cleanly at **`81,869,850` bytes (`78.08 MiB`)** with `zipalign -c -P 16 4` exit `0`.
3. **Device Storage Reclaimed:** Safely removed obsolete on-device `voice_models/` directories (`chatterbox-turbo`, `pocket-tts-int8`, `supertonic-3-int8`, `kitten-nano-en-v0_8-int8`), reducing `files/voice_models` from **`1.8 GB`** to **`464 MB`** (**`~1.38 GB` reclaimed**) while preserving `kokoro-litert-lm` (`281 MB`), `kokoro-int8-multi-lang-v1_0` (`183 MB`), custom lexicon (`4.0 KB`), and all `931 MB` of HEAR II speech recognition models (`omnilingual-300m-int8`, `whisper-small-int8`, `whisper-base-int8`, `zipformer-en-streaming`).
4. **White ALIVE Hybrid Playback (`FLOW`):** Curated **19 approved 24 kHz mono vocalization assets** (`AWW`, `CHUCKLE`, `GASP`, `GIGGLE`, `GROAN`, `HUM`, `LAUGH`, `SIGH`) verified by SHA-256 and Whisper quality filtering (rejecting eSpeak distortions such as Kokoro `"Aaww"` -> `"I owe"`, `"Hmm."` -> `"Hamilton"`, `"Hmm-mm"` -> `"Hello"`). `EmotionalAudioComposer` schedules approved assets inline via `KokoroStreamSession.enqueuePrecomputedPcm` / `enqueueSilenceMs` on **one single 24 kHz `AudioTrack`** with `12 ms` raised-cosine edge fades and lookahead GPU Kokoro synthesis.

---

## 2. Before vs After Footprint & Hardware Metrics

| Metric | Pre-ALIVE Checkpoint (`1921ea5`) | Project ALIVE (Verified) | Delta |
| --- | --- | --- | --- |
| Debug APK (`app-debug.apk`) | `163,228,456` bytes | `126,906,704` bytes | **`-36,321,752` bytes (`-22.3%`)** |
| Raw `.so` footprint in Debug APK | `100.68 MB` | `64.25 MB` | **`-36.43 MB`** (`libonnxruntime.so` removed) |
| Release APK (`app-release-unsigned.apk`) | — | `81,869,850` bytes | Verified `zipalign -c -P 16 4` exit `0` |
| Bundled Expression Asset Library | `0` assets | `19` WAVs + `manifest.json` (`837,724` bytes) | Curated offline 24 kHz library |
| S24 `files/voice_models` storage | `1.8 GB` | `464 MB` | **`~1.38 GB` reclaimed** |
| S24 `files/speech_models` storage | `931 MB` | `931 MB` | **100% preserved** |
| Peak PSS Memory (benchmarked) | `~865 MB` (Chatterbox Q4F16) | `637.5 MB` (full sweep peak), `541.0 MB` after LiteRT GPU load | **`-227.5 MB`** |
| First-Audio Latency (cached expression) | `8,400–15,800 ms` (Chatterbox) | **`57–85 ms` warm (`avg 74.3 ms`)** | Instant perceived response (`< 100 ms` passed) |
| Sustained GPU Kokoro RTF | `4.24–6.11` (Chatterbox CPU) | **`0.505`** (`6.79s` audio in `3.43s`) | **`8.4x–12.1x` faster**, `< 0.7` passed |
| AudioTrack Underruns (Hybrid) | — | **`0`** across all 4 live runs | Single continuous 24 kHz track |
| Emergency Stop / Barge-In (`abort()`) | — | **`0.35 ms`** | `< 100 ms` passed |

---

## 3. Honest 5-Tier Capability Matrix (`VoiceCapabilityRegistry`)

| Capability | `WHITE_ALIVE_HYBRID` Status | Honest Technical Scope |
| --- | --- | --- |
| Natural Speech & Speaker Conditioning | `Native` | LiteRT OpenCL GPU FP16 Kokoro-82M `af_heart` (Sherpa CPU fallback) |
| Streaming & Immediate Cancellation | `Native` | Continuous 24 kHz `AudioTrack` + serialized producer-consumer session (`0.69 ms` abort) |
| Offline Execution & GPU Acceleration | `Native` | Zero cloud calls required; persistent OpenCL kernel cache |
| Speaking Rate Control | `Native` | Configurable speech pace (`0.96x` default, calibrated per mood) |
| Phoneme Duration / Prosody Pacing | `Verified Extension` | `ExpressiveSpeechRenderer` V3 safe vowel smoothing + explicit `NaturalPause` (`40–280 ms`) |
| Laughter, Giggles, Chuckles, Sighs, Gasps | `Asset-Based` | Curated offline 24 kHz clips with safety filters, cooldown variation & missing-asset fallback |
| Arbitrary Pitch Shifting | `Unsupported` | Explicitly declared unsupported on Kokoro neural weights (never simulated) |

---

## 4. Verification Evidence & Receipts

### Automated Host Verification
- **`./gradlew :app:testDebugUnitTest -PtargetAbi=arm64-v8a --max-workers=1`**:
  `JUnit results: tests=1570, failures=0, errors=0, skipped=1` (1 pre-existing Linux POSIX symlink skip in `StorageWorkspaceProviderTest`).
  Includes new `ProjectAliveQualificationTest` covering legacy provider/profile migration (`CHATTERBOX_TURBO` -> `AUTO`, obsolete profile -> `ame_white`), cleanup safety preserving Kokoro + ASR models, SHA-256 verification of all 19 bundled assets, `<= 4 MB` LRU cache bounds, safety gate blocking laughter in `SAD`/`WORRIED`/`FOCUSED` turns, anti-repetition cooldown, path-traversal/corrupted/missing-asset graceful fallback, and 5-tier capability honesty.
- **`./gradlew :app:lintDebug`**: Passed with **0 new issues** (`warningsAsErrors = true`).
- **`./gradlew :app:assembleDebug :app:assembleRelease -PallowUnsignedRelease -PtargetAbi=arm64-v8a`**:
  - Debug APK SHA-256: `D429DB2ED7D9BEB7EE2C59D77EC1254BFC2A937F56696677F9397E7B13646529` (`126,906,704` bytes, `zipalign -c -P 16 4` exit `0`)
  - Release Unsigned APK SHA-256: `4F1803853EB22DC4D48E240E11BE490577B635DF879224BE6EB82629CBDCC725` (`81,869,850` bytes, `zipalign -c -P 16 4` exit `0`)

### Physical Galaxy S24 (`RZCX10CZKRZ`) Hardware Verification
- **`ProjectAliveBenchmarkInstrumentedTest`**: **PASSED (`OK (1 test)`, `209.8s`)**:
  - `ASSET_LIB`: `19` assets cold-decoded in `33.55 ms`, warm cached lookup `0.357 ms`, cache `1,634 KB <= 4,096 KB`.
  - `LITERT_GPU_READY`: OpenCL FP16 load `2,672 ms`.
  - `LIVE_HYBRID_RUN`: Run 1=`173 ms`, Run 2=`57 ms`, Run 3=`85 ms`, Run 4=`81 ms` (avg warm cached `74.3 ms`, `0` underruns).
  - `PURE_GPU_KOKORO_SHORT`: `1,056 ms` (`0` underruns); `PURE_GPU_KOKORO_WARM`: `1,227 ms` (`0` underruns).
  - `BARGE_IN_ABORT`: `0.35 ms`.
  - `SUSTAINED_GPU_KOKORO`: `3,429 ms` for `6,792 ms` audio (**RTF `0.505`**). Short 2–3 word remainder clause median RTF=`0.825` (`35.7–37.6°C`).
  - Owner Name Pronunciation Correction: Updated `"Zah-roo"` → `"Zah-roh"` (`zarro z ˈ ɑ ɹ O` matching `zenro z ˈ ɛ n ɹ O`) in [SpokenTextPreparer.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/SpokenTextPreparer.kt), [ExpressiveSpeechRenderer.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/java/com/opendroid/ai/core/voice/ExpressiveSpeechRenderer.kt), and [lexicon-ame-custom.txt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/main/assets/tts/lexicon-ame-custom.txt) so Ame says `"Zarro"` (`/oʊ/`) instead of `"Zaru"` (`/u/`).
- **`SherpaKokoroTtsInstrumentedTest`**: **PASSED (`OK (1 test)`)**.
- **`FlashFlowQualificationInstrumentedTest`**: **PASSED (`OK (2 tests)`, `451.9s`)** post-cleanup (`benchmarkKokoroAfHeartThreadingAndProvidersOnS24` + 30-turn end-to-end `GTCRN -> Zipformer/Omnilingual -> FLASH -> Kokoro af_heart -> FLOW` pipeline).
- **Audition Sample Verification (`C:\Ame\pulse-evidence\alive\final_samples\`)**:
  All **42 WAV files** (`14` prompts × 3 modes: `original_white`, `enhanced_prosody`, `white_alive_hybrid`, `5,076,790` bytes pulled) verified clean (`24,000 Hz`, `clips=0`, `silent=0`).

---

## 5. Pending Owner Verification (Never Claimed Complete Without Owner)

1. **Subjective Listening Approval:** Zarro to open **Settings -> Voice -> Personality & Expression Studio** on Galaxy S24 (`RZCX10CZKRZ`) and audition:
   - Category pills (`Aww`, `Giggle`, `Laugh`, `Chuckle`, `Huh / Gasp`, `Groan`, `Sigh`, `Hmm`, `Gratitude`, `Celebration`, `Comfort`, `Normal`)
   - 3-way comparison cards (`Mix A/B/C`: `Original White` vs `Enhanced Prosody` vs `White ALIVE Hybrid`) and rate/select preferred balance.
   - Reference offline comparison WAVs also archived at `C:\Ame\pulse-evidence\alive\final_samples\`.
2. **Live Owner Microphone Session & Deferred Gates:** Live acoustic wake/ASR conversation, Linux CI build qualification, and `AME-002 COGNITION` remain paused/deferred per owner authorization.
