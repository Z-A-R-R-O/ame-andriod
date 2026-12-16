# AME-001 — PULSE FINAL QUALIFICATION REPORT
## Operation First Contact: Samsung Galaxy S24 Hardware Intelligence Qualification & Milestone Closure

**Milestone:** AME-001 — PULSE (PULSE-01 through PULSE-08)  
**Branch:** `feat/ame-001-pulse`  
**Code Baseline Commit:** `3d8c07d` (local checkpoint tag `ame-001-pulse07-checkpoint`)  
**Application Identity:** `Ame` (`com.zarro.ame`, `versionName="0.1.0"`, `versionCode=1`, `minSdk=26`, `targetSdk=36`)  
**Physical Hardware:** Samsung Galaxy S24 (`SM-S921B` / `e1sxins`, `arm64-v8a`, Android 17 SDK 37, One UI `90000`, Build `CP2A.260605.016.S921BXXUIEZJD`, Serial `RZCX10CZKRZ`)  
**Owner Execution Directive:** Option 2 (ARM64 offline inference, VAD, Keystore TEE, UI/startup/memory/thermal, connectivity restore, app data preservation; defer live room-microphone acoustics and multi-hour standby battery drain to dedicated owner session).

---

## 1. Source Integrity & Portable Git Backup

- **Immutable Upstream Provenance (`verify-genesis-source.py`):**
  - Upstream commit preserved: `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`
  - Upstream tree preserved: `4a3c91e0d9770c28036a52c192c97f72fd11d8ab`
  - Current `upstream/opendroid` HEAD subtree: `1b465f817725a3320aa923ada7f1e40b5db55118`
  - Verdict: `DOWNSTREAM_AME_DEVELOPMENT` (exit code `0`)
- **Portable Git Bundle Receipt (`PULSE-08` Section 03):**
  - Path: `C:\Ame\pulse-evidence\pulse-08\backups\ame-andriod-genesis-pulse.bundle`
  - Size: `62,542,268` bytes
  - SHA-256: `211D92CDC1991F1473E1687EFD98E68B2DFF5E73132E2BCFCB6C0E4262873C89`
  - Contents: `feat/ame-000-genesis` (`919d80b`), `feat/ame-001-pulse` (`3d8c07d`), `main` (`6c606d4`), and tag `ame-001-pulse07-checkpoint`.
  - Verification: `git bundle verify` and clean test clone checkout to `3d8c07d7fdae3bed3ac3b3af7e1a9309c33bf7df` succeeded.

---

## 2. Final ARM64 & Companion APK Receipts

| Artifact | Size (Bytes) | SHA-256 | ABI / Alignment |
|---|---|---|---|
| **ARM64 Debug APK (Installed on S24)** (`ame-0.1.0-pulse07-arm64-debug.apk`) | `80,665,892` | `4F7D3E68471EC9944892DD77990D04CAF642C95733DB4F88398E306568E704A8` | `arm64-v8a`; `zipalign -c -P 16 -v 4` OK; v2 debug cert `dc16481f...` |
| **Universal Debug APK** (`ame-0.1.0-pulse07-universal-debug.apk`) | `135,201,337` | `C096E3332D3034F4043E19137CA4F24642F174E6C73A7875C1D2F2680714F445` | `arm64-v8a`, `x86_64` |
| **Unsigned Release R8 APK** (`ame-0.1.0-pulse07-release-unsigned.apk`) | `117,847,165` | `93980EDA6A3A2887F1B4F14468B666F37F1FF74B9D5180A23544F66C8E2968E0` | `minifyEnabled=true`, `shrinkResources=true` |

On-device verification (`SM-S921B`): `primaryCpuAbi=arm64-v8a`, OS kernel `PAGESIZE=4096` bytes (`arm64-v8a` APK pre-aligned at `0x4000` / 16 KB across all 4 native `.so` libraries: `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`, `liblitertlm_jni.so`, `libsherpa-onnx-jni.so`).

