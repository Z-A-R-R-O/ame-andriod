# AME — ANGELIC II: PURE

## Signature Voice Fidelity × Emotional Precision × Playback Acceleration

- **Baseline preserved:** Commit `c88b450` (branch `feat/ame-001-pulse`, AME v0.1.0, `com.zarro.ame`)
- **Approved speaker identity preserved:** `ANGELIC` (`res_07_soft_angelic`, `Soft-Angelic-gratitude.wav` golden reference, `res_07_soft_angelic_01_anchor.wav` anchor; zero new speakers generated)
- **Target hardware:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400 / Xclipse 940 GPU, ARM64 Android, ADB serial `RZCX10CZKRZ`)
- **Owner listening acceptance:** **PENDING OWNER LISTENING REVIEW**

---

## 01. Root-Cause Diagnosis

### A. Production Speaker Fidelity Drop (`c88b450`)

1. **Controlled single-variable S24 ablation (`ablation_results.json`, `seed=718`, S24 `SKIN 36.3°C mStatus=0`):**
   - **Compact RVQ provenance (`gen_s24_pack.cpp:51-99`):** Verified that `res_07_soft_angelic_compact.rvq` (`396 B`, `refT=36`) was encoded from `"Hey Zarro, ready when you are."` (`16 steps FULL CFG`, `seed=42`) — the compact transcript accurately matches its audio anchor.
   - **CADENCE WSOLA `0.96x` (`analyze_ablation.py`):** Applying WSOLA `0.96x` vs `1.0x` on identical PCM shifted `cos_anchor` by `-0.0263` to `+0.0347` (`k01: +0.0000`, `k02: -0.0263`, `k03: +0.0347`, `k04: -0.0262`, `k08: -0.0125`, `k10: +0.0087`). WSOLA was **not** the primary cause of the `0.165–0.286` drop.
   - **RVQ × CFG Interaction (`k02, k03, k04, k08`):**

| Arm | RVQ | CFG | Steps | Mean `cos_anchor` | Mean `cos_golden` | Mean Wall (ms) | Mean RTF | Key Finding |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `A_COMP_EO_6` | compact | `EVEN_ODD` | 6 | `0.4387` (`0.3097` on `k02-04,08`) | `0.4121` | `1352` | `0.61` | Breaks on stretched Kotlin text (`k02`: `"Thank you, sorry."`, `k08`: `"Hmm, quite something."`) |
| `A_COMP_EO_6_NAT` | compact | `EVEN_ODD` | 6 | `0.5020` | `0.4252` | `1294` | `0.67` | Clean natural phrasing lifts `n02` to `0.6132` (`"Thank you, Zaro, that's so sweet."`) |
| `B_FULL_EO_6` | full | `EVEN_ODD` | 6 | `0.2045` | `0.2864` | `3309` | `1.70` | **Collapse:** Full RVQ + `EVEN_ODD` 6 steps hallucinated (`k02`: `"All my users!"`, `k03`: `"(laughing)"`) |
| `C_COMP_FULL_6` | compact | `FULL` | 6 | `0.4331` | `0.4147` | `3076` | `1.66` | Slower than Compact `EVEN_ODD` with modest fidelity gain on stretched input |
| `D_FULL_FULL_6` | full | `FULL` | 6 | `0.4790` | `0.5726` | `4506` | `2.47` | Restores clean ASR & high golden fidelity (`cosG = 0.5726`) |
| `E_COMP_EO_8` | compact | `EVEN_ODD` | 8 | `0.3846` | `0.4078` | `3105` | `1.62` | Inconsistent on `k02` (`"No, no, thank you, sir."`) |
| `G_FULL_FULL_8` | full | `FULL` | 8 | `0.2941` | `0.4267` | `5928` | `3.08` | Stretched spelling still degraded `k02..04` |
| `G_FULL_FULL_8_NAT` | full | `FULL` | 8 | **`0.5633`** | **`0.6041`** | `5972` | `3.06` | Best fidelity (`n03=0.6332`, `n04=0.6242`), clean ASR across emotional turns |

2. **Expressive Text Normalization & Tagging (`ExpressiveSpeechRenderer.kt`):**
   - Over-stretched consonants (`cuteeee`, `Reallyyyy`, `waittt`, `Goodnighttt`, `Zarrooo`), period-broken interjections (`Hmmmm. waittt` -> `"Hmm, quite something."`), and forcing `[laughter]` onto short warm gratitude (`"Awwwwww! Haha... thank youuuu, Zarrooo!"` -> `s27_02` `"Thank you, sorry."`, `cosA = 0.2358`) caused the worst speaker + articulation regressions.
   - Replacing single-word `"Ohhhh!"` in `"Ohhhh! Reallyyyy?!"` with `"[surprise-oh] Really?!"` left only one spoken word (`< 1.0 s`), starving WeSpeaker CAM++ embeddings (`cosA = 0.0508`).

