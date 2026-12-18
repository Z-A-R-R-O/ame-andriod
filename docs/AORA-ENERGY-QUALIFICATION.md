# AORA-001 & AORA-007 Energy, Memory & Endurance Qualification

**Device:** Samsung Galaxy S24 (`s5e9945`, Android 17 / SDK 37)  
**Artifact Evidence:** `C:\Ame\aora-evidence\aora_s24_qualification.txt`

## 1. Isolated `:aora` Sentinel Process Memory (`dumpsys` / `ActivityManager.getProcessMemoryInfo`)

Measured directly on Samsung Galaxy S24:
- **Pre-AORA Full App Baseline (`MainActivity` launched):** `270,534 KB` (`~264.2 MB`)
- **Active Test Harness Full App Process (`main_process_pss_mb`):** **`477.26 MB`**
- **Isolated `:aora` Sentinel Process (`AoraSentinelService`, `sentinel_aora_pss_mb`):** **`25.25 MB`** (first probe observed `22.45 MB`, re-verified at `25.25 MB`, **~94.7% PSS reduction** vs main process, well under the `50 MB` sentinel target).
- **`OpenDroidApp.onCreate()` Guard:** Skips Hilt singletons, Room database, preference migration, memory cleanup, and LLM monitor initialization inside `:aora`.

## 2. Acoustic VAD Standby Gate & Standby Privacy Accounting

- **Quiet Room KWS Skip Ratio (`AoraEnergyVadGate` + `LocalWakeWordDetector` on 120 quiet frames on S24):** **`100%` ONNX transducer skip (`vad_silence_skip_pct=100`)**. Only lightweight RMS + ring-buffer circular copies (`500 ms` volatile pre-gate) execute during silent room periods.
- **Persistent Disk Audio During Standby:** **`0 bytes`** (circular volatile arrays overwritten and explicitly zeroed on stop/consume).
- **Standby Network / Cloud Requests:** **`0`** (100% offline Sherpa-ONNX 3M KWS).
- **Long-Held Standby WakeLocks:** **`0`** acquired in `ZERO` standby (`AoraSentinelService` relies on standard compliant `microphone` FGS notification + Android `AudioRecord` blocking read).

## 3. Endurance Qualification Status (Strict Honest Separation)

Multi-hour wall-clock battery drain tests cannot run inside a bounded session and were **NOT fabricated**.

| Qualification Item | Status | Measured Telemetry / Next Action |
| :--- | :--- | :--- |
| Isolated `:aora` PSS vs Main Process | **VERIFIED** | `25.25 MB` vs `477.26 MB` on S24 |
| VAD Quiet-Room Inference Skip (`>= 95%`) | **VERIFIED** | `100%` skip on S24 quiet room sweep (`0` dropped speech onsets in unit test) |
| Simultaneous 6-Phrase & Zero Self-Echo (`>= 300` runs) | **VERIFIED** | `321` wake evaluations, `0` negative triggers, `0` echo triggers |
| Parallel IGNITION & `1,655` Host Unit Suite | **VERIFIED** | `1,655` passed, `0` failed (`1` Linux-specific skipped in baseline CI test) |
| 8-Hour Overnight Screen-Off Standby Drain Test | **PENDING / SCHEDULED** | Requires overnight owner session (`dumpsys batterystats`) |
| 24-Hour Normal Usage & 72-Hour Reliability Endurance | **PENDING / SCHEDULED** | Requires multi-day physical owner burn-in with Battery Optimization = Unrestricted |

### Reproducible ADB Protocol for 8h / 24h / 72h Endurance Measurement
```powershell
adb -s RZCX10CZKRZ shell dumpsys batterystats --reset
# Enable AORA Standby in AME Settings -> Voice -> AORA Always-On Wake (Screen-Off optional)
# Leave device unplugged overnight (8h) or across 24h/72h normal use, then collect:
adb -s RZCX10CZKRZ shell dumpsys batterystats com.zarro.ame > C:\Ame\aora-evidence\batterystats_aora.txt
adb -s RZCX10CZKRZ shell dumpsys meminfo com.zarro.ame:aora > C:\Ame\aora-evidence\meminfo_aora.txt
```
