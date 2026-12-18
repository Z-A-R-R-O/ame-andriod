# LOVQ × AORA — MONO 08, Operation IRIS & Complete EDGE Panel Report

**Status:** Physical Galaxy S24 hardware-verified engineering release candidate (`feat/ame-003-lovq-aora`), pending owner UI/eye acceptance review and extended endurance runs.

## 1. Scope Delivered

Per owner directives:
1. **UI Baseline Preserved (`MONO 08`):** Reverted all `MONO PURE` UI/theme/font changes back to `lovq-aora-v1` (`4bae2a1`) while keeping only targeted eye and EDGE panel enhancements.
2. **Operation IRIS (Eye Correction & Hardware Compose Fix):**
   - **Root cause of broken left eyeball (`02_voice_sheet` defect):**
     1. `LovqCanvasPainter` previously reused a single `eyeBuffer` (`maskBuffer`, `browBuffer`) across `drawEye(isLeft = true)` and `drawEye(isLeft = false)` inside the same Jetpack Compose `Canvas` (`RecordingCanvas`) frame. Android's HWUI deferred display-list rasterizer read the already-overwritten right-eye buffer (`mask-r` + `iris-r`) when drawing the left eye socket (`x = 220`), producing a ghost/split double eyeball on the left side.
     2. `repairGazeMaskNotches()` in `LovqAssetStore` only bridged horizontal interior gaps up to alpha `220`, leaving an `86%` bleed-through and an open left-edge notch on `gaze-mask-l`.
     3. Upper-diagonal excursion (`8.6 px`) reached tight eyelash contour edges (`mask-l`/`mask-r` at `y = 42..48`).
   - **Fixes implemented:**
     - Dedicated per-eye and per-brow bitmaps/canvases (`eyeBufferL/R`, `maskBufferL/R`, `browBufferL/R`) in `LovqFaceCanvas.kt`.
     - Upgraded `repairGazeMaskNotches()` in `LovqAssetStore.kt` to fill horizontal spans (`first+1..last-1`) and vertical cleft gaps (`gap 2..14 px`) to full opaque alpha (`255`) while keeping closed-lid frames `k = 0..3` at `0`.
     - Pre-baked `monochromeStrength` saturation cache across portrait, eye frames, irises, lashes, and brows (`7.53 ms` p50 / `7.95 ms` p95 on Galaxy S24), sub-frame `gaze-mask` interpolation, zero iris rendering for `open <= 0.16f`, and calibrated excursion (`5.8f / 6.2f` horizontal, `4.5f` vertical).
3. **Complete Workable EDGE Panel + Advanced Position Editing + Direct Settings Category:**
   - Promoted **`EDGE`** (`SettingsCategory.EDGE`) directly to the top-level Settings list (`SettingsScreen.kt`), opening straight into the expanded `EdgeStudioSection` (`initialExpanded = true`).
   - Added persistent horizontal & vertical positioning to `AoraEdgeConfig` (`AoraModelsAndState.kt`): `verticalBiasPct` (`10..85%`), `handleHorizontalInsetDp` (`0..24 dp`), `panelHorizontalOffsetDp` (`0..140 dp`), `panelVerticalOffsetDp` (`-160..+160 dp`), plus `withResetPosition()`.
   - Added **Position Edit Mode (Drag Preview)** (`EdgeStudioSection.kt`) allowing 2D direct drag of the handle and expanded panel inside the dummy phone preview, quick alignment presets (`Upper 22%`, `Center 45%`, `Lower 68%`, `Reset Pos`), four fine position sliders, and a direct `"Open Live In-App/Global EDGE Panel"` button.
   - Added `InAppEdgeOverlay` (`EdgeStudioSection.kt` + `Navigation.kt`) mirroring `AoraEdgeOverlayService` 1:1 when `SYSTEM_ALERT_WINDOW` is not yet granted, yielding automatically once global overlay permission is granted.
   - Upgraded `AoraEdgeOverlayService.kt` with `280 ms` slide/fade expansion, bottom portrait gradient fade, `60 FPS` activity-gated `EdgeWaveView`, soft silver halo inner bloom (`EdgePerimeterView`), `systemGestureExclusion` / `systemGestureExclusionRects` to avoid Android edge-back conflicts, and automatic `MainActivity` / `Settings` on-resume service synchronization.

## 2. Host & Galaxy S24 Verification Results

| Check | Target | Measured Result |
| --- | --- | --- |
| Unit test suite | `:app:testDebugUnitTest` (`summarize-junit.py`) | `tests=1660, failures=0, errors=0, skipped=1` |
| Android Lint | `:app:lintDebug` | `0` new issues (`Lint found no new issues`) |
| S24 Instrumented Qualification | `LovqAoraS24InstrumentedTest`, `AoraS24InstrumentedTest` (`RZCX10CZKRZ`, SDK 37, `s5e9945`) | `OK (3 tests)` in `34.368 s` |
| LOVQ Canvas Pacing on S24 | `lovq_aora_s24_qualification.txt` | `assets_decode=309 ms`, `p50=7.53 ms`, `p95=7.95 ms`, `phrase_end_to_detect=21 ms`, `preroll=4800` samples (`rms=0.0361`), `lip_sync_step=0 ms` |
| Closed-lid IRIS Leak Guard | `qualifyIrisGazeAlignmentAndBlinkOnS24` | `0` cyan/blue iris leak pixels on `iris_s24_closed.png` |
| AORA Wake & Isolation on S24 | `aora_s24_qualification.txt` | `positive=275/321`, `recorded=41/45`, `negative_false=0`, `self_echo_false=0`, `vad_silence_skip=100%`, `kws_p50=0.151 ms`, `kws_p95=12.994 ms`, `sentinel_aora_pss=41.26 MB`, `main_process_pss=489.21 MB` |
| S24 Cold Start | `am start -W` | `956 ms` (`TotalTime`) |
| Live S24 UI & Edge Panel Checks | Visual `screencap` inspection | Verified Home (`01_home_clean.png`), right-edge inward swipe expanding live Edge Panel (`02_edge_open_swipe.png`), clean left/right irises across neutral & gaze captures, top-level Settings `EDGE` entry (`04_settings_root.png`), and `Position Edit Mode` + vertical/horizontal sliders (`05_settings_edge_studio.png`, `06_settings_edge_position_sliders.png`) |

## 3. Build & Receipt Artifacts (`C:\Ame\mono08-iris-edge-evidence\`)

- Debug APK: `receipts\ame-mono08-iris-edge-debug.apk` (`229,862,995` bytes, `SHA256=0C833A252943BB5D115E2CDAB18D13AF90D50FAD5DDD6ACB429658E8FA485643`)
- Instrumented Test APK: `receipts\ame-mono08-iris-edge-debug-androidTest.apk` (`2,621,566` bytes, `SHA256=9E7665A2C2D49C97C468EB52867DDC7C099318FD4D889F1184B607A149DF4D69`)

## 4. Deferred / Owner Review Items

- Extended `8h / 24h / 72h` battery & standby endurance runs remain `PENDING / SCHEDULED` for owner-operated sessions.
- Physical `SYSTEM_ALERT_WINDOW` ("Appear on top") overlay permission remains owner-controlled (`Default mode: default`) and was not forced via ADB; global overlay over external apps activates automatically once permitted in Settings -> `EDGE` -> `Authorize System Overlay`.
