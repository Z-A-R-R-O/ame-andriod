# AORA-000 Hardware & Android Capability Audit (Galaxy S24)

**Audit Device:** Samsung Galaxy S24 (`RZCX10CZKRZ`)  
**SoC / Board:** `ro.hardware = s5e9945`, `ro.board.platform = erd9945` (Exynos 2400)  
**OS Build:** Android 17 (SDK 37)  
**Application ID:** `com.zarro.ame`

## 1. Hardware-Assisted `SoundTrigger` DSP Audit

Inspection via ADB (`dumpsys soundtrigger` and `cmd role get-role-holders android.app.role.ASSISTANT`):
- Current system `ROLE_ASSISTANT` holder: `com.google.android.googlequicksearchbox` (holding privileged `ATTACH` / `LIST_MODULE` access).
- Android's `SoundTrigger` / `AlwaysOnHotwordDetector` hardware DSP path is restricted at the OS permission boundary to system-signed privileged binaries holding `android.permission.MANAGE_SOUND_TRIGGER` and `android.permission.CAPTURE_AUDIO_HOTWORD` (`signature|privileged`).
- **Architectural Determination:** As a third-party user-installed application without root or OEM signing keys, AME **cannot** and **will not attempt** to access hardware `SoundTrigger` DSP hotword offload. AME implements a transparent, compliant alternative: an isolated `:aora` `foregroundServiceType="microphone"` sentinel backed by an energy VAD pre-gate (`AoraEnergyVadGate`) and 3M Sherpa-ONNX transducer.

## 2. Runtime Permission & AppOps State

Inspected via `cmd appops get com.zarro.ame`:
- `RECORD_AUDIO: foreground` (enforced by Android runtime: background non-FGS starts cannot open microphone; microphone access requires a compliant active `foregroundServiceType="microphone"` started from a foreground context or user-approved Digital Assistant session).
- Lockscreen policy (`KeyguardManager.isKeyguardLocked`): verified on-device via `AoraHardwareCapabilityAudit` to block sensitive actions while locked.

## 3. Baseline Main Process Memory Footprint (Pre-AORA)

Measured via `adb shell dumpsys meminfo com.zarro.ame` after launching `MainActivity`:
- **TOTAL PSS:** `270,534 KB` (~`264.2 MB`)
- **Native Heap:** `61,960 KB`
- **Dalvik Heap:** `15,430 KB`
- **`.dex` mmap:** `91,901 KB`
- **EGL mtrack:** `20,277 KB`
- **GL mtrack:** `20,800 KB`

Because the full main intelligence process carries Compose/EGL/GL UI surfaces, Room, Hilt, LLM providers, and audio runtimes (~`264 MB`), isolating `AORA-001 ZERO` standby into a dedicated `:aora` OS process with a strict `OpenDroidApp.onCreate()` process guard eliminates UI, database, and model residency from wake standby.
