# AME-001 — OPERATION BLOOM × HEAR II: QUALIFICATION REPORT

**Principle:** `ZARRO FIRST. ALWAYS. ZARRO FIRST.`  
**Branch:** `feat/ame-001-pulse`  
**Rollback Checkpoint Tag:** `bloom-hear2-pre-checkpoint` (`a060400`)  
**Target Device:** Samsung Galaxy S24 (`SM-S921B`, Exynos 2400 / `s5e9945`, Xclipse 940 GPU, Android SDK 37 preview)

---

## 1. HEAR II — Microphone & ASR Root-Cause Investigation

Code inspection of `AndroidWakeAudioSource.kt`, `LocalWhisperSpeechProvider.kt`, `SherpaOnnxSpeechEngine.kt`, `SpeechRecognitionModels.kt`, and live Galaxy S24 A/B hardware benchmarks established four concrete causes of real-world speech degradation relative to clean synthetic fixtures:

1. **Premature Single-Segment Cut-off (`LocalWhisperSpeechProvider.kt`)**:
   - Previously `onAudioChunk` immediately terminated capture (`shouldFinalize = true`) on the first `vadPort.hasSegment()` trigger (`420 ms` Fast / `550 ms` Balanced) and discarded the rest of the buffered utterance, cutting off mid-sentence pauses (e.g. *"Hey Ame, ... remind me to study at 8"*) and clipping soft onset/trailing syllables.
   - **Fix**: Implemented adaptive multi-pause hangover (`adaptiveHangoverSamples`: `0.56s–0.96s`, plus extra early-speech thinking grace `< 1.1s`) and volatile PCM window slicing (`180 ms` pre-speech lead margin and `220 ms` post-speech tail margin) while preserving immediate endpointing for synthetic VAD unit-test stubs.
2. **Triple-Layer Noise Suppression Stacking (`AndroidWakeAudioSource.kt` + `LocalWhisperSpeechProvider.kt`)**:
   - Previously `VOICE_RECOGNITION` (Samsung HAL DSP) + Android OS `NoiseSuppressor` + neural GTCRN ran simultaneously, risking consonant attenuation and non-linear harmonic artifacts on speech, while `SherpaOnlineSpeechDenoiser.flush()` passed unpadded partial tail blocks (`< 256` samples) into GTCRN.
   - **Fix**: Added `VoiceInputSourceMode` (`AUTO`, `VOICE_RECOGNITION_RAW`, `MIC_UNPROCESSED`), disabled stacking Android's platform `NoiseSuppressor` whenever GTCRN is active, padded ragged GTCRN flush tails to exact `frameShift = 256`, and exposed genuine acoustic capture telemetry (`rmsDb`, `peakAmplitude`, `noiseFloorDb`, `estimatedSnrDb`, `clippedFrames`, `audioSourceLabel`).
3. **GTCRN Repetition & Cross-Script Hallucinations Observed on Galaxy S24 (`BloomHear2BenchmarkInstrumentedTest`)**:
   - Measured directly on `SM-S921B`:
     - `whisper-small-int8` on `mix_en_hi.wav`: RAW decoded in `5243 ms` (`हे, आमे प्लीस तुमरो मानिंग आत बजे रेमाँणडर सेट कर दो.`), whereas GTCRN triggered an `18,998 ms` autoregressive character-loop hallucination (`रेमाँँँँँ...`).
     - `whisper-base-int8` on `hi_01.wav`: outputted Perso-Arabic script (`کل سبہ آٹ بجے...`) instead of Devanagari, whereas `omnilingual-300m-int8` decoded `hi_01.wav`, `ta_01.wav`, and `tl_01.wav` in `490–799 ms` with clean native scripts.
     - `whisper-base-int8` on `mix_en_hi.wav`: transcribed `"Hey Ame"` as `"Hey, Amit"`.
   - **Fix**: Added uncertainty-triggered strictly-local secondary offline escalation in `LocalWhisperSpeechProvider` for blank/fragmented outputs, repeated character hallucination loops (`(.)\1{6,}`), and Perso-Arabic script mismatches when Devanagari Hindi (`hi`) is requested.
