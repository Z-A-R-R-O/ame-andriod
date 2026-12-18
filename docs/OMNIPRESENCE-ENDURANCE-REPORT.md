# AME — OMNIPRESENCE ENDURANCE REPORT

**Branch:** `feat/ame-003-lovq-aora`  
**Device Inspected:** Samsung Galaxy S24 (`SM-S921B`, `s5e9945`, Android 17 / SDK 37 preview)  
**Core Principle:** **ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 01. Multi-Hour Endurance Classification (Honest Reporting)

| Endurance Window | Classification | Reason / Observed State |
|---|---|---|
| **Short-Window Background & Dozing Hold (Verified)** | **Physically qualified (minutes-scale)** | Verified `com.zarro.ame:aora` holding `VOICE_RECOGNITION` FGS (`foregroundId=3001`, `silenced:false`) across minimized home screen, Settings foregrounding, airplane mode, Battery Saver (`low_power=1`), and physical `mWakefulness=Dozing` screen-off. |
| **8-Hour Continuous Always Alive Endurance** | **Blocked / Not executed** | Multi-hour wall-clock endurance test was not run within this engineering session (`batteryPct` during S24 testing was `8%–11%` and `battExempt=false`). |
| **24-Hour Continuous Always Alive Endurance** | **Blocked / Not executed** | Multi-day wall-clock endurance run not executed; cannot be extrapolated or simulated from short-window telemetry. |
| **72-Hour Continuous Always Alive Endurance** | **Blocked / Not executed** | Multi-day wall-clock endurance run not executed. |

---

## 02. Standby Resource Telemetry Measured on `SM-S921B`

### `:aora` Process Memory Footprint (`dumpsys meminfo com.zarro.ame:aora`)

- **Initial Instrumentation Startup PSS (`AoraS24InstrumentedTest`):** `59.38 MB`
- **Settled Live App Background Launch (`dumpsys meminfo com.zarro.ame:aora`, PID `15045`):**
  - **Total PSS:** `178,313 KB` (`174.1 MB`, matching `162.0 MB` observed in `AlwaysAliveS24QualificationTest` post-edit)
  - **Native Heap PSS:** `50,768 KB` (`Sherpa-ONNX` 3M KWS + `Silero VAD` native buffers; zero Gemma or OmniVoice weights loaded in `:aora`)
  - **Java Heap PSS:** `6,060 KB`
  - **Activities / Graphics:** `0` Activities, `0 KB` Graphics (`ViewRootImpl: 0`)
  - **Standby Heavy-Engine Check:** `!liteRt.isEngineResident()` verified (`Gemma 4 E2B` & `OmniVoice` remain unloaded until wake).

### CPU & Wake Pipeline Cost

- **AORA VAD Gating:** `100%` of quiet ambient frames (`<= threshold`) bypass ONNX execution (`vad_silence_skip_pct=100`).
- **KWS Frame Compute when Voiced:** `p50 = 0.165 ms`, `p95 = 14.130 ms` per `100 ms` frame on `SM-S921B` (`numThreads = 2`).
- **Power/Doze Policy Observation:** `isIgnoringBatteryOptimizations = false` on owner device at audit time. For genuine multi-day standby on Samsung One UI without sleeping-app throttling, owner must tap **Battery Exempt** inside **Settings -> Always Alive** before running real-world 8h/24h/72h unplugged measurements.

---

## 03. Recommended Unplugged Protocol for Owner 8h/24h/72h Sign-Off

1. Charge Galaxy S24 to `>= 90%`, open **Settings -> Always Alive**, grant **Battery Exempt** (`Unrestricted`) and **Assistant Role**, verify **Sentinel Active: YES** and **Microphone: Available**.
2. Disconnect USB cable and check battery percentage at `T+0h`, `T+8h`, `T+24h`, and `T+72h` alongside `Recoveries` / `Last Activation` inside **Settings -> Always Alive**.
3. Verify spoken `Ameila` / `Hey Ameila` / `Ame` / `Hey Ame` / `Amy` / `Hey Amy` response with screen off at each checkpoint.