---

## 3. Physical Samsung Galaxy S24 Performance, UI & Telemetry

### Startup, Frame Pacing & Memory (`C:\Ame\pulse-evidence\pulse-08\logs\`)
- **Cold Startup (`am start -W`, 3 runs):** `776 ms`, `751 ms`, `741 ms` -> **Median `751 ms`** (`< 1.5 s` target met even on debug APK).
- **Warm Startup (3 runs):** `59 ms`, `36 ms`, `42 ms` -> **Median `42 ms`** (`< 500 ms` target met).
- **Multi-Screen UI Frame Timing (`dumpsys gfxinfo com.zarro.ame`, 249 frames rendered across Onboarding, Home Dark/Light, Voice Sheet, Chat, Tasks, Space, Settings, Local Models — debug build):**
  - `50th percentile`: `12 ms`
  - `90th percentile`: `34 ms`
  - `95th percentile`: `89 ms`
  - `99th percentile`: `150 ms`
  - `Janky frames`: `22 (8.84%)` | `Number Missed Vsync`: `1`
- **Memory Footprint (`dumpsys meminfo com.zarro.ame`):**
  - Idle launch baseline: `TOTAL PSS: 234,795 KB` (`RSS: 331,417 KB`)
  - Post multi-tab traversal: `TOTAL PSS: 249,873 KB` (`RSS: 354,465 KB`)
  - Post offline ML test + return to Home: `TOTAL PSS: 227,479 KB` (`RSS: 329,989 KB`, `Native Heap: 17,036 KB`)
- **Thermals, Battery & Stability:**
  - `Thermal Status: 0` throughout session (`AP: 33.3°C -> 39.4°C`, `BAT: 27.3°C -> 35.5°C` during peak offline Whisper benchmarking + USB charging `level 13% -> 14%`).
  - App Standby Bucket: `10` (`ACTIVE`).
  - `0` Ame fatal crashes or ANRs across all `logcat` captures (`s24_crash_anr_check.txt`, `s24_ame_logcat.txt`).
