# PROJECT FLOW MASTERPLAN
## HEAR VII CRYSTAL × LINGUA ULTRA × AORA × EDGE LIVE

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

- **Repository:** `Z-A-R-R-O/ame-andriod`
- **Branch:** `feat/ame-003-lovq-aora`
- **Starting Checkpoint:** `5850bf6`
- **Application:** `AME` (`com.zarro.ame`, version `0.1.0`) · Personal identity: **Ameila** (`she/her`)
- **Target Hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400)

---

## 1. Mission & Owner Acceptance Target

Transform AME from separated wake-word, speech recognition, cognitive, and overlay subsystems into one seamless, hands-free, crystal-clear human-level interaction pipeline capable of handling:

> *"Hey Ameila, open WhatsApp."* — unlocked phone, main AME UI closed, Always-on standby enabled, no manual mic tap, no artificial pause between wake phrase and command.

## 2. End-to-End Architecture

```
Microphone (:aora AoraSentinelService)
  └─ AndroidWakeAudioSource (VOICE_RECOGNITION without double NS/AEC + adaptive noise-floor AGC)
  └─ AoraEnergyVadGate (floorRms 0.0004..0.006, 600ms pre-gate ring)
  └─ LocalWakeWordDetector (1.4s live pre-roll transfer, synchronous AudioRecord release before IPC)
        │
        ▼ (ACTION_SENTINEL_WAKE + float[] tail via AoraProcessBridge)
Main Process (:app OpenDroidService — zero audible ack beep over user speech)
  └─ AudioSessionCoordinator.notifyExternalSentinelWake(...)
  └─ AoraExperienceController (auto-expands EDGE panel open = true, panelExpanded = true)
  └─ HEAR VII CRYSTAL (LocalWhisperSpeechProvider / Sherpa-ONNX / Omnilingual 300M / Zipformer)
  └─ LINGUA ULTRA (FlowUnderstandingAndLinguaEngine: 5-part understanding, wake stripping, Tamil/Tanglish, negation & self-corrections)
        │
        ▼
AgentLoop + REFLEX Fast Action Router (< 5 ms deterministic bypass before LLM)
  ├─ STOP_SPEAKING / CANCEL_TASK / NEGATED_ABORT / WAKE_ONLY
  ├─ InstalledAppResolver (exact label/package priority -> com.whatsapp vs com.whatsapp.w4b + ambiguity detection)
  └─ Scoped Permission Gate:
       ├─ Authorized -> OpenAppAction / OpenBrowserAction / WebSearchAction + verified English outcome + ANGELIC speech
       └─ Confirmation needed -> AgentState.PlanProposed -> EDGE Inline Permission Card (Allow / Remember / Deny / Disambiguate)
```

## 3. Delivery Documents

- [HEAR-VII-CRYSTAL-REPORT.md](HEAR-VII-CRYSTAL-REPORT.md)
- [LINGUA-ULTRA-QUALIFICATION.md](LINGUA-ULTRA-QUALIFICATION.md)
- [WISPR-FLOW-ARCHITECTURE-RESEARCH.md](WISPR-FLOW-ARCHITECTURE-RESEARCH.md)
- [EDGE-LIVE-IMPLEMENTATION.md](EDGE-LIVE-IMPLEMENTATION.md)
- [WAKE-TO-ACTION-QUALIFICATION.md](WAKE-TO-ACTION-QUALIFICATION.md)
- [ACTION-PERMISSION-SECURITY.md](ACTION-PERMISSION-SECURITY.md)

## 4. Verification Summary

- **Unit Tests (`:app:testDebugUnitTest`):** `1,680` tests completed, `0` failures, `0` errors, `1` skipped (deferred Linux UI test).
- **Static Analysis (`:app:lintDebug`):** `0` new lint errors.
- **Galaxy S24 Instrumentation (`SM-S921B`):** `FlowAsrAndWhatsAppS24Test` and `AlwaysAliveS24QualificationTest` passed (`OK (2 tests)`).
- **Final Installed Debug APK:** `app-debug.apk`, `309,601,851` bytes, SHA-256 `457E6A8C258973A747D92ECD7F675551D91FA826EF38B6BD267316C3A0651EF8`.
- **Owner Live Room-Speech Session:** Ready on Galaxy S24 (`SM-S921B`) with `Always Alive`, `OVERLAY`, `RECORD_AUDIO`, and battery exemption active; final live acoustic confirmation awaits an owner-operated voice session.