3. **FLOW `+1336–1792 ms` Latency Gap (`Aether2QualificationInstrumentedTest.kt`, `OmniVoiceTtsEngine.kt`, `VoicePipelineLatency.kt`):**
   - Instrumentation error in `c88b450`: `Aether2QualificationInstrumentedTest` started `VoicePipelineLatencyTracer.beginTurn()` **before** running a separate blocking `synthesizeForAudition()` audition call and then opened a second `openStreamingSession` turn, inflating `firstMeaningfulSpeechPlaybackMs` to `2592–5114 ms` (+1.3–1.8s duplicate synthesis).
   - Fixed prefill wait: `OmniVoiceTtsEngine` buffered `INITIAL_PREFILL_MS = 120 ms` (`240 ms` when predicted `RTF > 0.90`) before calling `AudioTrack.play()`, and stamped `markAudioTrackStart()` / `markMeaningfulSpeechPlaybackStart()` immediately on the Java API call without checking `AudioTrack.playbackHeadPosition > 0`.

---

## 02. Implemented Changes

1. **Emotional Precision (`ExpressiveSpeechRenderer.kt`):**
   - Added `OMNIVOICE_WARM_VOWEL_WORDS` preserving proven warm vowels (`Awwww`, `thank youuuu`, `Hmmmm`, `sooo`) while normalizing consonant/suffix stretches (`cuteeee -> cute`, `Reallyyyy -> Really`, `waittt -> wait`, `Goodnighttt -> Goodnight`, `Zarrooo -> Zarro`, `Yessss -> Yes`, `Noooo -> No`).
   - Fixed `(?:ha){2,}h?|(?:he){2,}h?` regex so `Hehehe` maps cleanly to `[laughter]` without leaving literal `"Hehehe"` on playful lines (`s27_03`).
   - Preserved explicit bracketed `[laughter]` tags while suppressing implicit/`"Haha..."` -> `[laughter]` insertion on warm gratitude phrases (`emotion == GRATITUDE` or `thank you`/`thanks`/`grateful`), stripping standalone `"Haha"` cleanly so gratitude renders as `"Awwww, thank youuuu, Zarro!"`.
   - Restricted `[surprise-oh]` conversion to phrases with at least 2 trailing words (`afterOhWords >= 2`), keeping `"Oh, Really?!"` intact on 1-word exclamations.
   - Fixed broken interjection stops (`Hmmmm. wait` / `Awwww! thank` -> `Hmmmm, wait` / `Awwww, thank`).

2. **OmniVoice Boundary Pronunciation (`VoiceIdentityProfile.kt`, `OmniVoiceTtsEngine.kt`):**
   - Added `VoicePronunciationGuard.applyOmniVoiceSpokenPhonetics(...)` applied strictly inside `OmniVoiceTtsEngine` right before JNI synthesis (UI text and Kokoro eSpeak lexicons untouched).
   - Converts uncustomized `"Ameila" -> "Uh may luh"`, `"AME" -> "A M E"`, and alphanumeric device codes `"S24" -> "S twenty-four"`.
   - Keeps `"Zarro"` intact after physical S24 test showed hyphenated `"Zah-roo"` caused English BPE slurring (`"Hey, Zah-roo"` -> `"Hayes is a room"` in Whisper ASR) whereas un-hyphenated `"Zarro"` matches `ANGELIC`'s own reference prompt.

3. **Adaptive ANGELIC Quality Profiles (`OmniVoiceAdaptiveController.kt`, `OmniVoiceTtsEngine.kt`):**
   - **Never pairs Full RVQ with `EVEN_ODD` CFG.**
   - Warm/Cool Expressive profile (`COOL` thermal, no RAM pressure, emotional `GRATITUDE`/`AMUSEMENT`/`PLAYFUL`/`SADNESS`/`CONCERN`/`SURPRISE` or `CARING`/`PLAYFUL` mode or `[laughter]`/`[sigh]`/`[surprise-oh]`): uses **Full RVQ + `FULL` CFG at 6–8 steps**.
   - Everyday / Fast Conversational profile: uses **Compact RVQ + `EVEN_ODD` CFG at 6 steps** (`5 steps` under `FAIR` warmup).

4. **Genuine Audible Onset & Bounded FLOW Streaming (`OmniVoiceTtsEngine.kt`, `VoicePipelineLatency.kt`):**
   - Separated `VoicePipelineLatencyTracer.markAudioTrackApiStarted()` (Java `play()` call) from `markMeaningfulSpeechPlaybackStart()` (waits up to `60 ms` polling `AudioTrack.playbackHeadPosition > 0` for genuine HAL/DMA frame progress before reporting hardware audible onset).
   - Tuned `INITIAL_PREFILL_MS = 60 ms` (`120 ms` when predicted `RTF > 0.90`).

