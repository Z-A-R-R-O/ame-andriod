# AME-003 — PROJECT AORA Masterplan
**Always On Reactive Agent · Personal Architecture & Qualification Plan**

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

- **Starting Baseline:** HEARTBEAT ULTRA (`0f56db08c45816b37067383bcbaf811fff1c599a`, tag `aora-pre-checkpoint`)
- **Branch:** `feat/ame-003-aora`
- **Target Device:** Samsung Galaxy S24 (Exynos 2400 `s5e9945`, Android 17 / SDK 37)
- **Product:** AME (`com.zarro.ame`) · **Persona:** Ameila (`She/her`)

## Phase Structure

| Milestone | Codename | Scope | Verification Criteria |
| :--- | :--- | :--- | :--- |
| `AORA-000` | Foundation Audit | Inspect Android `SoundTrigger`, `ROLE_ASSISTANT`, AppOps, FGS rules, and baseline `meminfo` on S24. | Document hardware/OEM boundaries with zero hidden-API bypasses. |
| `AORA-001` | ZERO | Ultra-low-power `:aora` sentinel process (`microphone` FGS, no Hilt/Room/LLM/TTS/UI) + `AoraEnergyVadGate`. | Silence frame skip ratio, isolated `:aora` PSS vs main process PSS. |
| `AORA-002` | SIGNAL | Simultaneous 6-phrase catalog (`Hey Ameila`, `Hey Ameilaa`, `Ameila`, `Ameilaa`, `Hey Ame`, `Ame`), strict short-phrase gating, output echo block. | `>= 300` wake trials on S24 + 0 false triggers on negatives & ANGELIC self-playback. |
| `AORA-003` | IGNITION | Parallel `speechEngine.prewarm()` + `ttsEngine.warmUp()`, 300 ms (`4800` sample) wake-tail handoff, continuing speech bypass of wake greeting. | Parallel readiness timing + unbroken `"Hey Ameila, what's my schedule?"` continuity. |
| `AORA-004` | OMNIPRESENT | Public `VoiceInteractionService` (`ROLE_ASSISTANT`), Keyguard sensitive-action lock guard, compliant `BootReceiver`. | Default assistant UI behavior & locked-state protection verified. |
| `AORA-005` | ECHO | Deterministic 10-state `AoraState` lifecycle (`DISABLED`, `ZERO`, `VERIFYING`, `IGNITION`, `LISTENING`, `THINKING`, `SPEAKING`, `ECHO`, `SUSPENDED`, `RECOVERING`) + thermal/RAM/battery adaptive window. | Unit state-machine tests for every canonical & recovery edge. |
| `AORA-006` | PHANTOM | Minimal monochrome Settings controls, live telemetry pills (state, VAD skip %, `:aora` PSS, last trigger), Temp Suspend, Immediate Mic Off. No permanent floating overlay. | Compose compile + lint + live settings persistence. |
| `AORA-007` | ETERNAL | Host unit suite, S24 physical wake/negative/IGNITION/`:aora` PSS benchmarks, source integrity, portable Git bundle, honest separation of multi-hour battery runs (`PENDING`). | Complete evidence archive under `C:\Ame\aora-evidence\`. |

## Privacy & Autonomy Boundaries
1. **Zero Persistent Standby Recording:** PCM audio remains inside volatile fixed-capacity ring buffers (`16,000` samples max in detector, `500 ms` VAD pre-gate) and is zeroed on wake consumption or stop.
2. **Zero Standby Cloud Calls:** Standby KWS runs exclusively offline via Sherpa-ONNX 3M transducer; zero network calls occur during `ZERO`.
3. **Zero Hidden API / Root / Accessibility Abuse:** Only documented public Android SDK APIs (`AudioRecord`, `ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE`, `VoiceInteractionService`, `RoleManager.ROLE_ASSISTANT`, `KeyguardManager`) are used.
4. **Lock-Screen Integrity:** Optional screen-off standby never unlocks the device and blocks sensitive assistant actions whenever `KeyguardManager.isKeyguardLocked` is true.
