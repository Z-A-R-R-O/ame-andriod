# AME — M0 Qualification Report

**Date:** 2026-12-31  
**Branch:** `refactor/ame-daily-use-m0`  
**Source commit:** `c1e4c7180ececc1ab14a6efee731e1d10bec4d37`  
**Upstream provenance:** `verify-genesis-source.py` → `DOWNSTREAM_AME_DEVELOPMENT` (exit `0`; `upstream/opendroid` tree `cfc59a7c8db77e0efb058334301cb43057d156dc`, pinned upstream `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67`).

## 1. Preserved Artifacts & Archive

All baseline artifacts and diagnostic logs have been archived **outside the repository** at:
`e:\A.M.E\.m0-build\archive\m0-c1e4c718\`

| Artifact | Size (bytes) | SHA-256 / Notes |
|---|---:|---|
| `app-debug.apk` | `337,914,742` | `a3513256038bef9f080faaf3a37b2fb6b62165755af0e7b69e7710202f05660b` |
| `SHA256SUMS` | — | Matches `app-debug.apk` |
| `M0-BUILD-RECEIPT.json` | `3,989` | Full source, toolchain, build, APK, and verification metadata |
| `hs_err_pid20368.log` | `96,479` | JVM crash log from initial `-Xmx3072m` paging-file OOM (DOS error 1455) |
| `replay_pid20368.log` | `2,578,780` | Companion JVM replay log |
| `logs/assemble-arm64.log` | `2,724` | Initial stopped build log |
| `logs/assemble-arm64-resume.log` | `3,548` | `ANDROID_PREFS_ROOT` conflict log |
| `logs/assemble-arm64-resume2.log` | `88,240` | Passing `:app:assembleDebug` log (`19m 27s`, exit `0`) |
| `logs/test-and-lint-m0.log` | `46,610` | Initial `-Xmx3072m` paging-file OOM log |
| `logs/test-and-lint-lowmem.log` | `7,348` | `:app:testDebugUnitTest` run (`-Xmx1536m`, `5m 9s`, exit `1`) |
| `logs/lint-lowmem.log` | `6,464` | `:app:lintDebug` run (`-Xmx1536m`, `18m 11s`, exit `0`) |

**Signing certificate fingerprint (v2 verified, `CN=Android Debug`, RSA-2048):**  
`e5533a86424b2a5a52ca667e43154799ad1d4256ef894dc54d44077e164ccddb`

**APK metadata:** `com.zarro.ame`, `versionName=0.1.0`, `versionCode=1`, `minSdk=26`, `compileSdk=36`, `targetSdk=36`, ABIs `arm64-v8a` and `x86_64`.

## 2. `StorageWorkspaceProviderTest` Root-Cause Investigation (Windows)

- **Failing test:** `StorageWorkspaceProviderTest > an absolute path inside the workspace still works` (`StorageWorkspaceProviderTest.kt:563`)
- **Error:** `java.lang.AssertionError: Couldn't read file: Only paths inside the workspace are allowed: /Users/SUNDAR/AppData/Local/Temp/robolectric-.../workspace/notes/todo.txt`
- **Root cause:** **Test fixture bug on cross-drive Windows hosts — NOT a production containment defect.**
  - In `StorageWorkspaceProviderTest.kt:437-438`:
    ```kotlin
    /** The path as an action would send it. Windows drops the drive so the path still starts with "/". */
    private val File.actionPath: String
        get() = absolutePath.substringAfter(':').replace('\\', '/')
    ```
  - The repo and Gradle test runner CWD sit on drive **`E:\`**, while Windows `%TEMP%` (where Robolectric creates `workspace`) sits on drive **`C:\`**.
  - `File.actionPath` strips `C:` leaving `/Users/SUNDAR/AppData/Local/Temp/...`.
  - In production code (`StorageWorkspaceProvider.kt:150-158`), `File("/Users/SUNDAR/...").canonicalPath` resolves against the current Windows drive root (`E:\Users\SUNDAR\...`), which is **not** under `workspaceCanonical` (`C:\Users\SUNDAR\...`).
  - `StorageWorkspaceProvider.resolveFile` **correctly rejects** it with `SecurityException("Only paths inside the workspace are allowed: ...")`.
  - Every other test calling `actionPath` passed only because those tests assert rejection (`assertFalse(result.success)`).
- **Action taken:** Production path containment in `StorageWorkspaceProvider.kt` was left completely intact and unweakened. Test failure is preserved transparently as baseline evidence (expected to pass on Linux CI and on same-drive hosts; proper fix when authorized is fixing `File.actionPath` or `resolveFile`'s test fixture rather than loosening containment).

## 3. Unit Tests, Lint & Active-Branch CI

- **JVM Unit Tests (`:app:testDebugUnitTest`):** `tests=1691, failures=1, errors=0, skipped=1` (exit `1`, single failure above).
- **Debug Lint (`:app:lintDebug`):** Exit `0` (`Lint found no new issues (11 errors filtered by baseline lint-baseline.xml; 4 stale baseline entries)`).
- **CI Helper Script Tests:** `python -m unittest discover -s .github/scripts -p 'test_*.py' -v` → **5/5 passed** (`0.115s`, exit `0`).
- **Active-Branch CI Workflow:** `.github/workflows/ame-active-ci.yml` created without modifying `.github/workflows/ame-genesis-ci.yml`. Structural validation passed (tabs check, required keys, all GitHub Actions pinned to 40-char commit SHAs). Not yet pushed or executed on GitHub.

## 4. Physical Galaxy S24 & Owner-Spoken Qualification

- **ADB check:** `C:\Users\SUNDAR\AppData\Local\Android\Sdk\platform-tools\adb.exe` (v37.0.0-14910828) returned an **empty device list** (`List of devices attached`).
- **Install / smoke protocol:** **Blocked on physical device access.** Do not uninstall any existing S24 app or clear data if the signing certificate differs from `e5533a86424b2a5a52ca667e43154799ad1d4256ef894dc54d44077e164ccddb`.
- **English / Tamil / Tanglish owner-spoken accuracy measurements:** **Blocked on S24 connection and owner-spoken test recordings.** Must capture clipped words, premature endpointing, hallucinations, and wrong intents before claiming baseline speech accuracy.

## 5. Clean Commit Preparation

**Files ready to commit (clean M0 docs & active CI):**
- `.github/workflows/ame-active-ci.yml`
- `docs/DAILY-USE-M0-BASELINE.md`
- `docs/M0-BUILD-RECEIPT.json`
- `docs/M0-QUALIFICATION-REPORT.md`

**Excluded (do NOT commit):**
- `.serena/` (local tool configuration)
- `.github/scripts/__pycache__/` (generated Python bytecode)
- `upstream/opendroid/hs_err_pid20368.log` (archived outside repo)
- `upstream/opendroid/replay_pid20368.log` (archived outside repo)

## 6. Exit-Gate Status & Required Owner Actions

**M0 Status: PARTIALLY COMPLETE — BLOCKED ON DEVICE & AUTHORIZATION.**

No M1 lifecycle/mic-safety edits or SONIC REBUILD changes have been started yet, because M0 physical-device and owner-spoken baseline qualification is not yet captured.

Owner actions needed to close M0:
1. Connect the Galaxy S24 via USB debugging (or wireless ADB) and authorize ADB so the verified APK can be installed and checked against the existing app's signing cert.
2. Provide or perform the owner-spoken English, Tamil, and Tanglish test prompts for the M0 smoke and speech-accuracy baseline.
3. Authorize: (a) removing the archived JVM crash logs (`hs_err_pid20368.log`, `replay_pid20368.log`) and `__pycache__` from the working tree, (b) committing the 4 clean M0 files, and (c) pushing `refactor/ame-daily-use-m0` to trigger `ame-active-ci.yml` on GitHub.
