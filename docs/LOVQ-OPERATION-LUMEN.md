# LOVQ OPERATION LUMEN
## Reactive Perimeter Lighting — Hardware Geometry & Event Integration Report

**ZARRO FIRST. ALWAYS. ZARRO FIRST.**

---

## 1. Visual Architecture Overhaul (`LumenRenderer.kt`)

Replaced the prior thick static gray double outline (`7–8 dp` outer band + `2 dp` inner frame) across system overlay (`AoraEdgeOverlayService`), in-app fallback overlay (`InAppEdgeOverlay`), and Edge Studio preview (`EdgeStudioSection`) with a single shared renderer:

- **Single Ultra-Thin Luminous Perimeter + Inward Diffused Glow:**
  - Single boundary clip (`Canvas.withClip(outerClipPath)`) guarantees glow diffuses strictly inward toward the display glass.
  - Gaussian inward bloom (`BlurMaskFilter(glowDepthPx, Blur.NORMAL)`) fades smoothly to zero with zero visible inner step or second solid outline.
  - Single `1.15 dp` (user-configurable `0.6–2.4 dp`) luminous core hairline traces the exact glass contour.
- **Exact Display Geometry (`LumenDisplayCorners`):**
  - Resolves real per-corner radii from API 31+ `WindowInsets.getRoundedCorner(...)` (`POSITION_TOP_LEFT`, `POSITION_TOP_RIGHT`, `POSITION_BOTTOM_RIGHT`, `POSITION_BOTTOM_LEFT`).
  - System overlay configured edge-to-edge with `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, and `fitInsetsTypes = 0` so gesture navigation bars, status bars, and punch-hole cutouts never clip or shrink perimeter illumination.
  - Verified on Galaxy S24 (`SM-S921B`): `LUMEN_S24_GEOMETRY w=1080 h=2340 corners=[108.0,108.0,108.0,108.0]`.

## 2. State-Driven Reactive Motion (`LumenRenderer.computeFrame`)

| State | Perimeter Behavior | Animation / Hardware Loop |
|---|---|---|
| `IDLE` / `READY` / `ECHO` | Fully invisible (`alpha = 0`) | **Zero Choreographer / GPU frames** |
| `WAKE_VERIFIED` | One crisp cinematic attack/decay flash (`650 ms`), triggered strictly on verified `WAKE_DETECTED` | Non-blocking; never delays mic capture |
| `LISTENING` | Real mic RMS × `audioSensitivity` + VAD boost, smooth attack/release envelope | Choreographer active during capture |
| `TRANSCRIBING` | Controlled low-intensity signal | Low-contrast pulse |
| `THINKING` | Traveling luminous arc seamlessly gliding around all 4 rounded corners (`PathMeasure`) | Continuous wrapped corner loop |
| `SPEAKING` | Synchronized directly to real `playbackRmsLevel` from ANGELIC II | Envelope-smoothed amplitude tracking |
| `WORKING` | Subtle slower low-intensity traveling segment (`DND` / Battery Saver suppressed) | Continuous wrapped loop |
| `LEARNING` | Calm 3.2 s meditative breathing pattern during genuine MENTOR sessions (`activeMentorSessions > 0`) | Sine-eased loop |
| `APPROVAL_REQUIRED` | Soft attention pulse paired with the live EDGE permission card | Smooth 1.5 s swell |
| `COMPLETE` | Single confirmation flash (`780 ms`) fading cleanly to invisible | Stops loop at completion |
| `ERROR` | Two restrained pulses fading to invisible (`920 ms`) | Stops loop at completion |
| `INTERRUPTED` | Rapid `280 ms` exponential decay canceling prior active glow | Stops loop at decay end |

## 3. Verification Summary

- **Unit Tests (`:app:testDebugUnitTest`):** `tests=1686, failures=0, errors=0, skipped=1` ([lumen-unit-summary.md](file:///C:/Ame/flow-evidence/lumen-unit-summary.md)), including [LumenRendererAndStateTest.kt](file:///C:/Ame/ame-andriod/upstream/opendroid/app/src/test/java/com/opendroid/ai/core/aora/LumenRendererAndStateTest.kt). *(1 skipped is the deferred G0 Linux UI test.)*
- **Lint (`:app:lintDebug`):** `0` new errors.
- **Galaxy S24 Instrumentation (`SM-S921B`):** `FlowAsrAndWhatsAppS24Test` + `AlwaysAliveS24QualificationTest` passed:
  - `LUMEN_S24_GEOMETRY w=1080 h=2340 corners=[108.0,108.0,108.0,108.0]`
  - `LUMEN_S24_OVERLAY_ARMED overlayPerm=true standbyActivity=IDLE`
  - `LUMEN_S24_SEQUENCE working=WORKING complete=COMPLETE settled=IDLE`
  - Live WindowManager flags verified via `dumpsys window windows`: single perimeter `TYPE_APPLICATION_OVERLAY` window (`(0,0)(fillxfill) layoutInDisplayCutoutMode=always fl=1000318`: `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`), zero duplicate perimeter overlays.
- **Installed Debug APK:** `309,601,851` bytes, SHA-256 `E7F417D2CFACFE55A5CF34C78E67E2442D77031B7812643D93F8B5B76BF88900`.
- **Owner Live Voice Session (`"Hey Ameila, open WhatsApp."`):** S24 standby armed and ready (`AoraEdgeOverlayService`, `AoraSentinelService`, `OpenDroidService` active); live human-voice room walkthrough pending owner test.