- **Visual Verification:** `13` physical screenshots captured in `C:\Ame\pulse-evidence\pulse-08\screenshots\` (`01_s24_launch.png` through `13_s24_voice_settings.png`), verifying edge-to-edge inset spacing, OLED Dark & Light themes, fail-closed Voice modal, active `Whisper Base Multilingual (INT8)` badge (`12_s24_whisper_base_installed.png`), and Settings navigation with zero visual clipping.

---

## 4. Physical ARM64 Hardware Intelligence Qualification (Offline Airplane Mode)

With owner consent, the verified local **Whisper Base Multilingual (INT8, 153 MB, MIT)** weights were staged cleanly under `files/speech_models/whisper-base-int8/` and verified via on-device `sha256sum`:
- `base-encoder.int8.onnx` (`29,120,534` B): `0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11`
- `base-decoder.int8.onnx` (`130,672,026` B): `9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d`
- `base-tokens.txt` (`816,730` B): `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126`

Network radios were explicitly disabled (`OFFLINE_CONFIRMED airplane=1 wifi=0`) before instrumentation and automatically restored afterward (`RESTORED_CONNECTIVITY airplane=0 wifi=1 data=0`). All 4 voice inference instrumentation tests passed in `7.248 s` (`OK (4 tests)`):

### 4.1 Offline Sherpa-ONNX Wake Engine (`SherpaOnnxWakeEngineInstrumentedTest`)
- **Model Init:** `644 ms` (`heapDeltaKb=5280`)
- **Frame Inference Timing:** Avg `2.90 ms` per 100 ms PCM chunk | Peak `13.69 ms` | Avg clip processing `34.67 ms`
- **Fixture Results:**
  - `heyAmeHits = 2/2` (`Hey_Ame` matched `v0_pos_hey_ah_meh.wav`, `v1_pos_hey_ah_meh.wav`)
  - `standaloneAme = Ame` (`v1_pos_ah_meh_1.wav`)
  - `negFalsePos = 0/6` (0 triggers on `v0_neg_amy.wav`, `v1_neg_hey_amy.wav`, `v1_neg_conversation.wav`, 3s silence, 3s white noise, 440 Hz tone)
- **Resource Teardown:** `sherpa.release()` confirmed `!sherpa.isInitialized`.

### 4.2 Bundled Silero VAD (`bundledSileroVadInt8PassesIntegrityAndDetectsSpeechOffline`)
- **Checksum & Inference:** Validated SHA-256; init `22 ms`, processing `70 ms`, segmented `44,928` speech samples (`~2.808 s`), deterministic `silero.release()`.

### 4.3 Offline Whisper Base Multilingual INT8 (`offlineWhisperModelTranscribesPriorityLanguagesWithoutNetworkWhenStaged`)
- **Model Load Time:** `1,038 ms` (`heapDeltaKb=2832`), deterministic `whisper.unload()`.
- **Real S24 ARM64 Fixture Transcriptions (Audio Duration -> Inference Time -> RTF -> Actual Output):**

| Fixture | Language Hint | Audio | Inference | RTF | Detected | Actual S24 Output | Assessment |
|---|---|---|---|---|---|---|---|
| `en_02.wav` | `en` | `3887 ms` | `507 ms` | `0.130` | `en` | `"Check my calendar for tomorrow morning and open settings."` | Exact |
| `ta_01.wav` | `ta` | `3287 ms` | `876 ms` | `0.266` | `ta` | `"நானே காலை எடு மனிக்கு நனேவோட்டல் அமே?"` | Script & `ta` tag improved over Tiny, but phonetic word errors remain |
| `hi_01.wav` | `hi` | `4223 ms` | `812 ms` | `0.192` | `hi` | `"کل سو بہت بجھے مجھے پڑنے کی یاد دلانا"` | Script inconsistency: emitted Perso-Arabic/Urdu script instead of Devanagari |
| `tl_01.wav` | `tl` | `3839 ms` | `651 ms` | `0.170` | `tl` | `"Paala lang mosa akil na mag-aral mamayang alas oto."` | Minor phonetic variance |
| `mix_en_hi.wav` | auto | `5111 ms` | `675 ms` | `0.132` | `hi` | `"Hey, Ami please tomorrow morning 8th Bhajay Remind us Set Kardo"` | Semantic intent recognizable; wake-word spelling & Hinglish phonetics imperfect |

**Known Multilingual Limitation (Retained Transparently):** Offline Whisper Base INT8 executes quickly on Galaxy S24 ARM64 silicon (`0.13x–0.27x` real-time) without cloud access, but Hindi output script can drift to Perso-Arabic/Urdu glyphs (`کل سو بہت...`) and Tamil recognition exhibits phonetic errors. Non-English multilingual accuracy is **best-effort / not qualification-certified**.

### 4.4 Hardware Security, Privacy & Local TTS Verification
- **Samsung Android Keystore TEE (`AndroidKeyStoreAeadCipherInstrumentationTest` & `AndroidProviderCredentialStoreInstrumentationTest`):** `OK (6 tests)` in `0.311 s` (hardware AES-256-GCM cipher round-trip, distinct IVs, AAD tamper rejection, corrupted ciphertext tag rejection, credential envelope storage).
- **Local TTS System Engines (`s24_tts_and_abi.txt`):** Verified installed `android.intent.action.TTS_SERVICE` providers on S24: `com.samsung.SMT` (default `3.5.02.65` / `3.5.02.58`) and `com.google.android.tts` (`googletts.google-speech-apk_20261109.02...`), integrated with lazy `TextToSpeechEngine` binding (`TextToSpeechEngineTest` Robolectric + `OperationButterQualificationTest` 50-cycle lifecycle/interruption suite).
- **Permissions & Privacy Preservation (`dumpsys package`):**
  - Accessibility Service & Notification Listener remain disabled (`not auto-granted`).
  - `READ_SMS`, `RECEIVE_SMS`, `SEND_SMS`, `READ_CALENDAR`, `POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, `CALL_PHONE`, `CAMERA`, `READ_CONTACTS`, `WRITE_CONTACTS`, `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` remain `granted=false`.
  - `RECORD_AUDIO` state recorded as `granted=true` (`USER_SET`), with Voice sheet initially verified fail-closed when `granted=false` (`04_s24_voice_sheet_dark.png`).
  - App data (`files/datastore/settings.preferences_pb`) and staged `whisper-base-int8` model weights preserved cleanly.