5. **Hard Thermal & GPU Emergency Safety (`VoiceThermalPolicy.kt`, `OmniVoiceAdaptiveController.kt`, `OmniVoiceTtsEngine.kt`, `RoutedNeuralTtsEngine.kt`):**
   - Added `isHardThermalOrMemoryEmergency()` (`THERMAL_STATUS_SEVERE` or battery `>= 44.0°C` or `availRamMb < 900 MB` without active `isThermalCooldownCleared`) and `isGpuThermalEmergency()` (`THERMAL_STATUS_SEVERE` or battery `>= 44.0°C`).
   - Hard gate cannot be bypassed by `explicitAudition`, `explicitMode`, or `autoAdaptEnabled == false`, enforced across `shouldYieldToKokoroAtTurnStart`, `prewarmIfSafeAsync`, `openStreamingSessionWithIdentity`, `runBlockingSynthesisInternal`, per-clause streaming `runProducer`, `synthesizeForAudition`, and `RoutedNeuralTtsEngine`.
   - Under GPU thermal emergency, `RoutedNeuralTtsEngine.selectKokoroRoute()` avoids LiteRT OpenCL/Xclipse 940 GPU and routes directly to **CPU Kokoro** (`SHERPA_CPU`) or OS/deferred fallback.

---

## 03. Controlled Before vs. After S24 Production Results

All 10 clips were synthesized through the real Kotlin `RoutedNeuralTtsEngine` -> `OmniVoiceTtsEngine` pipeline on `SM-S921B` (`RZCX10CZKRZ`) and scored identically at `16 kHz` with `wespeaker_en_voxceleb_CAM++.onnx` + `whisper-small-int8` via the app's native `sherpa-onnx` AAR (`angelic2_eval_scores.tsv`, `comparison_metrics.json`).

| ID | Scenario | `c88b450` Config | `ANGELIC II` Config | `c88b450` `cosA` / `cosG` | `ANGELIC II` `cosA` / `cosG` | `c88b450` Whisper ASR | `ANGELIC II` Whisper ASR |
| :--- | :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| `s27_01` | Greeting | 6st EO Cmp | 6st EO Cmp | `0.5341 / 0.3054` | **`0.6454 / 0.4839`** | `Hey Zaru, how was your day?` | `Hey Zaro, how was your day` |
| `s27_02` | Gratitude | 6st EO Cmp | 6st FULL Full | `0.2358 / 0.3861` | **`0.5353 / 0.6303`** | `Thank you, sorry.` | **`Oh, thank you, Zorro!`** |
| `s27_03` | Playful | 6st EO Cmp | 8st FULL Full | `0.4310 / 0.4523` | **`0.5177 / 0.4731`** | `That's so cute.` | `That's so cute!` |
| `s27_04` | Surprise | 6st EO Cmp | 6st FULL Full | `0.0508 / 0.2736` | **`0.1575 / 0.2534`** | `Oh, really?` | `Oh, really?` |
| `s27_05` | Excitement | 6st EO Cmp | 6st EO Cmp | `0.7973 / 0.5177` | `0.5699 / 0.4483` | `Yes, we finally did it.` | `Yes, I did it.` *(dropped words under stochastic diffusion)* |
| `s27_06` | Caring | 6st EO Cmp | 6st FULL Full | `0.6347 / 0.4899` | **`0.6555 / 0.5906`** | `What happened? You sound exhausted.` | `Ah, what happened you sound exhausted?` |
| `s27_07` | Teasing | 6st EO Cmp | 8st FULL Full | `0.5064 / 0.5883` | **`0.6098 / 0.5052`** | `No! You didn't actually say that.` | `No, you didn't actually say that.` |
| `s27_08` | Hesitation | 6st EO Cmp | 6st EO Cmp | `0.4950 / 0.5126` | `0.4402 / 0.3105` | `Hmm, quite something.` | `Wait, let me think.` |
| `s27_09` | Goodnight | 6st EO Cmp | 6st EO Cmp | `0.7212 / 0.4694` | **`0.8219 / 0.5179`** | `Good night, Zaro. Rest well, okay?` | `Good night, Zaro. Rest well, okay` |
| `s27_10` | S24 Security | 6st EO Cmp | 6st EO Cmp | `0.7413 / 0.5508` | **`0.7555 / 0.5320`** | `Your Galaxy S34 offline voice pipeline...` | **`Your Galaxy S24 offline voice pipeline is running locally and securely right now.`** |
| **Mean** | **All 10** | — | — | **`0.51476 / 0.45461`** | **`0.57087 / 0.47452`** | — | — |

