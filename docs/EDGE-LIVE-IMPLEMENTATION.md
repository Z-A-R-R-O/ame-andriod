# EDGE LIVE IMPLEMENTATION
## Global LOVQ Monochrome Panel, Live Streaming, Clause Sync & Native Settings Navigation

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Adaptive Panel & LOVQ Aesthetic (`AoraEdgeOverlayService.kt`)

Upgraded from a static `132 dp` status box to an interactive floating assistant companion:
- **Adaptive Dimensions:** `268 dp` expanded (`minHeight 280 dp`), `240 dp` compact (`24 dp` corner radius, matte charcoal `#0D0E10` fill, `#33363E` hairline border) with `280 ms` decelerate edge slide-in animation.
- **Header Controls:** `Ame.` monochrome title, live understanding stage badge (`HEARD AMEILA`, `LISTENING...`, `UNDERSTANDING...`, `PERMISSION REQUESTED`, `SPEAKING`, `READY`), **Settings gear (`⚙`)**, **Compact/Expanded toggle (`⤡`/`⤢`)**, and **Minimize (`×`)**.
- **Mascot & ECHO Waveform:** Retains `EdgeMascotPortraitView` (LOVQ + IRIS eyes) and `EdgeWaveView` audio pulse above collapsible task summary, owner transcript pill, and action status line.
- **Controls Dock:** Dual monochrome pill controls (`◉ Speak` / `◉ Listening` / `◉ Interrupt`, and `□ Stop`) wired directly to `AoraExperienceController`.

## 2. Genuine Clause-Synced Text Highlight (Zero Fabricated Word Timers)

- Added `setOnClauseAudioStartListener` on `KokoroStreamSession` across `OmniVoiceTtsEngine`, `MediaPipeKokoroTtsEngine`, and `SherpaKokoroTtsEngine`, plus `UtteranceProgressListener.onStart` mapping for Android clause TTS in `TextToSpeechEngine`.
- Callbacks fire **only when PCM frames for that clause are written to `AudioTrack` after playback starts**, updating `VoicePlaybackStatus.activeClauseText` and `completedSpokenCharCount` inside `AudioSessionCoordinator`.
- `AoraExperienceController` maps real clause progress onto `streamingResponseText` (`spokenCharEndIndex`), which `AoraEdgeOverlayService` renders as bright white already-spoken text over muted upcoming text inside a scrollable response container.

## 3. Global Overlay Settings Navigation (`AoraOverlayNavigationBridge.kt`)

- Clicking the EDGE **`⚙` Settings** button minimizes the panel, posts `AoraOverlayNavigationBridge.requestSettings("EDGE")`, and launches `MainActivity` (`EXTRA_EDGE_DESTINATION = "settings"`, `onNewIntent`).
- `MainDashboard` in `Navigation.kt` observes `AoraOverlayNavigationBridge.pendingTarget` and switches straight to `Screen.Settings` -> `SettingsCategory.EDGE`, resolving the previously unnavigable Settings icon.