---

## 5. Regression Summary Across PULSE & Genesis

| Check | Scope / Environment | Outcome | Notes |
|---|---|---|---|
| **JVM Unit Regression (`:app:testDebugUnitTest --rerun`)** | Windows host (`3d8c07d`) | **`tests=1524, failures=0, errors=0, skipped=1`** | **1 skipped** NTFS permission test (deferred pre-release to Linux) |
| **Android Lint (`:app:lintDebug`)** | `3d8c07d` | **PASSED (`0` new errors)** | 15 pre-existing baseline issues |
| **Release R8 Compilation (`-PallowUnsignedRelease`)** | `3d8c07d` | **PASSED (`117,847,165` B)** | `minifyEnabled=true`, `shrinkResources=true` |
| **Emulator Instrumentation (`genesis-api26` & `genesis-api36`)** | x86_64 AVDs (`3d8c07d`) | **PASSED (`18/18` each)** | `ServiceReadiness`, `ClickTargeting`, `ScreenScrape`, Keystore, Wake, Speech (Tiny INT8) |
| **S24 Keystore TEE Hardware Instrumentation** | Physical `SM-S921B` (`arm64-v8a`) | **PASSED (`6/6` in `0.311 s`)** | `Accessibility` instrumentation intentionally skipped on S24 to honor no auto-grant policy |
| **S24 Offline Wake + Silero VAD + Whisper Base INT8** | Physical `SM-S921B` (`airplane=1, wifi=0`) | **PASSED (`4/4` in `7.248 s`)** | Real ARM64 native ONNX execution on staged Whisper Base INT8 |

---

## 6. Classification Matrix (Honest PULSE-08 Verdict)

### HARDWARE-VERIFIED (Physical Galaxy S24 `SM-S921B`)
- Clean ARM64 (`zipalign -P 16`) debug APK install & non-destructive data preservation
- Cold startup (`751 ms` median) & warm startup (`42 ms` median)
- Compose OLED Light & Dark UI rendering, onboarding, navigation, fail-closed mic prompt, Model Manager (`whisper-base-int8` active), and `gfxinfo` 249-frame capture (`p50=12ms`, `8.84%` jank on debug build)
- Physical offline Sherpa-ONNX KWS (`Hey Ame` + standalone `Ame`, `0/6` false triggers on fixtures) with radios disabled
- Physical offline Silero VAD segmentation & deterministic native resource teardown
- Physical offline Whisper Base Multilingual INT8 inference on `en`, `ta`, `hi`, `tl`, `mix_en_hi`
- Samsung Android Keystore AES-256-GCM hardware TEE encryption
- Installed on-device TTS engines (`com.samsung.SMT`, `com.google.android.tts`) & thermal/memory stability (`Thermal Status: 0`, PSS ~`227–250 MB`)

