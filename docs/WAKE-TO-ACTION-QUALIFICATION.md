# WAKE-TO-ACTION QUALIFICATION
## REFLEX Fast Action Router, Installed App Disambiguation & Hardware Evidence

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Deterministic REFLEX Action Routing (`ReflexFastActionRouter.kt`)

Executes in `< 5 ms` inside `AgentLoop.processQueryLocked` prior to LLM intent classification:
- **Supported Immediate Routes:** `OPEN_APP`, `OPEN_BROWSER`, `WEB_SEARCH`, `STOP_SPEAKING`, `CANCEL_TASK`, `NEGATED_ABORT`, and `WAKE_ONLY`.
- **Installed App Resolution (`InstalledAppResolver.kt`):**
  - Explicit `<queries>` launcher intent + `VIEW https` visibility in `AndroidManifest.xml`.
  - Tier 1 exact package name match -> Tier 2 exact normalized label match -> Tier 3 token/prefix match -> Tier 4 bounded Levenshtein recovery (`<= 2` edits).
  - Unambiguously resolves `"WhatsApp"` -> `com.whatsapp` even when `"WhatsApp Business"` (`com.whatsapp.w4b`) is also installed on Galaxy S24.
  - Surfacing `DisambiguateApp` inside EDGE when multiple non-exact matches tie (e.g., `"Notes"` across `"Samsung Notes"` and `"Keep Notes"`).
  - Reports honest `"App '<name>' is not installed on this device"` (`AppNotInstalled`) instead of hallucinating success.
- **Hardened `OpenAppAction` (`SystemActions.kt`):** Wraps `context.startActivity` safely in error handling (no unhandled exceptions or fake delays) and reduces transition settle wait from `2000 ms` to `350 ms`.

## 2. Galaxy S24 (`SM-S921B`) Physical Verification Evidence

- **ADB Serial:** `RZCX10CZKRZ` (`SM-S921B`, Android API 36/17).
- **`FlowAsrAndWhatsAppS24Test` + `AlwaysAliveS24QualificationTest` (`OK (2 tests)`, `41.336 s`):**
  - `LAUNCHER_APPS=110 whatsapp=WhatsApp chrome=Chrome` discovered via `PackageManager`.
  - Verified `"Hey Ameila, open WhatsApp."` (`wakeTriggered=true`) -> `LaunchApp(com.whatsapp)`.
  - Verified `"Open Chrome... illa, WhatsApp open pannu"` -> `LaunchApp(com.whatsapp)`.
  - Verified `:aora` sentinel Process PSS `187.9 MB`, `kwsInitMs=1213-1527 ms`, `decodeAvgMs=65.7 ms`, `STAGE=VAD_ACTIVE rms=0.0101 peak=0.0385 floor=0.0012 gate=0.0020`, `posMatched=3/3`, `amyMatches=2/2`, `convFalseTriggers=0`.
- **Unit Regression Suite (`:app:testDebugUnitTest`):** `1,680` tests, `0` failures, `0` errors, `1` skipped (deferred Linux UI test).
- **Static Lint (`:app:lintDebug`):** `0` new lint errors.
- **Final APK Receipt (`app-debug.apk`):** `309,601,851` bytes, SHA-256 `457E6A8C258973A747D92ECD7F675551D91FA826EF38B6BD267316C3A0651EF8`.

## 3. Honest Status Classification

| Requirement | Status |
|---|---|
| `:aora` S24 AGC / VAD gate on real mic frames | Hardware-verified (`SM-S921B`) |
| Offline ASR benchmark across all 4 installed models | Hardware-verified (`SM-S921B`) |
| S24 `PackageManager` WhatsApp (`com.whatsapp`) vs `w4b` resolution | Hardware-verified (`SM-S921B`) |
| Always-Alive `:aora` 6-phrase wake + sentinel continuity | Hardware-verified (`SM-S921B`) |
| Full human room-speech `"Hey Ameila, open WhatsApp."` end-to-end UX | **Ready for owner live voice session** (automated harness cannot synthesize human room voice cleanly without owner speech) |