4. **Lack of Contextual Alias Disambiguation & Personal Dictionary (`SpeechUnderstandingEngine.kt`, `PersonalDictionary.kt`)**:
   - **Fix**: Implemented `SpeechUnderstandingEngine` + `PersonalDictionary` + `SpeechCorrectionLearner`:
     - Context-gated `"Amy"` / `"Ami"` / `"Amit"` → `"Ame"` normalization ONLY in assistant-addressed context (*"Hey Amy, set a timer"*, *"Hey Amit please check calendar"*), keeping third-person mentions (*"Call Amy at 5 pm"*, *"Call Amit tomorrow morning"*) untouched.
     - Canonical mappings for **`Zarro`** (`Zaa - Roo`, aliases `Zara`/`Zaro`/`Sarro`, guarding numerical `"zero percent"`), **`Zenro`**, and **`OpenDroid`**.
     - Explicit/follow-up correction learning (*"No Ame, I said Zarro not Zara"*, *"Change Zeno to Zenro"*) storing only text pairs (zero raw mic audio) with Settings controls to disable/delete/clear.
     - Honest `AsrConfidenceSignal` (`HIGH`/`MEDIUM`/`LOW`/`UNKNOWN`) backed solely by real cross-pass agreement or measured SNR — never fabricated percentages.

---

## 2. Operation BLOOM — Architecture Delivered

- **Personality Core V2 (`AmeIdentityCore.kt` `ame-identity-v2.0`, `PersonalityModels.kt`)**: Preserves `"Ame"`, `"she/her"`, `"ZARRO FIRST. ALWAYS. ZARRO FIRST."`, and honest OpenDroid/provider transparency across 6 adaptive modes (`EVERYDAY`, `PLAYFUL`, `CARING`, `FOCUSED`, `CELEBRATION`, `CALM`), compactly injected into existing single-turn FLASH prompts without adding extra sequential LLM round-trips.
- **`ConversationEmotionEngine.kt`**: Evaluates wording, sarcasm/dry frustration markers (*"Oh great, another crash"*), celebration vs negated success (*"won't"*), exam stress, tiredness/late-night cues, technical work intent, and multi-turn history into tentative emotions without fabricating emotions from mic amplitude.
- **`ExpressiveSpeechRenderer.kt`**: Separates UI `displayedText` from `normalizedSpokenText`, strips internal emotion/stage directives (`[caring]`, `(softly)`, `<pause/>`), enforces `"Zarro"` → `"Zah-roo"` (`Zaa - Roo`), `"Ame"` → `"Ah-meh"`, `"Zenro"` → `"Zen-roh"`, and normalizes elongated conversational spellings (`Heyyy`, `Zarrooo`, `Awww`, `Hmmmm`, `Yessss`, `Ohhh`, `Hehe`, `Goodnighttt`) cleanly before LiteRT GPU Kokoro (`af_heart`, `0.96x`) synthesis.
- **Race Fix in `MediaPipeKokoroTtsEngine.kt`**: Dispatches `onCompleted(natural)` prior to `doneLatch.countDown()` in `LiteRtStreamSession.dispatchCompletion` so callers awaiting stream completion observe final callback state deterministically.
- **Settings UI (`SettingsScreen.kt`, `SettingsViewModel.kt`, `LLMConfig.kt`)**:
  - `Identity`: **Personality & Expression (BLOOM)** card (Automatic Contextual Adaptation, Professional Mode, Natural Expressive Spelling, Intensity/Playfulness/Warmth sliders, Response Length & Emoji Preference chips, Expressive Voice Preview).
  - `Voice`: **Microphone Audio Source**, **Personal Dictionary & Speech Learning** (add/remove/scope entries, toggle/clear learned corrections).

---

## 3. Observed Verification & S24 Hardware Results

### 3.1 Unit Tests, Lint & Source Policy (Final Code)
- **Full Unit Regression Suite** (`./gradlew :app:testDebugUnitTest`): `tests=1553, failures=0, errors=0, skipped=1` (the 1 skipped test is the pre-existing Linux-only platform test carried forward from Genesis/Pulse).
  - Includes **`SpeechUnderstandingAndHear2Test`** (52 contextual disambiguation, multilingual mixed-script, correction learning, adaptive pause hangover + secondary escalation cases) and **`BloomPersonalityAndEmotionTest`** (105 emotional/multi-turn/sarcasm/mode scenarios + expressive rendering + Personality Core V2).
- **Android Lint** (`./gradlew :app:lintDebug` & `lintVitalRelease`): **0 new issues** (`Lint found no new issues`).
- **Source Integrity Policy** (`.github/scripts/verify-genesis-source.py`): Upstream Genesis baseline preserved; all downstream paths tracked.

### 3.2 Galaxy S24 (`SM-S921B`) Hardware Measurements (`BloomHear2BenchmarkInstrumentedTest`)
Command: `am instrument -w -e class com.opendroid.ai.core.voice.BloomHear2BenchmarkInstrumentedTest com.zarro.ame.test/androidx.test.runner.AndroidJUnitRunner` -> **`OK (1 test)` in `112.707s`**.