### DEFERRED (Not Passed — Requires Dedicated Session / Linux Host)
1. **Live Acoustic Room Microphone Qualification (S24):** Quiet vs noisy room false-activation rates, `Hey Ame` vs standalone `Ame` far/near-field pickup, live wake-to-query `"Hey Ame, remind me..."`, and acoustic TTS speaker self-trigger testing with Zarro speaking directly.
2. **Samsung Extended Background & Battery Qualification:** Multi-hour Doze/screen-off foreground service persistence, One UI battery-saver hibernation tests, Bluetooth/wired headset routing changes, and multi-hour standby battery drain % measurement.
3. **Accessibility Service Physical S24 Verification:** Intentionally deferred/unrun on physical S24 (`ServiceReadiness`, `ClickTargeting`, `KnownScreenScrape` ran `18/18` on API 26/36 AVDs, not auto-enabled on owner device).
4. **Linux NTFS Verification (`1` skipped JVM test):** Deferred from `AME-000` / `PULSE` and preserved as mandatory before production release (`v1.0`).

### **PULSE MILESTONE VERDICT: HARDWARE-QUALIFIED FOR PERSONAL OWNER TESTING (WITH EXPLICIT DEFERRALS)**
Ame (`com.zarro.ame`, `v0.1.0`) is safely installed on Zarro's Samsung Galaxy S24 with Whisper Base INT8 offline-ready and Keystore TEE encryption, ARM64 native ONNX wake/VAD/ASR, startup (`751 ms` cold / `42 ms` warm), UI layout, and privacy fail-safes verified on real hardware. Final completion of real-room acoustic accuracy, One UI long-duration standby battery drain, and pre-release Linux CI check remain tracked above prior to `v1.0` production release.

---

## 7. Interactive Manual Testing Guide for Zarro (On Your Galaxy S24)

Note: **Whisper Base Multilingual (INT8)** (`153 MB`, `• Active`) is already installed on your phone, so you can test **offline immediately** without waiting on downloads.

1. **Test Pure Offline Voice Query (English & Multilingual):**
   - Open **Ame** -> tap **Voice** -> verify **Speech Mode** chip shows `Local` (or `Auto`, which prefers installed Whisper).
   - Enable **Airplane Mode** on your S24 -> tap **Talk to Ame** -> speak: *"Hey Ame, check my schedule for tomorrow morning"*.
   - **Expected:** Circular orb pulses with your real voice amplitude; transcript appears locally without network access (~`0.5–0.9 s` decode for ~4s audio); tapping **Stop** halts capture immediately.
   - **Known Limitations:** Hindi may transcribe in Perso-Arabic/Urdu script (`کل...`), Tamil may show phonetic word errors, and long mixed sentences may split or mistranscribe accented words. Always review transcripts before sending/acting.
2. **Test `"Hey Ame"` vs Standalone `"Ame"` Wake Standby:**
   - Open **Home -> Voice** (or **Settings -> Voice & Wake Detection** and scroll to the wake controls).
   - Toggle **Wake Standby ON** (status pill changes to listening/standby). Notice Notification icon/foreground mic behavior required by Android.
   - Try speaking *"Hey Ame"* at arm's length vs across the room, and speak casual words like *"Hey Amy"* or normal conversation (`0/6` false triggers expected on `Hey Ame`; standalone `"Ame"` is shorter and more prone to room false triggers).
   - Tap **Emergency Stop** anytime to halt microphone ownership immediately.
3. **Test Local Voice Output (TTS) & Self-Trigger Prevention:**
   - Ensure **Voice Output Provider** is set to **Auto** or **On-device** (uses Samsung `SMT` / Google TTS).
   - Send a short chat message (with AI provider configured or offline UI prompt) or trigger spoken output -> confirm Ame speaks warmly without her own voice re-triggering `"Hey Ame"` wake standby.
4. **Verify Privacy & Samsung Permissions:**
   - Open **Settings -> Permissions & Integrations** (or Android App Info). Confirm Accessibility and Notification Access remain **OFF** unless you explicitly choose to enable them for device automation.
   - Test **Revoke Microphone permission** in Android Settings while Voice/Wake is active -> reopen/tap Voice -> confirm Ame fails closed cleanly (`"Microphone access is required..."`).
