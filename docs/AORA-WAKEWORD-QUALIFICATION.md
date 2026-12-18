# AORA-002 Wake-Word Qualification Report (Galaxy S24)

**Device:** Samsung Galaxy S24 (`s5e9945`, Android 17 / SDK 37)  
**Test Class:** `com.opendroid.ai.core.aora.AoraS24InstrumentedTest` & `SherpaOnnxWakeEngineInstrumentedTest` (`OK (3 tests)`)  
**Engine:** Offline `sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20` (SHA-256 validated assets in `assets/wake/zh-en-3m`)

## 1. Simultaneous 6-Phrase Coverage (`WakePhraseMode.BOTH`)

Evaluated **321 positive wake runs** (45 perturbed real human `wake_eval` recordings + 276 Android TTS-synthesized utterances + gain/noise perturbations) with all 6 target phrases enabled simultaneously:

| Category | Observed Hits / Trials | Rate | Notes |
| :--- | :---: | :---: | :--- |
| `ameila` | **46 / 46** | **100.0%** | Primary `"Ameila"` phoneme sequences (`EY1` / `IY1`) |
| `hey_ameilaa` | **46 / 46** | **100.0%** | Elongated `"Hey Ameilaa"` |
| `ameilaa` | **45 / 46** | **97.8%** | Elongated `"Ameilaa"` |
| `hey_ame_v0` (human clip) | **14 / 15** | **93.3%** | Real human recording (`v0_pos_hey_ah_meh.wav` + perturbations) |
| `hey_ame_v1` (human clip) | **14 / 15** | **93.3%** | Real human recording (`v1_pos_hey_ah_meh.wav` + perturbations) |
| `ame_v1` (human clip) | **13 / 15** | **86.7%** | Real human `"Ah-meh"` (`v1_pos_ah_meh_1.wav` + perturbations) |
| `hey_ameila` (synth) | **38 / 46** | **82.6%** | Synthesized Android US TTS `"Hey Ameila"` |
| `ame` (synth) | **33 / 46** | **71.7%** | Synthesized `"Ah-meh"` phonetics |
| `hey_ame` (synth) | **23 / 46** | **50.0%** | Synthesized `"Hey Ah-meh"` (note: hyphenated TTS prosody vs human `hey_ame_v0/v1` at `93.3%`) |
| **Combined Recorded Fixtures** | **41 / 45** | **91.1%** | All real human recorded fixtures across gain/noise perturbations |
| **Combined 321-Run Suite** | **272 / 321** | **84.7%** | Includes synthetic hyphenated `"Ah-meh"` TTS prosody |

## 2. False Trigger & Own-Voice Echo Safety

| Corpus / Condition | Count Tested | False Triggers Observed | Verification Status |
| :--- | :---: | :---: | :--- |
| Negative `wake_eval` WAVs (`v0_neg_amy`, `v1_neg_hey_amy`, `v1_neg_conversation`) | 3 | **0** | **VERIFIED** |
| Unprotected raw KWS over ANGELIC audition WAVs (`lifelike_audition` + `heartbeat_audition`) | 74 WAVs | **3** (`25_compliment_smile.wav:Ame`, `12_compliment_smile.wav:Ame`, `39_pro_identity.wav:Ame`) | Motivates output echo gate & strict `@Ame` check |
| `LocalWakeWordDetector` with **AORA Output Echo Gate Active** (`setSelfOutputPlaybackActive(true)`) over all 74 ANGELIC WAVs + positive wake WAV | 75 WAVs | **0** | **VERIFIED** |
| Short transient impulse / stranger ZCR check on standalone `@Ame` (`AoraArchitectureTest`) | Unit suite | Rejected strictly | **VERIFIED** |

## 3. On-Device KWS & IGNITION Timing (S24)
- **KWS Frame Compute Latency:** Median (`p50`) = **`0.212 ms`**, `p95` = **`43.506 ms`** (chunked Zipformer pass within `100 ms` real-time frame budget).
- **Non-blocking IGNITION Handoff:** **`0 ms`** main-thread wait (`STANDBY -> IGNITION -> LISTENING` immediately transfers 300 ms pre-roll while `SileroVAD` + `Kokoro` prewarm in parallel, completing full model warm-up in **`454 ms`**).
- **Manual Live Acoustic Acceptance:** Multi-speaker distance / room-noise tests beyond the automated S24 suite remain for live interactive sessions with Zarro.
