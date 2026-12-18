# LIVE WAKE-TO-ACTION REPORT
## P6–P8 — EDGE Session Lifecycle, Verification Matrix & Physical Galaxy S24 Status

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. EDGE LIVE Session Lifecycle Fixes (`P6`, `AoraExperienceController.kt`)

1. **Auto-Expand on Verified Wake:** On `AudioSessionState.WAKE_DETECTED` or `LISTENING (VOICE_QUERY)`, `AoraExperienceController` clears prior reply/transcript buffers, tracks `panelOpenedByVoiceTurn = true`, expands EDGE (`panelOpen = true`, `panelExpanded = true`), and fires a single `WAKE_VERIFIED` flash (`EdgeActivityLighting.WAKE_VERIFIED`).
2. **Immediate Exit from Listening State:** Exiting `AudioSessionState.LISTENING` immediately clears `vadSpeechActive = false`, updates `understandingStage` (`"Understanding..."` / `"Running action..."`), and clears `userPartialTranscript` upon returning to `STANDBY`/`DISABLED`.
3. **Stuck Task ID Fix:** Fixed `agent_plan` vs `agent_plan_` filter mismatch on `AgentState.Idle` and `AgentState.Error` so action tasks no longer leave LUMEN stuck animating after execution completes.
4. **Clean Auto-Minimize:** Added `scheduleAutoMinimizeAfterTurnLocked()` (`2,200 ms` after `COMPLETE` flash / idle settlement) to collapse voice-triggered EDGE overlays cleanly back to the handle unless an approval prompt is active or the owner manually pinned the panel open.

## 2. Qualification Summary (`P8`)

| Check / Target | Outcome | Evidence |
|---|---|---|
| Full Unit Regression Suite (`:app:testDebugUnitTest`) | **PASSED** (`1,690` passed, `1` skipped G0 Linux test, `0` failed) | `summarize-junit.py`: `tests=1691, failures=0, errors=0, skipped=1` |
| Static Analysis (`:app:lintDebug`) | **PASSED** (`0` new issues; `11` baseline-filtered) | Gradle `:app:lintDebug` (`BUILD SUCCESSFUL`) |
| Final ARM64 Debug APK (`-PtargetAbi=arm64-v8a`) | **BUILT & HASHED** (`184,434,725` bytes) | `app-debug.apk` SHA-256 `79EFA0BFA15831C203025C2E9B080BF5F394C4A4957D8902156FD2234CF5FE1D` |
| `:aora` Process Isolation (`OpenDroidApp`, `numThreads=1`) | **MEASURED ON S24** (`185.0 MiB` -> `84.9 MiB` compiled PSS; `Dalvik Heap 2.1 MiB`) | `dumpsys meminfo -d com.zarro.ame:aora` |
| Native `whisper.cpp` v1.9.6 JNI + ARM64 Build | **COMPILED & LOADED ON S24** (`libame_whisper_jni.so` + `ggml-large-v3-turbo-q5_0.bin` SHA-256 exact) | `AmeWhisperJNI` logcat on `SM-S921B` |
| `AlwaysAliveS24QualificationTest` (pre-Turbo native edit) | **PASSED** (`OK (1 test)`, `5.597 s`) | `OMNIPRESENCE_S24` logcat on `SM-S921B` |
| Full Whisper Turbo Q5 Vulkan vs CPU + Live Spoken S24 Trials | **PENDING S24 RECONNECTION** (`batt=6%` -> USB disconnected mid-CPU Turbo sweep) | Requires owner charging S24 and re-running `SonicUltraS24QualificationTest` + live room trials |

## 3. Resuming Physical S24 Acceptance Once Reconnected

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
.\gradlew.bat :app:installDebug :app:installDebugAndroidTest -PtargetAbi=arm64-v8a
& $adb -s RZCX10CZKRZ shell cmd package compile -m speed-profile -f com.zarro.ame
& $adb -s RZCX10CZKRZ shell am instrument -w -e class com.opendroid.ai.core.voice.SonicUltraS24QualificationTest com.zarro.ame.test/androidx.test.runner.AndroidJUnitRunner
```
Owner live room-voice acceptance cases to validate interactively after S24 recharge:
1. `"Hey Ameila, open WhatsApp."` (verify wake -> EDGE expand -> live partial -> approval/launch -> auto-minimize)
2. `"Hey Ameila, WhatsApp open pannu."` (verify Tanglish launch without manual mode switch)
3. `"Hey Ameila, don't open WhatsApp."` (verify safety abort, zero launch)
4. `"Hey Ameila, open Chrome... actually WhatsApp."` (verify pause/correction -> opens WhatsApp only)
