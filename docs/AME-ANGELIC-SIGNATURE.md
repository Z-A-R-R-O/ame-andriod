# AME — HARMONY: PROJECT ANGELIC Signature Voice Qualification

**Product Identity:** AME (`com.zarro.ame` v0.1.0)  
**Personal Identity:** Ameila (`she/her`)  
**Signature Voice:** **ANGELIC** (`res_07_soft_angelic`, `IdentityApprovalStatus.APPROVED`)  
**Target Device:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400, Xclipse 940 Vulkan 1.3.304 GPU, `RZCX10CZKRZ`)  
**Branch:** `feat/ame-001-pulse` (base commit `032cac3`)

---

## 1. Executive Summary & Honesty Statement

Zarro selected `Soft-Angelic-gratitude.wav` (`H_res_07_soft_angelic_s02`) as the golden perceptual target for Ameila's signature voice inside AME.

- **Exact Golden Reproduction:** Re-synthesizing `res_07_soft_angelic` at `16 steps`, `FULL` CFG (`cfg_mode = 0`), `Full RVQ`, `seed = 718`, `postproc = 1` on Galaxy S24 reproduced `C:\Ame\pulse-evidence\vocal-dna\raw-audio\H_res_07_soft_angelic_s02.wav` **bit-for-bit** (`SHA-256: 4ACC4BC544932D66050845B87251548C46E912676239093FF07018305F5DD669`, `60240` samples at `24000 Hz`, `max_abs_sample_diff = 0.0`, `pearson_corr = 1.0`, WeSpeaker CAM++ `cos_golden = 1.0000`).
- **Promoted Default Identity:** `res_07_soft_angelic` has been promoted as **ANGELIC** (`APPROVED`, `generationSeed = 718`, `defaultPace = 1.0f`) across `VoiceIdentityProfile.kt`, `VoiceIdentityManager`, `LLMConfig.kt`, `SettingsRepository.kt`, and `SettingsViewModel.kt`, with automatic one-shot migration from legacy `res_01_sweet_spark` defaults while keeping **Sweet Spark (Previous)** recoverable in Settings and Audition Studio.
- **Latency & RTF Honesty:** Across 50 adaptive turns inside the Android app on S24 (`Aether2QualificationInstrumentedTest`), ANGELIC achieved `medSynthMs = 1522 ms`, `p95SynthMs = 2216 ms`, `meanRtf = 0.750` (Section 27 Kotlin runtime clips: `wallMs = 1238–2107 ms`, `rtf = 0.503–0.832`, `cancelMaxMs = 1 ms`, `underruns = 0`). Across the standalone 10-emotion C++ audition deck (`C06_EO`), mean wall time was `2991 ms` and mean RTF was `1.023` (`0.86–1.11`). OmniVoice Adaptive Q8_0 does **not** meet `< 0.7` mean RTF across mixed turns (though individual longer sentences reach `0.503–0.669`), nor `< 1000 ms` total wall latency on S24; **GPU Kokoro White** remains the offline fallback for `< 0.7` RTF and thermal/memory protection.
- **Owner Listening Gate:** Final AETHER acceptance remains **PENDING owner listening sign-off** on the before/after audition clips in `C:\Ame\pulse-evidence\angelic\final_audition\` and `final_audition_lufs\`.

---

## 2. Golden Sample Provenance & Pinned Checksums

All golden assets remain immutable in `C:\Ame\pulse-evidence\vocal-dna\` and are pinned in `ResonanceIdentityCatalog`:

| Asset | Path / Identifier | Size / Format | SHA-256 |
|---|---|---|---|
| **Source Anchor WAV** | `vocal-dna/reference-audio/res_07_soft_angelic_01_anchor.wav` | `183,884 B` · `24 kHz mono S16` (`91,920` samples / `3.83s`) | `0CFD813988F1D563C69FB50E2FFF3460D95ED9A5779B83708BE70DCC4ABBBAC5` |
| **Full RVQ Conditioning** | `res_07_soft_angelic_01_anchor.rvq` | `1,012 B` (`refT = 92`, `K = 8`) | `7CA1D4A163F2762555A5924EAB1380B192EDF1D834DE0F8764AD757BB51CF8ED` |
| **Compact RVQ Conditioning** | `res_07_soft_angelic_compact.rvq` | `396 B` (`refT = 36`, `K = 8`) | `6980DB5F021FBDD2DD502764B6883061266A78DE7B41DDAD7075C49474C7B424` |
| **Golden Raw Synthesis** | `vocal-dna/raw-audio/H_res_07_soft_angelic_s02.wav` | `120,524 B` · `60,240` samples (`2.51s`) | `4ACC4BC544932D66050845B87251548C46E912676239093FF07018305F5DD669` |
| **Golden Loudness-Matched (-18 LUFS)** | `vocal-dna/loudness-matched/H_res_07_soft_angelic_s02.wav` | `120,524 B` · `-18.0 LUFS` (`peak = 0.71112`) | `5D20DB7F68F719DEF56EA848C05E5B93444A3791344E6CB1C36B45D118153518` |
| **Acoustic LM Model** | `omnivoice-base-Q8_0.gguf` | `620.9 MB` weights | `2882D887921798AEA13D45236556BDF8012842AB6F8CD2690943EEAD6289F298` |
| **Audio Tokenizer / DAC** | `omnivoice-tokenizer-Q4_K_M.gguf` | `486 tensors` (`24 kHz`) | `988FC32BC699BCE361C44E9AF8383BE9811960441F293EB5AB4EC6BF6386378D` |

### Exact Golden Generation Parameters
- **Reference Transcript (Full):** `"Hey Zarro! I am Ame, and everything is ready whenever you want to begin."`
- **Anchor Creation Prompt:** `"female, young adult, moderate pitch, british accent"` (`12 steps`, `FULL` CFG, `seed = 718`, `F0 mean = 198.78 Hz`, `DC = -2.85e-6`).
- **Golden Utterance Text (`H_res_07_soft_angelic_s02`):** `"Awwww... really? Thank youuuu! That's so sweet."`
- **MaskGIT / Sampling Config (`diag_vocal_dna.cpp`):** `steps = 16`, `cfg_schedule_mode = 0 (FULL)`, `guidance_scale = 2.0`, `t_shift = 0.1`, `layer_penalty_factor = 5.0`, `position_temperature = 5.0`, `class_temperature = 0.0`, `seed = 718`, `lang = "en"`, `denoise = true`, `preprocess_prompt = true`, `postproc = true`.
- *Note on anchor preservation:* `res_07_soft_angelic_01_anchor.rvq` and `_compact.rvq` remain the conditioning anchors; the gratitude recording (`s02`, `F0 mean = 343.51 Hz`) was **not** substituted as a conditioning anchor so calm speech stays centered around `~198–205 Hz` while excited/grateful inflections rise organically.

---

## 3. S24 CFG Schedule, RVQ Length & Expressive Vowel Sweep (46 Utterances)

Measured on Galaxy S24 (`sweep_timings.tsv`, `sweep_full_results.json`, `sweep_acoustics.json`, evaluated with WeSpeaker CAM++ and Whisper Small INT8):

| Config | RVQ | Steps | CFG Mode | Mean RTF | Mean Wall (ms) | Cos (Anchor) | Cos (Golden s02) | Mean WER | Mean F0 (Hz) | HNR (dB) | CPPS (dB) | Max \|DC\| |
|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `G16_FULL` (Golden) | Full | 16 | `FULL (0)` | 3.849 | 8188.6 | 0.7148 | 0.7113 | 0.305 | 275.1 | 13.46 | 10.49 | 0.000077 |
| `E08_FULL` (`EXPRESSIVE`) | Full | 8 | `FULL (0)` | 3.175 | 6728.3 | 0.7095 | 0.5797 | 0.249 | 295.4 | 11.53 | 9.22 | 0.000076 |
| `E06_FULL` | Full | 6 | `FULL (0)` | 2.471 | 5344.4 | 0.6553 | 0.5999 | 0.263 | 277.1 | 11.28 | 9.29 | 0.000088 |
| `E08_EO` | Full | 8 | `EVEN_ODD (1)` | 2.645 | 5626.4 | 0.5598 | 0.4599 | 0.235 | 313.6 | 8.83 | 8.13 | 0.000041 |
| `E06_EO` | Full | 6 | `EVEN_ODD (1)` | 2.046 | 4466.4 | 0.5454 | 0.4958 | 0.689 | 281.4 | 9.47 | 8.75 | 0.000058 |
| `E08_F2` | Full | 8 | `FIRST_2 (2)` | 2.119 | 4552.2 | 0.5367 | 0.4616 | 0.449 | 253.5 | 10.15 | 8.54 | 0.000056 |
| `E06_F2` | Full | 6 | `FIRST_2 (2)` | 1.759 | 3831.1 | 0.5148 | 0.4570 | 0.435 | 251.9 | 7.87 | 8.27 | 0.000110 |
| `E04_F2` | Full | 4 | `FIRST_2 (2)` | 1.346 | 2933.4 | 0.5806 | 0.4946 | 0.590 | 263.7 | 8.72 | 7.73 | 0.000247 |
| `C06_F2` | Compact | 6 | `FIRST_2 (2)` | 1.257 | 2645.4 | 0.6478 | 0.5151 | 0.424 | 226.7 | 15.78 | 10.81 | 0.000062 |
| **`C06_EO` (`DAILY/AUTO`)** | **Compact** | **6** | **`EVEN_ODD (1)`** | **1.211** | **2520.4** | **0.6796** | **0.5610** | **0.263** | **254.1** | **12.56** | **9.40** | **0.000125** |
| `E08_S0` | Full | 8 | `STEP0_ONLY (3)` | 1.979 | 4307.2 | 0.4242 | 0.4615 | 0.342 | 348.3 | 13.50 | 9.06 | 0.000304 |

**Key findings from sweep:**
1. **`C06_EO` (Compact RVQ, 6 steps, `EVEN_ODD`)** is the clear daily winner: fastest sweep mean (`2520.4 ms`, `1.211 RTF`), `cos_anchor = 0.6796` (vs `0.51–0.56` on Full RVQ with `EVEN_ODD`/`FIRST_2`), and `WER = 0.263`.
2. **`E08_FULL` (`EXPRESSIVE`)** restores `FULL` CFG (`cos_anchor = 0.7095`, `WER = 0.249`) at 8 steps instead of the weaker `10 steps EVEN_ODD`. **`ULTRA` (`G16_FULL`)** is pinned to `16 steps FULL CFG` matching Golden `Soft-Angelic-gratitude.wav`.
3. **Expressive vowels (`s02` vs `s02flat`):** Keeping expressive stretches (`"Awwww... really? Thank youuuu!"`) yielded `dur = 2.51s`, `cos_golden = 1.0000` at `G16_FULL` (vs `2.18s`, `cos_golden = 0.6153` when flattened), while `C06_EO_s02` transcribed cleanly as `"Really? Thank you! That's so sweet."`.

---

## 4. HARMONY Engineering Corrections Implemented

1. **Identity Promotion & Safe Recoverable Migration** (`VoiceIdentityProfile.kt`, `LLMConfig.kt`, `SettingsRepository.kt`, `SettingsViewModel.kt`):
   - `ANGELIC` (`res_07_soft_angelic`) is promoted to `APPROVED` primary default (`ANGELIC_IDENTITY_ID`, `defaultPace = 1.0f`, `generationSeed = 718L`) with pinned SHA-256 reference checksum.
   - `res_01_sweet_spark` is retained as `"Sweet Spark (Previous)"` (`PROVISIONAL`, selectable in Settings and Audition Studio).
   - One-shot `angelicIdentityMigrated` flags in both `VoiceIdentityStoreSnapshot` and `LLMConfig` upgrade persisted `res_01_sweet_spark` installs once without overriding any subsequent manual switch-back.
2. **Pitch-Preserving CADENCE Pace Scaling** (`OmniVoiceTtsEngine.kt`):
   - Replaced pitch-shifting `PcmAudioUtils.resampleLinear(...)` inside `applySimplePaceStretchIfNeeded` with `CadenceAudioTimeScaler.applyPitchPreservingRate(...)` (WSOLA) so pace changes preserve ANGELIC's fundamental pitch contour `F0`.
3. **DC Offset Guard** (`SherpaKokoroTtsEngine.kt`, `OmniVoiceTtsEngine.kt`):
   - Added `PcmAudioUtils.removeDcOffsetIfNeeded(samples, threshold = 0.0015f)` invoked at the entry of `OmniVoiceTtsEngine.trimChunkEdges`. Legacy Sweet Spark exhibited up to `|DC| = 0.048535`; ANGELIC raw output measured `<= 0.000125`, and post-guard runtime Kotlin WAVs measured `<= 0.000085`.
4. **Expressive Vowel Preservation & Nonverbal Guard** (`ExpressiveSpeechRenderer.kt`):
   - `renderOmniVoiceInternal` now preserves expressive vowel stretches up to 4 letters (`"Awwww"`, `"youuuu"`, `"Yessss"`, `"Hmmmm"`) when `personalityMode != FOCUSED`, `expressionMode != ORIGINAL_WHITE`, and `expressivenessIntensity >= 0.40f`, while clamping extreme 5+ letter runs (`"Awwwwwww" -> "Awwww"`).
5. **CFG & Thermal Policy Calibration** (`OmniVoiceAdaptiveController.kt`, `VoiceThermalPolicy.kt`):
   - Calibrated `VoiceThermalPolicy` sustained thresholds from unrealistically tight desktop expectations (`1.05f / 1.40f / 0.88f`) to S24-measured thresholds (`SUSTAINED_SLOW_RTF_THRESHOLD = 1.65f`, `CRITICAL_RTF_THRESHOLD = 2.25f`, `RECOVERY_RTF_THRESHOLD = 1.35f`) so cool `C06_EO` turns do not trigger false immediate Kokoro fallbacks while genuine GPU overheating / RAM scarcity escalates and recovers reliably.
6. **True Self II Synthetic KWS Speed Alignment** (`TrueSelf2S24InstrumentedTest.kt`):
   - Calibrated synthetic Kokoro KWS probe `"Hey Ameila, what time is it?"` to `speed = 1.0f` (matching `qualify_ameila_phonetics_and_kws.py` and ANGELIC `1.0x` pace; measured in both Python and S24 that `0.96f` synthetic Kokoro borders the `keywordsScore = 1.75` Zipformer beam threshold and returns `null`).

---

## 5. 10-Scenario Emotional Generalization & Before/After S24 Results

All 34 audition WAVs were generated on Galaxy S24 (`audition_manifest.tsv` -> `C:\Ame\pulse-evidence\angelic\final_audition\` and `-18 LUFS` normalized copies in `final_audition_lufs\`):

### Aggregate Comparison
| Voice / Profile | Clips | Mean Wall (ms) | Mean RTF | Cos (Anchor) | Cos (Golden) | Mean WER | Max \|DC\| |
|---|---:|---:|---:|---:|---:|---:|---:|
| **BEFORE: Sweet Spark (Legacy `E06_F2`)** | 4 | 3403 | 1.438 | 0.1306 | 0.3053 | 0.312 | `0.048535` |
| **AFTER: ANGELIC Daily (`C06_EO`)** | **10** | **2991** | **1.023** | **0.7014** | **0.5705** | **0.174** | **`0.000125`** |
| **AFTER: ANGELIC Expressive (`E08_FULL`)** | 10 | 7669 | 2.526 | 0.7660 | 0.6014 | 0.145 | `0.000076` |
| **AFTER: ANGELIC Golden (`G16_FULL`)** | 10 | 16131 | 5.340 | 0.7876 | 0.6485 | 0.192 | `0.000077` |

### Per-Scenario ANGELIC Daily (`C06_EO`) Breakdown on Galaxy S24
| Scenario | Utterance Text | Wall (ms) | RTF | F0 Mean/Med (Hz) | HNR / CPPS (dB) | Cos (Anchor) | WER | Whisper Small Transcript |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 01 Everyday | `"Hey, Zarro! How was your day?"` | 2028 | 1.10 | 200.1 / 194.3 | 14.16 / 11.68 | 0.669 | 0.17 | `"Hey Zaro, how was your day?"` |
| 02 Gratitude | `"Awwww... really? Thank youuuu! That's so sweet."` | 2176 | 0.91 | 415.8 / 458.2 | 12.26 / 6.34 | 0.466 | 0.29 | `"Really? Thank you! That's so sweet."` |
| 03 Playful teasing | `"Wait, did you actually debug that at midnight? You're trouble."` | 3202 | 1.04 | 190.0 / 181.3 | 8.84 / 9.58 | 0.626 | 0.00 | `"Wait, did you actually debug that at midnight? You're trouble."` |
| 04 Laughter | `"[laughter] Oh my gosh, that's hilarious!"` | 2304 | 1.08 | 204.6 / 203.5 | 10.85 / 9.16 | 0.753 | 0.00 | `"Oh my gosh, that's hilarious."` |
| 05 Caring | `"[sigh] You've had a really long day, Zarro..."` | 3467 | 0.96 | 194.3 / 190.7 | 14.29 / 10.93 | 0.813 | 0.07 | `"You've had a really long day, Zaro. Take a breath and rest for a bit."` |
| 06 Surprise | `"[surprise-oh] Wait, really? It compiled cleanly..."` | 3386 | 0.96 | 218.0 / 200.3 | 14.11 / 11.19 | 0.747 | 0.10 | `"Oh wait, really? It compiled cleanly on the very first run?"` |
| 07 Hesitation | `"Hmmmm... let me think for a second..."` | 3327 | 1.11 | 200.3 / 197.4 | 15.83 / 10.46 | 0.672 | 0.07 | `"Hmm, let me think for a second. I think we can do that cleaner."` |
| 08 Excitement | `"Yessss! Everything passed, Zarro, we actually nailed it!"` | 3255 | 1.11 | 191.7 / 177.4 | 14.78 / 10.30 | 0.633 | 0.38 | `"Yes! Everything past Zaro, we actually nailed it."` |
| 09 Goodnight | `"Goodnight, Zarro. Rest well, okay?"` | 2246 | 1.10 | 196.1 / 180.9 | 12.97 / 10.42 | 0.831 | 0.60 | `"Good night Zaro, rest well okay."` |
| 10 Professional | `"Your local audio pipeline keeps voice buffers volatile..."` | 4520 | 0.86 | 204.8 / 188.6 | 14.03 / 10.51 | 0.805 | 0.07 | `"Your local audio pipeline keeps voice buffers volatile in memory with a hardware-enforced cancellation."` |

---

## 6. Kotlin Runtime & Automated Test Verification

- **Unit Tests (`:app:testDebugUnitTest`):** `tests=1591, failures=0, errors=0, skipped=1` (the single skipped test is the pre-existing Linux-only storage case documented since G0). Covers ANGELIC promotion, legacy Sweet Spark migration + recovery preservation, WSOLA pitch-preserving cadence scaling, DC offset guard, vowel preservation, S24 thermal hysteresis (`1.21x` COOL -> `1.90x` HOT), and `16 steps FULL CFG` Ultra mode.
- **Android Lint (`:app:lintDebug`):** `0` new issues (`11` pre-existing baseline items in `lint-baseline.xml`).
- **Galaxy S24 Instrumentation (`SherpaOnnxWakeEngineInstrumentedTest`, `TrueSelf2S24InstrumentedTest`, `Aether2QualificationInstrumentedTest`):** **`OK (5 tests)`** in `148.884 s`.
  - Active identity confirmed on device: `IDENTITY=res_07_soft_angelic`, `compactRefT=36`, `cacheTag=omnivoice-base-Q8_0:2882d887|omnivoice-tokenizer-Q4_K_M:988fc32b|0cfd813988f1d563c69fb50e2fff3460d95ed9a5779b83708be70dcc4abbbac5|2102507233|-2122776756`.
  - 50-turn sustained S24 runtime (`AETHER2_50_TURNS`): `ovInitMs=3018`, `medSynthMs=1522`, `p95SynthMs=2216`, `meanRtf=0.750`, `fallbackTransitions=0`, `cancelMaxMs=1`, `underruns=0`, `peakPssMb=1085.4`, `startTempC=39.0 -> endTempC=44.0`, `osThermal=3`, `availRamMb=2148`, followed by clean Kokoro GPU fallback transition verification.
  - Kotlin Section 27 WAVs (`C:\Ame\pulse-evidence\angelic\s24_app_qual\s27_*_kotlin_adaptive.wav`): `wallMs=1238–2107 ms`, `rtf=0.503–0.832`, `cos_anchor` mean `0.5058` (`0.7820` calm excitement / `0.7545` tech clarity), DC mean `<= 0.000085`.
- **Debug ARM64 APK Receipt:**
  - `C:\Ame\pulse-evidence\angelic\receipts\ame-0.1.0-harmony-angelic-arm64-debug.apk`
  - `SHA-256: 258B20206387B72AB8E8F188627864C3A3196713C93462F2CE99FB0D1F7D3665`

---

## 7. Remaining Gate Before Final Acceptance

1. **Owner Listening Approval:** Zarro listens to `C:\Ame\pulse-evidence\angelic\final_audition\` (raw) or `C:\Ame\pulse-evidence\angelic\final_audition_lufs\` (`-18 LUFS` normalized) — comparing `00_REF_Soft-Angelic-gratitude_golden_*`, `00_REF_Kokoro_White_af_heart_s02.wav`, `BEFORE_SPK_*`, `DAILY_ANG_*`, `EXP_ANG_*`, and `GOLD_ANG_*` — and confirms whether ANGELIC daily delivery meets expectations across everyday conversation and emotional range.
2. **Real-Voice Acoustic Session:** Validate live owner microphone interruption, screen-off standby, and extended battery qualification with the newly promoted ANGELIC default build installed on `SM-S921B`.
