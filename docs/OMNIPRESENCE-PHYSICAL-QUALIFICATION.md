# AME — OMNIPRESENCE PHYSICAL QUALIFICATION (AORA × DYNAMIC EDGE)

**Branch:** `feat/ame-003-lovq-aora`  
**Device Tested:** Samsung Galaxy S24 (`SM-S921B`, `s5e9945`, Android 17 / SDK 37 preview, serial `RZCX10CZKRZ`)  
**Verified APK SHA-256:** `6F18C13973A82F2C730B2F127C22B4202EF9D066B89A8A5375A138F28AEDD3F4` (`309,601,851` bytes)

---

## 01. Physical Galaxy S24 Background & OS Scenario Qualification

All scenarios below were executed directly on `SM-S921B` over ADB with `com.zarro.ame` launched cleanly, followed by OS state manipulation and direct inspection of `ps -A`, `dumpsys activity services com.zarro.ame`, `dumpsys audio`, `dumpsys power`, and `dumpsys meminfo com.zarro.ame:aora`:

| Scenario / Capability | Classification | Observed Evidence / Honest Constraint |
|---|---|---|
| **Minimized App (`KEYCODE_HOME`) + Another App Active (`com.android.settings`)** | **Physically qualified** | `com.zarro.ame:aora` (`PID 15045`) remained active running `AoraSentinelService` (`isForeground=true`, `foregroundId=3001`, `types=0x00000080` `microphone`, `Activities: 0`, `Graphics: 0`), holding open `AudioRecord` capture session `1330497` (`VOICE_RECOGNITION`, `1ch 16000Hz ENCODING_PCM_16BIT`, `silenced:false`). |
| **Main Service Stop (`OpenDroidService` stopped via `AlwaysAliveS24QualificationTest`)** | **Physically qualified** | After `ctx.stopService(OpenDroidService)`, `sentinelAliveBefore=true` and `sentinelAliveAfterMainStop=true` persisted because `AlwaysAliveHealthStore.alwaysAliveEnabled == true`. |
| **Network Disconnected (Airplane Mode Enabled)** | **Physically qualified** | With `airplane_mode_on=1`, both `com.zarro.ame:aora` and `AudioRecord` capture session `1330497` remained alive and `silenced:false` (100% offline 3M Sherpa-ONNX KWS). Restored `airplane_mode_on=0` after verification. |
| **Battery Saver Active (`low_power = 1`)** | **Physically qualified (short window)** | With Android Battery Saver active (`low_power=1`), `com.zarro.ame:aora` and `VOICE_RECOGNITION` audio capture remained alive and `silenced:false`. Restored `low_power=0` after check. (Live wake precision under prolonged Samsung One UI aggressive background restrictions without battery exemption requires owner exemption below.) |
| **Physical Screen Off (`KEYCODE_POWER` -> `mWakefulness=Dozing`)** | **Physically qualified (Process & Mic Hold)** / **Live Human Voice Screen-Off Recall Untested** | Verified `mWakefulness=Dozing`, `mHoldingDisplaySuspendBlocker=false`, `com.zarro.ame:aora` alive, and `AudioRecord` session `1330497` active & **`silenced:false`** under One UI Dozing screen-off. Spoken human acoustic trigger with locked pocketed phone requires interactive owner voice test. |
| **Dynamic EDGE × EVOLUTION Wiring & System Overlay** | **Physically qualified** | S24 audit confirmed `micPerm=true` and `overlayPerm=true` (granted in owner environment); `AoraEdgeOverlayService` active alongside `AoraExperienceController` collecting `EvolutionEngine.edgeEvents`. |
| **Owner Device Settings & OS Constraints** | **Owner Action Needed / OS Limit** | S24 audit reports `battExempt=false` (`isIgnoringBatteryOptimizations`), `assistantRole=false`, and `soundTriggerThirdPartyAccessible=false` (privileged DSP `CAPTURE_AUDIO_HOTWORD` unavailable to normal apps). Enable **Battery Exempt** and **Assistant Role** directly in **Settings -> Always Alive** for maximum Samsung One UI longevity. |
| **`BootReceiver` Reboot / Package Update Recovery** | **Implemented (`Blocked` for live device reboot cycle)** | `BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`, and `MY_PACKAGE_REPLACED` implemented with `AlwaysAliveHealthStore` gating and `BOOT_BLOCKED_BY_OS` diagnostics. Not exercised with a full physical reboot over ADB during this turn. |
| **`force-stop` vs. Supported Restart** | **Implemented (Contract Enforced)** | Room v13 + `AlwaysAliveHealthStore` persist preferences/logs across `am force-stop com.zarro.ame`. Android OS intentionally blocks services after owner `force-stop` until manual relaunch or supported `BOOT_COMPLETED` recovery; disk persistence is **not** falsely claimed as running background service continuity. |
| **8h / 24h / 72h Multi-Hour Battery Endurance** | **Blocked (Unelapsed Wall-Clock Duration)** | See [OMNIPRESENCE-ENDURANCE-REPORT.md](OMNIPRESENCE-ENDURANCE-REPORT.md): physical device was tested at `8%–11%` battery over ~30 minutes of active build/ADB runs; 8h/24h/72h continuous unplug windows were **not** executed. |