| Stage / Item | Observed Result on `SM-S921B` |
|---|---|
| `GTCRN` Init (`gtcrn_simple.onnx`) | `ok=true` (`rawRms=0.0648–0.1025`, `cleanRms=0.0637–0.1021`) |
| `whisper-base-int8` (`en`/`ta`/`hi`/`tl`/`mix_en_hi`) | Raw `468–845 ms`, GTCRN `429–834 ms`; `mix_en_hi` raw/GTCRN emitted `"Hey, Amit..."` (now handled cleanly via `ASSISTANT_CONTEXT_ONLY`) |
| `whisper-small-int8` (`en`/`ta`/`hi`/`tl`/`mix_en_hi`) | Raw `1425–5243 ms`; GTCRN caused `18,998 ms` loop on `mix_en_hi` (loop escalation guard added) |
| `omnilingual-300m-int8` (`en`/`ta`/`hi`/`tl`/`mix_en_hi`) | Raw `490–799 ms`, GTCRN `526–879 ms` (clean Tamil, Hindi Devanagari, Tagalog) |
| GPU Kokoro `af_heart` (`0.96x`) — `Heyyy, Zarrooo!` → `Hey, Zah-roo!` | `firstAudioMs=1195`, `totalMs=3256`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Awww, what happened?` | `firstAudioMs=1085`, `totalMs=2085`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Hmmmm, let me think.` → `Hmm, let me think.` | `firstAudioMs=1048`, `totalMs=2194`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Yessss! We finally did it!` → `Yes! We finally did it!` | `firstAudioMs=1012`, `totalMs=3823`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Ohhh, now I understand.` → `Oh, now I understand.` | `firstAudioMs=1120`, `totalMs=2374`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Hehe, really?` | `firstAudioMs=998`, `totalMs=1933`, natural completion, 0 underruns |
| GPU Kokoro `af_heart` (`0.96x`) — `Goodnighttt, Zarro.` → `Goodnight, Zarro.` (`Zah-roo` applied internally) | `firstAudioMs=1325`, `totalMs=2399`, natural completion, 0 underruns |

### 3.3 ARM64 APK Receipts (`-PtargetAbi=arm64-v8a`, 16 KB Aligned)
- **Debug APK**: `100,834,481` bytes | SHA-256: `D93B42A610E472F8ED38453447BDD29B6D7A9501297432EB5C1D10BF7CB31921` | `zipalign -c -P 16`: Verification successful
- **Unsigned Release APK**: `80,960,760` bytes | SHA-256: `EC5BD9E1E320119DE3119F201536B82F07CBEABDBF5FD796BC0FA93D03BC63D3` | `zipalign -c -P 16`: Verification successful

---

## 4. Known Limitations & Pending Owner Validation

- **Live Owner Acoustic & Subjective Qualification (DEFERRED TO OWNER SESSION)**: Automated fixture tests prove offline ASR throughput/regressions and GPU Kokoro playback stability, **not** owner subjective voice charm or real-room microphone WER across distances/accents.
- **Multilingual Mixed-Script Accuracy**: Offline INT8 models still misspell occasional code-switched words (`mix_en_hi` shifted into Gujarati script on Omnilingual and Devanagari phonetic transliteration on Whisper); owner live mic testing is required to decide between `Auto (Whisper Base + Secondary Escalation)`, `Omnilingual 300M`, or `System` per language preference.
- **Linux CI Platform Test**: Pre-existing 1 skipped Linux platform test remains deferred per Genesis/Pulse owner scope.

---

## 5. Interactive Operation SYNC × HEAR II Testing Guide for Zarro

1. **Pronunciation & Expressive Voice Check** (`Settings → Ame Identity & Personality`):
   - Tap **"Preview Expressive Voice (Ame White)"** to verify *"Zarro"* sounds clearly like **"Zaa - Roo"** and expressive cues flow without stuttering or clipped letters.
   - Adjust *Expression Intensity*, *Playfulness*, *Warmth*, and *Professional Mode*, then try *"Yay I finished my exam!"*, *"Ugh this bug won't go away"*, *"Goodnight Ame, exhausted today"*, and *"Check git status"* in Chat.
2. **Real-Microphone Multi-Pause & Disambiguation Check** (`Settings → Voice & Wake Detection`):
   - Speak with a natural mid-sentence pause: *"Hey Ame ... remind me to study at eight"* (confirm Ame waits instead of cutting you off mid-thought).
   - Compare **"Hey Amy, check my alarm"** (should become *"Hey Ame..."*) vs **"Call Amy at 5 pm"** (must stay *"Call Amy..."*).
   - Test a spoken correction (*"No Ame, I said Zarro not Zara"*) and confirm `"Zaro -> Zarro"` appears under *Learned from Spoken Corrections* (with one-tap *Clear Learned* available anytime).
   - If room echo or low volume persists on S24, test toggling *Microphone Audio Source* between **Smart Auto** and **Direct Raw Mic**, or disabling *Neural Noise Suppression (GTCRN)*.
