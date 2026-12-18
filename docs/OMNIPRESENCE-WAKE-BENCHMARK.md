# AME — OMNIPRESENCE WAKE BENCHMARK (GALAXY S24)

**Device:** Samsung Galaxy S24 (`SM-S921B`, `s5e9945` Exynos 2400, Android 17 / SDK 37 preview)  
**Engine:** Sherpa-ONNX Zipformer 3M Keyword Spotting (`assets/wake/zh-en-3m`)  
**Configuration:** `WakePhraseMode.BOTH` (all 6 phrases + elongated variants active), `WakeSensitivity.BALANCED`, `WakePronunciation.AH_MEH`, `numThreads = 2`, `numTrailingBlanks = 1`

---

## 01. Physical Device Corpus Results (`AoraS24InstrumentedTest`)

Executed on physical `SM-S921B` hardware with live Sherpa-ONNX 3M native ARM64 inference:

- **Total Positive Wake Corpus (`323` trials across recorded `wake_eval` WAVs + Android TTS perturbations):** `292 / 323` matched (`90.4%`)
- **Recorded Physical `wake_eval` Subset (`75` perturbed trials):** `70 / 75` matched (`93.3%`)
- **Per-Phrase Breakdown (Clean + Gain `0.85x–1.15x` + Room Noise Perturbations):**
  - `ameila` (TTS corpus): `31 / 31` (`100%`)
  - `ameilaa` (elongated TTS): `28 / 31` (`90.3%`)
  - `hey_ameila` (TTS): `27 / 31` (`87.1%`)
  - `hey_ameilaa` (elongated TTS): `30 / 31` (`96.8%`)
  - `ame` (TTS): `24 / 31` (`77.4%`)
  - `ame_v1` (recorded WAV): `14 / 15` (`93.3%`)
  - `hey_ame` (TTS): `24 / 31` (`77.4%`)
  - `hey_ame_v0` (recorded WAV): `14 / 15` (`93.3%`)
  - `hey_ame_v1` (recorded WAV): `12 / 15` (`80.0%`)
  - `amy` (TTS): `30 / 31` (`96.8%`)
  - `amy_v0` (recorded `v0_neg_amy.wav`, now enabled as `Amy`): `15 / 15` (`100%`)
  - `hey_amy` (TTS): `28 / 31` (`90.3%`)
  - `hey_amy_v1` (recorded `v1_neg_hey_amy.wav`, now enabled as `Hey Amy`): `15 / 15` (`100%`)

---

## 02. False-Trigger Suppression, VAD Gate & Latency

- **Conversational Non-Wake Negative Fixture (`wake_eval/v1_neg_conversation.wav`):** `0` false triggers (`negative_false_triggers=0`).
- **ANGELIC II Own-Voice Playback Raw Scan (`74` generated WAVs, unguarded):** `5` raw phoneme collisions (`24_compliment_proud.wav:Amy`, `11_compliment_proud.wav:Amy`, `12_compliment_smile.wav:Ame`, `34_thoughtful_tradeoff.wav:Ame`, `39_pro_identity.wav:Amy`).
- **Self-Output Echo Guard Enabled (`LocalWakeWordDetector.setSelfOutputPlaybackActive(true)`):** `0` false triggers across all `74` ANGELIC WAVs (`self_echo_false_triggers=0`).
- **AORA VAD Silence Skip Rate (quiet ambient frames):** `100%` (`vad_silence_skip_pct=100`, preventing unnecessary ONNX invocations during room silence).
- **KWS Inference Latency per 100 ms (`1600`-sample) Audio Chunk (`AoraS24InstrumentedTest`):**
  - `p50`: `0.165 ms`
  - `p95`: `14.130 ms` (inside the `100 ms` real-time frame budget)
- **IGNITION Wake Handoff Overhead:** `0 ms` non-blocking handoff (`parallel_warm_complete_ms=369 ms`).

---

## 03. Post-Edit `AlwaysAliveS24QualificationTest` Receipt (`SM-S921B`)

Run immediately after the final `AlwaysAliveHealthStore.kt` edit (`apk SHA-256: 6F18C13973A82F2C730B2F127C22B4202EF9D066B89A8A5375A138F28AEDD3F4`):

- **Engine Init (`6` phrases active):** `949 ms` (warm cache in earlier run: `525 ms`)
- **Bundled `wake_eval` Positives:** `3 / 3` (`[Hey_Ame, Ame, Hey_Ame]`), `amyMatches=2/2`, `convFalseTriggers=0`
- **Full-Clip Decode Time (average):** `50.4 ms`
- **Heavy Model Resident Check in `:aora` Standby Test:** `!liteRt.isEngineResident()` verified prior to standby check.
- **Sentinel Survival After `OpenDroidService` Stop:** `sentinelAliveBefore=true`, `sentinelAliveAfterMainStop=true`

---

## 04. Honest Remaining Benchmark Gaps

- **Live Far-Field / Noisy-Room Spoken Human Sweep:** **Not executed** in an automated noisy acoustic chamber; live microphone recall was exercised cleanly via pre-recorded `wake_eval` fixtures, Android TTS acoustic synthesis, and S24 hardware `AudioRecord` path validation, while real human room-distance / ambient-noise wake rate remains for interactive owner usage via **Settings -> Always Alive -> Test Wake Word**.
