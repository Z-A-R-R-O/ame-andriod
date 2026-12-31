# AME — M0/M1 S24 Migration & Physical Qualification Report

**Date:** 2026-12-31  
**Device:** Samsung Galaxy S24 (`RZCX10CZKRZ`, `SM-S921B`, Exynos 2400 `s5e9945`, `arm64-v8a`)  
**OS:** Android 17 (SDK 37), Build `CP2A.260605.016.S921BXXSJEZK1`  
**Stable signing identity:** `e5533a86424b2a5a52ca667e43154799ad1d4256ef894dc54d44077e164ccddb` (`e:\A.M.E\.m0-build\android\debug.keystore`, RSA-2048)

## 1. Preserved Artifacts & Rollback Options

| Artifact | Path | Size (bytes) | SHA-256 |
|---|---|---:|---|
| Original S24 APK (`dc16481f...`) | `e:\A.M.E\.m0-build\s24-installed-check.apk` | `184,434,725` | Historical rollback |
| Verified M0 APK (`c1e4c718`) | `e:\A.M.E\.m0-build\archive\m0-c1e4c718\app-debug.apk` | `337,914,742` | `a3513256038bef9f080faaf3a37b2fb6b62165755af0e7b69e7710202f05660b` |
| Verified M1 APK (`05d58d81`) | `e:\A.M.E\.m0-build\archive\m1-05d58d81\app-debug.apk` | `338,968,216` | `25d35193505e24a99de84e0b231746f6165eeb4920c9e74262963f344815b19c` |
| External S24 backup (`238` files) | `e:\A.M.E\.m0-build\s24-backup\external_files\` | `3,056,196,547` | Verified (`0` skipped) |
| Internal S24 backup (`489` entries) | `e:\A.M.E\.m0-build\s24-backup\internal_data.tar` | `2,944,905,216` | `684850c7d279445a1bf458c103c13bda103c36bb426bc24be1536d06442d049f` |
| `gemma-4-E2B-it.litertlm` | `s24-backup\...\Gemma4-E2B\` | `2.3G` | `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415` |
| `Qwen2.5-0.5B-Instruct...task` | `s24-backup\...\qwen2.50.5b\` | `521M` | `e608953f169aeb1bd7b9155fec2559825e08453fc209b84eda3a781ed0452fd2` |

### Unrecoverable / Explicitly Skipped Data
Because the old S24 APK (`dc16481f...`) was signed with a different keystore not present on this host, the following Android Keystore / UID-bound files were **not** restored:
- `shared_prefs/opendroid_provider_credentials.xml` (encrypted cloud API credentials — must be re-entered if cloud providers are used)
- `shared_prefs/android.app.ActivityThread.IDS.xml` (runtime internal)
- `shared_prefs/com.google.mlkit.internal.xml` (ML Kit installation ID)
- `databases/com.google.android.datatransport.events*` (telemetry queue)

## 2. M0 vs M1 Physical Smoke Comparison (S24)

| Check | M0 (`c1e4c718` APK) | M1 (`05d58d81` APK) |
|---|---|---|
| Install mode | Fresh install after uninstall (`e5533a86...`) | **In-place upgrade (`adb install -r`)** — same `e5533a86...` key |
| Cold launch (`MainActivity`) | `Status: ok`, `910ms` (PID `24393`) | `Status: ok`, `1464ms` (PID `30246`) |
| `logcat` errors on launch | `0` app errors | `0` app errors |
| `RECORD_AUDIO` revoke + relaunch | `WARM`, `211ms`, PID `25883` (no crash) | `COLD`, `929ms`, PID `32666` (no crash) |
| `gemma-4-E2B-it.litertlm` | Bit-for-bit SHA-256 verified | Preserved (`2.3G`) |
| `speech_models` / `voice_models` | Restored (`1.4G` / `1.3G`, `21` identity files) | Preserved (`1.4G` / `1.3G`) |
| `databases` / `evolution` | Restored (`1.1M` / `36K`) | Preserved (`1.1M` / `36K`) |
| Permissions after test | `RECORD_AUDIO=true`, `POST_NOTIFICATIONS=true` | `RECORD_AUDIO=true`, `POST_NOTIFICATIONS=true` |
| Battery / Thermal | `76%`, `33.5°C`, Status `0` | `76%`, `36.4°C`, Status `0` |

## 3. Automated CI Evidence

- **M0 (`refactor/ame-daily-use-m0` at `19922f02c1c3419a52677b7fe4e2be1a4aa6000e`):**  
  GitHub Actions run **`52961471208`** — **PASSED** (`provenance-and-scripts` 9s, `build-test-lint` 17m 59s, `tests=1691, failures=0, errors=0, skipped=0`).
- **M1 (`refactor/ame-daily-use-m1` at `05d58d816259e2a2146a216ad80aed6742c8b3ed`):**  
  GitHub Actions run **`52968327564`** — **PASSED** (`provenance-and-scripts` 8s, `build-test-lint` 8m 42s, `tests=1726, failures=0, errors=0, skipped=0`).

## 4. What Still Requires Live Owner Speech / Timed Endurance

Per strict truthfulness rules, the following cannot be fabricated or marked passed via synthetic runs:
1. **Owner-spoken acoustic qualification (M0/M1/SONIC REBUILD):** English (≥100 utterances), Tamil (≥100 utterances), and Tanglish (≥60 utterances) recorded/spoken by the owner to measure real WER, CER, clipped words, premature endpointing, hallucinations, and intent accuracy across the 5 installed ASR models (`zipformer-en-streaming`, `whisper-base-int8`, `whisper-small-int8`, `whisper-large-v3-turbo-q5`, `omnilingual-300m-int8`).
2. **AORA wake & battery endurance:** Real timed screen-off standby test matched against wake-disabled baseline (no 8h/24h claims without elapsed wall-clock runs).
3. **7-day daily-use owner trial** (Phase 8).
4. **Cloud API credentials re-entry** (if owner wants cloud fallback beyond local `Gemma4-E2B` / `Qwen2.5-0.5B`).
