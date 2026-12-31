# AME daily-use refactor — M0 baseline

Recorded 2026-12-31. Status: **baseline started**. M0 covers provenance, reproducibility, CI evidence, and the existing Android interaction paths. UI and learning changes are outside this milestone.

## Source and toolchain

| Item | Recorded value |
|---|---|
| Baseline commit | `c1e4c7180ececc1ab14a6efee731e1d10bec4d37` |
| Baseline branch | `feat/ame-003-lovq-aora` |
| Working branch | `refactor/ame-daily-use-m0` |
| Upstream source | OpenDroid `d2e5f32c82243b371c0cd6aafdb3a860b50e8f67` |
| Android build root | `upstream/opendroid` |
| App | `com.zarro.ame`, `0.1.0` (version code `1`), min SDK 26, compile and target SDK 36 |
| Toolchain | Microsoft JDK 21.0.13, Gradle 9.7.0, AGP 9.3.1, Kotlin 2.4.0 |
| Installed tools observed | Android SDK 36, Build Tools 36.0.0, CMake 3.31.6, NDK 28.2.13676358 |
| CI | Root GitHub Actions and CircleCI automatically target Genesis. GitHub returned no push, pull request, or manual workflow run for the baseline SHA. |
| Device | ADB returned an empty device list. No physical-device measurements were taken. |

The pinned source check (`python .github/scripts/verify-genesis-source.py`) exited successfully with `DOWNSTREAM_AME_DEVELOPMENT`. It audited the subtree rooted at `cfc59a7c8db77e0efb058334301cb43057d156dc`. This checks source provenance and the allowlist.

## Build and APK evidence

- **Fresh build:** `gradlew.bat --offline --no-daemon :app:assembleDebug` failed before task execution. The wrapper was denied write access to the Gradle distribution lock in the Windows user cache. The retry used the cached Gradle 9.7.0 executable, a writable temporary GRADLE_USER_HOME, and the existing dependencies via GRADLE_RO_DEP_CACHE. It reached resource generation, dex merging, Kotlin symbol processing, and :app:configureCMakeDebug[arm64-v8a]. No further task output appeared for about two minutes after CMake configuration started, so the run was stopped. No APK was produced and no specific CMake error was captured.
- **Existing debug APK:** A neighboring local checkout at the same Git SHA has an `app-debug.apk` of **181,372,097 bytes**, SHA-256 `26f155eae7a5e849c74d871263e35c38b506b7b557d6f2e057896f9e13dba6d2`. Android Build Tools verified its v2 signature. APK metadata identifies `com.zarro.ame` version `0.1.0` and `arm64-v8a`. There was no build receipt tying this APK to the baseline SHA. Keep it as a reference artifact until a fresh signed build and install are verified.
- **Tests:** No new JVM, emulator, or S24 results captured. Earlier results remain historical evidence.

## Before-and-after smoke protocol

Use the same S24, APK build options, Android version, route, and speech/TTS/answer models for both runs. Record the build SHA, APK hash, model IDs and actual backends, warm/cold state, battery, thermal state, screen state, and network condition. Track durations from monotonic events. Keep audio and transcripts out of diagnostic logs.

| Journey | Record | Minimum pass condition |
|---|---|---|
| Tap-to-talk, then open WhatsApp | Capture start, speech end, final transcript ready, action outcome | Correct installed package, exactly one effect, truthful receipt |
| Short spoken question, then interruption | Speech end, final transcript ready, first audible output, playback stop | Useful answer, playback stops, next turn receives no stale audio or callback |
| Wake followed by an immediate command | Wake phrase end, wake event, capture start, transcript and action outcome | Leading words survive the handoff, then permitted standby returns |
| Dictation and command boundaries | Expected and observed intent, selected target, whether an action ran | Negation and correction are honored, dictation does not execute commands |
| Mic off and revoked permission | Stop event, capture state, restart or recovery result | Capture stops, service restart honors saved off and current permission |
| Screen-off standby | False wakes, missed wakes, battery delta, recovery events | Measure against a matched wake-off session before claiming endurance |

For comparable timings, record at least 30 successful and failed attempts in total per qualified warm/cold route, report the denominator, and publish p50/p95 for successful measurements alongside the failure count. A missing model, missing data, or skipped route does not establish a pass. Earlier S24 findings are documented in [wake-to-action](WAKE-TO-ACTION-QUALIFICATION.md), [Sonic endpointing](SONIC-ENDPOINT-ROOT-CAUSE.md), [Whisper Turbo](WHISPER-TURBO-S24-BENCHMARK.md), and [standby endurance](OMNIPRESENCE-ENDURANCE-REPORT.md). Do not substitute those measurements for a run of this baseline.

## M0 remaining

1. Produce a fresh debug APK in an environment with writable Gradle and SDK build state. Save the command, logs, SHA, APK hash and signing result.
2. Run existing unit and lint checks, and record instrumented smoke results separately from physical S24 runs.
3. Capture the reference S24 runs above. Keep the verified APK and its receipt for comparison and rollback.
4. Add repeatable active-branch checks. Keep Genesis qualification separate and preserve its historical receipts.