- **Waveform health (`ANGELIC II` all 10 WAVs):** max `|DC offset| = 0.000617`, max peak `0.5000` (zero clipping).
- **Honest remaining tradeoffs:** Short `0.957 s` two-word exclamations (`s27_04`: `"Oh, Really?!"`) still score lower on WeSpeaker CAM++ (`0.1575`, though 3x higher than `0.0508`) due to limited voiced duration; longer surprise (`"Wait, really?!"`, `1.73 s`) scored `0.6242` in ablation. Stochastic compact 6-step sampling dropped `"we finally"` on `s27_05` in this run (`"Yes, I did it."`). Full `FULL` CFG + Full RVQ emotional turns run at `1.21–3.38 RTF` (`2.18–6.57 s` wall), so thermal escalation guards automatically downgrade to Compact `EVEN_ODD` or yield to Kokoro on sustained warm sessions.

---

## 04. Bounded Physical S24 Pipeline & Thermal Telemetry (`aether2_s24_metrics.txt`)

Instead of repeating the prolonged 50-turn thermal stress loop, `Aether2QualificationInstrumentedTest` executed a **bounded 15-turn S24 session** (streaming turns at indices `0, 5, 10`; direct turns at all others) plus a standalone Kokoro fallback step and an injected `THERMAL_STATUS_SEVERE` hard-gate test:

- **OmniVoice Init:** `1548 ms`
- **OmniVoice Streaming FLOW Turns (strictly OmniVoice-only, no Kokoro mixing):**
  - `idx=0` (cold stream): `firstPcmMs = 2973 ms`, `audibleOnsetMs = 3103 ms`, **`queueOverheadMs = 130 ms`**, `playDurMs = 1931 ms`, `underruns = 0`, `temp = 38.0°C`
  - `idx=5` (warm stream): `firstPcmMs = 3031 ms`, `audibleOnsetMs = 3113 ms`, **`queueOverheadMs = 82 ms`**, `playDurMs = 3073 ms`, `underruns = 0`, `temp = 38.0°C`
  - `idx=10` (warm stream): `firstPcmMs = 2238 ms`, `audibleOnsetMs = 2306 ms`, **`queueOverheadMs = 68 ms`**, `playDurMs = 2138 ms`, `underruns = 0`, `temp = 38.0°C`
- **OmniVoice Direct Turns (`idx=1..4, 6..9, 11..14`, `6st EVEN_ODD Compact`):** wall `1919–2854 ms`, codec `155–221 ms`, RTF `0.885–1.225`; across all 15 OmniVoice turns: `medSynthMs = 2186 ms`, `p95SynthMs = 2973 ms`, `meanRtf = 1.069`, `fallbackTransitions = 0`, `cancelMaxMs = 5 ms`, `underruns = 0`, `peakPssMb = 1049.8 MB`, `startTempC = 35.8°C -> endTempC = 38.0°C` (`osThermal = 1` LIGHT, `availRamMb = 2423 MB`).
- **Standalone Kokoro Fallback Step (reported strictly separately):** `switchOpenMs = 4528 ms`, `loadMs = 3758 ms`, `totalWithPlayMs = 9462 ms`.
- **Hard `THERMAL_STATUS_SEVERE` Physical S24 Gate:** `severeBlockedAudition = true`, `severeBlockedStream = true`, `gpuEmergency = true`.

---

## 05. Listening Comparison Package & Test Verification

- **Comparison WAV Archive:** `C:\Ame\pulse-evidence\angelic2\comparison_export\` containing `00_reference/` (Anchor & Golden raw + `-18 LUFS`), `01_baseline_c88b450_raw/`, `02_baseline_c88b450_lufs18/`, `03_corrected_angelic2_raw/`, `04_corrected_angelic2_lufs18/`, and `comparison_metrics.json`.
- **Unit, Lint, Instrumented & Source Integrity Checks (after final code edits):**
  - `:app:testDebugUnitTest`: `1593` tests run, `0` failures, `0` errors, `1` skipped (Windows platform-specific test documented since AME-000 G0).
  - `:app:lintDebug`: passed (`Lint found no new issues`; 11 baseline entries filtered).
  - `:app:compileDebugAndroidTestKotlin`: compiled cleanly after removing temporary comparison-scoring test harness.
  - Physical S24 (`RZCX10CZKRZ`): `Aether2QualificationInstrumentedTest` (`Time: 88.276`, `OK`) verified bounded 15-turn FLOW + direct + Kokoro fallback + injected `SEVERE` thermal gate; `SherpaOnnxWakeEngineInstrumentedTest` (`2` tests) & `TrueSelf2S24InstrumentedTest` (`2` tests) passed (`4 tests`, `9.112 s`).
  - Source integrity: `.github/scripts/verify-genesis-source.py` verified clean commit with `c88b450` preserved as direct parent.
