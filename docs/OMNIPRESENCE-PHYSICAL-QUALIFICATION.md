# AME — OMNIPRESENCE PHYSICAL QUALIFICATION (AORA × DYNAMIC EDGE)

**Branch:** `feat/ame-003-lovq-aora`  
**Device Tested:** Samsung Galaxy S24 (`SM-S921B`, `RZCX10CZKRZ`, Android SDK 37 preview)

---

## 01. Integration & Runtime Continuity Honest Classification

| Capability | Classification | Observed Evidence / Honest Constraint |
|---|---|---|
| **Dynamic EDGE × EVOLUTION Wiring** | **Implemented** & **Physically qualified (In-App)** | `AoraExperienceController` collects `EvolutionEngine.edgeEvents` & `snapshot`, updating `AoraExperienceState` (`activeLearningLabel`, `activeLearningDetail`, `pendingClarificationCount`, `activeMentorSessions`), `InAppEdgeOverlay`, and `AoraEdgeOverlayService`. Verified live on S24 (`edgeLabel='Needs clarification'` / `'Unknown Procedure'`). |
| **External-App System Overlay (`SYSTEM_ALERT_WINDOW`)** | **Implemented** / **Owner Permission Required** | `AoraHardwareCapabilityAudit.canDrawOverlays` on S24 reports **`overlayPerm=false`**. Owner must explicitly grant *"Display over other apps"* for external-app floating EDGE interaction. |
| **Standby Process Isolation & Memory (`AORA ZERO`)** | **Physically qualified** | Isolated `com.zarro.ame:aora` process measured on S24 at **`191,909 KB` (`187.4 MB`) Total PSS** (`266,752 KB` RSS), separate from main app idle **`235,571 KB` (`230.0 MB`) Total PSS**; local Gemma/OmniVoice weights are released when entering `ZERO`. |
| **Background Execution / Battery Optimization / Role** | **Implemented** / **Owner Settings Required** | On S24 audit: `micPerm=true`, `battUnrestricted=false`, `assistantRole=false`, `soundTriggerPublic=false` (third-party Android apps cannot invoke privileged SoundTrigger DSP hotword APIs without `CAPTURE_AUDIO_HOTWORD`). |
| **`force-stop` vs. Supported Restart** | **Implemented (Contract Enforced)** | Room v13 + DataStore persist across `am force-stop com.zarro.ame`. Android OS intentionally terminates services on explicit owner `force-stop` until manual relaunch or supported `BOOT_COMPLETED` reboot recovery; disk persistence is **not** claimed as background service continuity after `force-stop`. |
| **Screen-Off Wake & 8h / 24h / 72h Battery Endurance** | **Blocked (Long-Duration Live Session Not Executed)** | Interactive live microphone wake recall/false-wake sweep (`screen-off` locked state) and real-time 8h / 24h / 72h battery drain runs were **not** executed during this engineering turn. Device was tested on USB power (`13% -> 17%`, `35.4°C–41.0°C`). |
